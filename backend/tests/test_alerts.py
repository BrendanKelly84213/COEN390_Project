import os
import unittest
from datetime import datetime, timedelta, timezone
from unittest import mock

from app.alerts import (
    AlertMonitor,
    AlertThresholds,
    evaluate_readings,
    evaluate_sensor_reading,
)
from app.models import (
    OutletConfig,
    SensorConfig,
    TerrariumConfig,
    parse_sensor_capabilities,
)
from app.sht31 import read_all_sensors, read_configured_sensors

NOW = datetime(2026, 11, 30, 12, 0, tzinfo=timezone.utc)


def reading(
    temperature: float | None,
    humidity: float | None,
    sensor_id: str = "sensor_00",
    terrarium_id: str = "terrarium_1",
    capabilities: frozenset[str] | None = None,
    display_name: str = "hot side",
) -> dict:
    data = {
        "terrarium_id": terrarium_id,
        "id": sensor_id,
        "display_name": display_name,
        "temperature_c": temperature,
        "humidity_pct": humidity,
    }
    if capabilities is not None:
        data["capabilities"] = capabilities
    return data


class AlertThresholdsTests(unittest.TestCase):
    def test_parses_firestore_schema_fields_and_ignores_invalid_values(self) -> None:
        thresholds = AlertThresholds.from_mapping(
            {
                "enabled": True,
                "min_temperature": 20,
                "max_temperature": "not a number",
                "min_humidity": None,
                "max_humidity": 70.5,
            }
        )

        self.assertTrue(thresholds.enabled)
        self.assertEqual(thresholds.min_temperature, 20.0)
        self.assertIsNone(thresholds.max_temperature)
        self.assertIsNone(thresholds.min_humidity)
        self.assertEqual(thresholds.max_humidity, 70.5)

    def test_falls_back_to_legacy_field_names(self) -> None:
        thresholds = AlertThresholds.from_mapping(
            {
                "temperature_min_c": 18,
                "temperature_max_c": 32,
                "humidity_min_pct": 35,
                "humidity_max_pct": 80,
            }
        )

        self.assertEqual(thresholds.min_temperature, 18.0)
        self.assertEqual(thresholds.max_temperature, 32.0)
        self.assertEqual(thresholds.min_humidity, 35.0)
        self.assertEqual(thresholds.max_humidity, 80.0)

    def test_missing_thresholds_means_no_limits(self) -> None:
        thresholds = AlertThresholds.from_mapping(None)

        self.assertTrue(thresholds.enabled)
        self.assertFalse(thresholds.has_any)

    def test_false_enabled_flag(self) -> None:
        thresholds = AlertThresholds.from_mapping({"enabled": "false"})

        self.assertFalse(thresholds.enabled)


class ModelParsingTests(unittest.TestCase):
    def test_parse_sensor_capabilities(self) -> None:
        self.assertEqual(
            parse_sensor_capabilities("humidity|temperature"),
            frozenset({"humidity", "temperature"}),
        )
        self.assertEqual(
            parse_sensor_capabilities("temperature"),
            frozenset({"temperature"}),
        )
        self.assertEqual(
            parse_sensor_capabilities("humidity"),
            frozenset({"humidity"}),
        )
        self.assertEqual(
            parse_sensor_capabilities(""),
            frozenset({"humidity", "temperature"}),
        )

    def test_sensor_config_parses_live_firestore_shape(self) -> None:
        sensor = SensorConfig.from_firestore(
            "fjbGNYjPy5LAzZC9Fz8F",
            "sensor_00",
            {
                "model": "SHT35",
                "display_name": "sens",
                "bus_id": "0",
                "i2c_address": "0x44",
                "type": "humidity|temperature",
                "outlet_id": "",
                "alert_thresholds": {
                    "min_temperature": 18.0,
                    "max_temperature": 35.0,
                    "min_humidity": 30.0,
                    "max_humidity": 80.0,
                },
            },
        )

        self.assertIsNotNone(sensor)
        assert sensor is not None
        self.assertEqual(sensor.terrarium_id, "fjbGNYjPy5LAzZC9Fz8F")
        self.assertEqual(sensor.sensor_id, "sensor_00")
        self.assertEqual(sensor.bus_num, 0)
        self.assertEqual(sensor.i2c_address, 0x44)
        self.assertEqual(sensor.address_hex, "0x44")
        self.assertIsNone(sensor.outlet_id)
        self.assertEqual(sensor.alert_thresholds.min_temperature, 18.0)
        self.assertEqual(sensor.alert_thresholds.max_humidity, 80.0)

    def test_outlet_config_parses_flat_and_nested_control_thresholds(self) -> None:
        flat_outlet = OutletConfig.from_firestore(
            "t1",
            "outlet_1_0",
            {
                "name": "Heat Pad",
                "type": "Heat",
                "sensorId": "",
                "controlModeAuto": False,
                "sensorThresholdLow": 22.0,
                "sensorThresholdHigh": 28.0,
                "desiredState": False,
                "actualState": False,
                "powerOnTime": 800,
                "powerOffTime": 2000,
            },
        )
        self.assertIsNone(flat_outlet.sensor_id)
        self.assertEqual(flat_outlet.control_thresholds.min_temperature, 22.0)
        self.assertEqual(flat_outlet.control_thresholds.max_temperature, 28.0)

        nested_outlet = OutletConfig.from_firestore(
            "t1",
            "humidifier_1",
            {
                "name": "Mister",
                "type": "Humidifier",
                "sensor_id": "sensor_01",
                "control_mode_auto": True,
                "control_thresholds": {
                    "min_humidity": 55.0,
                    "max_humidity": 75.0,
                },
            },
        )
        self.assertEqual(nested_outlet.sensor_id, "sensor_01")
        self.assertTrue(nested_outlet.control_mode_auto)
        self.assertEqual(nested_outlet.control_thresholds.min_humidity, 55.0)
        self.assertEqual(nested_outlet.control_thresholds.max_humidity, 75.0)

    def test_validate_associations_detects_non_one_to_one_mapping(self) -> None:
        s1 = SensorConfig(
            terrarium_id="t1", sensor_id="s1", bus_num=0, i2c_address=0x44, outlet_id="o1"
        )
        s2 = SensorConfig(
            terrarium_id="t1", sensor_id="s2", bus_num=0, i2c_address=0x45, outlet_id="o1"
        )
        o1 = OutletConfig(terrarium_id="t1", outlet_id="o1", sensor_id="s1")
        terrarium = TerrariumConfig(terrarium_id="t1", sensors=(s1, s2), outlets=(o1,))

        warnings = terrarium.validate_associations()
        self.assertTrue(any("multiple sensors" in w for w in warnings))

    def test_allows_one_sensor_controlling_multiple_outlets(self) -> None:
        sht35 = SensorConfig.from_firestore(
            "t1",
            "sht35_1",
            {
                "bus_id": "0",
                "i2c_address": "0x44",
                "type": "humidity|temperature",
                "outlet_ids": ["heater_1", "humidifier_1"],
            },
        )
        assert sht35 is not None
        self.assertEqual(sht35.outlet_ids, ("heater_1", "humidifier_1"))
        self.assertEqual(sht35.outlet_id, "heater_1")

        heater = OutletConfig(
            terrarium_id="t1", outlet_id="heater_1", outlet_type="Heat", sensor_id="sht35_1"
        )
        humidifier = OutletConfig(
            terrarium_id="t1",
            outlet_id="humidifier_1",
            outlet_type="Humidifier",
            sensor_id="sht35_1",
        )
        terrarium = TerrariumConfig(
            terrarium_id="t1", sensors=(sht35,), outlets=(heater, humidifier)
        )

        self.assertEqual(terrarium.validate_associations(), [])
        self.assertEqual(
            [o.outlet_id for o in terrarium.outlets_for_sensor("sht35_1")],
            ["heater_1", "humidifier_1"],
        )

    def test_warns_when_outlet_metric_is_not_supported_by_sensor(self) -> None:
        temp_only = SensorConfig(
            terrarium_id="t1",
            sensor_id="s_temp",
            bus_num=0,
            i2c_address=0x44,
            sensor_type="temperature",
            capabilities=frozenset({"temperature"}),
        )
        humidifier = OutletConfig(
            terrarium_id="t1",
            outlet_id="hum_1",
            outlet_type="Humidifier",
            sensor_id="s_temp",
        )
        terrarium = TerrariumConfig(
            terrarium_id="t1", sensors=(temp_only,), outlets=(humidifier,)
        )

        warnings = terrarium.validate_associations()
        self.assertTrue(any("requires humidity" in w for w in warnings))


class EvaluateReadingsTests(unittest.TestCase):
    def test_publishes_below_and_above_alerts_per_sensor(self) -> None:
        thresholds_by_sensor = {
            ("terrarium_1", "sensor_00"): AlertThresholds(
                min_temperature=20.0,
                max_humidity=60.0,
            )
        }

        alerts = evaluate_readings(
            [reading(19.5, 70.0)], thresholds_by_sensor, NOW
        )

        self.assertEqual(len(alerts), 2)
        by_type = {alert.alert_type: alert for alert in alerts}

        temperature = by_type["temperature"]
        self.assertEqual(temperature.terrarium_id, "terrarium_1")
        self.assertEqual(temperature.sensor_id, "sensor_00")
        self.assertEqual(temperature.condition, "below")
        self.assertEqual(temperature.value, 19.5)
        self.assertEqual(temperature.threshold, 20.0)
        self.assertEqual(temperature.unit, "°C")
        self.assertEqual(temperature.timestamp, NOW)

        humidity = by_type["humidity"]
        self.assertEqual(humidity.condition, "above")
        self.assertEqual(humidity.value, 70.0)
        self.assertEqual(humidity.threshold, 60.0)
        self.assertEqual(humidity.unit, "%")

    def test_respects_single_metric_sensor_capabilities(self) -> None:
        thresholds = AlertThresholds(
            min_temperature=20.0,
            max_humidity=60.0,
        )

        temp_only = reading(
            15.0,
            None,
            capabilities=frozenset({"temperature"}),
        )
        temp_alerts = evaluate_sensor_reading(temp_only, thresholds, NOW)
        self.assertEqual([a.alert_type for a in temp_alerts], ["temperature"])

        humidity_only = reading(
            None,
            85.0,
            capabilities=frozenset({"humidity"}),
        )
        hum_alerts = evaluate_sensor_reading(humidity_only, thresholds, NOW)
        self.assertEqual([a.alert_type for a in hum_alerts], ["humidity"])

    def test_exactly_at_threshold_does_not_alert(self) -> None:
        thresholds = AlertThresholds(
            min_temperature=20.0,
            max_temperature=30.0,
            min_humidity=40.0,
            max_humidity=60.0,
        )

        alerts = evaluate_readings([reading(20.0, 60.0)], thresholds, NOW)

        self.assertEqual(alerts, [])

    def test_disabled_thresholds_produce_no_alerts(self) -> None:
        thresholds = AlertThresholds(min_temperature=20.0, enabled=False)

        alerts = evaluate_readings([reading(10.0, 50.0)], thresholds, NOW)

        self.assertEqual(alerts, [])

    def test_alert_document_matches_firestore_shape(self) -> None:
        thresholds = AlertThresholds(min_temperature=20.0)

        alert = evaluate_readings([reading(19.5, 50.0)], thresholds, NOW)[0]
        document = alert.to_document()

        self.assertEqual(document["terrarium_id"], "terrarium_1")
        self.assertEqual(document["sensor_id"], "sensor_00")
        self.assertEqual(document["sensor_name"], "hot side")
        self.assertEqual(document["type"], "temperature")
        self.assertEqual(document["condition"], "below")
        self.assertEqual(document["value"], 19.5)
        self.assertEqual(document["threshold"], 20.0)
        self.assertEqual(document["unit"], "°C")
        self.assertIn("below the configured minimum", document["message"])
        self.assertEqual(document["timestamp"], NOW)


class FakeAlertModeTests(unittest.TestCase):
    def test_fake_alert_readings_cross_default_thresholds(self) -> None:
        with mock.patch.dict(
            os.environ, {"SENSOR_MODE": "fake_alert"}, clear=True
        ):
            readings = read_all_sensors()

        self.assertEqual(readings[0]["temperature_c"], 15.0)
        self.assertEqual(readings[0]["humidity_pct"], 85.0)

        thresholds = AlertThresholds(
            min_temperature=20.0,
            max_humidity=70.0,
        )
        alerts = evaluate_readings(readings, thresholds, NOW)

        self.assertEqual(
            {alert.alert_type for alert in alerts},
            {"temperature", "humidity"},
        )

    def test_read_configured_sensors_respects_capabilities_and_isolates_errors(
        self,
    ) -> None:
        s_temp = SensorConfig(
            terrarium_id="t1",
            sensor_id="s_temp",
            bus_num=0,
            i2c_address=0x44,
            sensor_type="temperature",
            capabilities=frozenset({"temperature"}),
        )
        s_bad = SensorConfig(
            terrarium_id="t1",
            sensor_id="s_bad",
            bus_num=1,
            i2c_address=0x45,
            sensor_type="humidity",
            capabilities=frozenset({"humidity"}),
        )

        def fake_read(bus_num: int, addr: int) -> tuple[float, float]:
            if bus_num == 1:
                raise OSError("I2C read error")
            return 24.567, 55.123

        with mock.patch("app.sht31.sht31_read", side_effect=fake_read):
            readings = read_configured_sensors([s_temp, s_bad])

        self.assertEqual(len(readings), 1)
        self.assertEqual(readings[0]["terrarium_id"], "t1")
        self.assertEqual(readings[0]["id"], "s_temp")
        self.assertEqual(readings[0]["temperature_c"], 24.57)
        self.assertIsNone(readings[0]["humidity_pct"])


class AlertMonitorTests(unittest.TestCase):
    def setUp(self) -> None:
        self.monitor = AlertMonitor(repeat_after_s=300)
        self.thresholds = AlertThresholds(min_temperature=20.0)

    def publish(self, at: datetime, value: float, terrarium_id: str = "t1") -> list:
        alerts, active = self.monitor.evaluate(
            [reading(value, 50.0, terrarium_id=terrarium_id)], self.thresholds, at
        )
        self.monitor.mark_published(active, alerts, at)
        return alerts

    def test_does_not_repeat_until_repeat_interval(self) -> None:
        self.assertEqual(len(self.publish(NOW, 19.0)), 1)
        self.assertEqual(len(self.publish(NOW + timedelta(seconds=60), 19.0)), 0)
        self.assertEqual(len(self.publish(NOW + timedelta(seconds=300), 19.0)), 1)

    def test_rearms_after_condition_clears(self) -> None:
        self.assertEqual(len(self.publish(NOW, 19.0)), 1)
        self.assertEqual(len(self.publish(NOW + timedelta(seconds=10), 22.0)), 0)
        self.assertEqual(len(self.publish(NOW + timedelta(seconds=20), 19.0)), 1)

    def test_keeps_identical_sensor_ids_independent_across_terrariums(self) -> None:
        batch = [
            reading(19.0, 50.0, sensor_id="sensor_00", terrarium_id="t1"),
            reading(18.0, 50.0, sensor_id="sensor_00", terrarium_id="t2"),
        ]
        alerts, active = self.monitor.evaluate(batch, self.thresholds, NOW)
        self.assertEqual(len(alerts), 2)
        self.assertEqual({a.terrarium_id for a in alerts}, {"t1", "t2"})
        self.monitor.mark_published(active, alerts, NOW)

        # Only t1 recovers; t2 stays below threshold.
        batch_2 = [
            reading(22.0, 50.0, sensor_id="sensor_00", terrarium_id="t1"),
            reading(18.0, 50.0, sensor_id="sensor_00", terrarium_id="t2"),
        ]
        alerts_2, active_2 = self.monitor.evaluate(
            batch_2, self.thresholds, NOW + timedelta(seconds=10)
        )
        self.assertEqual(alerts_2, [])
        self.monitor.mark_published(active_2, alerts_2, NOW + timedelta(seconds=10))

        # t1 drops again -> fresh alert for t1 only; t2 still throttled.
        alerts_3, _ = self.monitor.evaluate(
            batch, self.thresholds, NOW + timedelta(seconds=20)
        )
        self.assertEqual(len(alerts_3), 1)
        self.assertEqual(alerts_3[0].terrarium_id, "t1")

    def test_failed_upload_does_not_commit_monitor_state(self) -> None:
        alerts, active = self.monitor.evaluate(
            [reading(19.0, 50.0)], self.thresholds, NOW
        )
        self.assertEqual(len(alerts), 1)

        retry_alerts, retry_active = self.monitor.evaluate(
            [reading(19.0, 50.0)], self.thresholds, NOW + timedelta(seconds=2)
        )

        self.assertEqual(len(retry_alerts), 1)
        self.assertEqual(retry_active, active)


if __name__ == "__main__":
    unittest.main()
