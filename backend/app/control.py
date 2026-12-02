"""GPIO outlet control logic (always on, always off, and auto threshold mode).

Each outlet under ``terrariums/{terrarium_id}/outlets/{outlet_id}`` specifies:
- ``gpio``: Raspberry Pi BCM pin number (validated against allowed pins and
  checked for conflicts across all outlets on the Pi).
- Mode: always on (``controlModeAuto=false, desiredState=true`` or
  ``mode="always_on"``), always off (``controlModeAuto=false,
  desiredState=false`` or ``mode="always_off"``), or auto
  (``controlModeAuto=true`` or ``mode="auto"``).
- Control thresholds (``sensorThresholdLow`` / ``sensorThresholdHigh`` or
  ``control_thresholds``), separate from sensor ``alert_thresholds``.

In auto mode, hysteresis control is applied against the associated sensor:
- ``sensor_value < min_threshold`` -> ON
- ``sensor_value > max_threshold`` -> OFF
- Otherwise -> keep current state

If auto mode cannot read its sensor or has invalid/missing thresholds, the
outlet fails safe to OFF.
"""

from __future__ import annotations

import logging
import os
from dataclasses import dataclass
from typing import Any, Iterable, Mapping

from .models import OutletConfig, TerrariumConfig

log = logging.getLogger("control")

_DISABLED_VALUES = {"0", "false", "no", "off"}

# Raspberry Pi 40-pin BCM GPIO pins excluding I2C0 (0, 1) and I2C1 (2, 3),
# which are used by the SHT3x sensors.
RESERVED_I2C_PINS = frozenset({0, 1, 2, 3})
DEFAULT_ALLOWED_BCM_PINS = frozenset(range(4, 28))


def _env_bool(name: str, default: bool) -> bool:
    raw = os.getenv(name)
    if raw is None or raw.strip() == "":
        return default
    return raw.strip().lower() not in _DISABLED_VALUES


def _parse_allowed_pins() -> frozenset[int]:
    raw = os.getenv("GPIO_ALLOWED_PINS")
    if raw is None or raw.strip() == "":
        return DEFAULT_ALLOWED_BCM_PINS
    pins: set[int] = set()
    for item in raw.split(","):
        item = item.strip()
        if not item:
            continue
        try:
            pin = int(item, 0)
        except ValueError:
            log.warning("Ignoring invalid pin %r in GPIO_ALLOWED_PINS", item)
            continue
        if 0 <= pin <= 27:
            pins.add(pin)
        else:
            log.warning(
                "Ignoring out-of-range BCM pin %d in GPIO_ALLOWED_PINS (expected 0-27)",
                pin,
            )
    return frozenset(pins) if pins else DEFAULT_ALLOWED_BCM_PINS


@dataclass(frozen=True)
class OutletControlResult:
    """Outcome of evaluating and applying control for one outlet."""

    terrarium_id: str
    outlet_id: str
    name: str
    outlet_type: str
    gpio: int | None
    sensor_id: str | None
    control_mode: str
    actual_state: bool
    applied: bool
    changed: bool
    reason: str

    @property
    def key(self) -> tuple[str, str]:
        return (self.terrarium_id, self.outlet_id)


class GPIOBackend:
    """Abstract GPIO pin driver."""

    mode: str = "abstract"

    def set_state(self, pin: int, on: bool) -> None:
        raise NotImplementedError

    def get_state(self, pin: int) -> bool:
        raise NotImplementedError

    def release_pin(self, pin: int) -> None:
        raise NotImplementedError

    def cleanup(self) -> None:
        raise NotImplementedError


class FakeGPIOBackend(GPIOBackend):
    """In-memory GPIO backend for laptop testing and SENSOR_MODE=fake."""

    mode = "fake"

    def __init__(self) -> None:
        self._pins: dict[int, bool] = {}

    @property
    def pins(self) -> dict[int, bool]:
        return dict(self._pins)

    def set_state(self, pin: int, on: bool) -> None:
        previous = self._pins.get(pin)
        self._pins[pin] = bool(on)
        if previous != bool(on):
            log.info("Fake GPIO %d -> %s", pin, "ON" if on else "OFF")

    def get_state(self, pin: int) -> bool:
        return self._pins.get(pin, False)

    def release_pin(self, pin: int) -> None:
        if pin in self._pins:
            if self._pins[pin]:
                log.info("Fake GPIO %d -> OFF (released)", pin)
            del self._pins[pin]

    def cleanup(self) -> None:
        for pin in list(self._pins):
            self.release_pin(pin)


class PiGPIOBackend(GPIOBackend):
    """Raspberry Pi hardware GPIO backend (uses gpiozero, falling back to RPi.GPIO)."""

    mode = "real"

    def __init__(self, *, active_high: bool = False) -> None:
        self._active_high = active_high
        self._driver: str | None = None
        self._devices: dict[int, Any] = {}
        self._states: dict[int, bool] = {}

    def _ensure_driver(self) -> str:
        if self._driver is not None:
            return self._driver
        try:
            import gpiozero  # noqa: F401

            self._driver = "gpiozero"
            return self._driver
        except ImportError:
            pass

        try:
            import RPi.GPIO as GPIO

            GPIO.setwarnings(False)
            GPIO.setmode(GPIO.BCM)
            self._driver = "rpi_gpio"
            return self._driver
        except ImportError as exc:
            raise RuntimeError(
                "No Raspberry Pi GPIO library installed (install gpiozero or RPi.GPIO, "
                "or set GPIO_MODE=fake for development)"
            ) from exc

    def set_state(self, pin: int, on: bool) -> None:
        driver = self._ensure_driver()
        target = bool(on)
        if driver == "gpiozero":
            device = self._devices.get(pin)
            if device is None:
                from gpiozero import OutputDevice

                device = OutputDevice(
                    pin,
                    active_high=self._active_high,
                    initial_value=False,
                )
                self._devices[pin] = device
            if target:
                device.on()
            else:
                device.off()
        else:
            import RPi.GPIO as GPIO

            if pin not in self._devices:
                initial_level = GPIO.LOW if self._active_high else GPIO.HIGH
                GPIO.setup(pin, GPIO.OUT, initial=initial_level)
                self._devices[pin] = True
            level = (
                (GPIO.HIGH if target else GPIO.LOW)
                if self._active_high
                else (GPIO.LOW if target else GPIO.HIGH)
            )
            GPIO.output(pin, level)

        previous = self._states.get(pin)
        self._states[pin] = target
        if previous != target:
            log.info("GPIO %d -> %s", pin, "ON" if target else "OFF")

    def get_state(self, pin: int) -> bool:
        return self._states.get(pin, False)

    def release_pin(self, pin: int) -> None:
        if pin not in self._devices:
            self._states.pop(pin, None)
            return
        try:
            if self._driver == "gpiozero":
                device = self._devices.pop(pin)
                device.off()
                device.close()
            elif self._driver == "rpi_gpio":
                import RPi.GPIO as GPIO

                self._devices.pop(pin, None)
                off_level = GPIO.LOW if self._active_high else GPIO.HIGH
                GPIO.output(pin, off_level)
                GPIO.cleanup(pin)
        except Exception:
            log.exception("Failed releasing GPIO pin %d", pin)
        finally:
            self._states.pop(pin, None)

    def cleanup(self) -> None:
        for pin in list(self._devices):
            self.release_pin(pin)


def build_gpio_backend() -> GPIOBackend:
    """Select FakeGPIOBackend or PiGPIOBackend from environment variables."""
    gpio_mode = (os.getenv("GPIO_MODE") or "").strip().lower()
    sensor_mode = (os.getenv("SENSOR_MODE") or "").strip().lower()
    active_high = _env_bool("GPIO_ACTIVE_HIGH", False)

    if gpio_mode == "fake":
        log.info("GPIO control using FakeGPIOBackend (GPIO_MODE=fake)")
        return FakeGPIOBackend()
    if gpio_mode == "real":
        log.info(
            "GPIO control using PiGPIOBackend (GPIO_MODE=real, active_high=%s)",
            active_high,
        )
        return PiGPIOBackend(active_high=active_high)

    if sensor_mode in {"fake", "fake_alert"}:
        log.info(
            "GPIO control defaulting to FakeGPIOBackend (SENSOR_MODE=%s)",
            sensor_mode,
        )
        return FakeGPIOBackend()

    log.info(
        "GPIO control using PiGPIOBackend (active_high=%s)",
        active_high,
    )
    return PiGPIOBackend(active_high=active_high)


def validate_outlet_gpios(
    outlets: Iterable[OutletConfig],
    *,
    allowed_pins: frozenset[int] = DEFAULT_ALLOWED_BCM_PINS,
) -> tuple[list[OutletConfig], dict[tuple[str, str], str]]:
    """Validate GPIO assignments across all outlets managed by this Pi.

    Returns ``(valid_outlets, invalid_reasons)`` where ``invalid_reasons`` is
    keyed by ``(terrarium_id, outlet_id)``. Any GPIO pin claimed by more than
    one switchable outlet is rejected for all conflicting outlets.
    """
    candidates: list[OutletConfig] = []
    errors: dict[tuple[str, str], str] = {}
    pin_owners: dict[int, list[OutletConfig]] = {}

    for outlet in outlets:
        if not outlet.switchable:
            errors[outlet.key] = "outlet is not switchable"
            continue

        if outlet.gpio is None:
            errors[outlet.key] = "no gpio pin configured"
            continue

        if outlet.gpio in RESERVED_I2C_PINS and outlet.gpio not in allowed_pins:
            errors[outlet.key] = (
                f"invalid gpio {outlet.gpio}: reserved for I2C sensor bus"
            )
            continue

        if outlet.gpio not in allowed_pins:
            errors[outlet.key] = (
                f"invalid gpio {outlet.gpio}: outside allowed BCM pins"
            )
            continue

        pin_owners.setdefault(outlet.gpio, []).append(outlet)
        candidates.append(outlet)

    valid: list[OutletConfig] = []
    for outlet in candidates:
        assert outlet.gpio is not None
        owners = pin_owners[outlet.gpio]
        if len(owners) > 1:
            owner_labels = ", ".join(
                f"{o.terrarium_id}/{o.outlet_id}" for o in owners
            )
            errors[outlet.key] = (
                f"gpio conflict on pin {outlet.gpio}: shared by {owner_labels}"
            )
            continue
        valid.append(outlet)

    return valid, errors


def evaluate_outlet_state(
    outlet: OutletConfig,
    sensor_reading: Mapping[str, Any] | None,
    current_state: bool,
) -> tuple[bool, str]:
    """Compute target ON/OFF state and human-readable reason for one outlet."""
    if outlet.control_mode == "always_on":
        return True, "manual: always on"

    if outlet.control_mode == "always_off":
        return False, "manual: always off"

    # Auto mode: naive hysteresis using outlet control thresholds.
    metric = outlet.control_metric
    if metric is None:
        return (
            False,
            f"auto fail-safe OFF: unsupported outlet type {outlet.outlet_type!r}",
        )

    min_threshold, max_threshold = outlet.control_bounds()
    if min_threshold is None or max_threshold is None:
        return False, "auto fail-safe OFF: control thresholds not configured"

    if min_threshold > max_threshold:
        return (
            False,
            f"auto fail-safe OFF: min threshold ({min_threshold:g}) > "
            f"max threshold ({max_threshold:g})",
        )

    if not outlet.sensor_id:
        return False, "auto fail-safe OFF: no sensor associated"

    if sensor_reading is None:
        return (
            False,
            f"auto fail-safe OFF: no reading for sensor {outlet.sensor_id!r}",
        )

    field = "temperature_c" if metric == "temperature" else "humidity_pct"
    raw_value = sensor_reading.get(field)
    if isinstance(raw_value, bool) or not isinstance(raw_value, (int, float)):
        return (
            False,
            f"auto fail-safe OFF: sensor {outlet.sensor_id!r} has no {metric} reading",
        )

    value = float(raw_value)
    unit = "°C" if metric == "temperature" else "%"

    if value < min_threshold:
        return (
            True,
            f"auto: {metric} {value:.2f} {unit} < min {min_threshold:.2f} {unit} -> ON",
        )
    if value > max_threshold:
        return (
            False,
            f"auto: {metric} {value:.2f} {unit} > max {max_threshold:.2f} {unit} -> OFF",
        )

    state_label = "ON" if current_state else "OFF"
    return (
        current_state,
        f"auto: {metric} {value:.2f} {unit} within "
        f"[{min_threshold:.2f}, {max_threshold:.2f}] {unit} -> hold {state_label}",
    )


class OutletController:
    """Applies evaluated outlet states to GPIO pins and tracks Firestore sync."""

    def __init__(
        self,
        backend: GPIOBackend,
        *,
        allowed_pins: frozenset[int] = DEFAULT_ALLOWED_BCM_PINS,
    ) -> None:
        self._backend = backend
        self._allowed_pins = allowed_pins
        self._active_pins: dict[tuple[str, str], int] = {}
        self._last_synced_state: dict[tuple[str, str], bool] = {}

    @property
    def backend(self) -> GPIOBackend:
        return self._backend

    @classmethod
    def from_env(cls) -> "OutletController":
        return cls(
            build_gpio_backend(),
            allowed_pins=_parse_allowed_pins(),
        )

    def apply(
        self,
        terrariums: Iterable[TerrariumConfig],
        readings: Iterable[Mapping[str, Any]],
    ) -> tuple[list[OutletControlResult], list[OutletControlResult]]:
        """Evaluate and drive all outlets across the Pi's terrariums.

        Returns ``(all_results, pending_firestore_updates)``. Call
        :meth:`mark_synced` after ``pending_firestore_updates`` commits to
        Firestore.
        """
        outlets = [
            outlet for terrarium in terrariums for outlet in terrarium.outlets
        ]
        readings_by_sensor: dict[tuple[str, str], Mapping[str, Any]] = {}
        for reading in readings:
            tid = str(reading.get("terrarium_id") or "").strip()
            sid = str(reading.get("id") or reading.get("sensor_id") or "").strip()
            if tid and sid:
                readings_by_sensor[(tid, sid)] = reading

        valid_outlets, invalid_reasons = validate_outlet_gpios(
            outlets, allowed_pins=self._allowed_pins
        )
        valid_by_key = {outlet.key: outlet for outlet in valid_outlets}

        # Release any GPIO pins that are no longer assigned to a valid outlet
        # (removed, reconfigured to a new pin, or now in conflict).
        for outlet_key, old_pin in list(self._active_pins.items()):
            current_outlet = valid_by_key.get(outlet_key)
            if current_outlet is None or current_outlet.gpio != old_pin:
                self._backend.release_pin(old_pin)
                del self._active_pins[outlet_key]
                self._last_synced_state.pop(outlet_key, None)

        all_results: list[OutletControlResult] = []
        pending_updates: list[OutletControlResult] = []

        for outlet in outlets:
            invalid_reason = invalid_reasons.get(outlet.key)
            if invalid_reason is not None:
                log.warning(
                    "Skipping outlet %s/%s: %s",
                    outlet.terrarium_id,
                    outlet.outlet_id,
                    invalid_reason,
                )
                all_results.append(
                    OutletControlResult(
                        terrarium_id=outlet.terrarium_id,
                        outlet_id=outlet.outlet_id,
                        name=outlet.name,
                        outlet_type=outlet.outlet_type,
                        gpio=outlet.gpio,
                        sensor_id=outlet.sensor_id,
                        control_mode=outlet.control_mode,
                        actual_state=False,
                        applied=False,
                        changed=False,
                        reason=invalid_reason,
                    )
                )
                continue

            assert outlet.gpio is not None
            current_state = (
                self._backend.get_state(outlet.gpio)
                if outlet.key in self._active_pins
                else False
            )
            sensor_reading = (
                readings_by_sensor.get((outlet.terrarium_id, outlet.sensor_id))
                if outlet.sensor_id
                else None
            )
            target_state, reason = evaluate_outlet_state(
                outlet, sensor_reading, current_state
            )

            try:
                self._backend.set_state(outlet.gpio, target_state)
            except Exception as exc:
                log.exception(
                    "Failed driving GPIO %d for outlet %s/%s",
                    outlet.gpio,
                    outlet.terrarium_id,
                    outlet.outlet_id,
                )
                all_results.append(
                    OutletControlResult(
                        terrarium_id=outlet.terrarium_id,
                        outlet_id=outlet.outlet_id,
                        name=outlet.name,
                        outlet_type=outlet.outlet_type,
                        gpio=outlet.gpio,
                        sensor_id=outlet.sensor_id,
                        control_mode=outlet.control_mode,
                        actual_state=current_state,
                        applied=False,
                        changed=False,
                        reason=f"gpio error: {exc}",
                    )
                )
                continue

            was_active = outlet.key in self._active_pins
            self._active_pins[outlet.key] = outlet.gpio
            changed = (not was_active) or (target_state != current_state)

            result = OutletControlResult(
                terrarium_id=outlet.terrarium_id,
                outlet_id=outlet.outlet_id,
                name=outlet.name,
                outlet_type=outlet.outlet_type,
                gpio=outlet.gpio,
                sensor_id=outlet.sensor_id,
                control_mode=outlet.control_mode,
                actual_state=target_state,
                applied=True,
                changed=changed,
                reason=reason,
            )
            all_results.append(result)

            last_synced = self._last_synced_state.get(outlet.key)
            if target_state != outlet.actual_state:
                pending_updates.append(result)
            elif last_synced is None:
                self._last_synced_state[outlet.key] = target_state
            elif target_state != last_synced:
                pending_updates.append(result)

        return all_results, pending_updates

    def mark_synced(self, updates: Iterable[OutletControlResult]) -> None:
        """Record outlet states confirmed written to Firestore."""
        for update in updates:
            if update.applied:
                self._last_synced_state[update.key] = update.actual_state

    def cleanup(self) -> None:
        """Safely turn off and release all driven GPIO pins."""
        self._backend.cleanup()
        self._active_pins.clear()
        self._last_synced_state.clear()
