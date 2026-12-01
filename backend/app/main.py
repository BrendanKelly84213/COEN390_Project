#Meant to cooordinate backend annd intereact with firestore API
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


class SensorBundle(BaseModel):
    sensors: list[SensorReading]
    timestamp: datetime


async def poll_loop(app: FastAPI):
    """Read sensors in the background and upload readings to Firebase."""

    sensor_configs = None


    while True:
        try:
            readings = await asyncio.to_thread(read_all_sensors)

            bundle = SensorBundle(
                sensors=[
                    SensorReading(
                        id=item["id"],
                        bus_num=item["bus_num"],
                        address=item["address"],
                        temperature_c=item["temperature_c"],
                        humidity_pct=item["humidity_pct"],
                    )
                    for item in readings
                ],
                timestamp=datetime.now(timezone.utc),
            )

            app.state.latest = bundle

        except Exception:
            log.exception("Sensor read failed")

        else:
            firebase = getattr(app.state, "firebase", None)

            # log.warning("Firebase enabled: %s", firebase.enabled if firebase else None)
            #Testing funcation to check uploading data to firebase

            if firebase is not None and firebase.enabled:
                try:
                    if sensor_configs is None:
                        sensor_configs = await asyncio.to_thread(
                            firebase.get_enabled_sensors
                        )
                        #print("Firestore sensor configurations:", sensor_configs)


                    firebase_readings = map_readings_to_firestore_sensors(
                        readings,
                        sensor_configs,
                    )

                    thresholds = await asyncio.to_thread(
                        firebase.get_alert_thresholds
                    )

                    alerts = []
                    active_keys = None

                    if thresholds is not None:
                        alerts, active_keys = app.state.alert_monitor.evaluate(
                            firebase_readings,
                            thresholds,
                            bundle.timestamp,
                        )

                    #log.warning("Attempting upload of %d sensor readings", len(firebase_readings))
                    #Testing funcation to check uploading data to firebase

                    uploaded = await asyncio.to_thread(
                        firebase.upload_measurements,
                        firebase_readings,
                        bundle.timestamp,
                        alerts,
                    )

                    #log.warning("Firebase measurement upload successful: %s", uploaded)
                    #Testing funcation to check uploading data to firebase

                    if uploaded:
                        if active_keys is not None:
                            app.state.alert_monitor.mark_published(
                                active_keys,
                                alerts,
                                bundle.timestamp,
                            )

                        if alerts:
                            log.info(
                                "Published %d alert(s) to Firestore",
                                len(alerts),
                            )
                    else:
                        log.warning(
                            "Firebase upload failed; local API is unaffected"
                        )

                except Exception:
                    log.exception("Unexpected Firebase upload error")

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
    app.state.firebase = FirebaseStore.from_env()
    app.state.alert_monitor = AlertMonitor.from_env()
    app.state.outlet_controller = OutletController.from_env()
    app.state.upload_scheduler = UploadScheduler.from_env()
    if app.state.firebase.enabled:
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


app = FastAPI(title="Sensor API", version="2.1.0", lifespan=lifespan)


@app.get("/api/v1/sensor_data", response_model=SensorBundle)
async def sensor_data():
    if app.state.latest is None:
        raise HTTPException(status_code=503, detail="No reading available yet")
    return app.state.latest

def map_readings_to_firestore_sensors(
    readings: list[dict],
    sensor_configs: list[dict],
) -> list[dict]:
    """Match physical readings to their Firestore sensor documents."""

    sensor_lookup = {}

    for sensor in sensor_configs:
        key = (
            int(sensor["bus_id"]),
            int(sensor["i2c_address"], 0),
        )
        sensor_lookup[key] = sensor

    mapped_readings = []

    for reading in readings:
        key = (
            int(reading["bus_num"]),
            int(reading["address"], 0),
        )

        sensor = sensor_lookup.get(key)

        if sensor is None:
            log.warning(
                "No Firestore sensor matches bus %s, address %s",
                reading["bus_num"],
                reading["address"],
            )
            continue

        mapped_readings.append({
            **reading,
            "id": sensor["id"],
            "terrarium_id": sensor["terrarium_id"],
            "bus_id": sensor["bus_id"],
            "i2c_address": sensor["i2c_address"],
        })

    return mapped_readings
