# Sensor Project

## API Contract at api/openapi.yaml

```http
GET /api/v1/sensor_data
```

Example response

```json
{
    "sensors": [
        {
            "id": "sensor_1",
            "bus_num": 1,
            "address": "0x44",
            "temperature_c": 23.68,
            "humidity_pct": 42.87
        }
    ],
    "timestamp": "2026-10-29T16:40:11.980986Z"
}
```

## Backend

### Run on Raspberry Pi (Linux)

```bash
cd backend
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt

# with sensor hooked up (defaults to 1 sensor on 1 bus, i2c-1 address 0x44)
uvicorn app.main:app --host 0.0.0.0 --port 8000

# with 2 sensors hooked up on 2 buses (i2c-1,i2c-0)
export SENSOR_BUSES=1,0
export SENSOR_ADDRESSES=0x44,0x44
uvicorn app.main:app --host 0.0.0.0 --port 8000

# with no sensor 
SENSOR_MODE=fake uvicorn app.main:app --host 0.0.0.0 --port 8000

# with no sensor, but deliberately out-of-range readings so alerts fire
SENSOR_MODE=fake_alert uvicorn app.main:app --host 0.0.0.0 --port 8000
```

## Configuration (environment variables)

The backend reads the following environment variables:

- `SENSOR_MODE`
    - `fake` = return generated demo values (no hardware required)
    - `fake_alert` = return fixed out-of-range values to test alerts
      (defaults: `15.0 °C`, `85.0 %`)
    - unset/other = use real SHT31 via I2C

- `FAKE_ALERT_TEMPERATURE_C`
    - Temperature used by `SENSOR_MODE=fake_alert` (default: `15.0`).

- `FAKE_ALERT_HUMIDITY_PCT`
    - Humidity used by `SENSOR_MODE=fake_alert` (default: `85.0`).

- `SENSOR_BUSES`
    - Comma-separated bus numbers, for example: `1` or `1,0`
    - maps to Linux I2C device numbers:
        - `i2c-1` -> `1`
        - `i2c-0` -> `0`
    - for example `SENSOR_BUSES=1`, i2c-1 is selected, one bus
    - `SENSOR_BUSES=1,0`, i2c-1 and i2c-0 is selected

- `SENSOR_ADDRESSES`
    - Example: `SENSOR_ADDRESSES=0x44,0x45` pr `SENSOR_ADDRESSES=0x44,0x44` for 2 buses
    - `SENSOR_ADDRESSES=0x44` for 1 bus

- `POLL_INTERVAL_S`
    - Polling interval in seconds for background reads (default: `2`).

### Bus/address pairing rules

Given `SENSOR_BUSES` and `SENSOR_ADDRESSES`, the backend builds sensor targets as follows:

1. One bus + many addresses -> use the same bus for all addresses.
2. Many buses + one address -> use the same address on all buses.
3. Same count on both sides -> pair by position.
4. Different counts (>1 on both sides) -> pair up to the shortest list.

Examples:

- `SENSOR_BUSES=1` and `SENSOR_ADDRESSES=0x44` -> `(1,0x44)`
- `SENSOR_BUSES=1` and `SENSOR_ADDRESSES=0x44,0x45` -> `(1,0x44), (1,0x45)`
- `SENSOR_BUSES=1,0` and `SENSOR_ADDRESSES=0x44` -> `(1,0x44), (0,0x44)`
- `SENSOR_BUSES=1,0` and `SENSOR_ADDRESSES=0x44,0x45` -> `(1,0x44), (0,0x45)`

## Firebase (Cloud Firestore)

Firebase is already configured for this project. Cloud upload is optional: the
backend serves the local API whether or not Firebase credentials are set.

### Run with Firebase

Set the service-account path and project ID, then start the backend:

```bash
cd backend
source .venv/bin/activate

export FIREBASE_CREDENTIALS=/etc/coen390/firebase-service-account.json
export FIREBASE_PROJECT_ID=your-firebase-project-id
uvicorn app.main:app --host 0.0.0.0 --port 8000
```

If application default credentials are already configured, setting
`FIREBASE_PROJECT_ID` alone is enough. The service-account file must not be
committed to the repository.

### Run without Firebase

Leave `FIREBASE_CREDENTIALS` and `FIREBASE_PROJECT_ID` unset, or disable uploads
explicitly:

```bash
cd backend
source .venv/bin/activate
FIREBASE_ENABLED=false uvicorn app.main:app --host 0.0.0.0 --port 8000
```

With no credentials, uploads are skipped automatically. The local API keeps
serving readings, and upload failures are logged without stopping polling.

### Firestore layout

Each Raspberry Pi manages up to 2 terrariums (`FIREBASE_MAX_TERRARIUMS=2`).
Sensors, measurements, outlets (control units), and alerts are nested under
each terrarium:

```text
devices/{device_id}
    device_id, claim_code, hostname, status ("unclaimed" | "claimed"),
    max_terrariums, terrarium_ids (optional), owner_uid / household_id,
    created_at, last_seen

terrariums/{terrarium_id}
    name, device_id, userId, members, created_at

terrariums/{terrarium_id}/sensors/{sensor_id}
    model, display_name, bus_id, i2c_address, type, outlet_id,
    alert_thresholds: {
        min_temperature, max_temperature, min_humidity, max_humidity
    },
    temperature_c, humidity_pct, timestamp, updated_at

terrariums/{terrarium_id}/sensors/{sensor_id}/measurements/{measurement_id}
    terrarium_id, sensor_id, bus_id, i2c_address,
    temperature_c, humidity_pct, timestamp, uploaded_at

terrariums/{terrarium_id}/outlets/{outlet_id}
    name, type, gpio, switchable, sensorId / sensor_id,
    controlModeAuto, desiredState, actualState, mode / control_mode,
    sensorThresholdLow, sensorThresholdHigh, control_thresholds,
    powerOnTime, powerOffTime, updated_at

terrariums/{terrarium_id}/alerts/{alert_id}
    terrarium_id, sensor_id, sensor_name, type, condition,
    value, threshold, unit, message, timestamp, created_at
```

- The Pi discovers each sensor's `bus_id`, `i2c_address`, `type`
  (`temperature`, `humidity`, or `humidity|temperature`), and
  `alert_thresholds` from Firestore and merges latest readings back into
  `terrariums/{terrarium_id}/sensors/{sensor_id}` without overwriting
  user-configured fields (including `outlet_id` and `alert_thresholds`).
- The Pi drives each outlet's `gpio` (BCM pin number) based on its mode
  (`always_on`, `always_off`, or `auto`) and merges `actualState` back onto
  `terrariums/{terrarium_id}/outlets/{outlet_id}`.
- `timestamp` is when the Pi recorded the reading (UTC).
- `updated_at` / `uploaded_at` / `created_at` are Firestore server timestamps.
- `alerts.type` is `temperature` or `humidity`; `alerts.condition` is `below`
  or `above`.

### Outlet Control (GPIO)

Each outlet under `terrariums/{terrarium_id}/outlets/{outlet_id}` specifies a
`gpio` (Raspberry Pi BCM pin number, default allowed range `4–27` so I2C sensor
pins `0–3` cannot be clobbered). The Pi validates every outlet across all of its
terrariums and refuses to drive any missing, out-of-range, or conflicting GPIO
pins.

Supported modes (via `controlModeAuto` + `desiredState`, or optional `mode` /
`control_mode`):
- **Always On:** `controlModeAuto: false`, `desiredState: true` (or `mode: "always_on"`)
- **Always Off:** `controlModeAuto: false`, `desiredState: false` (or `mode: "always_off"`)
- **Auto:** `controlModeAuto: true` (or `mode: "auto"`), using the outlet's own
  control thresholds (`sensorThresholdLow` / `sensorThresholdHigh` or
  `control_thresholds`) against its linked sensor (`sensorId`). One sensor
  (such as an SHT35 measuring both temperature and humidity) can drive multiple
  outlets simultaneously—for example, a heater and a humidifier—each evaluating
  its own metric and thresholds independently:
  - `sensor_value < min_threshold` → **ON**
  - `sensor_value > max_threshold` → **OFF**
  - In between → **hold current state** (hysteresis)
  - Missing sensor, missing reading, or invalid thresholds → **fail-safe OFF**

GPIO environment variables:
- `GPIO_MODE` - `fake` (in-memory mock for laptop testing) or `real` (Raspberry
  Pi `gpiozero` / `RPi.GPIO`). Defaults to `fake` when `SENSOR_MODE` is `fake`
  or `fake_alert`, otherwise `real`.
- `GPIO_ACTIVE_HIGH` - `false` by default (active-low relays: GPIO LOW = ON,
  GPIO HIGH = OFF); set `true` for active-high relay boards.
- `GPIO_ALLOWED_PINS` - optional comma-separated allowlist of BCM pins (default
  `4–27`).

Inspect live outlet decisions locally at `GET /api/v1/outlets`,
`GET /api/v1/terrariums`, or `GET /api/v1/device`.

### Automatic Device Pairing (QR Code / Zero Terrarium Config)

Instead of hardcoding `FIREBASE_TERRARIUM_IDS` on the Pi, each Raspberry Pi
automatically derives a stable `device_id` from its hardware serial number
(`/sys/firmware/devicetree/base/serial-number`) and a deterministic
`XXXX-XXXX` `claim_code`.

1. On startup, the Pi registers/heartbeats itself at `devices/{device_id}`
   with `status: "unclaimed"` and its `claim_code`.
2. Print or export the Pi's pairing QR code (encodes
   `{"claim_code":"XXXX-XXXX","device_id":"..."}`):
   ```bash
   cd backend
   source .venv/bin/activate
   python -m scripts.show_device_qr
   # Optional: save a printable sticker image
   python -m scripts.show_device_qr --out device_qr.png
   ```
3. When the Android app scans the QR code (or enters `claim_code`), it marks
   `devices/{device_id}` as `status: "claimed"` and links up to 2 terrariums
   by setting `device_id` on `terrariums/{terrarium_id}` (and/or listing them
   in `devices/{device_id}.terrarium_ids`).
4. When `FIREBASE_TERRARIUM_IDS`, `FIREBASE_USER_ID`, and
   `FIREBASE_HOUSEHOLD_ID` are unset, the Pi automatically discovers its
   assigned terrariums via `device_id` without any manual config changes.

### Alerts

Alerts are evaluated per sensor using that sensor's `alert_thresholds` map on
`terrariums/{terrarium_id}/sensors/{sensor_id}` and published to
`terrariums/{terrarium_id}/alerts/{alert_id}`:

```json
{
  "min_temperature": 20.0,
  "max_temperature": 30.0,
  "min_humidity": 40.0,
  "max_humidity": 70.0
}
```

- A minimum alerts when the reading is **below** the value; a maximum alerts
  when it is **above** the value. Omit a field (or set it to `null`) to disable
  that side of the check.
- Single-metric sensors (`type: "temperature"` or `type: "humidity"`) only
  record and evaluate their supported metric.
- An alert is written when a reading first crosses a threshold. If the
  condition persists, it is repeated at most once every `ALERT_REPEAT_S`
  seconds (default `300`). The monitor re-arms when the reading returns to the
  normal range.
- Alerts are written in the same Firestore batch as the measurements. If the
  batch fails, both are retried on the next poll.

To test alerts without hardware, set `SENSOR_MODE=fake_alert`. Override the
fake values if your thresholds are different:

```bash
SENSOR_MODE=fake_alert \
FAKE_ALERT_TEMPERATURE_C=35 \
FAKE_ALERT_HUMIDITY_PCT=20 \
uvicorn app.main:app --host 0.0.0.0 --port 8000
```

### Test the live Firestore threshold path

Use the integration script to read the real sensor `alert_thresholds` from
Firestore, create a synthetic reading that violates them, and optionally
publish the resulting alert(s). It is a dry run unless `--publish` is passed:

```bash
cd backend
export FIREBASE_CREDENTIALS=monitor-dev-service-account.json
export FIREBASE_TERRARIUM_IDS=<terrarium_id>   # or FIREBASE_USER_ID=<uid>

# Read thresholds and show the alert(s) that would be sent
python -m scripts.test_firebase_alerts

# Actually write the alert document(s) to Firestore
python -m scripts.test_firebase_alerts --publish
```

Use `--terrarium-id`, `--sensor-id`, `--temperature`, or `--humidity` to target
a specific sensor or force a specific reading.

### Firebase environment variables

- `FIREBASE_ENABLED` - `true` by default; set `false` to disable cloud sync.
- `FIREBASE_CREDENTIALS` - path to a service account JSON file.
  `GOOGLE_APPLICATION_CREDENTIALS` is also accepted.
- `FIREBASE_PROJECT_ID` - optional project override; if set without a credentials
  file, application default credentials are used.
- `FIREBASE_DEVICE_ID` - optional device ID override (auto-derived from
  Raspberry Pi CPU serial on Pi hardware, or persisted UUID on dev machines).
- `FIREBASE_CLAIM_CODE` - optional pairing code override (deterministically
  derived from `device_id` by default).
- `FIREBASE_DEVICES_COLLECTION` - device registry collection (default:
  `devices`).
- `FIREBASE_DEVICE_HEARTBEAT_S` - how often to refresh `devices/{device_id}`
  heartbeat, in seconds (default: `60`).
- `FIREBASE_TERRARIUM_IDS` - optional comma-separated terrarium ID override
  (if unset, the Pi auto-discovers terrariums assigned to its `device_id`).
- `FIREBASE_USER_ID` - optional user/member ID used to scope terrariums when
  `FIREBASE_TERRARIUM_IDS` is unset (matches `userId` or `members`).
- `FIREBASE_HOUSEHOLD_ID` - optional household/group ID filter when neither
  `FIREBASE_TERRARIUM_IDS` nor `FIREBASE_USER_ID` is set.
- `FIREBASE_MAX_TERRARIUMS` - maximum terrariums managed by one Pi (default:
  `2`).
- `FIREBASE_TERRARIUMS_COLLECTION` - top-level collection name (default:
  `terrariums`).
- `FIREBASE_SENSORS_SUBCOLLECTION` - sensors subcollection (default:
  `sensors`).
- `FIREBASE_OUTLETS_SUBCOLLECTION` - outlets subcollection (default:
  `outlets`).
- `FIREBASE_MEASUREMENTS_SUBCOLLECTION` - history subcollection (default:
  `measurements`).
- `FIREBASE_ALERTS_SUBCOLLECTION` - alerts subcollection under each terrarium
  (default: `alerts`).
- `FIREBASE_USE_LISTENERS` - `true` by default; uses Firestore real-time
  `on_snapshot` listeners for terrariums, sensors, and outlets instead of
  polling Firestore on a timer (set `false` to fall back to polling).
- `FIREBASE_LATEST_UPLOAD_INTERVAL_S` - minimum seconds between latest-reading
  writes to `terrariums/{id}/sensors/{id}` per sensor (default: `30`). Local
  I2C polling, GPIO control, alerts, and outlet `actualState` updates still run
  immediately at `POLL_INTERVAL_S`.
- `FIREBASE_HISTORY_UPLOAD_INTERVAL_S` - minimum seconds between historical
  writes to `terrariums/{id}/sensors/{id}/measurements` per sensor (default:
  `300` / 5 minutes).
- `FIREBASE_CONFIG_REFRESH_S` - polling fallback interval when
  `FIREBASE_USE_LISTENERS=false`, in seconds (default: `60`).
- `ALERT_REPEAT_S` - how often to repeat an alert while a condition persists, in
  seconds (default: `300`).
- `FIREBASE_MAX_ATTEMPTS` - upload attempts per poll (default: `3`).
- `FIREBASE_RETRY_BACKOFF_S` - base retry delay in seconds (default: `0.5`).

If Firebase is not configured or an upload fails after all retries, the error is
logged and the sensor API continues serving readings.

## Android app (Firestore)

The Android app reads Cloud Firestore directly. It does not poll the Pi's HTTP
API.

### Run

1. Make sure `android/app/google-services.json` is present. It is git-ignored,
   so use the project's copy.
2. Open the `android/` directory in Android Studio, sync Gradle, and run the app.

The Google Services Gradle plugin is applied when that file exists. Without it,
the app still builds but shows a configuration message. Use
`google-services.json` for the app; keep the Pi's service-account JSON on the
server.

The deployed [`firestore.rules`](firestore.rules) allow client reads for
sensors, measurements, and alerts, and deny client writes; the Pi writes with
the Admin SDK. Deploy the updated rules before running the app, otherwise the
`alerts` listener will show a permission error.

### What the app shows

- Latest reading for every sensor from the `sensors` collection.
- The newest 20 alert documents from the top-level `alerts` collection,
  including the alert type, sensor, reading, threshold, message, and timestamp.
- Tap a sensor card to load the newest 20 entries from
  `sensors/{sensor_id}/measurements`.
- Firestore snapshot listeners update the screen automatically as the Pi
  uploads new readings or alerts.
