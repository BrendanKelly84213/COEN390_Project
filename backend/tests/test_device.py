import asyncio
import json
import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

from app.alerts import AlertMonitor
from app.control import FakeGPIOBackend, OutletController
from app.device import (
    DeviceIdentity,
    build_qr_payload,
    derive_claim_code,
    resolve_device_id,
)
from app.firebase_store import FirebaseStore
from app.main import poll_once
from tests.test_firebase_alerts import FakeClient


class DeviceIdentityTests(unittest.TestCase):
    def test_reads_raspberry_pi_devicetree_serial(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            dt_file = Path(tmpdir) / "serial-number"
            dt_file.write_bytes(b"100000008A3F2C11\x00")
            with mock.patch.dict(os.environ, {}, clear=True):
                device_id = resolve_device_id(
                    dt_serial_path=dt_file,
                    cpuinfo_path=Path(tmpdir) / "missing",
                    id_file=Path(tmpdir) / "device_id",
                )
        self.assertEqual(device_id, "100000008a3f2c11")

    def test_falls_back_to_cpuinfo_serial(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            cpuinfo = Path(tmpdir) / "cpuinfo"
            cpuinfo.write_text(
                "Hardware\t: BCM2835\nSerial\t\t: 00000000deadbeef\n",
                encoding="utf-8",
            )
            with mock.patch.dict(os.environ, {}, clear=True):
                device_id = resolve_device_id(
                    dt_serial_path=Path(tmpdir) / "missing",
                    cpuinfo_path=cpuinfo,
                    id_file=Path(tmpdir) / "device_id",
                )
        self.assertEqual(device_id, "00000000deadbeef")

    def test_persists_generated_id_on_non_pi_machine(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            id_file = Path(tmpdir) / "nested" / "device_id"
            with mock.patch.dict(os.environ, {}, clear=True):
                first = resolve_device_id(
                    dt_serial_path=Path(tmpdir) / "missing1",
                    cpuinfo_path=Path(tmpdir) / "missing2",
                    id_file=id_file,
                )
                second = resolve_device_id(
                    dt_serial_path=Path(tmpdir) / "missing1",
                    cpuinfo_path=Path(tmpdir) / "missing2",
                    id_file=id_file,
                )
        self.assertTrue(first.startswith("dev-"))
        self.assertEqual(first, second)

    def test_env_override_takes_precedence(self) -> None:
        with mock.patch.dict(
            os.environ, {"FIREBASE_DEVICE_ID": "pi-custom-01"}, clear=True
        ):
            self.assertEqual(resolve_device_id(), "pi-custom-01")

    def test_claim_code_and_qr_payload_are_deterministic(self) -> None:
        with mock.patch.dict(os.environ, {}, clear=True):
            code_a = derive_claim_code("100000008a3f2c11")
            code_b = derive_claim_code("100000008a3f2c11")
        self.assertEqual(code_a, code_b)
        self.assertRegex(code_a, r"^[2-9A-HJ-NP-Z]{4}-[2-9A-HJ-NP-Z]{4}$")

        payload = json.loads(build_qr_payload("100000008a3f2c11", code_a))
        self.assertEqual(
            payload,
            {"device_id": "100000008a3f2c11", "claim_code": code_a},
        )


class DeviceRegistrationAndDiscoveryTests(unittest.TestCase):
    def setUp(self) -> None:
        self.client = FakeClient()
        self.identity = DeviceIdentity(
            device_id="100000008a3f2c11",
            claim_code="A7K9-2P3Q",
            hostname="romepi5",
        )
        self.store = FirebaseStore(
            self.client,
            device_identity=self.identity,
            max_terrariums=2,
            max_attempts=1,
            retry_backoff_s=0,
        )

    def test_register_device_creates_unclaimed_and_preserves_claimed_fields(
        self,
    ) -> None:
        doc = self.store.register_device(force=True)
        self.assertIsNotNone(doc)
        assert doc is not None
        self.assertEqual(doc["device_id"], "100000008a3f2c11")
        self.assertEqual(doc["claim_code"], "A7K9-2P3Q")
        self.assertEqual(doc["status"], "unclaimed")

        # Simulate Android app claiming the device in Firestore.
        self.client.documents["devices/100000008a3f2c11"].update(
            {
                "status": "claimed",
                "owner_uid": "user_42",
                "terrarium_ids": ["t1"],
            }
        )

        # Next heartbeat must preserve claimed status and owner_uid.
        refreshed = self.store.register_device(force=True)
        assert refreshed is not None
        self.assertEqual(refreshed["status"], "claimed")
        self.assertEqual(refreshed["owner_uid"], "user_42")
        self.assertEqual(
            self.client.documents["devices/100000008a3f2c11"]["status"], "claimed"
        )

    def test_unclaimed_device_does_not_read_other_users_terrariums(self) -> None:
        self.client.documents["terrariums/someone_elses"] = {
            "name": "Not Mine",
            "device_id": "other-pi-999",
        }
        self.client.documents["terrariums/unassigned"] = {"name": "Unassigned"}

        terrariums = self.store.get_terrariums(force=True)
        self.assertEqual(terrariums, [])

    def test_discovers_terrariums_by_device_id_and_device_doc_list_capped_at_two(
        self,
    ) -> None:
        self.client.documents["terrariums/t1"] = {
            "name": "Tank 1",
            "device_id": "100000008a3f2c11",
        }
        self.client.documents["terrariums/t2"] = {
            "name": "Tank 2",
            "deviceId": "100000008a3f2c11",
        }
        self.client.documents["terrariums/t3"] = {
            "name": "Tank 3",
        }
        self.client.documents["terrariums/other"] = {
            "name": "Other Pi",
            "device_id": "other-pi",
        }
        self.client.documents["devices/100000008a3f2c11"] = {
            "status": "claimed",
            "terrarium_ids": ["t2", "t3"],
        }

        terrariums = self.store.get_terrariums(force=True)
        assert terrariums is not None
        self.assertEqual([t.terrarium_id for t in terrariums], ["t1", "t2"])

    def test_poll_once_registers_device_and_discovers_terrarium_automatically(
        self,
    ) -> None:
        self.client.documents["terrariums/t_auto"] = {
            "name": "Auto Discovered",
            "device_id": "100000008a3f2c11",
        }
        self.client.documents["terrariums/t_auto/sensors/sensor_00"] = {
            "model": "SHT35",
            "bus_id": "0",
            "i2c_address": "0x44",
            "type": "humidity|temperature",
        }
        self.client.documents["terrariums/t_auto/outlets/outlet_1"] = {
            "name": "Heater",
            "type": "Heat",
            "gpio": 17,
            "sensorId": "sensor_00",
            "controlModeAuto": True,
            "sensorThresholdLow": 24.0,
            "sensorThresholdHigh": 28.0,
            "actualState": False,
        }

        backend = FakeGPIOBackend()
        fake_app = SimpleNamespace(
            state=SimpleNamespace(
                latest=None,
                terrariums=[],
                outlet_results=[],
                device_doc=None,
                device_identity=self.identity,
                firebase=self.store,
                alert_monitor=AlertMonitor(repeat_after_s=300),
                outlet_controller=OutletController(backend),
            )
        )

        with mock.patch("app.sht31.sht31_read", return_value=(21.0, 50.0)):
            asyncio.run(poll_once(fake_app))

        self.assertIn("devices/100000008a3f2c11", self.client.documents)
        self.assertEqual(
            [t.terrarium_id for t in fake_app.state.terrariums], ["t_auto"]
        )
        self.assertEqual(backend.pins, {17: True})
        self.assertTrue(
            self.client.documents["terrariums/t_auto/outlets/outlet_1"]["actualState"]
        )


if __name__ == "__main__":
    unittest.main()
