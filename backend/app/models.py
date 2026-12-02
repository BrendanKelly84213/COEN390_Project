"""Domain models for terrariums, sensors, and controllable outlets in Firestore.

Firestore layout::

    terrariums/{terrarium_id}
    terrariums/{terrarium_id}/sensors/{sensor_id}
    terrariums/{terrarium_id}/sensors/{sensor_id}/measurements/{measurement_id}
    terrariums/{terrarium_id}/outlets/{outlet_id}
    terrariums/{terrarium_id}/alerts/{alert_id}
"""

from __future__ import annotations

import logging
import math
import re
from dataclasses import dataclass, field
from typing import Any, Mapping

from .alerts import AlertThresholds

log = logging.getLogger("models")

SUPPORTED_METRICS = frozenset({"temperature", "humidity"})
_METRIC_ALIASES = {
    "temperature": "temperature",
    "temp": "temperature",
    "heat": "temperature",
    "humidity": "humidity",
    "rh": "humidity",
}
_SPLIT_RE = re.compile(r"[|,;/\s]+")


def _clean_optional_str(value: Any) -> str | None:
    if value is None:
        return None
    text = str(value).strip()
    return text or None


def _clean_str(value: Any, default: str = "") -> str:
    cleaned = _clean_optional_str(value)
    return cleaned if cleaned is not None else default


def _clean_str_list(value: Any) -> tuple[str, ...]:
    if value is None:
        return ()
    if isinstance(value, str):
        cleaned = value.strip()
        return (cleaned,) if cleaned else ()
    if isinstance(value, (list, tuple, set, frozenset)):
        seen: set[str] = set()
        items: list[str] = []
        for item in value:
            cleaned = _clean_optional_str(item)
            if cleaned and cleaned not in seen:
                seen.add(cleaned)
                items.append(cleaned)
        return tuple(items)
    return ()


def _number(value: Any) -> float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    number = float(value)
    return number if math.isfinite(number) else None


def _optional_int(value: Any) -> int | None:
    if isinstance(value, bool) or value is None:
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    if isinstance(value, str):
        raw = value.strip()
        if not raw:
            return None
        try:
            return int(raw, 0)
        except ValueError:
            return None
    return None


def _boolean(value: Any, default: bool = False) -> bool:
    if value is None:
        return default
    if isinstance(value, bool):
        return value
    if isinstance(value, str):
        return value.strip().lower() not in {"", "0", "false", "no", "off"}
    return bool(value)


def parse_sensor_capabilities(sensor_type: Any) -> frozenset[str]:
    """Parse a sensor ``type`` field into measured metrics.

    Examples:
        ``"humidity|temperature"`` -> ``{"humidity", "temperature"}``
        ``"temperature"`` -> ``{"temperature"}``
        ``"humidity"`` -> ``{"humidity"}``
        ``None`` / ``""`` -> ``{"humidity", "temperature"}``
    """
    tokens: list[str] = []
    if isinstance(sensor_type, str):
        tokens = [tok for tok in _SPLIT_RE.split(sensor_type.strip()) if tok]
    elif isinstance(sensor_type, (list, tuple, set, frozenset)):
        for item in sensor_type:
            if isinstance(item, str):
                tokens.extend(tok for tok in _SPLIT_RE.split(item.strip()) if tok)

    metrics = {
        _METRIC_ALIASES[token.lower()]
        for token in tokens
        if token.lower() in _METRIC_ALIASES
    }
    return frozenset(metrics) if metrics else SUPPORTED_METRICS


def format_i2c_address(address: int) -> str:
    return f"0x{address:02X}"


@dataclass(frozen=True)
class ControlThresholds:
    """Control limits stored on an outlet document.

    Supports both nested ``control_thresholds`` maps
    (``min_temperature`` / ``max_temperature`` / ``min_humidity`` /
    ``max_humidity``) and flat Android fields
    (``sensorThresholdLow`` / ``sensorThresholdHigh``).
    """

    low: float | None = None
    high: float | None = None
    min_temperature: float | None = None
    max_temperature: float | None = None
    min_humidity: float | None = None
    max_humidity: float | None = None

    @classmethod
    def from_outlet_mapping(
        cls,
        data: Mapping[str, Any] | None,
        outlet_type: str = "",
    ) -> "ControlThresholds":
        if not isinstance(data, Mapping):
            return cls()

        nested = data.get("control_thresholds")
        nested_map = nested if isinstance(nested, Mapping) else {}

        min_temp = _number(nested_map.get("min_temperature"))
        max_temp = _number(nested_map.get("max_temperature"))
        min_hum = _number(nested_map.get("min_humidity"))
        max_hum = _number(nested_map.get("max_humidity"))

        low = _number(data.get("sensorThresholdLow"))
        high = _number(data.get("sensorThresholdHigh"))

        normalized_type = outlet_type.strip().lower()
        if "heat" in normalized_type or "temp" in normalized_type:
            if min_temp is None:
                min_temp = low
            if max_temp is None:
                max_temp = high
            if low is None:
                low = min_temp
            if high is None:
                high = max_temp
        elif "humid" in normalized_type:
            if min_hum is None:
                min_hum = low
            if max_hum is None:
                max_hum = high
            if low is None:
                low = min_hum
            if high is None:
                high = max_hum
        else:
            if low is None:
                low = min_temp if min_temp is not None else min_hum
            if high is None:
                high = max_temp if max_temp is not None else max_hum

        return cls(
            low=low,
            high=high,
            min_temperature=min_temp,
            max_temperature=max_temp,
            min_humidity=min_hum,
            max_humidity=max_hum,
        )


@dataclass(frozen=True)
class SensorConfig:
    """One sensor configured under ``terrariums/{terrarium_id}/sensors/{sensor_id}``."""

    terrarium_id: str
    sensor_id: str
    bus_num: int
    i2c_address: int
    model: str = "SHT35"
    display_name: str = ""
    sensor_type: str = "humidity|temperature"
    capabilities: frozenset[str] = SUPPORTED_METRICS
    outlet_id: str | None = None
    outlet_ids: tuple[str, ...] = ()
    alert_thresholds: AlertThresholds = field(default_factory=AlertThresholds)
    user_id: str | None = None

    def __post_init__(self) -> None:
        merged: list[str] = []
        seen: set[str] = set()
        for raw in (self.outlet_id, *self.outlet_ids):
            cleaned = _clean_optional_str(raw)
            if cleaned and cleaned not in seen:
                seen.add(cleaned)
                merged.append(cleaned)
        object.__setattr__(self, "outlet_ids", tuple(merged))
        object.__setattr__(self, "outlet_id", merged[0] if merged else None)

    @property
    def address_hex(self) -> str:
        return format_i2c_address(self.i2c_address)

    @property
    def key(self) -> tuple[str, str]:
        return (self.terrarium_id, self.sensor_id)

    @property
    def measures_temperature(self) -> bool:
        return "temperature" in self.capabilities

    @property
    def measures_humidity(self) -> bool:
        return "humidity" in self.capabilities

    @classmethod
    def from_firestore(
        cls,
        terrarium_id: str,
        sensor_id: str,
        data: Mapping[str, Any] | None,
    ) -> "SensorConfig | None":
        if not isinstance(data, Mapping):
            log.warning(
                "Skipping sensor %s/%s: document data is empty",
                terrarium_id,
                sensor_id,
            )
            return None

        bus_num = _optional_int(
            data.get("bus_id") if "bus_id" in data else data.get("bus_num")
        )
        i2c_address = _optional_int(
            data.get("i2c_address")
            if "i2c_address" in data
            else data.get("address")
        )
        if bus_num is None or i2c_address is None:
            log.warning(
                "Skipping sensor %s/%s: invalid or missing bus_id=%r / i2c_address=%r",
                terrarium_id,
                sensor_id,
                data.get("bus_id", data.get("bus_num")),
                data.get("i2c_address", data.get("address")),
            )
            return None

        raw_type = _clean_str(data.get("type"), "humidity|temperature")
        capabilities = parse_sensor_capabilities(data.get("type"))
        outlet_id = _clean_optional_str(
            data.get("outlet_id") if "outlet_id" in data else data.get("outletId")
        )
        outlet_ids = _clean_str_list(
            data.get("outlet_ids")
            if "outlet_ids" in data
            else data.get("outletIds")
        )
        raw_thresholds = data.get("alert_thresholds")
        thresholds = (
            AlertThresholds.from_mapping(raw_thresholds)
            if isinstance(raw_thresholds, Mapping)
            else AlertThresholds()
        )

        return cls(
            terrarium_id=terrarium_id,
            sensor_id=sensor_id,
            bus_num=bus_num,
            i2c_address=i2c_address,
            model=_clean_str(data.get("model"), "SHT35"),
            display_name=_clean_str(data.get("display_name")),
            sensor_type=raw_type,
            capabilities=capabilities,
            outlet_id=outlet_id,
            outlet_ids=outlet_ids,
            alert_thresholds=thresholds,
            user_id=_clean_optional_str(
                data.get("userId") if "userId" in data else data.get("user_id")
            ),
        )


@dataclass(frozen=True)
class OutletConfig:
    """One controllable outlet under ``terrariums/{terrarium_id}/outlets/{outlet_id}``."""

    terrarium_id: str
    outlet_id: str
    name: str = ""
    outlet_type: str = ""
    gpio: int | None = None
    switchable: bool = True
    sensor_id: str | None = None
    control_mode: str = "always_off"  # "auto", "always_on", or "always_off"
    control_mode_auto: bool = False
    desired_state: bool = False
    actual_state: bool = False
    control_thresholds: ControlThresholds = field(default_factory=ControlThresholds)
    power_on_time: int | None = None
    power_off_time: int | None = None
    user_id: str | None = None

    @property
    def key(self) -> tuple[str, str]:
        return (self.terrarium_id, self.outlet_id)

    @property
    def control_metric(self) -> str | None:
        """Return 'temperature' for heaters, 'humidity' for humidifiers, else None."""
        normalized = self.outlet_type.strip().lower()
        if "heat" in normalized or "temp" in normalized:
            return "temperature"
        if "humid" in normalized or "mist" in normalized:
            return "humidity"
        return None

    def control_bounds(self) -> tuple[float | None, float | None]:
        """Return (min_threshold, max_threshold) for this outlet's controlled metric."""
        metric = self.control_metric
        if metric == "temperature":
            low = (
                self.control_thresholds.min_temperature
                if self.control_thresholds.min_temperature is not None
                else self.control_thresholds.low
            )
            high = (
                self.control_thresholds.max_temperature
                if self.control_thresholds.max_temperature is not None
                else self.control_thresholds.high
            )
            return low, high
        if metric == "humidity":
            low = (
                self.control_thresholds.min_humidity
                if self.control_thresholds.min_humidity is not None
                else self.control_thresholds.low
            )
            high = (
                self.control_thresholds.max_humidity
                if self.control_thresholds.max_humidity is not None
                else self.control_thresholds.high
            )
            return low, high
        return self.control_thresholds.low, self.control_thresholds.high

    @classmethod
    def from_firestore(
        cls,
        terrarium_id: str,
        outlet_id: str,
        data: Mapping[str, Any] | None,
    ) -> "OutletConfig":
        data = data if isinstance(data, Mapping) else {}
        outlet_type = _clean_str(data.get("type"))
        sensor_id = _clean_optional_str(
            data.get("sensor_id") if "sensor_id" in data else data.get("sensorId")
        )
        gpio = _optional_int(
            data.get("gpio") if "gpio" in data else data.get("gpio_pin")
        )
        switchable = _boolean(data.get("switchable"), True)

        control_mode_auto = _boolean(
            data.get("controlModeAuto")
            if "controlModeAuto" in data
            else data.get("control_mode_auto"),
            False,
        )
        desired_state = _boolean(
            data.get("desiredState")
            if "desiredState" in data
            else data.get("desired_state"),
            False,
        )
        raw_mode = _clean_optional_str(
            data.get("control_mode")
            if "control_mode" in data
            else data.get("mode")
        )
        control_mode = _resolve_control_mode(
            raw_mode, control_mode_auto, desired_state
        )
        if control_mode == "auto":
            control_mode_auto = True
        elif control_mode == "always_on":
            control_mode_auto = False
            desired_state = True
        else:
            control_mode_auto = False
            desired_state = False

        return cls(
            terrarium_id=terrarium_id,
            outlet_id=outlet_id,
            name=_clean_str(data.get("name")),
            outlet_type=outlet_type,
            gpio=gpio,
            switchable=switchable,
            sensor_id=sensor_id,
            control_mode=control_mode,
            control_mode_auto=control_mode_auto,
            desired_state=desired_state,
            actual_state=_boolean(
                data.get("actualState")
                if "actualState" in data
                else data.get("actual_state"),
                False,
            ),
            control_thresholds=ControlThresholds.from_outlet_mapping(
                data, outlet_type
            ),
            power_on_time=_optional_int(
                data.get("powerOnTime")
                if "powerOnTime" in data
                else data.get("power_on_time")
            ),
            power_off_time=_optional_int(
                data.get("powerOffTime")
                if "powerOffTime" in data
                else data.get("power_off_time")
            ),
            user_id=_clean_optional_str(
                data.get("userId") if "userId" in data else data.get("user_id")
            ),
        )


def _resolve_control_mode(
    raw_mode: str | None,
    control_mode_auto: bool,
    desired_state: bool,
) -> str:
    if raw_mode is not None:
        normalized = raw_mode.strip().lower().replace("-", "_").replace(" ", "_")
        if normalized == "auto":
            return "auto"
        if normalized in {"on", "always_on", "true", "1"}:
            return "always_on"
        if normalized in {"off", "always_off", "false", "0"}:
            return "always_off"
        if normalized == "manual":
            return "always_on" if desired_state else "always_off"
    if control_mode_auto:
        return "auto"
    return "always_on" if desired_state else "always_off"


@dataclass(frozen=True)
class TerrariumConfig:
    """One terrarium document plus its sensors and outlets subcollections."""

    terrarium_id: str
    name: str = ""
    user_id: str | None = None
    members: tuple[str, ...] = ()
    sensors: tuple[SensorConfig, ...] = ()
    outlets: tuple[OutletConfig, ...] = ()

    def outlets_for_sensor(self, sensor_id: str) -> list[OutletConfig]:
        """Return all outlets linked to ``sensor_id`` (1-to-many supported)."""
        return [outlet for outlet in self.outlets if outlet.sensor_id == sensor_id]

    def validate_associations(self) -> list[str]:
        """Return warnings if sensor<->outlet associations are inconsistent.

        One sensor may drive multiple outlets (for example, one SHT35 driving
        both a heater and a humidifier), while each outlet maps to at most one
        sensor.
        """
        warnings: list[str] = []
        sensors_by_id = {sensor.sensor_id: sensor for sensor in self.sensors}
        outlets_by_id = {outlet.outlet_id: outlet for outlet in self.outlets}

        outlet_to_sensors: dict[str, list[str]] = {}
        for sensor in self.sensors:
            for outlet_id in sensor.outlet_ids:
                outlet_to_sensors.setdefault(outlet_id, []).append(
                    sensor.sensor_id
                )
                outlet = outlets_by_id.get(outlet_id)
                if outlet is None:
                    warnings.append(
                        f"Terrarium {self.terrarium_id}: sensor {sensor.sensor_id!r} "
                        f"references unknown outlet {outlet_id!r}"
                    )
                elif outlet.sensor_id and outlet.sensor_id != sensor.sensor_id:
                    warnings.append(
                        f"Terrarium {self.terrarium_id}: sensor {sensor.sensor_id!r} "
                        f"points to outlet {outlet.outlet_id!r}, which points back to "
                        f"sensor {outlet.sensor_id!r}"
                    )

        for outlet_id, linked_sensors in outlet_to_sensors.items():
            if len(linked_sensors) > 1:
                warnings.append(
                    f"Terrarium {self.terrarium_id}: outlet {outlet_id!r} is "
                    f"referenced by multiple sensors: {linked_sensors}"
                )

        for outlet in self.outlets:
            if not outlet.sensor_id:
                continue
            sensor = sensors_by_id.get(outlet.sensor_id)
            if sensor is None:
                warnings.append(
                    f"Terrarium {self.terrarium_id}: outlet {outlet.outlet_id!r} "
                    f"references unknown sensor {outlet.sensor_id!r}"
                )
            elif (
                outlet.control_metric is not None
                and outlet.control_metric not in sensor.capabilities
            ):
                warnings.append(
                    f"Terrarium {self.terrarium_id}: outlet {outlet.outlet_id!r} "
                    f"({outlet.outlet_type}) requires {outlet.control_metric}, "
                    f"which sensor {sensor.sensor_id!r} ({sensor.sensor_type}) "
                    f"does not measure"
                )

        return warnings
