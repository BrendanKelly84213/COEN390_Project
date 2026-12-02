"""SHT3x (SHT31 / SHT35) I2C sensor reader.

Supports both:
- Firestore-driven sensor configs (:func:`read_configured_sensors`) where each
  sensor specifies its ``terrarium_id``, ``sensor_id``, ``bus_num``,
  ``i2c_address``, and ``capabilities`` (temperature, humidity, or both).
- Environment-variable fallback (:func:`read_all_sensors`) for local/offline
  testing without Firestore.
"""

from __future__ import annotations

import logging
import os
import random
import time
from typing import Any, Iterable

from .models import SensorConfig

log = logging.getLogger("sensors")

# SHT30 / SHT31 / SHT35 single-shot measurement, high repeatability, no clock stretching.
CMD_MEASURE = (0x24, 0x00)

DEFAULT_FAKE_ALERT_TEMPERATURE_C = 15.0
DEFAULT_FAKE_ALERT_HUMIDITY_PCT = 85.0


def _sensor_mode() -> str:
    return (os.getenv("SENSOR_MODE") or "").strip().lower()


def _env_float(name: str, default: float) -> float:
    raw = os.getenv(name)
    if raw is None or raw.strip() == "":
        return default
    try:
        return float(raw)
    except ValueError:
        log.warning("Invalid %s=%r; using %.1f", name, raw, default)
        return default


def _parse_int_list(value: str | None, default: list[int]) -> list[int]:
    if value is None or value.strip() == "":
        return default

    parsed: list[int] = []
    for item in value.split(","):
        item = item.strip()
        if item:
            parsed.append(int(item, 0))

    return parsed or default


def get_sensor_configs() -> list[tuple[int, int]]:
    buses = _parse_int_list(os.getenv("SENSOR_BUSES"), [0, 1])
    addresses = _parse_int_list(os.getenv("SENSOR_ADDRESSES"), [0x44, 0x45])

    if len(buses) == 1 and len(addresses) > 1:
        return [(buses[0], addr) for addr in addresses]
    if len(addresses) == 1 and len(buses) > 1:
        return [(bus, addresses[0]) for bus in buses]
    if len(buses) == len(addresses):
        return list(zip(buses, addresses))

    count = min(len(buses), len(addresses))
    return [(buses[i], addresses[i]) for i in range(count)]


def sht31_read(bus_num: int, addr: int = 0x44) -> tuple[float, float]:
    """Read raw temperature (°C) and relative humidity (%) from an SHT3x sensor."""
    mode = _sensor_mode()
    if mode == "fake_alert":
        temp_c = _env_float(
            "FAKE_ALERT_TEMPERATURE_C", DEFAULT_FAKE_ALERT_TEMPERATURE_C
        )
        humidity_pct = _env_float(
            "FAKE_ALERT_HUMIDITY_PCT", DEFAULT_FAKE_ALERT_HUMIDITY_PCT
        )
        return round(temp_c, 2), round(humidity_pct, 2)

    if mode == "fake":
        return round(random.uniform(20, 25), 2), round(random.uniform(40, 60), 2)

    from smbus2 import SMBus, i2c_msg

    with SMBus(bus_num) as bus:
        write_msg = i2c_msg.write(addr, list(CMD_MEASURE))
        bus.i2c_rdwr(write_msg)
        time.sleep(0.02)

        read_msg = i2c_msg.read(addr, 6)
        bus.i2c_rdwr(read_msg)
        data = list(read_msg)

    raw_t = (data[0] << 8) | data[1]
    raw_h = (data[3] << 8) | data[4]

    temp_c = -45.0 + (175.0 * raw_t / 65535.0)
    humidity_pct = 100.0 * raw_h / 65535.0

    return temp_c, humidity_pct


def read_configured_sensors(sensors: Iterable[SensorConfig]) -> list[dict[str, Any]]:
    """Read each Firestore-configured sensor on its I2C bus and address.

    Within one poll cycle, identical ``(bus_num, i2c_address)`` pairs are read
    once so the bus is not polled redundantly. Individual read failures are
    logged and skipped so remaining sensors keep reporting.
    """
    readings: list[dict[str, Any]] = []
    bus_cache: dict[tuple[int, int], tuple[float, float] | None] = {}

    for sensor in sensors:
        hw_key = (sensor.bus_num, sensor.i2c_address)
        if hw_key not in bus_cache:
            try:
                bus_cache[hw_key] = sht31_read(sensor.bus_num, sensor.i2c_address)
            except Exception:
                log.exception(
                    "Failed reading sensor %s/%s on bus %d address %s",
                    sensor.terrarium_id,
                    sensor.sensor_id,
                    sensor.bus_num,
                    sensor.address_hex,
                )
                bus_cache[hw_key] = None

        raw = bus_cache[hw_key]
        if raw is None:
            continue

        temp_c, humidity_pct = raw
        readings.append(
            {
                "terrarium_id": sensor.terrarium_id,
                "id": sensor.sensor_id,
                "bus_num": sensor.bus_num,
                "address": sensor.address_hex,
                "model": sensor.model,
                "display_name": sensor.display_name,
                "type": sensor.sensor_type,
                "capabilities": sensor.capabilities,
                "outlet_id": sensor.outlet_id,
                "outlet_ids": list(sensor.outlet_ids),
                "temperature_c": (
                    round(temp_c, 2) if sensor.measures_temperature else None
                ),
                "humidity_pct": (
                    round(humidity_pct, 2) if sensor.measures_humidity else None
                ),
            }
        )

    return readings


def read_all_sensors() -> list[dict[str, Any]]:
    """Fallback sensor reader configured via SENSOR_BUSES and SENSOR_ADDRESSES."""
    readings: list[dict[str, Any]] = []
    for index, (bus_num, addr) in enumerate(get_sensor_configs(), start=1):
        temp_c, humidity_pct = sht31_read(bus_num, addr)
        readings.append(
            {
                "id": f"sensor_{index}",
                "bus_num": bus_num,
                "address": f"0x{addr:02X}",
                "temperature_c": round(temp_c, 2),
                "humidity_pct": round(humidity_pct, 2),
            }
        )
    return readings
