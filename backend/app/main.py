import asyncio
import logging
import os
from contextlib import asynccontextmanager
from datetime import datetime, timezone

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel

from .alerts import AlertMonitor
from .firebase_store import FirebaseStore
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
    alert_thresholds: AlertThresholdsResponse


class OutletConfigResponse(BaseModel):
    outlet_id: str
    terrarium_id: str
    name: str
    type: str
    sensor_id: str | None = None
    control_mode_auto: bool
    desired_state: bool
    actual_state: bool
    control_thresholds: ControlThresholdsResponse


class TerrariumResponse(BaseModel):
    terrarium_id: str
    name: str
    user_id: str | None = None
    sensors: list[SensorConfigResponse]
    outlets: list[OutletConfigResponse]


def _serialize_terrarium(terrarium: TerrariumConfig) -> TerrariumResponse:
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
                sensor_id=outlet.sensor_id,
                control_mode_auto=outlet.control_mode_auto,
                desired_state=outlet.desired_state,
                actual_state=outlet.actual_state,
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
            )
            for item in readings
        ],
        timestamp=timestamp,
    )


async def poll_once(app: FastAPI) -> None:
    """Execute one poll cycle: load config (if Firebase enabled), read I2C, and sync."""
    firebase = getattr(app.state, "firebase", None)
    timestamp = datetime.now(timezone.utc)

    if firebase is not None and firebase.enabled:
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
        if not configured_sensors:
            log.info(
                "No sensors configured across %d terrarium(s) in Firestore",
                len(terrariums),
            )
            app.state.latest = SensorBundle(sensors=[], timestamp=timestamp)
            return

        try:
            readings = await asyncio.to_thread(
                read_configured_sensors, configured_sensors
            )
        except Exception:
            log.exception("Sensor read failed")
            return

        bundle = _build_bundle(readings, timestamp)
        app.state.latest = bundle

        if not readings:
            return

        try:
            thresholds_by_sensor = {
                sensor.key: sensor.alert_thresholds for sensor in configured_sensors
            }
            alerts, active_keys = app.state.alert_monitor.evaluate(
                readings, thresholds_by_sensor, bundle.timestamp
            )
            uploaded = await asyncio.to_thread(
                firebase.upload_measurements,
                readings,
                bundle.timestamp,
                alerts,
            )
            if uploaded:
                app.state.alert_monitor.mark_published(
                    active_keys, alerts, bundle.timestamp
                )
                if alerts:
                    log.info("Published %d alert(s) to Firestore", len(alerts))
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
    """Read all configured sensors in the background so requests never touch the I2C bus."""
    while True:
        await poll_once(app)
        await asyncio.sleep(POLL_INTERVAL_S)


@asynccontextmanager
async def lifespan(app: FastAPI):
    app.state.latest = None
    app.state.terrariums = []
    app.state.firebase = FirebaseStore.from_env()
    app.state.alert_monitor = AlertMonitor.from_env()
    task = asyncio.create_task(poll_loop(app))
    try:
        yield
    finally:
        task.cancel()
        try:
            await task
        except asyncio.CancelledError:
            pass


app = FastAPI(title="Sensor API", version="2.0.0", lifespan=lifespan)


@app.get("/api/v1/sensor_data", response_model=SensorBundle)
async def sensor_data():
    if app.state.latest is None:
        raise HTTPException(status_code=503, detail="No reading available yet")
    return app.state.latest


@app.get("/api/v1/terrariums", response_model=list[TerrariumResponse])
async def list_terrariums():
    terrariums = getattr(app.state, "terrariums", [])
    return [_serialize_terrarium(terrarium) for terrarium in terrariums]
