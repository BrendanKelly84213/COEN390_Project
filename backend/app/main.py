import asyncio
import logging
import os
import time
from contextlib import asynccontextmanager
from datetime import datetime, timezone

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel

from .alerts import AlertMonitor
from .control import OutletControlResult, OutletController
from .device import DeviceIdentity
from .firebase_store import FirebaseStore, UploadScheduler
from .models import TerrariumConfig
from .sht31 import read_all_sensors, read_configured_sensors

log = logging.getLogger("sensor-api")
POLL_INTERVAL_S = float(os.getenv("POLL_INTERVAL_S", "2"))


class SensorReading(BaseModel):
    id: str
    bus_num: int
    address: str
    temperature_c: float | None = None
    humidity_pct: float | None = None
    terrarium_id: str | None = None
    display_name: str | None = None
    model: str | None = None
    type: str | None = None
    outlet_id: str | None = None
    outlet_ids: list[str] | None = None


class SensorBundle(BaseModel):
    sensors: list[SensorReading]
    timestamp: datetime


class AlertThresholdsResponse(BaseModel):
    enabled: bool
    min_temperature: float | None = None
    max_temperature: float | None = None
    min_humidity: float | None = None
    max_humidity: float | None = None


class ControlThresholdsResponse(BaseModel):
    low: float | None = None
    high: float | None = None
    min_temperature: float | None = None
    max_temperature: float | None = None
    min_humidity: float | None = None
    max_humidity: float | None = None


class SensorConfigResponse(BaseModel):
    sensor_id: str
    terrarium_id: str
    bus_num: int
    i2c_address: str
    model: str
    display_name: str
    type: str
    capabilities: list[str]
    outlet_id: str | None = None
    outlet_ids: list[str] = []
    alert_thresholds: AlertThresholdsResponse


class OutletConfigResponse(BaseModel):
    outlet_id: str
    terrarium_id: str
    name: str
    type: str
    gpio: int | None = None
    switchable: bool
    sensor_id: str | None = None
    control_mode: str
    control_mode_auto: bool
    desired_state: bool
    actual_state: bool
    control_thresholds: ControlThresholdsResponse


class OutletStatusResponse(BaseModel):
    outlet_id: str
    terrarium_id: str
    name: str
    type: str
    gpio: int | None = None
    sensor_id: str | None = None
    control_mode: str
    actual_state: bool
    applied: bool
    reason: str


class TerrariumResponse(BaseModel):
    terrarium_id: str
    name: str
    user_id: str | None = None
    sensors: list[SensorConfigResponse]
    outlets: list[OutletConfigResponse]


class DeviceStatusResponse(BaseModel):
    device_id: str
    claim_code: str
    hostname: str
    status: str
    qr_payload: str
    terrarium_ids: list[str]


def _serialize_terrarium(
    terrarium: TerrariumConfig,
    live_outlets: dict[tuple[str, str], OutletControlResult] | None = None,
) -> TerrariumResponse:
    live_outlets = live_outlets or {}
    return TerrariumResponse(
        terrarium_id=terrarium.terrarium_id,
        name=terrarium.name,
        user_id=terrarium.user_id,
        sensors=[
            SensorConfigResponse(
                sensor_id=sensor.sensor_id,
                terrarium_id=sensor.terrarium_id,
                bus_num=sensor.bus_num,
                i2c_address=sensor.address_hex,
                model=sensor.model,
                display_name=sensor.display_name,
                type=sensor.sensor_type,
                capabilities=sorted(sensor.capabilities),
                outlet_id=sensor.outlet_id,
                outlet_ids=list(
                    dict.fromkeys(
                        (
                            *sensor.outlet_ids,
                            *(
                                outlet.outlet_id
                                for outlet in terrarium.outlets_for_sensor(
                                    sensor.sensor_id
                                )
                            ),
                        )
                    )
                ),
                alert_thresholds=AlertThresholdsResponse(
                    enabled=sensor.alert_thresholds.enabled,
                    min_temperature=sensor.alert_thresholds.min_temperature,
                    max_temperature=sensor.alert_thresholds.max_temperature,
                    min_humidity=sensor.alert_thresholds.min_humidity,
                    max_humidity=sensor.alert_thresholds.max_humidity,
                ),
            )
            for sensor in terrarium.sensors
        ],
        outlets=[
            OutletConfigResponse(
                outlet_id=outlet.outlet_id,
                terrarium_id=outlet.terrarium_id,
                name=outlet.name,
                type=outlet.outlet_type,
                gpio=outlet.gpio,
                switchable=outlet.switchable,
                sensor_id=outlet.sensor_id,
                control_mode=outlet.control_mode,
                control_mode_auto=outlet.control_mode_auto,
                desired_state=outlet.desired_state,
                actual_state=(
                    live_outlets[outlet.key].actual_state
                    if outlet.key in live_outlets and live_outlets[outlet.key].applied
                    else outlet.actual_state
                ),
                control_thresholds=ControlThresholdsResponse(
                    low=outlet.control_thresholds.low,
                    high=outlet.control_thresholds.high,
                    min_temperature=outlet.control_thresholds.min_temperature,
                    max_temperature=outlet.control_thresholds.max_temperature,
                    min_humidity=outlet.control_thresholds.min_humidity,
                    max_humidity=outlet.control_thresholds.max_humidity,
                ),
            )
            for outlet in terrarium.outlets
        ],
    )


def _build_bundle(readings: list[dict], timestamp: datetime) -> SensorBundle:
    return SensorBundle(
        sensors=[
            SensorReading(
                id=item["id"],
                bus_num=item["bus_num"],
                address=item["address"],
                temperature_c=item.get("temperature_c"),
                humidity_pct=item.get("humidity_pct"),
                terrarium_id=item.get("terrarium_id"),
                display_name=item.get("display_name") or None,
                model=item.get("model"),
                type=item.get("type"),
                outlet_id=item.get("outlet_id"),
                outlet_ids=item.get("outlet_ids"),
            )
            for item in readings
        ],
        timestamp=timestamp,
    )


async def poll_once(app: FastAPI) -> None:
    """Execute one poll cycle: load config, read I2C, drive GPIO outlets, and sync."""
    firebase = getattr(app.state, "firebase", None)
    outlet_controller = getattr(app.state, "outlet_controller", None)
    timestamp = datetime.now(timezone.utc)

    if firebase is not None and firebase.enabled:
        device_doc = await asyncio.to_thread(firebase.register_device)
        if device_doc is not None:
            app.state.device_doc = device_doc

        terrariums = await asyncio.to_thread(firebase.get_terrariums)
        if terrariums is None:
            log.warning(
                "No terrarium configuration loaded from Firestore yet; skipping poll"
            )
            return

        app.state.terrariums = terrariums
        configured_sensors = [
            sensor for terrarium in terrariums for sensor in terrarium.sensors
        ]

        readings: list[dict] = []
        if configured_sensors:
            try:
                readings = await asyncio.to_thread(
                    read_configured_sensors, configured_sensors
                )
            except Exception:
                log.exception("Sensor read failed")
                readings = []
        else:
            log.info(
                "No sensors configured across %d terrarium(s) in Firestore",
                len(terrariums),
            )

        bundle = _build_bundle(readings, timestamp)
        app.state.latest = bundle

        # Drive GPIO outlets (manual always_on/always_off + auto threshold hysteresis).
        outlet_results: list[OutletControlResult] = []
        pending_outlet_updates: list[OutletControlResult] = []
        if outlet_controller is not None:
            try:
                outlet_results, pending_outlet_updates = await asyncio.to_thread(
                    outlet_controller.apply, terrariums, readings
                )
                app.state.outlet_results = outlet_results
            except Exception:
                log.exception("Outlet control update failed")

        alerts = []
        active_keys = None
        if readings:
            thresholds_by_sensor = {
                sensor.key: sensor.alert_thresholds for sensor in configured_sensors
            }
            alerts, active_keys = app.state.alert_monitor.evaluate(
                readings, thresholds_by_sensor, bundle.timestamp
            )

        upload_scheduler = getattr(app.state, "upload_scheduler", None)
        upload_now = time.monotonic()
        if upload_scheduler is not None:
            due_latest, due_history = upload_scheduler.select_due(
                readings, now=upload_now
            )
        else:
            due_latest, due_history = readings, readings

        if (
            not due_latest
            and not due_history
            and not alerts
            and not pending_outlet_updates
        ):
            return

        try:
            uploaded = await asyncio.to_thread(
                firebase.upload_measurements,
                due_latest,
                bundle.timestamp,
                alerts,
                pending_outlet_updates,
                history_sensors=due_history,
            )
            if uploaded:
                if upload_scheduler is not None and (due_latest or due_history):
                    upload_scheduler.mark_uploaded(
                        due_latest, due_history, now=upload_now
                    )
                if active_keys is not None:
                    app.state.alert_monitor.mark_published(
                        active_keys, alerts, bundle.timestamp
                    )
                if outlet_controller is not None and pending_outlet_updates:
                    outlet_controller.mark_synced(pending_outlet_updates)
                if alerts:
                    log.info("Published %d alert(s) to Firestore", len(alerts))
                if pending_outlet_updates:
                    log.info(
                        "Synced %d outlet state update(s) to Firestore",
                        len(pending_outlet_updates),
                    )
            else:
                log.warning("Firebase upload failed; local API is unaffected")
        except Exception:
            log.exception("Unexpected Firebase upload error")
        return

    # Local/offline fallback when Firebase is disabled.
    try:
        readings = await asyncio.to_thread(read_all_sensors)
        app.state.latest = _build_bundle(readings, timestamp)
    except Exception:
        log.exception("Sensor read failed")


async def poll_loop(app: FastAPI):
    """Read sensors and apply outlet control in the background."""
    while True:
        await poll_once(app)
        await asyncio.sleep(POLL_INTERVAL_S)


@asynccontextmanager
async def lifespan(app: FastAPI):
    app.state.latest = None
    app.state.terrariums = []
    app.state.outlet_results = []
    app.state.device_doc = None
    app.state.firebase = FirebaseStore.from_env()
    app.state.device_identity = (
        app.state.firebase.device_identity or DeviceIdentity.resolve()
    )
    app.state.alert_monitor = AlertMonitor.from_env()
    app.state.outlet_controller = OutletController.from_env()
    app.state.upload_scheduler = UploadScheduler.from_env()
    if app.state.firebase.enabled:
        app.state.device_doc = await asyncio.to_thread(
            app.state.firebase.register_device
        )
        await asyncio.to_thread(app.state.firebase.start_listeners)
    task = asyncio.create_task(poll_loop(app))
    try:
        yield
    finally:
        task.cancel()
        try:
            await task
        except asyncio.CancelledError:
            pass
        app.state.firebase.stop_listeners()
        app.state.outlet_controller.cleanup()


app = FastAPI(title="Sensor API", version="2.2.0", lifespan=lifespan)


@app.get("/api/v1/device", response_model=DeviceStatusResponse)
async def device_status():
    identity = getattr(app.state, "device_identity", None) or DeviceIdentity.resolve()
    device_doc = getattr(app.state, "device_doc", None) or {}
    terrariums = getattr(app.state, "terrariums", [])
    terrarium_ids = [t.terrarium_id for t in terrariums]
    raw_status = str(device_doc.get("status") or "").strip().lower()
    status = (
        raw_status
        if raw_status in {"claimed", "unclaimed"}
        else ("claimed" if terrarium_ids else "unclaimed")
    )
    return DeviceStatusResponse(
        device_id=identity.device_id,
        claim_code=identity.claim_code,
        hostname=identity.hostname,
        status=status,
        qr_payload=identity.qr_payload,
        terrarium_ids=terrarium_ids,
    )


@app.get("/api/v1/sensor_data", response_model=SensorBundle)
async def sensor_data():
    if app.state.latest is None:
        raise HTTPException(status_code=503, detail="No reading available yet")
    return app.state.latest


@app.get("/api/v1/terrariums", response_model=list[TerrariumResponse])
async def list_terrariums():
    terrariums = getattr(app.state, "terrariums", [])
    live_outlets = {
        result.key: result for result in getattr(app.state, "outlet_results", [])
    }
    return [_serialize_terrarium(terrarium, live_outlets) for terrarium in terrariums]


@app.get("/api/v1/outlets", response_model=list[OutletStatusResponse])
async def list_outlets():
    results = getattr(app.state, "outlet_results", [])
    return [
        OutletStatusResponse(
            outlet_id=result.outlet_id,
            terrarium_id=result.terrarium_id,
            name=result.name,
            type=result.outlet_type,
            gpio=result.gpio,
            sensor_id=result.sensor_id,
            control_mode=result.control_mode,
            actual_state=result.actual_state,
            applied=result.applied,
            reason=result.reason,
        )
        for result in results
    ]
