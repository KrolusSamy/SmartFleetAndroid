# BLE protocol: car unit (ESP32-C6) ↔ driver's Android phone

For the Android team. Read this with `ANDROID_APP_GUIDE.md`. The firmware side is done and tested to compile;
nothing in this file needs the Pi.

## What the phone does over BLE

1. **Sends its GPS** to the car unit about once a second while driving. The unit uses it when the car's own
   GPS (NEO-6M) has no fix (Lite tier: the phone is the only GPS), and checks it against the car's GPS and
   the engine's speed (fake-GPS detection).
2. **Tells the unit who is driving** (the signed-in user's id), so trips, events and scores are counted for
   the right driver.
3. **Receives live data and events** to show the driver warnings (speeding, outside the allowed area) and
   crash information.

## Finding the unit

- Advertised name: `SmartFleet-<car number>`, e.g. `SmartFleet-NU-001`
- Service UUID (also in the advertisement): `6e3c0001-8b7a-4c1d-9f2e-5a3b1c0d5f01`
- Scan with a filter on that service UUID, connect to the one whose name matches the car the driver is
  assigned to (the app knows the car numbers from `GET /api/my`).
- After connecting: **request MTU 517** (`gatt.requestMtu(517)`), then discover services. Live messages are
  up to ~300 bytes; with the default MTU (23) they would be cut.

## Characteristics

| Name | UUID | Properties | Content |
|---|---|---|---|
| GPS | `6e3c0003-8b7a-4c1d-9f2e-5a3b1c0d5f01` | Write, Write without response | JSON, phone → unit |
| DRIVER | `6e3c0004-8b7a-4c1d-9f2e-5a3b1c0d5f01` | Write | JSON, phone → unit |
| LIVE | `6e3c0002-8b7a-4c1d-9f2e-5a3b1c0d5f01` | Read, Notify | JSON, unit → phone, 1 per second |
| EVENT | `6e3c0005-8b7a-4c1d-9f2e-5a3b1c0d5f01` | Read, Notify | JSON, unit → phone, on each event |
| INFO | `6e3c0006-8b7a-4c1d-9f2e-5a3b1c0d5f01` | Read | `{"car":"NU-001","fw":"SF-ESP32-2.0","proto":1}` |

All values are UTF-8 JSON objects on one line, no nesting.

### GPS (write, every 1 s)

```json
{"lat":30.010512,"lon":30.986734,"acc":6.5,"spd":42.3,"crs":271.0,"alt":38.0,"t":1765212345}
```

| Field | From Android `Location` | Notes |
|---|---|---|
| `lat`, `lon` | `latitude`, `longitude` | required, degrees |
| `acc` | `accuracy` | metres; the unit ignores fixes worse than 25 m |
| `spd` | `speed * 3.6` | **km/h** (Android gives m/s). Leave out if `!hasSpeed()` |
| `crs` | `bearing` | degrees 0–360. Leave out if `!hasBearing()` |
| `alt` | `altitude` | metres, optional |
| `t` | `time / 1000` | UNIX seconds |

Use "write without response" for GPS (no need to wait); the unit treats a fix older than 3 s as gone.

### DRIVER (write, once after connecting and after sign-in changes)

```json
{"id":"12","name":"Ali Hassan"}
```

`id` = `user.id` from the server (`POST /api/token` or `GET /api/me`). The server only accepts it if that user
has access to the car. On sign-out, just disconnect.

### LIVE (notify, 1 per second)

```json
{"car":"NU-001","st":"DRIVE","obd":"OK","dbg":0,"indoor":0,"in_car":1,"spd":44,"rpm":2100,"cool":86,
 "lat":30.010512,"lon":30.986734,"psrc":"GPS","hdg":271,"rev":0,"crash":0,"warn":"SPEED"}
```

`st`: `DRIVE`, `IGN`, `PARK`, `CRASH`, `NOOBD`. `warn`: `""`, `"SPEED"` (over the limit), `"GEOFENCE"` (outside the
allowed area / inside a forbidden area). Show a clear, non-distracting warning when `warn` is not empty (a
colour band + a short sound; never something the driver has to read while moving).
`dbg`, `indoor`, and `in_car` report the active firmware modes (0/1); in indoor mode `obd` is `BYPASSED` and
vehicle OBD values are omitted.

### EVENT (notify)

```json
{"id":7,"type":"CRASH","sub":"","sev":3,"peak":5.21,"pose":"UPRIGHT"}
```

On `CRASH` or `ROLLOVER`: show a full-screen "Are you OK?" with a 30 s countdown and a big "Call 123"
(Egypt ambulance) button. The company is already alerted by the server; the app only helps the driver.

## How the app uses LIVE (no extra BLE fields needed)

- **Driving or not:** `st` = `DRIVE` and `spd` ≥ the policy's `minSpeed` (default 10 km/h) switch the app's
  phone-use checks on (unlocks, hand-held calls, apps other than navigation). The engine speed from OBD is
  more reliable than the phone's GPS. Details: [ANDROID_APP_GUIDE.md](ANDROID_APP_GUIDE.md) §5.
- **Phone in the car:** a working BLE link means the phone is within ~10–30 m of the unit. Phone checks run
  only while connected.
- **Where the car's position comes from:** `psrc` is shown on the app's GPS screen (`GPS` = car's NEO-6M,
  `PHONE` = this phone, `DR` = dead reckoning).
- **Speed limit:** not in LIVE. The server works it out from the road (OpenStreetMap) and sends only the
  result, as `warn` = `SPEED`. The app shows the number from `GET /api/cars/<n>/live` (`car.limit`) when it
  has internet.

## Android notes

- Permissions: `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` (Android 12+), `ACCESS_FINE_LOCATION`,
  `ACCESS_BACKGROUND_LOCATION` only if needed, `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_LOCATION` +
  `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`.
- Run the BLE link and the GPS in a **foreground service** with a notification ("Smart Fleet: connected to
  NU-001"), otherwise Android stops it when the screen is off.
- Reconnect automatically: on disconnect, scan again every 10 s while the service runs.
- Use `FusedLocationProviderClient` (or `LocationManager.GPS_PROVIDER` if Google Play services are not
  wanted) at 1 s interval, high accuracy, only while connected to the car.
- iPhone: a web page cannot use BLE (Safari has no Web Bluetooth), so the BLE part is Android-only for now.

## Testing without the app

Use **nRF Connect** (Android): connect to `SmartFleet-NU-001`, write to GPS as UTF-8 text
`{"lat":30.0105,"lon":30.9867,"acc":5,"spd":30}` and watch the unit's USB serial monitor: the telemetry shows
`phn=1` and `psrc=PHONE` (when the car's GPS has no fix). Subscribe to LIVE to see the 1 s messages.

## Security (current prototype → product)

Now: open GATT (anyone nearby can read LIVE and write GPS); the server re-checks the driver id, and the unit
flags a phone GPS that disagrees with the car (GPS_MISMATCH). Product: pairing with a passkey printed in the
car's QR code (the brief's "QR onboarding"), and characteristics that need an encrypted link.
