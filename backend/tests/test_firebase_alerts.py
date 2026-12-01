import asyncio
import unittest
from datetime import datetime, timezone
from types import SimpleNamespace
from unittest import mock

from app.alerts import AlertMonitor, AlertThresholds, evaluate_readings
from app.firebase_store import FirebaseStore
from app.main import poll_once

NOW = datetime(2026, 11, 30, 12, 0, tzinfo=timezone.utc)


class FakeSnapshot:
    def __init__(self, doc_id, data, reference=None):
        self.id = doc_id
        self._data = data
        self.exists = data is not None
        self.reference = reference

    def to_dict(self):
        return dict(self._data) if self._data is not None else None


class FakeDocument:
    def __init__(self, documents, path):
        self._documents = documents
        self._path = path
        self.id = path.rsplit("/", 1)[-1]

    def get(self):
        return FakeSnapshot(self.id, self._documents.get(self._path), self)

    def set(self, data, merge=False):
        if merge:
            self._documents.setdefault(self._path, {}).update(data)
        else:
            self._documents[self._path] = dict(data)

    def collection(self, name):
        return FakeCollection(self._documents, f"{self._path}/{name}")


class FakeQuery:
    def __init__(self, documents, path, filters=(), limit_n=None):
        self._documents = documents
        self._path = path
        self._filters = tuple(filters)
        self._limit_n = limit_n

    def where(self, field=None, op=None, value=None, *, filter=None):
        if filter is not None:
            field = filter.field_path
            op = filter.op_string
            value = filter.value
        return FakeQuery(
            self._documents,
            self._path,
            self._filters + ((field, op, value),),
            self._limit_n,
        )

    def limit(self, count):
        return FakeQuery(self._documents, self._path, self._filters, count)

    def _matches(self, data):
        for field, op, value in self._filters:
            actual = data.get(field)
            if op == "==":
                if actual != value:
                    return False
            elif op == "array_contains":
                if not isinstance(actual, list) or value not in actual:
                    return False
        return True

    def stream(self):
        prefix = f"{self._path}/"
        results = []
        for doc_path, data in self._documents.items():
            if not doc_path.startswith(prefix):
                continue
            remainder = doc_path[len(prefix) :]
            if "/" in remainder:
                continue
            if self._matches(data):
                ref = FakeDocument(self._documents, doc_path)
                results.append(FakeSnapshot(remainder, data, ref))
                if self._limit_n is not None and len(results) >= self._limit_n:
                    break
        return results


class FakeCollection(FakeQuery):
    def __init__(self, documents, path):
        super().__init__(documents, path)

    def document(self, document_id=None):
        if document_id is None:
            document_id = f"auto_{len(self._documents)}"
        return FakeDocument(self._documents, f"{self._path}/{document_id}")


class FakeBatch:
    def __init__(self, documents):
        self._documents = documents
        self._operations = []

    def set(self, reference, data, merge=False):
        self._operations.append((reference, data, merge))

    def commit(self):
        for reference, data, merge in self._operations:
            reference.set(data, merge=merge)


class FakeClient:
    def __init__(self):
        self.documents = {}
        self.batches = 0

    def collection(self, name):
        return FakeCollection(self.documents, name)

    def batch(self):
        self.batches += 1
        return FakeBatch(self.documents)


class FirebaseStoreTerrariumTests(unittest.TestCase):
    def setUp(self) -> None:
        self.client = FakeClient()
        self.client.documents["terrariums/t1"] = {
            "name": "Gecko World",
            "userId": "user_1",
        }
        self.client.documents["terrariums/t1/sensors/sensor_00"] = {
            "model": "SHT35",
            "display_name": "hot side",
            "bus_id": "0",
            "i2c_address": "0x44",
            "type": "humidity|temperature",
            "outlet_id": "outlet_1_0",
            "alert_thresholds": {
                "min_temperature": 20.0,
                "max_temperature": 35.0,
                "min_humidity": 30.0,
                "max_humidity": 70.0,
            },
        }
        self.client.documents["terrariums/t1/outlets/outlet_1_0"] = {
            "name": "Heat Pad",
            "type": "Heat",
            "sensorId": "sensor_00",
            "controlModeAuto": True,
            "sensorThresholdLow": 24.0,
            "sensorThresholdHigh": 28.0,
            "desiredState": False,
            "actualState": False,
        }

        self.store = FirebaseStore(
            self.client,
            terrarium_ids=("t1",),
            max_attempts=1,
            retry_backoff_s=0,
        )

    def test_reads_terrarium_sensors_outlets_and_caches_until_forced(self) -> None:
        terrariums = self.store.get_terrariums()
        self.assertIsNotNone(terrariums)
        assert terrariums is not None
        self.assertEqual(len(terrariums), 1)
        t1 = terrariums[0]
        self.assertEqual(t1.terrarium_id, "t1")
        self.assertEqual(t1.name, "Gecko World")
        self.assertEqual(len(t1.sensors), 1)
        self.assertEqual(t1.sensors[0].alert_thresholds.min_temperature, 20.0)
        self.assertEqual(t1.sensors[0].outlet_id, "outlet_1_0")
        self.assertEqual(len(t1.outlets), 1)
        self.assertEqual(t1.outlets[0].sensor_id, "sensor_00")
        self.assertEqual(t1.outlets[0].control_thresholds.min_temperature, 24.0)

        # Mutate Firestore and confirm cache holds until force=True.
        self.client.documents["terrariums/t1/sensors/sensor_00"]["alert_thresholds"][
            "min_temperature"
        ] = 18.0
        cached = self.store.get_terrariums()
        assert cached is not None
        self.assertEqual(cached[0].sensors[0].alert_thresholds.min_temperature, 20.0)

        refreshed = self.store.get_terrariums(force=True)
        assert refreshed is not None
        self.assertEqual(
            refreshed[0].sensors[0].alert_thresholds.min_temperature, 18.0
        )

    def test_caps_terrariums_to_max_two_per_pi(self) -> None:
        self.client.documents["terrariums/t2"] = {"name": "Two", "userId": "user_1"}
        self.client.documents["terrariums/t3"] = {"name": "Three", "userId": "user_1"}

        store = FirebaseStore(
            self.client,
            user_id="user_1",
            max_terrariums=2,
            max_attempts=1,
            retry_backoff_s=0,
        )
        terrariums = store.get_terrariums(force=True)
        assert terrariums is not None
        self.assertEqual(len(terrariums), 2)

    def test_supports_members_array_filter_for_household_sharing(self) -> None:
        self.client.documents["terrariums/shared"] = {
            "name": "Shared Tank",
            "members": ["member_a", "member_b"],
        }
        store = FirebaseStore(
            self.client,
            user_id="member_b",
            max_terrariums=2,
            max_attempts=1,
            retry_backoff_s=0,
        )
        terrariums = store.get_terrariums(force=True)
        assert terrariums is not None
        self.assertEqual([t.terrarium_id for t in terrariums], ["shared"])

    def test_uploads_readings_and_alerts_under_terrarium_and_preserves_sensor_fields(
        self,
    ) -> None:
        reading = {
            "terrarium_id": "t1",
            "id": "sensor_00",
            "bus_num": 0,
            "address": "0x44",
            "display_name": "hot side",
            "temperature_c": 19.5,
            "humidity_pct": 50.0,
        }
        thresholds = {("t1", "sensor_00"): AlertThresholds(min_temperature=20.0)}
        alerts = evaluate_readings([reading], thresholds, NOW)

        uploaded = self.store.upload_measurements([reading], NOW, alerts)

        self.assertTrue(uploaded)
        self.assertEqual(self.client.batches, 1)

        # Latest reading merged onto terrariums/t1/sensors/sensor_00 without
        # clobbering existing metadata or alert_thresholds.
        sensor_doc = self.client.documents["terrariums/t1/sensors/sensor_00"]
        self.assertEqual(sensor_doc["temperature_c"], 19.5)
        self.assertEqual(sensor_doc["humidity_pct"], 50.0)
        self.assertEqual(sensor_doc["model"], "SHT35")
        self.assertEqual(sensor_doc["outlet_id"], "outlet_1_0")
        self.assertEqual(sensor_doc["alert_thresholds"]["min_temperature"], 20.0)

        # Historical measurement written to subcollection.
        measurement_docs = [
            data
            for path, data in self.client.documents.items()
            if path.startswith("terrariums/t1/sensors/sensor_00/measurements/")
        ]
        self.assertEqual(len(measurement_docs), 1)
        self.assertEqual(measurement_docs[0]["terrarium_id"], "t1")
        self.assertEqual(measurement_docs[0]["sensor_id"], "sensor_00")
        self.assertEqual(measurement_docs[0]["bus_id"], "0")
        self.assertEqual(measurement_docs[0]["i2c_address"], "0x44")
        self.assertEqual(measurement_docs[0]["temperature_c"], 19.5)

        # Alert written under terrariums/t1/alerts/.
        alert_docs = [
            data
            for path, data in self.client.documents.items()
            if path.startswith("terrariums/t1/alerts/")
        ]
        self.assertEqual(len(alert_docs), 1)
        self.assertEqual(alert_docs[0]["terrarium_id"], "t1")
        self.assertEqual(alert_docs[0]["sensor_id"], "sensor_00")
        self.assertEqual(alert_docs[0]["type"], "temperature")
        self.assertEqual(alert_docs[0]["condition"], "below")
        self.assertEqual(alert_docs[0]["value"], 19.5)
        self.assertEqual(alert_docs[0]["threshold"], 20.0)

    def test_poll_once_reads_firestore_sensors_and_publishes_readings_and_alerts(
        self,
    ) -> None:
        fake_app = SimpleNamespace(
            state=SimpleNamespace(
                latest=None,
                terrariums=[],
                firebase=self.store,
                alert_monitor=AlertMonitor(repeat_after_s=300),
            )
        )

        with mock.patch("app.sht31.sht31_read", return_value=(17.5, 55.0)):
            asyncio.run(poll_once(fake_app))

        self.assertIsNotNone(fake_app.state.latest)
        self.assertEqual(len(fake_app.state.latest.sensors), 1)
        self.assertEqual(fake_app.state.latest.sensors[0].terrarium_id, "t1")
        self.assertEqual(fake_app.state.latest.sensors[0].temperature_c, 17.5)

        alert_docs = [
            data
            for path, data in self.client.documents.items()
            if path.startswith("terrariums/t1/alerts/")
        ]
        self.assertEqual(len(alert_docs), 1)
        self.assertEqual(alert_docs[0]["type"], "temperature")


if __name__ == "__main__":
    unittest.main()
