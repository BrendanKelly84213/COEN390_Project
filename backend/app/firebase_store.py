"""Firebase Firestore integration for terrarium sensors, outlets, readings, and alerts.

The backend runs fine without Firebase. Cloud sync is enabled only when
credentials are configured; upload failures are logged and never stop the
local sensor API.
"""

from __future__ import annotations

import logging
import os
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
        config_refresh_s: float = 60.0,
        max_attempts: int = 3,
        retry_backoff_s: float = 0.5,
    ) -> None:
        self._client = client
        self._terrariums_collection = terrariums_collection
        self._sensors_subcollection = sensors_subcollection
        self._outlets_subcollection = outlets_subcollection
        self._measurements_subcollection = measurements_subcollection
        self._alerts_subcollection = alerts_subcollection
        self._terrarium_ids = tuple(
            tid.strip() for tid in terrarium_ids if tid and tid.strip()
        )
        self._user_id = (user_id or "").strip() or None
        self._household_id = (household_id or "").strip() or None
        self._max_terrariums = max(1, int(max_terrariums))
        self._config_refresh_s = max(0.0, float(config_refresh_s))
        self._terrariums: list[TerrariumConfig] | None = None
        self._terrariums_read_at = 0.0
        self._max_attempts = max(1, int(max_attempts))
        self._retry_backoff_s = max(0.0, float(retry_backoff_s))
        self._server_timestamp = (
            firestore_module.SERVER_TIMESTAMP if firestore_module is not None else None
        )

    @property
    def enabled(self) -> bool:
        return self._client is not None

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

        refresh_default = _env_float("FIREBASE_ALERT_THRESHOLDS_REFRESH_S", 10.0)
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
            "Firebase sync enabled (project=%s, terrariums=%s, max_terrariums=%d, "
            "terrarium_ids=%s, user_id=%s, household_id=%s)",
            getattr(app, "project_id", project_id or "unknown"),
            terrariums_collection,
            options["max_terrariums"],
            list(options["terrarium_ids"]) or "auto",
            options["user_id"] or "any",
            options["household_id"] or "any",
        )
        return cls(client, firestore, **options)

    def get_terrariums(self, *, force: bool = False) -> list[TerrariumConfig] | None:
        """Read this Pi's terrariums along with their sensors and outlets.

        Returns the last known terrariums when a refresh fails, or ``None`` if
        no configuration has ever been read (or Firebase is disabled).
        """
        if not self.enabled:
            return None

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
            return list(self._terrariums) if self._terrariums is not None else None

        self._terrariums = terrariums
        self._terrariums_read_at = now
        return list(terrariums)

    def _fetch_terrariums(self) -> list[TerrariumConfig]:
        terrariums_col = self._client.collection(self._terrariums_collection)
        snapshots = self._select_terrarium_snapshots(terrariums_col)

        terrariums: list[TerrariumConfig] = []
        for snapshot in snapshots:
            terrarium_id = snapshot.id
            data = snapshot.to_dict() or {}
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

            raw_members = data.get("members")
            members = (
                tuple(str(m).strip() for m in raw_members if str(m).strip())
                if isinstance(raw_members, list)
                else ()
            )
            raw_user = data.get("userId") if "userId" in data else data.get("user_id")
            user_id = str(raw_user).strip() if raw_user else None

            terrarium = TerrariumConfig(
                terrarium_id=terrarium_id,
                name=str(data.get("name") or "").strip(),
                user_id=user_id,
                members=members,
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
        return self.upload_measurements([], timestamp, alerts)

    def upload_measurements(
        self,
        sensors: list[dict[str, Any]],
        timestamp: datetime,
        alerts: list[Alert] | None = None,
        outlet_states: list[OutletControlResult] | None = None,
    ) -> bool:
        """Upload sensor readings, alerts, and outlet actualState updates in one batch.

        Returns True if the Firestore batch committed (or there was nothing to
        write), False if uploads are disabled or all retry attempts failed.
        """
        if not self.enabled:
            return False

        alerts = alerts or []
        outlet_states = outlet_states or []
        if not sensors and not alerts and not outlet_states:
            return True

        recorded_at = _as_utc(timestamp)
        for attempt in range(1, self._max_attempts + 1):
            try:
                self._write_batch(sensors, recorded_at, alerts, outlet_states)
                if outlet_states:
                    self._update_cached_outlet_states(outlet_states)
                return True
            except Exception:
                if attempt >= self._max_attempts:
                    log.exception(
                        "Firebase upload failed after %d attempt(s); "
                        "%d reading(s), %d alert(s), and %d outlet state(s) dropped",
                        attempt,
                        len(sensors),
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
        sensors: Iterable[dict[str, Any]],
        recorded_at: datetime,
        alerts: Iterable[Alert],
        outlet_states: Iterable[OutletControlResult] = (),
    ) -> None:
        batch = self._client.batch()
        upload_time = self._server_timestamp
        terrariums_col = self._client.collection(self._terrariums_collection)
        operations = 0

        for sensor in sensors:
            terrarium_id = str(sensor.get("terrarium_id") or "").strip()
            sensor_id = str(sensor.get("id") or sensor.get("sensor_id") or "").strip()
            if not terrarium_id or not sensor_id:
                log.warning(
                    "Skipping measurement upload without terrarium_id/sensor_id: %r",
                    sensor,
                )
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
            latest: dict[str, Any] = {
                "timestamp": recorded_at,
                "updated_at": upload_time,
            }
            if temperature_c is not None:
                reading["temperature_c"] = temperature_c
                latest["temperature_c"] = temperature_c
            if humidity_pct is not None:
                reading["humidity_pct"] = humidity_pct
                latest["humidity_pct"] = humidity_pct

            sensor_ref = (
                terrariums_col.document(terrarium_id)
                .collection(self._sensors_subcollection)
                .document(sensor_id)
            )
            batch.set(
                sensor_ref.collection(self._measurements_subcollection).document(),
                reading,
            )
            # Merge only the latest reading fields so user-configured fields
            # (display_name, alert_thresholds, outlet_id, model, type, etc.)
            # remain intact.
            batch.set(sensor_ref, latest, merge=True)
            operations += 2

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
        if self._terrariums is None:
            return
        by_key = {state.key: state.actual_state for state in outlet_states}
        if not by_key:
            return
        updated_terrariums: list[TerrariumConfig] = []
        for terrarium in self._terrariums:
            updated_outlets = tuple(
                replace(outlet, actual_state=by_key[outlet.key])
                if outlet.key in by_key
                else outlet
                for outlet in terrarium.outlets
            )
            updated_terrariums.append(replace(terrarium, outlets=updated_outlets))
        self._terrariums = updated_terrariums
