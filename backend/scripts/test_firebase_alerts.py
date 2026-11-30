"""Integration check for per-sensor Firestore alert thresholds.

Reads terrariums and their sensor documents from
``terrariums/{terrarium_id}/sensors/{sensor_id}`` through the same
:class:`~app.firebase_store.FirebaseStore` used by the backend, creates a
synthetic reading that violates each sensor's ``alert_thresholds``, and prints
the alert(s) that would be published to
``terrariums/{terrarium_id}/alerts/{alert_id}``.

By default nothing is written to Firestore. Pass ``--publish`` to write the
alert document(s).

Usage::

    cd backend
    export FIREBASE_CREDENTIALS=monitor-dev-service-account.json
    export FIREBASE_TERRARIUM_IDS=<terrarium_id>
    python -m scripts.test_firebase_alerts

    # Actually publish the test alert(s)
    python -m scripts.test_firebase_alerts --publish
"""

from __future__ import annotations

import argparse
from datetime import datetime, timezone

from app.alerts import Alert, AlertThresholds, evaluate_sensor_reading
from app.firebase_store import FirebaseStore
from app.models import SensorConfig


def _has_thresholds(thresholds: AlertThresholds) -> bool:
    return thresholds.has_any


def _violating_value(
    minimum: float | None,
    maximum: float | None,
    fallback: float,
) -> tuple[float, str]:
    if minimum is not None:
        return round(minimum - 1.0, 2), f"below minimum {minimum:g}"
    if maximum is not None:
        return round(maximum + 1.0, 2), f"above maximum {maximum:g}"
    return fallback, "no threshold configured, using demo value"


def _synthetic_reading(
    sensor: SensorConfig,
    temperature_override: float | None,
    humidity_override: float | None,
) -> tuple[dict, list[str]]:
    thresholds = sensor.alert_thresholds
    notes: list[str] = []

    temperature: float | None = None
    if sensor.measures_temperature:
        temperature, temperature_reason = _violating_value(
            thresholds.min_temperature,
            thresholds.max_temperature,
            15.0,
        )
        if temperature_override is not None:
            temperature = temperature_override
            temperature_reason = "manual override"
        notes.append(f"temperature={temperature:g} °C ({temperature_reason})")

    humidity: float | None = None
    if sensor.measures_humidity:
        humidity, humidity_reason = _violating_value(
            thresholds.min_humidity,
            thresholds.max_humidity,
            85.0,
        )
        if humidity_override is not None:
            humidity = humidity_override
            humidity_reason = "manual override"
        notes.append(f"humidity={humidity:g} % ({humidity_reason})")

    reading = {
        "terrarium_id": sensor.terrarium_id,
        "id": sensor.sensor_id,
        "bus_num": sensor.bus_num,
        "address": sensor.address_hex,
        "display_name": sensor.display_name,
        "type": sensor.sensor_type,
        "capabilities": sensor.capabilities,
        "outlet_id": sensor.outlet_id,
        "temperature_c": temperature,
        "humidity_pct": humidity,
    }
    return reading, notes


def main() -> int:
    parser = argparse.ArgumentParser(
        description=(
            "Read per-sensor alert thresholds from Firestore terrariums and "
            "generate test alerts. Dry-run unless --publish is given."
        )
    )
    parser.add_argument(
        "--publish",
        action="store_true",
        help="write the generated alert document(s) to Firestore",
    )
    parser.add_argument(
        "--terrarium-id",
        default=None,
        help="only inspect sensors belonging to this terrarium ID",
    )
    parser.add_argument(
        "--sensor-id",
        default=None,
        help="only inspect this sensor ID",
    )
    parser.add_argument(
        "--temperature",
        type=float,
        default=None,
        help="override the synthetic temperature in °C",
    )
    parser.add_argument(
        "--humidity",
        type=float,
        default=None,
        help="override the synthetic humidity in %%",
    )
    args = parser.parse_args()

    store = FirebaseStore.from_env()
    if not store.enabled:
        print(
            "Firebase is disabled. Set FIREBASE_CREDENTIALS (and optionally "
            "FIREBASE_PROJECT_ID), then run this again."
        )
        return 1

    terrariums = store.get_terrariums(force=True)
    if terrariums is None:
        print("Could not read terrariums from Firestore. Check the backend log.")
        return 1

    if args.terrarium_id:
        terrariums = [
            t for t in terrariums if t.terrarium_id == args.terrarium_id
        ]

    if not terrariums:
        print("No matching terrariums found in Firestore.")
        return 1

    timestamp = datetime.now(timezone.utc)
    all_alerts: list[Alert] = []
    matched_sensors = 0

    for terrarium in terrariums:
        print(
            f"Terrarium {terrarium.terrarium_id} ({terrarium.name or 'unnamed'}) "
            f"- {len(terrarium.sensors)} sensor(s), {len(terrarium.outlets)} outlet(s)"
        )
        for sensor in terrarium.sensors:
            if args.sensor_id and sensor.sensor_id != args.sensor_id:
                continue
            matched_sensors += 1
            thresholds = sensor.alert_thresholds
            print(
                f"  Sensor {sensor.sensor_id} ({sensor.display_name or sensor.model}) "
                f"bus={sensor.bus_num} addr={sensor.address_hex} "
                f"type={sensor.sensor_type} outlet_id={sensor.outlet_id or 'none'}"
            )
            print(
                f"    alert_thresholds: enabled={thresholds.enabled}, "
                f"min_temperature={thresholds.min_temperature}, "
                f"max_temperature={thresholds.max_temperature}, "
                f"min_humidity={thresholds.min_humidity}, "
                f"max_humidity={thresholds.max_humidity}"
            )
            if not thresholds.enabled or not _has_thresholds(thresholds):
                print("    (no active alert thresholds configured)")
                continue

            reading, notes = _synthetic_reading(
                sensor, args.temperature, args.humidity
            )
            print("    synthetic reading: " + ", ".join(notes))
            alerts = evaluate_sensor_reading(reading, thresholds, timestamp)
            for alert in alerts:
                print(f"    -> [{alert.alert_type}] {alert.message}")
            all_alerts.extend(alerts)

    if matched_sensors == 0:
        print("No matching sensors found in the selected terrarium(s).")
        return 1

    if not all_alerts:
        print(
            "No alerts were generated. Check that alert_thresholds are configured "
            "or use --temperature/--humidity to choose a violating value."
        )
        return 1

    print(f"\nGenerated {len(all_alerts)} alert(s) total.")
    if not args.publish:
        print(
            "Dry run only. Re-run with --publish to write these alert "
            "document(s) to terrariums/{terrarium_id}/alerts."
        )
        return 0

    if not store.upload_alerts(all_alerts, timestamp):
        print("Publishing failed. Check the backend log for the Firestore error.")
        return 1

    print(
        f"Published {len(all_alerts)} alert(s) to "
        f"{store.terrariums_collection}/{{terrarium_id}}/{store.alerts_subcollection}."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
