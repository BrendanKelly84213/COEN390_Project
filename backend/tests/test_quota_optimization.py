import asyncio
import unittest
from datetime import datetime, timezone
from types import SimpleNamespace
from unittest import mock

from app.alerts import AlertMonitor
from app.control import FakeGPIOBackend, OutletController
from app.firebase_store import FirebaseStore, UploadScheduler
from app.main import poll_once
from tests.test_firebase_alerts import (
    FakeBatch,
    FakeClient,
    FakeCollection,
    FakeDocument,
    FakeQuery,
    FakeSnapshot,
)

NOW = datetime(2026, 11, 30, 21, 0, tzinfo=timezone.utc)


class FakeWatch:
    def __init__(self, on_unsubscribe):
        self.unsubscribed = False
        self._on_unsubscribe = on_unsubscribe

    def unsubscribe(self):
        if not self.unsubscribed:
            self.unsubscribed = True
            self._on_unsubscribe()


class WatchableClient(FakeClient):
    """FakeClient that supports Firestore on_snapshot listeners and counts reads."""

    def __init__(self):
        super().__init__()
        self.watches = {}  # key -> list[callback]
        self.active_watch_count = 0
        self.stream_calls = 0
        self.get_calls = 0

    def _register_watch(self, key, callback):
        self.watches.setdefault(key, []).append(callback)
        self.active_watch_count += 1

        def _remove():
            callbacks = self.watches.get(key, [])
            if callback in callbacks:
                callbacks.remove(callback)
            self.active_watch_count -= 1

        return FakeWatch(_remove)

    def push_doc(self, path, data):
        if data is None:
            self.documents.pop(path, None)
        else:
            self.documents[path] = dict(data)
        doc_id = path.rsplit("/", 1)[-1]
        snap = FakeSnapshot(doc_id, data, WatchableDocument(self, path))
        for cb in list(self.watches.get(("doc", path), [])):
            cb([snap], [], NOW)

    def push_collection(self, path):
        prefix = f"{path}/"
        snaps = []
        for doc_path, data in self.documents.items():
            if not doc_path.startswith(prefix):
                continue
            remainder = doc_path[len(prefix) :]
            if "/" in remainder:
                continue
            snaps.append(
                FakeSnapshot(remainder, data, WatchableDocument(self, doc_path))
            )
        for key, callbacks in list(self.watches.items()):
            if key[0] == "query" and key[1] == path:
                filters = key[2]
                matched = [s for s in snaps if _matches_filters(s.to_dict(), filters)]
                for cb in list(callbacks):
                    cb(matched, [], NOW)

    def collection(self, name):
        return WatchableCollection(self, name)


def _matches_filters(data, filters):
    for field, op, value in filters:
        actual = data.get(field)
        if op == "==" and actual != value:
            return False
        if op == "array_contains" and (
            not isinstance(actual, list) or value not in actual
        ):
            return False
    return True


class WatchableDocument(FakeDocument):
    def __init__(self, client, path):
        super().__init__(client.documents, path)
        self._client = client

    def get(self):
        self._client.get_calls += 1
        return super().get()

    def collection(self, name):
        return WatchableCollection(self._client, f"{self._path}/{name}")

    def on_snapshot(self, callback):
        watch = self._client._register_watch(("doc", self._path), callback)
        snap = FakeSnapshot(self.id, self._documents.get(self._path), self)
        callback([snap], [], NOW)
        return watch


class WatchableQuery(FakeQuery):
    def __init__(self, client, path, filters=(), limit_n=None):
        super().__init__(client.documents, path, filters, limit_n)
        self._client = client

    def where(self, field=None, op=None, value=None, *, filter=None):
        if filter is not None:
            field = filter.field_path
            op = filter.op_string
            value = filter.value
        return WatchableQuery(
            self._client,
            self._path,
            self._filters + ((field, op, value),),
            self._limit_n,
        )

    def limit(self, count):
        return WatchableQuery(self._client, self._path, self._filters, count)

    def stream(self):
        self._client.stream_calls += 1
        return super().stream()

    def on_snapshot(self, callback):
        key = ("query", self._path, self._filters)
        watch = self._client._register_watch(key, callback)
        # Deliver initial snapshot synchronously like Firestore's first watch event.
        prefix = f"{self._path}/"
        snaps = []
        for doc_path, data in self._documents.items():
            if not doc_path.startswith(prefix):
                continue
            remainder = doc_path[len(prefix) :]
            if "/" in remainder:
                continue
            if self._matches(data):
                snaps.append(
                    FakeSnapshot(
                        remainder, data, WatchableDocument(self._client, doc_path)
                    )
                )
                if self._limit_n is not None and len(snaps) >= self._limit_n:
                    break
        callback(snaps, [], NOW)
        return watch


class WatchableCollection(WatchableQuery):
    def __init__(self, client, path):
        super().__init__(client, path)

    def document(self, document_id=None):
        if document_id is None:
            document_id = f"auto_{len(self._documents)}"
        return WatchableDocument(self._client, f"{self._path}/{document_id}")


class UploadSchedulerTests(unittest.TestCase):
    def test_throttles_latest_and_history_independently(self) -> None:
        scheduler = UploadScheduler(latest_interval_s=30.0, history_interval_s=300.0)
        r1 = {"terrarium_id": "t1", "id": "s1", "temperature_c": 22.0}

        # Initial poll: both due.
        latest, history = scheduler.select_due([r1], now=100.0)
        self.assertEqual(len(latest), 1)
        self.assertEqual(len(history), 1)
        scheduler.mark_uploaded(latest, history, now=100.0)

        # 10s later: neither due.
        latest, history = scheduler.select_due([r1], now=110.0)
        self.assertEqual(latest, [])
        self.assertEqual(history, [])

        # 30s later: only latest due, not history.
        latest, history = scheduler.select_due([r1], now=130.0)
        self.assertEqual(len(latest), 1)
        self.assertEqual(history, [])
        scheduler.mark_uploaded(latest, history, now=130.0)

        # 300s after initial: both due again.
        latest, history = scheduler.select_due([r1], now=400.0)
        self.assertEqual(len(latest), 1)
        self.assertEqual(len(history), 1)

    def test_failed_upload_is_retried_when_not_marked(self) -> None:
        scheduler = UploadScheduler(latest_interval_s=30.0, history_interval_s=300.0)
        r1 = {"terrarium_id": "t1", "id": "s1", "temperature_c": 22.0}

        latest, history = scheduler.select_due([r1], now=100.0)
        self.assertEqual(len(latest), 1)
        # Do not call mark_uploaded -> retry on next poll.
        retry_latest, retry_history = scheduler.select_due([r1], now=102.0)
        self.assertEqual(len(retry_latest), 1)
        self.assertEqual(len(retry_history), 1)


class ThrottledPollOnceTests(unittest.TestCase):
    def test_poll_once_skips_redundant_writes_but_syncs_alerts_and_outlets_immediately(
        self,
    ) -> None:
        client = FakeClient()
        client.documents["terrariums/t1"] = {"name": "Tank"}
        client.documents["terrariums/t1/sensors/s1"] = {
            "model": "SHT35",
            "bus_id": "0",
            "i2c_address": "0x44",
            "type": "humidity|temperature",
            "alert_thresholds": {"min_temperature": 20.0},
        }
        client.documents["terrariums/t1/outlets/o1"] = {
            "name": "Heater",
            "type": "Heat",
            "gpio": 17,
            "sensorId": "s1",
            "controlModeAuto": True,
            "sensorThresholdLow": 22.0,
            "sensorThresholdHigh": 26.0,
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
                upload_scheduler=UploadScheduler(
                    latest_interval_s=30.0, history_interval_s=300.0
                ),
            )
        )

        # t=0s: normal reading (24°C) -> initial latest + history write (1 batch).
        with (
            mock.patch("app.sht31.sht31_read", return_value=(24.0, 50.0)),
            mock.patch("app.main.time.monotonic", return_value=1000.0),
        ):
            asyncio.run(poll_once(fake_app))

        self.assertEqual(client.batches, 1)
        self.assertEqual(
            len([p for p in client.documents if "/measurements/" in p]), 1
        )

        # t=2s: still normal -> 0 Firestore writes, but local API updated!
        with (
            mock.patch("app.sht31.sht31_read", return_value=(24.5, 51.0)),
            mock.patch("app.main.time.monotonic", return_value=1002.0),
        ):
            asyncio.run(poll_once(fake_app))

        self.assertEqual(client.batches, 1)
        self.assertEqual(fake_app.state.latest.sensors[0].temperature_c, 24.5)

        # t=4s: drops to 18°C -> alert + heater ON synced IMMEDIATELY, still 1 measurement.
        with (
            mock.patch("app.sht31.sht31_read", return_value=(18.0, 50.0)),
            mock.patch("app.main.time.monotonic", return_value=1004.0),
        ):
            asyncio.run(poll_once(fake_app))

        self.assertEqual(client.batches, 2)
        self.assertTrue(client.documents["terrariums/t1/outlets/o1"]["actualState"])
        self.assertEqual(len([p for p in client.documents if "/alerts/" in p]), 1)
        self.assertEqual(
            len([p for p in client.documents if "/measurements/" in p]), 1
        )

        # t=35s: latest reading due (writes sensors/s1), history still NOT due.
        with (
            mock.patch("app.sht31.sht31_read", return_value=(18.5, 50.0)),
            mock.patch("app.main.time.monotonic", return_value=1035.0),
        ):
            asyncio.run(poll_once(fake_app))

        self.assertEqual(client.batches, 3)
        self.assertEqual(
            client.documents["terrariums/t1/sensors/s1"]["temperature_c"], 18.5
        )
        self.assertEqual(
            len([p for p in client.documents if "/measurements/" in p]), 1
        )

        # t=305s: history now due -> appends 2nd measurement doc.
        with (
            mock.patch("app.sht31.sht31_read", return_value=(19.0, 50.0)),
            mock.patch("app.main.time.monotonic", return_value=1305.0),
        ):
            asyncio.run(poll_once(fake_app))

        self.assertEqual(client.batches, 4)
        self.assertEqual(
            len([p for p in client.documents if "/measurements/" in p]), 2
        )


class SnapshotListenerTests(unittest.TestCase):
    def test_listeners_serve_live_updates_with_zero_polling_reads(self) -> None:
        client = WatchableClient()
        client.documents["terrariums/t1"] = {"name": "Gecko World", "userId": "u1"}
        client.documents["terrariums/t1/sensors/s1"] = {
            "model": "SHT35",
            "bus_id": "0",
            "i2c_address": "0x44",
            "type": "humidity|temperature",
        }
        client.documents["terrariums/t1/outlets/o1"] = {
            "name": "Heater",
            "type": "Heat",
            "gpio": 17,
            "controlModeAuto": False,
            "desiredState": False,
            "actualState": False,
        }

        store = FirebaseStore(
            client,
            terrarium_ids=("t1",),
            max_attempts=1,
            retry_backoff_s=0,
        )
        started = store.start_listeners(timeout_s=1.0)
        self.assertTrue(started)
        self.assertTrue(store.listeners_active)
        self.assertEqual(client.stream_calls, 0)
        self.assertEqual(client.get_calls, 0)

        terrariums = store.get_terrariums()
        assert terrariums is not None
        self.assertEqual(len(terrariums), 1)
        self.assertEqual(terrariums[0].outlets[0].control_mode, "always_off")

        # Simulate user flipping outlet to Always On in Firestore -> instant push!
        client.documents["terrariums/t1/outlets/o1"]["desiredState"] = True
        client.push_collection("terrariums/t1/outlets")

        updated = store.get_terrariums()
        assert updated is not None
        self.assertEqual(updated[0].outlets[0].control_mode, "always_on")
        self.assertEqual(client.stream_calls, 0)
        self.assertEqual(client.get_calls, 0)

        store.stop_listeners()
        self.assertFalse(store.listeners_active)
        self.assertEqual(client.active_watch_count, 0)

    def test_query_listener_attaches_and_detaches_subcollection_watches(self) -> None:
        client = WatchableClient()
        client.documents["terrariums/t1"] = {"name": "One", "userId": "u1"}
        client.documents["terrariums/t1/outlets/o1"] = {"name": "H1", "gpio": 17}

        store = FirebaseStore(client, user_id="u1", max_terrariums=2)
        self.assertTrue(store.start_listeners(timeout_s=1.0))
        # 1 root query watch + 1 sensors watch + 1 outlets watch = 3 watches
        self.assertEqual(client.active_watch_count, 3)

        # Remove t1 -> subcollection watches must unsubscribe cleanly.
        client.documents.pop("terrariums/t1")
        client.push_collection("terrariums")
        self.assertEqual(client.active_watch_count, 1)
        self.assertEqual(store.get_terrariums(), [])

        store.stop_listeners()
        self.assertEqual(client.active_watch_count, 0)


if __name__ == "__main__":
    unittest.main()
