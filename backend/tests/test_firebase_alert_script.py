import unittest

from app.alerts import AlertThresholds
from app.models import SensorConfig
from scripts.test_firebase_alerts import (
    _has_thresholds,
    _synthetic_reading,
    _violating_value,
)


class SyntheticReadingTests(unittest.TestCase):
    def test_has_thresholds_detects_configured_values(self) -> None:
        self.assertFalse(_has_thresholds(AlertThresholds()))
        self.assertTrue(_has_thresholds(AlertThresholds(min_temperature=20.0)))

    def test_violating_value_prefers_minimum_then_maximum(self) -> None:
        self.assertEqual(_violating_value(20.0, 30.0, 15.0)[0], 19.0)
        self.assertEqual(_violating_value(None, 30.0, 15.0)[0], 31.0)
        self.assertEqual(_violating_value(None, None, 15.0)[0], 15.0)

    def test_synthetic_reading_violates_configured_limits(self) -> None:
        sensor = SensorConfig(
            terrarium_id="t1",
            sensor_id="sensor_test",
            bus_num=0,
            i2c_address=0x44,
            alert_thresholds=AlertThresholds(
                min_temperature=20.0,
                max_humidity=70.0,
            ),
        )

        reading, _ = _synthetic_reading(sensor, None, None)

        self.assertEqual(reading["terrarium_id"], "t1")
        self.assertEqual(reading["id"], "sensor_test")
        self.assertLess(reading["temperature_c"], 20.0)
        self.assertGreater(reading["humidity_pct"], 70.0)

    def test_synthetic_reading_respects_single_metric_sensor(self) -> None:
        sensor = SensorConfig(
            terrarium_id="t1",
            sensor_id="temp_only",
            bus_num=0,
            i2c_address=0x44,
            sensor_type="temperature",
            capabilities=frozenset({"temperature"}),
            alert_thresholds=AlertThresholds(
                min_temperature=20.0,
                max_humidity=70.0,
            ),
        )

        reading, _ = _synthetic_reading(sensor, None, None)

        self.assertLess(reading["temperature_c"], 20.0)
        self.assertIsNone(reading["humidity_pct"])

    def test_synthetic_reading_honours_overrides(self) -> None:
        sensor = SensorConfig(
            terrarium_id="t1",
            sensor_id="sensor_1",
            bus_num=0,
            i2c_address=0x44,
            alert_thresholds=AlertThresholds(min_temperature=20.0),
        )

        reading, _ = _synthetic_reading(sensor, 35.0, 20.0)

        self.assertEqual(reading["temperature_c"], 35.0)
        self.assertEqual(reading["humidity_pct"], 20.0)


if __name__ == "__main__":
    unittest.main()
