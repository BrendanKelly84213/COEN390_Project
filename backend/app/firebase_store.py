"""Firebase Firestore integration for terrarium sensors, outlets, readings, and alerts.

The backend runs fine without Firebase. Cloud sync is enabled only when
credentials are configured; upload failures are logged and never stop the
local sensor API.

Quota-friendly architecture:
- Real-time ``on_snapshot`` listeners track terrarium, sensor, and outlet
  configuration changes without polling Firestore on every cycle.
- Latest sensor readings (``sensors/{id}``) and historical points
  (``sensors/{id}/measurements/{id}``) use independent upload intervals
  (defaults: 30 s latest, 300 s history) while local I2C polling and GPIO
  control continue at ``POLL_INTERVAL_S``.
- Alerts and outlet ``actualState`` changes are always uploaded immediately.
"""

from __future__ import annotations

import logging
import os
import threading
import time
from dataclasses import replace
from datetime import datetime, timezone
from typing import Any, Iterable, Sequence

from .alerts import Alert
from .control import OutletControlResult
from .device import DeviceIdentity
from .models import OutletConfig, SensorConfig, TerrariumConfig

log = logging.getLogger("firebase")

_DISABLED_VALUES = {"0", "false", "no", "off"}
DEFAULT_MAX_TERRARIUMS = 2
DEFAULT_LATEST_UPLOAD_INTERVAL_S = 30.0
DEFAULT_HISTORY_UPLOAD_INTERVAL_S = 300.0
DEFAULT_DEVICE_HEARTBEAT_S = 300.0
DEFAULT_CONFIG_REFRESH_S = 60.0


def _env_bool(name: str, default: bool) -> bool:
    raw = os.getenv(name)
    if raw is None or raw.strip() == "":
        return default
    return raw.strip().lower() not in _DISABLED_VALUES


def _env_int(name: str, default: int, minimum: int = 1) -> int:
    raw = os.getenv(name)
    if raw is None or raw.strip() == "":
        return default
    try:
        value = int(raw)
    except ValueError:
        log.warning("Invalid %s=%r; using %d", name, raw, default)
        return default
    return max(minimum, value)


def _env_float(name: str, default: float) -> float:
    raw = os.getenv(name)
    if raw is None or raw.strip() == "":
        return default
    try:
        return max(0.0, float(raw))
    except ValueError:
        log.warning("Invalid %s=%r; using %.1f", name, raw, default)
        return default


def _env_csv(name: str) -> tuple[str, ...]:
    raw = os.getenv(name)
    if raw is None or raw.strip() == "":
        return ()
    seen: set[str] = set()
    items: list[str] = []
    for part in raw.split(","):
        cleaned = part.strip()
        if cleaned and cleaned not in seen:
            seen.add(cleaned)
            items.append(cleaned)
    return tuple(items)


def _as_utc(value: datetime) -> datetime:
    if value.tzinfo is None:
        return value.replace(tzinfo=timezone.utc)
    return value.astimezone(timezone.utc)


def _where(collection: Any, field: str, op: str, value: Any) -> Any:
    """Apply a Firestore filter, using FieldFilter when supported."""
    try:
        from google.cloud.firestore_v1.base_query import FieldFilter

        return collection.where(filter=FieldFilter(field, op, value))
    except (ImportError, TypeError):
        return collection.where(field, op, value)


def _safe_unsubscribe(watch: Any) -> None:
    if watch is None:
        return
    try:
        watch.unsubscribe()
    except Exception:
        log.debug("Ignoring error while unsubscribing Firestore watch", exc_info=True)


def _parse_terrarium_metadata(
    terrarium_id: str, data: dict[str, Any] | None
) -> dict[str, Any]:
    data = data or {}
    raw_members = data.get("members")
    members = (
        tuple(str(m).strip() for m in raw_members if str(m).strip())
        if isinstance(raw_members, list)
        else ()
    )
    raw_user = data.get("userId") if "userId" in data else data.get("user_id")
    user_id = str(raw_user).strip() if raw_user else None
    return {
        "terrarium_id": terrarium_id,
        "name": str(data.get("name") or "").strip(),
        "user_id": user_id,
        "members": members,
    }


def _sensor_key(reading: dict[str, Any]) -> tuple[str, str] | None:
    tid = str(reading.get("terrarium_id") or "").strip()
    sid = str(reading.get("id") or reading.get("sensor_id") or "").strip()
    if not tid or not sid:
        return None
    return (tid, sid)


class UploadScheduler:
    """Throttles Firestore latest and history writes independently of I2C polling.

    Local sensor reads and GPIO control can run every few seconds while:
    - ``sensors/{id}`` latest values are synced at ``latest_interval_s`` (default 30 s)
    - ``sensors/{id}/measurements/{id}`` history points are appended at
      ``history_interval_s`` (default 300 s / 5 min)

    Timestamps are committed only via :meth:`mark_uploaded` after Firestore
    confirms the batch, so failed uploads are retried on the next poll.
    """

    def __init__(
        self,
        *,
        latest_interval_s: float = DEFAULT_LATEST_UPLOAD_INTERVAL_S,
        history_interval_s: float = DEFAULT_HISTORY_UPLOAD_INTERVAL_S,
    ) -> None:
        self._latest_interval_s = max(0.0, float(latest_interval_s))
        self._history_interval_s = max(0.0, float(history_interval_s))
        self._last_latest_at: dict[tuple[str, str], float] = {}
        self._last_history_at: dict[tuple[str, str], float] = {}

    @property
    def latest_interval_s(self) -> float:
        return self._latest_interval_s

    @property
    def history_interval_s(self) -> float:
        return self._history_interval_s

    @classmethod
    def from_env(cls) -> "UploadScheduler":
        return cls(
            latest_interval_s=_env_float(
                "FIREBASE_LATEST_UPLOAD_INTERVAL_S",
                DEFAULT_LATEST_UPLOAD_INTERVAL_S,
            ),
            history_interval_s=_env_float(
                "FIREBASE_HISTORY_UPLOAD_INTERVAL_S",
                DEFAULT_HISTORY_UPLOAD_INTERVAL_S,
            ),
        )

    def select_due(
        self,
        readings: Iterable[dict[str, Any]],
        *,
        now: float | None = None,
    ) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
        """Return ``(due_latest_readings, due_history_readings)``."""
        current = time.monotonic() if now is None else float(now)
        due_latest: list[dict[str, Any]] = []
        due_history: list[dict[str, Any]] = []

        for reading in readings:
            key = _sensor_key(reading)
            if key is None:
                continue

            last_latest = self._last_latest_at.get(key)
            if (
                last_latest is None
                or self._latest_interval_s == 0.0
                or current - last_latest >= self._latest_interval_s
            ):
                due_latest.append(reading)

            last_history = self._last_history_at.get(key)
            if (
                last_history is None
                or self._history_interval_s == 0.0
                or current - last_history >= self._history_interval_s
            ):
                due_history.append(reading)

        return due_latest, due_history

    def mark_uploaded(
        self,
        latest_readings: Iterable[dict[str, Any]],
        history_readings: Iterable[dict[str, Any]],
        *,
        now: float | None = None,
    ) -> None:
        """Record timestamps after a Firestore batch commits successfully."""
        current = time.monotonic() if now is None else float(now)
        for reading in latest_readings:
            key = _sensor_key(reading)
            if key is not None:
                self._last_latest_at[key] = current
        for reading in history_readings:
            key = _sensor_key(reading)
            if key is not None:
                self._last_history_at[key] = current


class FirebaseStore:
    """Reads terrarium/sensor/outlet configs and writes readings, alerts, and device status.

    Firestore layout::

        devices/{device_id}
        terrariums/{terrarium_id}
        terrariums/{terrarium_id}/sensors/{sensor_id}
        terrariums/{terrarium_id}/sensors/{sensor_id}/measurements/{id}
        terrariums/{terrarium_id}/outlets/{outlet_id}
        terrariums/{terrarium_id}/alerts/{alert_id}
    """

    def __init__(
        self,
        client: Any | None,
        firestore_module: Any | None = None,
        *,
        terrariums_collection: str = "terrariums",
        devices_collection: str = "devices",
        sensors_subcollection: str = "sensors",
        outlets_subcollection: str = "outlets",
        measurements_subcollection: str = "measurements",
        alerts_subcollection: str = "alerts",
        terrarium_ids: Sequence[str] = (),
        user_id: str | None = None,
        household_id: str | None = None,
        device_identity: DeviceIdentity | None = None,
        device_heartbeat_s: float = DEFAULT_DEVICE_HEARTBEAT_S,
        max_terrariums: int = DEFAULT_MAX_TERRARIUMS,
        config_refresh_s: float = DEFAULT_CONFIG_REFRESH_S,
        use_listeners: bool = True,
        max_attempts: int = 3,
        retry_backoff_s: float = 0.5,
    ) -> None:
        self._client = client
        self._terrariums_collection = terrariums_collection
        self._devices_collection = devices_collection
        self._sensors_subcollection = sensors_subcollection
        self._outlets_subcollection = outlets_subcollection
        self._measurements_subcollection = measurements_subcollection
        self._alerts_subcollection = alerts_subcollection
        self._terrarium_ids = tuple(
            tid.strip() for tid in terrarium_ids if tid and tid.strip()
        )
        self._user_id = (user_id or "").strip() or None
        self._household_id = (household_id or "").strip() or None
        self._device_identity = device_identity
        self._device_heartbeat_s = max(0.0, float(device_heartbeat_s))
        self._device_doc: dict[str, Any] | None = None
        self._device_registered = False
        self._device_heartbeat_at = 0.0
        self._max_terrariums = max(1, int(max_terrariums))
        self._config_refresh_s = max(0.0, float(config_refresh_s))
        self._use_listeners = bool(use_listeners)
        self._terrariums: list[TerrariumConfig] | None = None
        self._terrariums_read_at = 0.0
        self._max_attempts = max(1, int(max_attempts))
        self._retry_backoff_s = max(0.0, float(retry_backoff_s))
        self._server_timestamp = (
            firestore_module.SERVER_TIMESTAMP if firestore_module is not None else None
        )

        # Real-time on_snapshot listener state.
        self._lock = threading.RLock()
        self._listeners_active = False
        self._listeners_ready = threading.Event()
        self._root_watches: list[Any] = []
        self._extra_terrarium_watches: dict[str, Any] = {}
        self._sensor_watches: dict[str, Any] = {}
        self._outlet_watches: dict[str, Any] = {}
        self._terrarium_meta_by_id: dict[str, dict[str, Any]] = {}
        self._query_terrarium_ids: list[str] = []
        self._device_terrarium_ids: list[str] = []
        self._sensors_by_terrarium: dict[str, tuple[SensorConfig, ...]] = {}
        self._outlets_by_terrarium: dict[str, tuple[OutletConfig, ...]] = {}
        self._warned_associations: dict[str, tuple[str, ...]] = {}

    @property
    def enabled(self) -> bool:
        return self._client is not None

    @property
    def listeners_active(self) -> bool:
        return self._listeners_active

    @property
    def terrariums_collection(self) -> str:
        return self._terrariums_collection

    @property
    def devices_collection(self) -> str:
        return self._devices_collection

    @property
    def device_identity(self) -> DeviceIdentity | None:
        return self._device_identity

    @property
    def device_id(self) -> str | None:
        return self._device_identity.device_id if self._device_identity else None

    @property
    def sensors_subcollection(self) -> str:
        return self._sensors_subcollection

    @property
    def outlets_subcollection(self) -> str:
        return self._outlets_subcollection

    @property
    def alerts_subcollection(self) -> str:
        return self._alerts_subcollection

    @property
    def max_terrariums(self) -> int:
        return self._max_terrariums

    @classmethod
    def from_env(cls) -> "FirebaseStore":
        """Build a store from environment variables.

        If Firebase is disabled or misconfigured, returns a disabled store so
        the local API keeps working.
        """
        terrariums_collection = (
            os.getenv("FIREBASE_TERRARIUMS_COLLECTION", "terrariums").strip()
            or "terrariums"
        )
        devices_collection = (
            os.getenv("FIREBASE_DEVICES_COLLECTION", "devices").strip()
            or "devices"
        )
        sensors_subcollection = (
            os.getenv("FIREBASE_SENSORS_SUBCOLLECTION", "sensors").strip()
            or "sensors"
        )
        outlets_subcollection = (
            os.getenv("FIREBASE_OUTLETS_SUBCOLLECTION", "outlets").strip()
            or "outlets"
        )
        measurements_subcollection = (
            os.getenv("FIREBASE_MEASUREMENTS_SUBCOLLECTION", "measurements").strip()
            or "measurements"
        )
        alerts_subcollection = (
            os.getenv("FIREBASE_ALERTS_SUBCOLLECTION", "alerts").strip()
            or "alerts"
        )

        refresh_default = _env_float(
            "FIREBASE_ALERT_THRESHOLDS_REFRESH_S", DEFAULT_CONFIG_REFRESH_S
        )
        config_refresh_s = _env_float("FIREBASE_CONFIG_REFRESH_S", refresh_default)
        device_identity = DeviceIdentity.resolve()

        options = dict(
            terrariums_collection=terrariums_collection,
            devices_collection=devices_collection,
            sensors_subcollection=sensors_subcollection,
            outlets_subcollection=outlets_subcollection,
            measurements_subcollection=measurements_subcollection,
            alerts_subcollection=alerts_subcollection,
            terrarium_ids=_env_csv("FIREBASE_TERRARIUM_IDS"),
            user_id=os.getenv("FIREBASE_USER_ID"),
            household_id=os.getenv("FIREBASE_HOUSEHOLD_ID"),
            device_identity=device_identity,
            device_heartbeat_s=_env_float(
                "FIREBASE_DEVICE_HEARTBEAT_S", DEFAULT_DEVICE_HEARTBEAT_S
            ),
            max_terrariums=_env_int(
                "FIREBASE_MAX_TERRARIUMS", DEFAULT_MAX_TERRARIUMS
            ),
            config_refresh_s=config_refresh_s,
            use_listeners=_env_bool("FIREBASE_USE_LISTENERS", True),
            max_attempts=_env_int("FIREBASE_MAX_ATTEMPTS", 3),
            retry_backoff_s=_env_float("FIREBASE_RETRY_BACKOFF_S", 0.5),
        )

        if not _env_bool("FIREBASE_ENABLED", True):
            log.info("Firebase sync disabled (FIREBASE_ENABLED=false)")
            return cls(None, **options)

        credentials_path = (
            os.getenv("FIREBASE_CREDENTIALS")
            or os.getenv("GOOGLE_APPLICATION_CREDENTIALS")
            or ""
        ).strip()
        project_id = (os.getenv("FIREBASE_PROJECT_ID") or "").strip()

        if not credentials_path and not project_id:
            log.info(
                "Firebase sync disabled: set FIREBASE_CREDENTIALS to a service "
                "account JSON file (or FIREBASE_PROJECT_ID to use application "
                "default credentials)"
            )
            return cls(None, **options)

        if credentials_path and not os.path.isfile(credentials_path):
            log.error(
                "Firebase sync disabled: credentials file not found: %s",
                credentials_path,
            )
            return cls(None, **options)

        try:
            import firebase_admin
            from firebase_admin import credentials, firestore
        except ImportError:
            log.warning(
                "Firebase sync disabled: firebase-admin is not installed "
                "(pip install -r requirements.txt)"
            )
            return cls(None, **options)

        try:
            if credentials_path:
                credential = credentials.Certificate(credentials_path)
            else:
                credential = None

            app_options = {"projectId": project_id} if project_id else None
            try:
                app = firebase_admin.get_app()
            except ValueError:
                app = firebase_admin.initialize_app(credential, app_options)

            client = firestore.client(app=app)
        except Exception:
            log.exception("Firebase sync disabled: client initialisation failed")
            return cls(None, **options)

        log.info(
            "Firebase sync enabled (project=%s, device_id=%s, claim_code=%s, "
            "terrariums=%s, max_terrariums=%d, listeners=%s, terrarium_ids=%s, "
            "user_id=%s, household_id=%s)",
            getattr(app, "project_id", project_id or "unknown"),
            device_identity.device_id,
            device_identity.claim_code,
            terrariums_collection,
            options["max_terrariums"],
            options["use_listeners"],
            list(options["terrarium_ids"]) or "device-auto",
            options["user_id"] or "any",
            options["household_id"] or "any",
        )
        return cls(client, firestore, **options)

    def start_listeners(self, *, timeout_s: float = 5.0) -> bool:
        """Start real-time Firestore ``on_snapshot`` listeners for config sync.

        Returns True if listeners were attached, False if Firebase is disabled,
        listeners are disabled, or the client does not support ``on_snapshot``
        (in which case :meth:`get_terrariums` falls back to cached polling).
        """
        if not self.enabled or not self._use_listeners:
            return False

        with self._lock:
            if self._listeners_active:
                return True

            terrariums_col = self._client.collection(self._terrariums_collection)
            if not callable(getattr(terrariums_col, "on_snapshot", None)):
                return False

            self._listeners_ready.clear()
            self._terrariums = []
            try:
                if self._terrarium_ids:
                    ids = list(self._terrarium_ids[: self._max_terrariums])
                    if len(self._terrarium_ids) > self._max_terrariums:
                        log.warning(
                            "FIREBASE_TERRARIUM_IDS lists %d terrariums, exceeding "
                            "max_terrariums=%d; using the first %d",
                            len(self._terrarium_ids),
                            self._max_terrariums,
                            self._max_terrariums,
                        )
                    self._query_terrarium_ids = ids
                    for tid in ids:
                        doc_ref = terrariums_col.document(tid)
                        watch = doc_ref.on_snapshot(
                            self._make_terrarium_doc_callback(tid)
                        )
                        self._root_watches.append(watch)
                    self._reconcile_subcollection_watches_locked()
                elif self._user_id:
                    query = _where(
                        terrariums_col, "userId", "==", self._user_id
                    ).limit(self._max_terrariums + 1)
                    self._root_watches.append(
                        query.on_snapshot(self._on_terrariums_query_snapshot)
                    )
                elif self._household_id:
                    query = _where(
                        terrariums_col, "household_id", "==", self._household_id
                    ).limit(self._max_terrariums + 1)
                    self._root_watches.append(
                        query.on_snapshot(self._on_terrariums_query_snapshot)
                    )
                elif self._device_identity is not None:
                    device_id = self._device_identity.device_id
                    query = _where(
                        terrariums_col, "device_id", "==", device_id
                    ).limit(self._max_terrariums + 1)
                    self._root_watches.append(
                        query.on_snapshot(self._on_terrariums_query_snapshot)
                    )
                    device_ref = self._client.collection(
                        self._devices_collection
                    ).document(device_id)
                    if callable(getattr(device_ref, "on_snapshot", None)):
                        self._root_watches.append(
                            device_ref.on_snapshot(self._on_device_doc_snapshot)
                        )
                else:
                    query = terrariums_col.limit(self._max_terrariums + 1)
                    self._root_watches.append(
                        query.on_snapshot(self._on_terrariums_query_snapshot)
                    )
            except Exception:
                log.exception(
                    "Failed starting Firestore on_snapshot listeners; falling "
                    "back to cached polling"
                )
                self.stop_listeners()
                return False

            self._listeners_active = True

        if timeout_s > 0:
            self._listeners_ready.wait(timeout=timeout_s)
        log.info("Firestore real-time on_snapshot listeners active")
        return True

    def stop_listeners(self) -> None:
        """Unsubscribe all active Firestore ``on_snapshot`` listeners."""
        with self._lock:
            for watch in self._root_watches:
                _safe_unsubscribe(watch)
            self._root_watches.clear()

            for watch in self._extra_terrarium_watches.values():
                _safe_unsubscribe(watch)
            self._extra_terrarium_watches.clear()

            for watch in self._sensor_watches.values():
                _safe_unsubscribe(watch)
            self._sensor_watches.clear()

            for watch in self._outlet_watches.values():
                _safe_unsubscribe(watch)
            self._outlet_watches.clear()

            self._terrarium_meta_by_id.clear()
            self._query_terrarium_ids.clear()
            self._device_terrarium_ids.clear()
            self._sensors_by_terrarium.clear()
            self._outlets_by_terrarium.clear()
            self._warned_associations.clear()
            self._listeners_active = False
            self._listeners_ready.clear()

    def _make_terrarium_doc_callback(self, terrarium_id: str):
        def _callback(snapshots: Any, _changes: Any, _read_time: Any) -> None:
            snap = (
                snapshots[0]
                if isinstance(snapshots, list) and snapshots
                else snapshots
            )
            with self._lock:
                if snap is not None and getattr(snap, "exists", False):
                    self._terrarium_meta_by_id[terrarium_id] = (
                        _parse_terrarium_metadata(terrarium_id, snap.to_dict())
                    )
                else:
                    self._terrarium_meta_by_id.pop(terrarium_id, None)
                self._rebuild_terrariums_locked()
                self._listeners_ready.set()

        return _callback

    def _on_terrariums_query_snapshot(
        self, snapshots: Any, _changes: Any, _read_time: Any
    ) -> None:
        docs = list(snapshots or [])
        with self._lock:
            new_ids: list[str] = []
            for snap in docs:
                tid = snap.id
                new_ids.append(tid)
                self._terrarium_meta_by_id[tid] = _parse_terrarium_metadata(
                    tid, snap.to_dict()
                )
            removed = set(self._query_terrarium_ids) - set(new_ids)
            for tid in removed:
                if tid not in self._device_terrarium_ids:
                    self._terrarium_meta_by_id.pop(tid, None)
            self._query_terrarium_ids = new_ids
            self._reconcile_subcollection_watches_locked()
            self._rebuild_terrariums_locked()
            self._listeners_ready.set()

    def _on_device_doc_snapshot(
        self, snapshots: Any, _changes: Any, _read_time: Any
    ) -> None:
        snap = (
            snapshots[0]
            if isinstance(snapshots, list) and snapshots
            else snapshots
        )
        with self._lock:
            if snap is not None and getattr(snap, "exists", False):
                data = snap.to_dict() or {}
                self._device_doc = dict(data)
                self._device_registered = True
                raw_ids = (
                    data.get("terrarium_ids")
                    if "terrarium_ids" in data
                    else data.get("terrariumIds")
                )
                self._device_terrarium_ids = (
                    [str(tid).strip() for tid in raw_ids if str(tid).strip()]
                    if isinstance(raw_ids, list)
                    else []
                )
            else:
                self._device_terrarium_ids = []
            self._reconcile_subcollection_watches_locked()
            self._rebuild_terrariums_locked()

    def _make_sensors_callback(self, terrarium_id: str):
        def _callback(snapshots: Any, _changes: Any, _read_time: Any) -> None:
            parsed: list[SensorConfig] = []
            for snap in snapshots or ():
                sensor = SensorConfig.from_firestore(
                    terrarium_id, snap.id, snap.to_dict()
                )
                if sensor is not None:
                    parsed.append(sensor)
            with self._lock:
                self._sensors_by_terrarium[terrarium_id] = tuple(parsed)
                self._rebuild_terrariums_locked()

        return _callback

    def _make_outlets_callback(self, terrarium_id: str):
        def _callback(snapshots: Any, _changes: Any, _read_time: Any) -> None:
            parsed = [
                OutletConfig.from_firestore(terrarium_id, snap.id, snap.to_dict())
                for snap in (snapshots or ())
            ]
            with self._lock:
                self._outlets_by_terrarium[terrarium_id] = tuple(parsed)
                self._rebuild_terrariums_locked()

        return _callback

    def _active_terrarium_ids_locked(self) -> list[str]:
        ordered: list[str] = []
        seen: set[str] = set()
        for tid in (*self._query_terrarium_ids, *self._device_terrarium_ids):
            if tid and tid not in seen:
                seen.add(tid)
                ordered.append(tid)
        if len(ordered) > self._max_terrariums:
            log.warning(
                "Found more than %d terrarium(s); capping to %d",
                self._max_terrariums,
                self._max_terrariums,
            )
            return ordered[: self._max_terrariums]
        return ordered

    def _reconcile_subcollection_watches_locked(self) -> None:
        terrariums_col = self._client.collection(self._terrariums_collection)
        active_ids = self._active_terrarium_ids_locked()
        active_set = set(active_ids)

        extra_needed = {
            tid
            for tid in active_ids
            if tid not in self._query_terrarium_ids and not self._terrarium_ids
        }
        for tid in list(self._extra_terrarium_watches):
            if tid not in extra_needed:
                _safe_unsubscribe(self._extra_terrarium_watches.pop(tid))
        for tid in extra_needed:
            if tid not in self._extra_terrarium_watches:
                doc_ref = terrariums_col.document(tid)
                self._extra_terrarium_watches[tid] = doc_ref.on_snapshot(
                    self._make_terrarium_doc_callback(tid)
                )

        for tid in list(self._sensor_watches):
            if tid not in active_set:
                _safe_unsubscribe(self._sensor_watches.pop(tid))
                self._sensors_by_terrarium.pop(tid, None)
                self._warned_associations.pop(tid, None)
        for tid in list(self._outlet_watches):
            if tid not in active_set:
                _safe_unsubscribe(self._outlet_watches.pop(tid))
                self._outlets_by_terrarium.pop(tid, None)

        for tid in active_ids:
            terrarium_ref = terrariums_col.document(tid)
            if tid not in self._sensor_watches:
                self._sensor_watches[tid] = terrarium_ref.collection(
                    self._sensors_subcollection
                ).on_snapshot(self._make_sensors_callback(tid))
            if tid not in self._outlet_watches:
                self._outlet_watches[tid] = terrarium_ref.collection(
                    self._outlets_subcollection
                ).on_snapshot(self._make_outlets_callback(tid))

    def _rebuild_terrariums_locked(self) -> None:
        terrariums: list[TerrariumConfig] = []
        for tid in self._active_terrarium_ids_locked():
            meta = self._terrarium_meta_by_id.get(tid)
            if meta is None:
                continue
            terrarium = TerrariumConfig(
                terrarium_id=tid,
                name=meta["name"],
                user_id=meta["user_id"],
                members=meta["members"],
                sensors=self._sensors_by_terrarium.get(tid, ()),
                outlets=self._outlets_by_terrarium.get(tid, ()),
            )
            warnings = tuple(terrarium.validate_associations())
            if warnings != self._warned_associations.get(tid):
                self._warned_associations[tid] = warnings
                for warning in warnings:
                    log.warning("%s", warning)
            terrariums.append(terrarium)
        self._terrariums = terrariums

    def register_device(self, *, force: bool = False) -> dict[str, Any] | None:
        """Register or heartbeat this Pi at ``devices/{device_id}``.

        Preserves app-managed fields such as ``status`` (when already
        ``claimed``), ``owner_uid``, ``household_id``, and ``terrarium_ids``.
        Subsequent heartbeats skip the extra read once initial registration has
        succeeded.
        """
        if not self.enabled or self._device_identity is None:
            return None

        now = time.monotonic()
        with self._lock:
            if (
                not force
                and self._device_doc is not None
                and now - self._device_heartbeat_at < self._device_heartbeat_s
            ):
                return dict(self._device_doc)
            already_registered = self._device_registered
            cached_doc = dict(self._device_doc) if self._device_doc is not None else None

        identity = self._device_identity
        device_ref = self._client.collection(self._devices_collection).document(
            identity.device_id
        )
        try:
            payload: dict[str, Any] = {
                "device_id": identity.device_id,
                "claim_code": identity.claim_code,
                "hostname": identity.hostname,
                "max_terrariums": self._max_terrariums,
                "last_seen": self._server_timestamp,
            }
            existing: dict[str, Any] | None = cached_doc
            if not already_registered or force:
                snapshot = device_ref.get()
                existing = (
                    snapshot.to_dict() if getattr(snapshot, "exists", False) else None
                )
                if existing is None:
                    payload["status"] = "unclaimed"
                    payload["created_at"] = self._server_timestamp

            device_ref.set(payload, merge=True)

            merged = dict(existing) if isinstance(existing, dict) else {}
            merged.update(payload)
            merged.setdefault("status", "unclaimed")
            with self._lock:
                self._device_doc = merged
                self._device_registered = True
                self._device_heartbeat_at = now
            return dict(merged)
        except Exception:
            log.exception(
                "Could not register/heartbeat device %s/%s in Firestore",
                self._devices_collection,
                identity.device_id,
            )
            return cached_doc

    def get_terrariums(self, *, force: bool = False) -> list[TerrariumConfig] | None:
        """Read this Pi's terrariums along with their sensors and outlets.

        When real-time ``on_snapshot`` listeners are active and ``force=False``,
        returns the live in-memory snapshot with zero Firestore reads.
        Otherwise uses cached polling with interval ``config_refresh_s``.
        """
        if not self.enabled:
            return None

        with self._lock:
            if self._listeners_active and not force:
                if self._terrariums is None:
                    return None
                return list(self._terrariums)

            now = time.monotonic()
            cache_is_fresh = (
                self._terrariums is not None
                and now - self._terrariums_read_at < self._config_refresh_s
            )
            if not force and cache_is_fresh:
                return list(self._terrariums)

        try:
            terrariums = self._fetch_terrariums()
        except Exception:
            log.exception("Could not read terrarium configuration from Firestore")
            with self._lock:
                return list(self._terrariums) if self._terrariums is not None else None

        with self._lock:
            self._terrariums = terrariums
            self._terrariums_read_at = time.monotonic()
            return list(terrariums)

    def _fetch_terrariums(self) -> list[TerrariumConfig]:
        terrariums_col = self._client.collection(self._terrariums_collection)
        snapshots = self._select_terrarium_snapshots(terrariums_col)

        terrariums: list[TerrariumConfig] = []
        for snapshot in snapshots:
            terrarium_id = snapshot.id
            meta = _parse_terrarium_metadata(terrarium_id, snapshot.to_dict())
            terrarium_ref = terrariums_col.document(terrarium_id)

            sensors: list[SensorConfig] = []
            for sensor_snap in terrarium_ref.collection(
                self._sensors_subcollection
            ).stream():
                sensor = SensorConfig.from_firestore(
                    terrarium_id, sensor_snap.id, sensor_snap.to_dict()
                )
                if sensor is not None:
                    sensors.append(sensor)

            outlets: list[OutletConfig] = []
            for outlet_snap in terrarium_ref.collection(
                self._outlets_subcollection
            ).stream():
                outlets.append(
                    OutletConfig.from_firestore(
                        terrarium_id, outlet_snap.id, outlet_snap.to_dict()
                    )
                )

            terrarium = TerrariumConfig(
                terrarium_id=terrarium_id,
                name=meta["name"],
                user_id=meta["user_id"],
                members=meta["members"],
                sensors=tuple(sensors),
                outlets=tuple(outlets),
            )
            for warning in terrarium.validate_associations():
                log.warning("%s", warning)
            terrariums.append(terrarium)

        return terrariums

    def _select_terrarium_snapshots(self, terrariums_col: Any) -> list[Any]:
        if self._terrarium_ids:
            ids = self._terrarium_ids
            if len(ids) > self._max_terrariums:
                log.warning(
                    "FIREBASE_TERRARIUM_IDS lists %d terrariums, exceeding "
                    "max_terrariums=%d; using the first %d",
                    len(ids),
                    self._max_terrariums,
                    self._max_terrariums,
                )
                ids = ids[: self._max_terrariums]

            found: list[Any] = []
            for terrarium_id in ids:
                snap = terrariums_col.document(terrarium_id).get()
                if getattr(snap, "exists", False):
                    found.append(snap)
                else:
                    log.warning(
                        "Configured terrarium %s/%s was not found in Firestore",
                        self._terrariums_collection,
                        terrarium_id,
                    )
            return found

        if self._user_id:
            by_id: dict[str, Any] = {}
            for snap in _where(
                terrariums_col, "userId", "==", self._user_id
            ).limit(self._max_terrariums + 1).stream():
                by_id[snap.id] = snap
            if len(by_id) <= self._max_terrariums:
                for snap in _where(
                    terrariums_col, "members", "array_contains", self._user_id
                ).limit(self._max_terrariums + 1).stream():
                    by_id.setdefault(snap.id, snap)
            return self._cap_snapshots(
                list(by_id.values()), f"user {self._user_id!r}"
            )

        if self._household_id:
            snaps = list(
                _where(
                    terrariums_col, "household_id", "==", self._household_id
                )
                .limit(self._max_terrariums + 1)
                .stream()
            )
            if not snaps:
                snaps = list(
                    _where(
                        terrariums_col, "householdId", "==", self._household_id
                    )
                    .limit(self._max_terrariums + 1)
                    .stream()
                )
            return self._cap_snapshots(
                snaps, f"household {self._household_id!r}"
            )

        if self._device_identity is not None:
            return self._select_terrariums_for_device(
                terrariums_col, self._device_identity.device_id
            )

        snaps = list(terrariums_col.limit(self._max_terrariums + 1).stream())
        return self._cap_snapshots(
            snaps,
            "unfiltered terrariums collection (set FIREBASE_TERRARIUM_IDS or "
            "pair this device via QR code)",
        )

    def _select_terrariums_for_device(
        self, terrariums_col: Any, device_id: str
    ) -> list[Any]:
        by_id: dict[str, Any] = {}

        # Primary lookup: terrariums tagged with this Pi's hardware device_id.
        for field_name in ("device_id", "deviceId"):
            if len(by_id) > self._max_terrariums:
                break
            for snap in (
                _where(terrariums_col, field_name, "==", device_id)
                .limit(self._max_terrariums + 1)
                .stream()
            ):
                by_id.setdefault(snap.id, snap)

        # Secondary lookup: terrarium_ids list stored directly on devices/{device_id}.
        if len(by_id) <= self._max_terrariums:
            device_snap = (
                self._client.collection(self._devices_collection)
                .document(device_id)
                .get()
            )
            device_data = (
                device_snap.to_dict()
                if getattr(device_snap, "exists", False)
                else None
            )
            if isinstance(device_data, dict):
                self._device_doc = dict(device_data)
                raw_ids = (
                    device_data.get("terrarium_ids")
                    if "terrarium_ids" in device_data
                    else device_data.get("terrariumIds")
                )
                if isinstance(raw_ids, list):
                    for raw_tid in raw_ids:
                        tid = str(raw_tid).strip()
                        if not tid or tid in by_id:
                            continue
                        snap = terrariums_col.document(tid).get()
                        if getattr(snap, "exists", False):
                            by_id[snap.id] = snap
                        else:
                            log.warning(
                                "Terrarium %s/%s listed on device %s was not found",
                                self._terrariums_collection,
                                tid,
                                device_id,
                            )
                        if len(by_id) > self._max_terrariums:
                            break

        return self._cap_snapshots(
            list(by_id.values()), f"device {device_id!r}"
        )

    def _cap_snapshots(self, snapshots: list[Any], source: str) -> list[Any]:
        if len(snapshots) > self._max_terrariums:
            log.warning(
                "Found more than %d terrarium(s) in %s; capping to %d",
                self._max_terrariums,
                source,
                self._max_terrariums,
            )
            return snapshots[: self._max_terrariums]
        return snapshots

    def upload_alerts(self, alerts: list[Alert], timestamp: datetime) -> bool:
        """Upload only alert documents (used by the integration test script)."""
        return self.upload_measurements([], timestamp, alerts, history_sensors=[])

    def upload_measurements(
        self,
        sensors: list[dict[str, Any]],
        timestamp: datetime,
        alerts: list[Alert] | None = None,
        outlet_states: list[OutletControlResult] | None = None,
        *,
        history_sensors: list[dict[str, Any]] | None = None,
    ) -> bool:
        """Upload sensor latest readings, history points, alerts, and outlet states.

        ``sensors`` controls which ``terrariums/{tid}/sensors/{sid}`` documents
        receive a merged latest reading. ``history_sensors`` controls which
        readings are appended to ``measurements/`` (defaults to ``sensors`` when
        omitted for backward compatibility; pass ``[]`` to skip history writes).
        """
        if not self.enabled:
            return False

        alerts = alerts or []
        outlet_states = outlet_states or []
        history_list = sensors if history_sensors is None else history_sensors
        if not sensors and not history_list and not alerts and not outlet_states:
            return True

        recorded_at = _as_utc(timestamp)
        for attempt in range(1, self._max_attempts + 1):
            try:
                self._write_batch(
                    sensors, history_list, recorded_at, alerts, outlet_states
                )
                if outlet_states:
                    self._update_cached_outlet_states(outlet_states)
                return True
            except Exception:
                if attempt >= self._max_attempts:
                    log.exception(
                        "Firebase upload failed after %d attempt(s); "
                        "%d latest, %d history, %d alert(s), and %d outlet state(s) dropped",
                        attempt,
                        len(sensors),
                        len(history_list),
                        len(alerts),
                        len(outlet_states),
                    )
                    return False

                delay = self._retry_backoff_s * (2 ** (attempt - 1))
                log.warning(
                    "Firebase upload attempt %d/%d failed; retrying in %.1fs",
                    attempt,
                    self._max_attempts,
                    delay,
                )
                if delay:
                    time.sleep(delay)

        return False

    def _write_batch(
        self,
        latest_sensors: Iterable[dict[str, Any]],
        history_sensors: Iterable[dict[str, Any]],
        recorded_at: datetime,
        alerts: Iterable[Alert],
        outlet_states: Iterable[OutletControlResult] = (),
    ) -> None:
        batch = self._client.batch()
        upload_time = self._server_timestamp
        terrariums_col = self._client.collection(self._terrariums_collection)
        operations = 0

        for sensor in latest_sensors:
            terrarium_id = str(sensor.get("terrarium_id") or "").strip()
            sensor_id = str(sensor.get("id") or sensor.get("sensor_id") or "").strip()
            if not terrarium_id or not sensor_id:
                log.warning(
                    "Skipping latest upload without terrarium_id/sensor_id: %r",
                    sensor,
                )
                continue

            temperature_c = sensor.get("temperature_c")
            humidity_pct = sensor.get("humidity_pct")
            if temperature_c is None and humidity_pct is None:
                continue

            latest: dict[str, Any] = {
                "timestamp": recorded_at,
                "updated_at": upload_time,
            }
            if temperature_c is not None:
                latest["temperature_c"] = temperature_c
            if humidity_pct is not None:
                latest["humidity_pct"] = humidity_pct

            sensor_ref = (
                terrariums_col.document(terrarium_id)
                .collection(self._sensors_subcollection)
                .document(sensor_id)
            )
            # Merge only the latest reading fields so user-configured fields
            # (display_name, alert_thresholds, outlet_id, model, type, etc.)
            # remain intact.
            batch.set(sensor_ref, latest, merge=True)
            operations += 1

        for sensor in history_sensors:
            terrarium_id = str(sensor.get("terrarium_id") or "").strip()
            sensor_id = str(sensor.get("id") or sensor.get("sensor_id") or "").strip()
            if not terrarium_id or not sensor_id:
                continue

            temperature_c = sensor.get("temperature_c")
            humidity_pct = sensor.get("humidity_pct")
            if temperature_c is None and humidity_pct is None:
                continue

            reading: dict[str, Any] = {
                "terrarium_id": terrarium_id,
                "sensor_id": sensor_id,
                "bus_id": str(sensor["bus_num"]),
                "i2c_address": sensor["address"],
                "timestamp": recorded_at,
                "uploaded_at": upload_time,
            }
            if temperature_c is not None:
                reading["temperature_c"] = temperature_c
            if humidity_pct is not None:
                reading["humidity_pct"] = humidity_pct

            sensor_ref = (
                terrariums_col.document(terrarium_id)
                .collection(self._sensors_subcollection)
                .document(sensor_id)
            )
            batch.set(
                sensor_ref.collection(self._measurements_subcollection).document(),
                reading,
            )
            operations += 1

        for alert in alerts:
            terrarium_id = alert.terrarium_id.strip()
            if not terrarium_id:
                log.warning(
                    "Skipping alert upload without terrarium_id for sensor %r",
                    alert.sensor_id,
                )
                continue
            document = alert.to_document()
            document["created_at"] = upload_time
            batch.set(
                terrariums_col.document(terrarium_id)
                .collection(self._alerts_subcollection)
                .document(),
                document,
            )
            operations += 1

        for outlet_state in outlet_states:
            terrarium_id = outlet_state.terrarium_id.strip()
            outlet_id = outlet_state.outlet_id.strip()
            if not terrarium_id or not outlet_id:
                continue
            outlet_ref = (
                terrariums_col.document(terrarium_id)
                .collection(self._outlets_subcollection)
                .document(outlet_id)
            )
            # Merge only actualState and timestamp so user-configured fields
            # (gpio, desiredState, controlModeAuto, thresholds, etc.) stay intact.
            batch.set(
                outlet_ref,
                {
                    "actualState": outlet_state.actual_state,
                    "updated_at": upload_time,
                },
                merge=True,
            )
            operations += 1

        if operations > 0:
            batch.commit()

    def _update_cached_outlet_states(
        self, outlet_states: Iterable[OutletControlResult]
    ) -> None:
        by_key = {state.key: state.actual_state for state in outlet_states}
        if not by_key:
            return
        with self._lock:
            if self._terrariums is None:
                return
            updated_terrariums: list[TerrariumConfig] = []
            for terrarium in self._terrariums:
                updated_outlets = tuple(
                    replace(outlet, actual_state=by_key[outlet.key])
                    if outlet.key in by_key
                    else outlet
                    for outlet in terrarium.outlets
                )
                if terrarium.terrarium_id in self._outlets_by_terrarium:
                    self._outlets_by_terrarium[terrarium.terrarium_id] = updated_outlets
                updated_terrariums.append(
                    replace(terrarium, outlets=updated_outlets)
                )
            self._terrariums = updated_terrariums
