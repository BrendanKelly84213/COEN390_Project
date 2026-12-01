import asyncio
import os
import unittest
from types import SimpleNamespace
from unittest import mock

from app.alerts import AlertMonitor
from app.control import (
    FakeGPIOBackend,
    OutletController,
    PiGPIOBackend,
    build_gpio_backend,
    evaluate_outlet_state,
    validate_outlet_gpios,
)
from app.firebase_store import FirebaseStore
from app.main import poll_once
from app.models import ControlThresholds, OutletConfig, SensorConfig, TerrariumConfig
from tests.test_firebase_alerts import FakeClient


def make_outlet(
    *,
    terrarium_id: str = "t1",
    outlet_id: str = "outlet_heat",
    outlet_type: str = "Heat",
    gpio: int | None = 17,
    switchable: bool = True,
    sensor_id: str | None = "sensor_00",
    control_mode: str = "auto",
    desired_state: bool = False,
    actual_state: bool = False,
    low: float | None = 24.0,
    high: float | None = 28.0,
) -> OutletConfig:
    return OutletConfig(
        terrarium_id=terrarium_id,
        outlet_id=outlet_id,
        name="Test Outlet",
        outlet_type=outlet_type,
        gpio=gpio,
        switchable=switchable,
        sensor_id=sensor_id,
        control_mode=control_mode,
        control_mode_auto=(control_mode == "auto"),
        desired_state=desired_state,
        actual_state=actual_state,
        control_thresholds=ControlThresholds(low=low, high=high),
    )


class OutletModelModeTests(unittest.TestCase):
    def test_parses_gpio_and_modes_from_firestore(self) -> None:
        always_on = OutletConfig.from_firestore(
            "t1",
            "o1",
            {
                "type": "Heat",
                "gpio": 17,
                "controlModeAuto": False,
                "desiredState": True,
            },
        )
        self.assertEqual(always_on.gpio, 17)
        self.assertEqual(always_on.control_mode, "always_on")

        always_off = OutletConfig.from_firestore(
            "t1",
            "o2",
            {
                "type": "Heat",
                "gpio": "27",
                "controlModeAuto": False,
                "desiredState": False,
            },
        )
        self.assertEqual(always_off.gpio, 27)
        self.assertEqual(always_off.control_mode, "always_off")

        auto_mode = OutletConfig.from_firestore(
            "t1",
            "o3",
            {
                "type": "Humidifier",
                "gpio": 22,
                "mode": "auto",
                "sensorId": "s1",
                "sensorThresholdLow": 45.0,
                "sensorThresholdHigh": 65.0,
            },
        )
        self.assertEqual(auto_mode.gpio, 22)
        self.assertEqual(auto_mode.control_mode, "auto")
        self.assertTrue(auto_mode.control_mode_auto)
        self.assertEqual(auto_mode.control_bounds(), (45.0, 65.0))


class GPIOValidationTests(unittest.TestCase):
    def test_rejects_missing_reserved_and_out_of_range_gpios(self) -> None:
        outlets = [
            make_outlet(outlet_id="missing", gpio=None),
            make_outlet(outlet_id="i2c_pin", gpio=2),
            make_outlet(outlet_id="too_high", gpio=40),
            make_outlet(outlet_id="not_switchable", gpio=17, switchable=False),
            make_outlet(outlet_id="good", gpio=18),
        ]

        valid, errors = validate_outlet_gpios(outlets)

        self.assertEqual([o.outlet_id for o in valid], ["good"])
        self.assertIn(("t1", "missing"), errors)
        self.assertIn(("t1", "i2c_pin"), errors)
        self.assertIn(("t1", "too_high"), errors)
        self.assertIn(("t1", "not_switchable"), errors)

    def test_rejects_duplicate_gpio_across_terrariums(self) -> None:
        o1 = make_outlet(terrarium_id="t1", outlet_id="heater_1", gpio=17)
        o2 = make_outlet(terrarium_id="t2", outlet_id="heater_2", gpio=17)
        o3 = make_outlet(terrarium_id="t2", outlet_id="humidifier_2", gpio=27)

        valid, errors = validate_outlet_gpios([o1, o2, o3])

        self.assertEqual([o.outlet_id for o in valid], ["humidifier_2"])
        self.assertIn("conflict", errors[("t1", "heater_1")])
        self.assertIn("conflict", errors[("t2", "heater_2")])

    def test_pi_gpio_backend_defaults_to_active_low(self) -> None:
        with mock.patch.dict(os.environ, {"GPIO_MODE": "real"}, clear=True):
            backend = build_gpio_backend()
        self.assertIsInstance(backend, PiGPIOBackend)
        assert isinstance(backend, PiGPIOBackend)
        self.assertFalse(backend._active_high)

        with mock.patch.dict(
            os.environ,
            {"GPIO_MODE": "real", "GPIO_ACTIVE_HIGH": "true"},
            clear=True,
        ):
            active_high_backend = build_gpio_backend()
        assert isinstance(active_high_backend, PiGPIOBackend)
        self.assertTrue(active_high_backend._active_high)


class HysteresisControlTests(unittest.TestCase):
    def test_manual_always_on_and_always_off(self) -> None:
        on_outlet = make_outlet(
            control_mode="always_on", desired_state=True, sensor_id=None
        )
        state, _ = evaluate_outlet_state(on_outlet, None, current_state=False)
        self.assertTrue(state)

        off_outlet = make_outlet(
            control_mode="always_off", desired_state=False, sensor_id=None
        )
        state, _ = evaluate_outlet_state(off_outlet, None, current_state=True)
        self.assertFalse(state)

    def test_heater_auto_hysteresis(self) -> None:
        heater = make_outlet(outlet_type="Heat", low=24.0, high=28.0)

        # Below min -> turn ON
        state, _ = evaluate_outlet_state(
            heater, {"temperature_c": 23.5, "humidity_pct": 50.0}, False
        )
        self.assertTrue(state)

        # Inside deadband while ON -> hold ON
        state, _ = evaluate_outlet_state(
            heater, {"temperature_c": 26.0, "humidity_pct": 50.0}, True
        )
        self.assertTrue(state)

        # Above max -> turn OFF
        state, _ = evaluate_outlet_state(
            heater, {"temperature_c": 28.5, "humidity_pct": 50.0}, True
        )
        self.assertFalse(state)

        # Inside deadband while OFF -> hold OFF
        state, _ = evaluate_outlet_state(
            heater, {"temperature_c": 26.0, "humidity_pct": 50.0}, False
        )
        self.assertFalse(state)

    def test_humidifier_auto_hysteresis(self) -> None:
        humidifier = make_outlet(outlet_type="Humidifier", low=45.0, high=65.0)

        state, _ = evaluate_outlet_state(
            humidifier, {"temperature_c": 25.0, "humidity_pct": 40.0}, False
        )
        self.assertTrue(state)

        state, _ = evaluate_outlet_state(
            humidifier, {"temperature_c": 25.0, "humidity_pct": 55.0}, True
        )
        self.assertTrue(state)

        state, _ = evaluate_outlet_state(
            humidifier, {"temperature_c": 25.0, "humidity_pct": 70.0}, True
        )
        self.assertFalse(state)

    def test_auto_mode_fails_safe_off_when_sensor_missing_or_invalid(self) -> None:
        no_sensor = make_outlet(sensor_id=None)
        self.assertFalse(evaluate_outlet_state(no_sensor, None, True)[0])

        heater = make_outlet(sensor_id="sensor_00")
        self.assertFalse(evaluate_outlet_state(heater, None, True)[0])

        # Humidifier linked to a temperature-only sensor (humidity_pct is None)
        humidifier = make_outlet(outlet_type="Humidifier", sensor_id="sensor_00")
        self.assertFalse(
            evaluate_outlet_state(
                humidifier, {"temperature_c": 20.0, "humidity_pct": None}, True
            )[0]
        )

        # Inverted thresholds (min > max)
        bad_bounds = make_outlet(low=30.0, high=20.0)
        self.assertFalse(
            evaluate_outlet_state(bad_bounds, {"temperature_c": 25.0}, True)[0]
        )


class OutletControllerIntegrationTests(unittest.TestCase):
    def test_reconfigures_and_releases_stale_or_conflicting_pins(self) -> None:
        backend = FakeGPIOBackend()
        controller = OutletController(backend)

        t1 = TerrariumConfig(
            terrarium_id="t1",
            outlets=(make_outlet(outlet_id="o1", gpio=17, control_mode="always_on"),),
        )
        results, pending = controller.apply([t1], [])
        self.assertTrue(results[0].actual_state)
        self.assertEqual(backend.pins, {17: True})
        self.assertEqual(len(pending), 1)
        controller.mark_synced(pending)

        # Re-applying unchanged state when Firestore already reflects True produces no write.
        t1_synced = TerrariumConfig(
            terrarium_id="t1",
            outlets=(
                make_outlet(
                    outlet_id="o1",
                    gpio=17,
                    control_mode="always_on",
                    actual_state=True,
                ),
            ),
        )
        _, pending_again = controller.apply([t1_synced], [])
        self.assertEqual(pending_again, [])

        # If Firestore's actualState drifts back to False externally, controller re-syncs it.
        t1_drifted = TerrariumConfig(
            terrarium_id="t1",
            outlets=(
                make_outlet(
                    outlet_id="o1",
                    gpio=17,
                    control_mode="always_on",
                    actual_state=False,
                ),
            ),
        )
        _, pending_heal = controller.apply([t1_drifted], [])
        self.assertEqual(len(pending_heal), 1)
        self.assertTrue(pending_heal[0].actual_state)

        # Reassign outlet to pin 27 -> pin 17 must be turned off & released.
        t1_moved = TerrariumConfig(
            terrarium_id="t1",
            outlets=(make_outlet(outlet_id="o1", gpio=27, control_mode="always_on"),),
        )
        controller.apply([t1_moved], [])
        self.assertNotIn(17, backend.pins)
        self.assertEqual(backend.pins, {27: True})

        # Introduce a GPIO conflict on pin 27 -> pin 27 must be released safely.
        t1_conflict = TerrariumConfig(
            terrarium_id="t1",
            outlets=(
                make_outlet(outlet_id="o1", gpio=27, control_mode="always_on"),
                make_outlet(outlet_id="o2", gpio=27, control_mode="always_on"),
            ),
        )
        conflict_results, _ = controller.apply([t1_conflict], [])
        self.assertEqual(backend.pins, {})
        self.assertTrue(all(not r.applied for r in conflict_results))

    def test_poll_once_drives_gpio_and_syncs_actual_state_to_firestore(self) -> None:
        client = FakeClient()
        client.documents["terrariums/t1"] = {"name": "Gecko World"}
        client.documents["terrariums/t1/sensors/sensor_00"] = {
            "model": "SHT35",
            "bus_id": "0",
            "i2c_address": "0x44",
            "type": "humidity|temperature",
            "outlet_id": "outlet_heat",
            "alert_thresholds": {
                "min_temperature": 18.0,
                "max_temperature": 35.0,
            },
        }
        client.documents["terrariums/t1/outlets/outlet_heat"] = {
            "name": "Basking Heater",
            "type": "Heat",
            "gpio": 17,
            "sensorId": "sensor_00",
            "controlModeAuto": True,
            "sensorThresholdLow": 24.0,
            "sensorThresholdHigh": 28.0,
            "desiredState": False,
            "actualState": False,
        }

        store = FirebaseStore(
            client,
            terrarium_ids=("t1",),
            max_attempts=1,
            retry_backoff_s=0,
        )
        backend = FakeGPIOBackend()
        controller = OutletController(backend)
        fake_app = SimpleNamespace(
            state=SimpleNamespace(
                latest=None,
                terrariums=[],
                outlet_results=[],
                firebase=store,
                alert_monitor=AlertMonitor(repeat_after_s=300),
                outlet_controller=controller,
            )
        )

        # 22.0°C is above alert min (18°C) so no alert, but below control min (24°C) -> heater ON.
        with mock.patch("app.sht31.sht31_read", return_value=(22.0, 50.0)):
            asyncio.run(poll_once(fake_app))

        self.assertEqual(backend.pins, {17: True})
        outlet_doc = client.documents["terrariums/t1/outlets/outlet_heat"]
        self.assertTrue(outlet_doc["actualState"])
        self.assertEqual(outlet_doc["gpio"], 17)
        self.assertEqual(outlet_doc["sensorThresholdLow"], 24.0)
        self.assertEqual(
            [p for p in client.documents if p.startswith("terrariums/t1/alerts/")],
            [],
        )

        # 29.0°C exceeds control max (28°C) -> heater turns OFF and syncs actualState=False.
        with mock.patch("app.sht31.sht31_read", return_value=(29.0, 50.0)):
            asyncio.run(poll_once(fake_app))

        self.assertEqual(backend.pins, {17: False})
        self.assertFalse(client.documents["terrariums/t1/outlets/outlet_heat"]["actualState"])

    def test_single_sht35_controls_both_heater_and_humidifier_independently(
        self,
    ) -> None:
        client = FakeClient()
        client.documents["terrariums/t1"] = {"name": "Gecko World"}
        client.documents["terrariums/t1/sensors/sht35_1"] = {
            "model": "SHT35",
            "bus_id": "0",
            "i2c_address": "0x44",
            "type": "humidity|temperature",
            "outlet_ids": ["outlet_heat", "outlet_hum"],
        }
        client.documents["terrariums/t1/outlets/outlet_heat"] = {
            "name": "Heat Pad",
            "type": "Heat",
            "gpio": 17,
            "sensorId": "sht35_1",
            "controlModeAuto": True,
            "sensorThresholdLow": 24.0,
            "sensorThresholdHigh": 28.0,
            "actualState": False,
        }
        client.documents["terrariums/t1/outlets/outlet_hum"] = {
            "name": "Humidifier Nozzle",
            "type": "Humidifier",
            "gpio": 27,
            "sensorId": "sht35_1",
            "controlModeAuto": True,
            "sensorThresholdLow": 45.0,
            "sensorThresholdHigh": 65.0,
            "actualState": False,
        }

        store = FirebaseStore(
            client,
            terrarium_ids=("t1",),
            max_attempts=1,
            retry_backoff_s=0,
        )
        backend = FakeGPIOBackend()
        fake_app = SimpleNamespace(
            state=SimpleNamespace(
                latest=None,
                terrariums=[],
                outlet_results=[],
                firebase=store,
                alert_monitor=AlertMonitor(repeat_after_s=300),
                outlet_controller=OutletController(backend),
            )
        )

        # Cold & humid (21°C, 70% RH) -> heater ON (GPIO 17), humidifier OFF (GPIO 27).
        with mock.patch("app.sht31.sht31_read", return_value=(21.0, 70.0)):
            asyncio.run(poll_once(fake_app))

        self.assertEqual(backend.pins, {17: True, 27: False})
        self.assertTrue(
            client.documents["terrariums/t1/outlets/outlet_heat"]["actualState"]
        )
        self.assertFalse(
            client.documents["terrariums/t1/outlets/outlet_hum"]["actualState"]
        )

        # Hot & dry (30°C, 35% RH) -> heater OFF (GPIO 17), humidifier ON (GPIO 27).
        with mock.patch("app.sht31.sht31_read", return_value=(30.0, 35.0)):
            asyncio.run(poll_once(fake_app))

        self.assertEqual(backend.pins, {17: False, 27: True})
        self.assertFalse(
            client.documents["terrariums/t1/outlets/outlet_heat"]["actualState"]
        )
        self.assertTrue(
            client.documents["terrariums/t1/outlets/outlet_hum"]["actualState"]
        )


if __name__ == "__main__":
    unittest.main()
