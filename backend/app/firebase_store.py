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

#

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
from .models import OutletConfig, SensorConfig, TerrariumConfig

log = logging.getLogger("firebase")

_DISABLED_VALUES = {"0", "false", "no", "off"}
DEFAULT_MAX_TERRARIUMS = 2
DEFAULT_LATEST_UPLOAD_INTERVAL_S = 30.0
DEFAULT_HISTORY_UPLOAD_INTERVAL_S = 300.0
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
    """Reads terrarium/sensor/outlet configs and writes readings and alerts.

    Firestore layout::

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
        sensors_subcollection: str = "sensors",
        outlets_subcollection: str = "outlets",
        measurements_subcollection: str = "measurements",
        alerts_subcollection: str = "alerts",
        terrarium_ids: Sequence[str] = (),
        user_id: str | None = None,
        household_id: str | None = None,
        max_terrariums: int = DEFAULT_MAX_TERRARIUMS,
        config_refresh_s: float = DEFAULT_CONFIG_REFRESH_S,
        use_listeners: bool = True,
        max_attempts: int = 3,
        retry_backoff_s: float = 0.5,
    ) -> None:
        self._client = client
        self._terrariums_collection = terrariums_collection
        self._sensors_subcollection = sensors_subcollection
        self._outlets_subcollection = outlets_subcollection
        self._measurements_subcollection = measurements_subcollection
        self._alerts_collection = alerts_collection
        self._alert_thresholds_document = alert_thresholds_document
        self._alert_thresholds_refresh_s = max(0.0, alert_thresholds_refresh_s)
        self._alert_thresholds: dict[tuple[str, str], AlertThresholds] | None = None
        self._alert_thresholds_read_at = 0.0
        self._max_attempts = max(1, max_attempts)
        self._retry_backoff_s = max(0.0, retry_backoff_s)
        self._server_timestamp = (
            firestore_module.SERVER_TIMESTAMP if firestore_module is not None else None
        )

        # Real-time on_snapshot listener state.
        self._lock = threading.RLock()
        self._listeners_active = False
        self._listeners_ready = threading.Event()
        self._root_watches: list[Any] = []
        self._sensor_watches: dict[str, Any] = {}
        self._outlet_watches: dict[str, Any] = {}
        self._terrarium_meta_by_id: dict[str, dict[str, Any]] = {}
        self._active_terrarium_ids: list[str] = []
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

    @classmethod #handles firebasse intialization
    def from_env(cls) -> "FirebaseStore":
        """Build a store from environment variables.

        If Firebase is disabled or misconfigured, returns a disabled store so
        the local API keeps working.
        """
        terrariums_collection = (
            os.getenv("FIREBASE_TERRARIUMS_COLLECTION", "terrariums").strip()
            or "terrariums"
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

        options = dict(
            terrariums_collection=terrariums_collection,
            sensors_subcollection=sensors_subcollection,
            outlets_subcollection=outlets_subcollection,
            measurements_subcollection=measurements_subcollection,
            alerts_subcollection=alerts_subcollection,
            terrarium_ids=_env_csv("FIREBASE_TERRARIUM_IDS"),
            user_id=os.getenv("FIREBASE_USER_ID"),
            household_id=os.getenv("FIREBASE_HOUSEHOLD_ID"),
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
            # os.getenv("FIREBASE_CREDENTIALS") Project crednetial looking at old FB
            os.getenv("GOOGLE_APPLICATION_CREDENTIALS") #Standard cred for new GB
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
            "Firebase sync enabled (project=%s, terrariums=%s, max_terrariums=%d, "
            "listeners=%s, terrarium_ids=%s, user_id=%s, household_id=%s)",
            getattr(app, "project_id", project_id or "unknown"),
            terrariums_collection,
            options["max_terrariums"],
            options["use_listeners"],
            list(options["terrarium_ids"]) or "auto",
            options["user_id"] or "any",
            options["household_id"] or "any",
        )
        return cls(client, firestore, **options)

    #New Ibrahima Function for parsing data withing a set terrarium
    def get_enabled_sensors(self) -> list[dict[str, Any]]:
        """Retrieve enabled sensors across all terrariums."""

        if not self.enabled:
            return []

        sensors = []

        try:
            terrariums = self._client.collection("terrariums").stream()

            for terrarium in terrariums:
                terrarium_id = terrarium.id

                sensor_docs = (
                    self._client.collection("terrariums")
                    .document(terrarium_id)
                    .collection("sensors")
                    .where("enabled", "==", True)
                    .stream()
                )

                for sensor in sensor_docs:
                    sensor_data = sensor.to_dict()

                    sensors.append({
                        **sensor_data,
                        "id": sensor.id,
                        "terrarium_id": terrarium_id,
                    })

            return sensors

        except Exception:
            log.exception("Could not retrieve sensors from Firestore")
            return []



    def get_alert_thresholds(
        self, *, force: bool = False
    ) -> dict[tuple[str, str], AlertThresholds] | None:
        """Read alert thresholds for each enabled sensor."""

        if not self.enabled:
            return None

        now = time.monotonic()

        cache_is_fresh = (
            self._alert_thresholds is not None
            and now - self._alert_thresholds_read_at
            < self._alert_thresholds_refresh_s
        )

        if not force and cache_is_fresh:
            return self._alert_thresholds

        try:
            thresholds_by_sensor = {}

            terrariums = self._client.collection("terrariums").stream()

            for terrarium in terrariums:
                terrarium_id = terrarium.id

                sensor_docs = (
                    self._client.collection("terrariums")
                    .document(terrarium_id)
                    .collection("sensors")
                    .where("enabled", "==", True)
                    .stream()
                )

                for sensor in sensor_docs:
                    sensor_data = sensor.to_dict() or {}

                    thresholds_by_sensor[(terrarium_id, sensor.id)] = (
                        AlertThresholds.from_mapping(
                            sensor_data.get("alert_thresholds")
                        )
                    )

        except Exception:
            log.exception("Could not read alert thresholds from Firestore")
            return self._alert_thresholds

        self._alert_thresholds = thresholds_by_sensor
        self._alert_thresholds_read_at = now

        return thresholds_by_sensor

    def _alert_thresholds_ref(self) -> Any:
        parts = [part for part in self._alert_thresholds_document.split("/") if part]
        if len(parts) != 2:
            raise ValueError(
                "FIREBASE_ALERT_THRESHOLDS_DOCUMENT must be a "
                "collection/document path"
            )

        snaps = list(terrariums_col.limit(self._max_terrariums + 1).stream())
        return self._cap_snapshots(
            snaps,
            "unfiltered terrariums collection (set FIREBASE_TERRARIUM_IDS or "
            "FIREBASE_USER_ID to scope this Pi)",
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
                "bus_id": sensor["bus_id"],
                "i2c_address": sensor["i2c_address"],
                "temperature_c": sensor["temperature_c"],
                "humidity_pct": sensor["humidity_pct"],
                "timestamp": recorded_at,
                "uploaded_at": upload_time,
            }
            if temperature_c is not None:
                reading["temperature_c"] = temperature_c
            if humidity_pct is not None:
                reading["humidity_pct"] = humidity_pct

            terrarium_id = str(sensor["terrarium_id"])

            sensor_ref = (
                self._client.collection("terrariums")
                .document(terrarium_id)
                .collection("sensors")
                .document(sensor_id)
            )
            batch.set(
                sensor_ref.collection(self._measurements_subcollection).document(),
                reading,
            )
            # Keep the latest reading on the sensor document for cheap reads.
            batch.set(
                sensor_ref,
                {
                    "bus_id": sensor["bus_id"],
                    "i2c_address": sensor["i2c_address"],
                    "temperature_c": sensor["temperature_c"],
                    "humidity_pct": sensor["humidity_pct"],
                    "timestamp": recorded_at,
                    "updated_at": upload_time,
                },
                merge=True,
            )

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

            alert_ref = (
                self._client.collection("terrariums")
                .document(alert.terrarium_id)
                .collection(self._alerts_collection)
                .document()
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

            batch.set(alert_ref, document)

        batch.commit()
