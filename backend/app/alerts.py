"""Temperature and humidity alert evaluation.

Alert thresholds are stored per sensor inside Firestore at
``terrariums/{terrarium_id}/sensors/{sensor_id}`` under ``alert_thresholds``::

    {
      "min_temperature": 20.0,
      "max_temperature": 30.0,
      "min_humidity": 40.0,
      "max_humidity": 70.0
    }

An optional ``enabled`` boolean (default ``true``) can disable alerts for a
sensor, and omitting (or setting ``null`` for) any bound disables that side of
the check.

This module only evaluates readings and builds alert documents. Uploading them
to ``terrariums/{terrarium_id}/alerts/{alert_id}`` is handled by
:mod:`app.firebase_store`.
"""

from __future__ import annotations

import logging
import math
import os
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any, Iterable, Mapping

log = logging.getLogger("alerts")

_DISABLED_VALUES = {"0", "false", "no", "off"}

# A condition is identified by the sensor, metric, direction, and threshold.
# Including the threshold means changing a threshold re-arms the alert.
AlertKey = tuple[str, str, str, str, float]


def _as_utc(value: datetime) -> datetime:
    if value.tzinfo is None:
        return value.replace(tzinfo=timezone.utc)
    return value.astimezone(timezone.utc)


def _number(value: Any) -> float | None:
    """Return a finite float, or None for missing/invalid Firestore values."""
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    number = float(value)
    return number if math.isfinite(number) else None


def _first_number(data: Mapping[str, Any], *keys: str) -> float | None:
    for key in keys:
        if key in data:
            parsed = _number(data.get(key))
            if parsed is not None:
                return parsed
    return None


def _boolean(value: Any, default: bool) -> bool:
    if value is None:
        return default
    if isinstance(value, bool):
        return value
    if isinstance(value, str):
        return value.strip().lower() not in _DISABLED_VALUES
    return bool(value)


@dataclass(frozen=True)
class AlertThresholds:
    """User-configured alert limits stored on a sensor document."""

    min_temperature: float | None = None
    max_temperature: float | None = None
    min_humidity: float | None = None
    max_humidity: float | None = None
    enabled: bool = True

    @property
    def has_any(self) -> bool:
        return any(
            value is not None
            for value in (
                self.min_temperature,
                self.max_temperature,
                self.min_humidity,
                self.max_humidity,
            )
        )

    @classmethod
    def from_mapping(cls, data: Mapping[str, Any] | None) -> "AlertThresholds":
        if not isinstance(data, Mapping):
            return cls()
        return cls(
            temperature_min_c=_number(data.get("min_temperature")),
            temperature_max_c=_number(data.get("max_temperature")),
            humidity_min_pct=_number(data.get("min_humidity")),
            humidity_max_pct=_number(data.get("max_humidity")),
            enabled=_boolean(data.get("enabled"), True),
        )


@dataclass(frozen=True)
class Alert:
    """One threshold violation ready to be written to Firestore."""

    terrarium_id: str
    sensor_id: str
    alert_type: str
    condition: str
    value: float
    threshold: float
    unit: str
    message: str
    timestamp: datetime
    sensor_name: str | None = None

    @property
    def key(self) -> AlertKey:
        return (
            self.terrarium_id,
            self.sensor_id,
            self.alert_type,
            self.condition,
            self.threshold,
        )

    def to_document(self) -> dict[str, Any]:
        return {
            "terrarium_id": self.terrarium_id,
            "sensor_id": self.sensor_id,
            "type": self.alert_type,
            "condition": self.condition,
            "value": round(self.value, 2),
            "threshold": self.threshold,
            "unit": self.unit,
            "message": self.message,
            "timestamp": self.timestamp,
        }
        if self.sensor_name:
            doc["sensor_name"] = self.sensor_name
        return doc


def _rules(
    thresholds: AlertThresholds,
) -> Iterable[tuple[str, str, float, str, str]]:
    """Yield (type, reading field, threshold, direction, unit) checks."""
    if thresholds.min_temperature is not None:
        yield (
            "temperature",
            "temperature_c",
            thresholds.min_temperature,
            "below",
            "°C",
        )
    if thresholds.max_temperature is not None:
        yield (
            "temperature",
            "temperature_c",
            thresholds.max_temperature,
            "above",
            "°C",
        )
    if thresholds.min_humidity is not None:
        yield ("humidity", "humidity_pct", thresholds.min_humidity, "below", "%")
    if thresholds.max_humidity is not None:
        yield ("humidity", "humidity_pct", thresholds.max_humidity, "above", "%")


def _resolve_thresholds(
    reading: Mapping[str, Any],
    thresholds: AlertThresholds
    | Mapping[tuple[str, str], AlertThresholds]
    | Mapping[str, AlertThresholds]
    | None,
) -> AlertThresholds | None:
    if isinstance(thresholds, AlertThresholds):
        return thresholds

    terrarium_id = str(reading.get("terrarium_id") or "")
    sensor_id = str(reading.get("id") or reading.get("sensor_id") or "unknown")

    if isinstance(thresholds, Mapping):
        by_pair = thresholds.get((terrarium_id, sensor_id))
        if isinstance(by_pair, AlertThresholds):
            return by_pair
        by_id = thresholds.get(sensor_id)
        if isinstance(by_id, AlertThresholds):
            return by_id
        return None

    inline = reading.get("alert_thresholds")
    if isinstance(inline, AlertThresholds):
        return inline
    if isinstance(inline, Mapping):
        return AlertThresholds.from_mapping(inline)
    return None


def evaluate_sensor_reading(
    reading: Mapping[str, Any],
    thresholds: AlertThresholds | None,
    timestamp: datetime,
) -> list[Alert]:
    """Return every threshold violation for a single sensor reading."""
    if thresholds is None or not thresholds.enabled:
        return []

    observed_at = _as_utc(timestamp)
    terrarium_id = str(reading.get("terrarium_id") or "")
    sensor_id = str(reading.get("id") or reading.get("sensor_id") or "unknown")
    raw_name = reading.get("display_name")
    sensor_name = str(raw_name).strip() if isinstance(raw_name, str) and raw_name.strip() else None

    capabilities = reading.get("capabilities")
    allowed_metrics = (
        {str(metric).lower() for metric in capabilities}
        if isinstance(capabilities, (set, frozenset, list, tuple))
        else None
    )

    alerts: list[Alert] = []
    for alert_type, field, threshold, condition, unit in _rules(thresholds):
        if allowed_metrics is not None and alert_type not in allowed_metrics:
            continue

        value = _number(reading.get(field))
        if value is None:
            continue

        if condition == "below":
            violated = value < threshold
            comparator = "below the configured minimum"
        else:
            violated = value > threshold
            comparator = "above the configured maximum"

        if not violated:
            continue

        label = "Temperature" if alert_type == "temperature" else "Humidity"
        alerts.append(
            Alert(
                terrarium_id=terrarium_id,
                sensor_id=sensor_id,
                alert_type=alert_type,
                condition=condition,
                value=value,
                threshold=threshold,
                unit=unit,
                message=(
                    f"{label} {value:.2f} {unit} is {comparator} "
                    f"of {threshold:.2f} {unit}"
                ),
                timestamp=observed_at,
                sensor_name=sensor_name,
            )
        )

    return alerts


def evaluate_readings(
    readings: Iterable[Mapping[str, Any]],
    thresholds_by_sensor: Mapping[tuple[str, str], AlertThresholds],
    timestamp: datetime,
) -> list[Alert]:
    """Return every threshold violation in one batch of sensor readings."""
    observed_at = _as_utc(timestamp)
    alerts: list[Alert] = []

    for sensor in readings:
        terrarium_id = str(sensor.get("terrarium_id") or "unknown")
        sensor_id = str(sensor.get("id") or "unknown")

        sensor_thresholds = thresholds_by_sensor.get(
            (terrarium_id, sensor_id)
        )

        if sensor_thresholds is None or not sensor_thresholds.enabled:
            continue
        for alert_type, field, threshold, condition, unit in _rules(sensor_thresholds):
            value = _number(sensor.get(field))
            if value is None:
                continue

            if condition == "below":
                violated = value < threshold
                comparator = "below the configured minimum"
            else:
                violated = value > threshold
                comparator = "above the configured maximum"

            if not violated:
                continue

            label = "Temperature" if alert_type == "temperature" else "Humidity"
            alerts.append(
                Alert(
                    terrarium_id=terrarium_id,
                    sensor_id=sensor_id,
                    alert_type=alert_type,
                    condition=condition,
                    value=value,
                    threshold=threshold,
                    unit=unit,
                    message=(
                        f"{label} {value:.2f} {unit} is {comparator} "
                        f"of {threshold:.2f} {unit}"
                    ),
                    timestamp=observed_at,
                )
            )

    return alerts


class AlertMonitor:
    """Keeps alerts from being republished on every poll.

    A new alert is produced when a reading first crosses a threshold. While the
    condition remains true it is repeated at most once every
    ``ALERT_REPEAT_S`` seconds (default 300). The state is only committed after
    the corresponding Firestore write succeeds, so failed uploads are retried.
    """

    def __init__(self, repeat_after_s: float = 300.0) -> None:
        self._repeat_after_s = max(0.0, float(repeat_after_s))
        self._last_published: dict[AlertKey, datetime] = {}

    @classmethod
    def from_env(cls) -> "AlertMonitor":
        raw = (os.getenv("ALERT_REPEAT_S") or "300").strip()
        try:
            repeat_after_s = float(raw)
        except ValueError:
            log.warning("Invalid ALERT_REPEAT_S=%r; using 300", raw)
            repeat_after_s = 300.0
        return cls(repeat_after_s)

    def evaluate(
        self,
        readings: Iterable[Mapping[str, Any]],
        thresholds_by_sensor: Mapping[tuple[str, str], AlertThresholds],
        timestamp: datetime,
    ) -> tuple[list[Alert], set[AlertKey]]:
        """Return alerts to publish now, plus all currently active conditions."""
        observed_at = _as_utc(timestamp)
        active: set[AlertKey] = set()
        alerts: list[Alert] = []

        for alert in evaluate_readings(
            readings, thresholds_by_sensor, observed_at
        ):
            key = alert.key
            active.add(key)

            last = self._last_published.get(key)
            elapsed = (
                (observed_at - last).total_seconds() if last is not None else None
            )
            if last is None or elapsed >= self._repeat_after_s:
                alerts.append(alert)

        return alerts, active

    def mark_published(
        self,
        active_keys: set[AlertKey],
        alerts: list[Alert],
        timestamp: datetime,
    ) -> None:
        """Commit monitor state after a successful Firestore batch."""
        published_at = _as_utc(timestamp)

        # Drop state for conditions that are no longer violating a threshold so
        # the next crossing produces a fresh alert.
        self._last_published = {
            key: value
            for key, value in self._last_published.items()
            if key in active_keys
        }
        for alert in alerts:
            self._last_published[alert.key] = published_at
