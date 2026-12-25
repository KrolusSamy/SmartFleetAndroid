# SmartFleet Android, BLE & Road-Intelligence Handoff

**Purpose:** handoff for the rest of the SmartFleet team  
**Snapshot date:** 11 December 2026  
**Android app version:** 1.1.0 (`versionCode = 2`)  
**Git branch:** `main`  
**Current integration commit:** `d3b67a4d8be4aa07b5927857e92f39ca0393f702`

> **Update, 24 December 2026:** the app is now version **1.3.0**. It works without the ESP32, judges and reports phone use while driving, and several bugs are fixed: see
> "Changes" in the root `README.md`. This document describes 1.1.0. Still true: everything about the BLE messages, the
> five-byte packet and the remaining work. No longer true: GPS, road lookup and app tracking wait for a BLE connection (3.2).

> This document separates what is implemented and tested in the Android/bench-test slice from the wider product requirements that still need to be joined by the ESP32-C6, Raspberry Pi and server teams. A successful Android build is not proof of a complete vehicle integration.

---

## 1. Project links

- **GitHub repository:** <https://github.com/alimostafa1789-spec/SmartFleetAndroid>
- **Current OSM/Valhalla integration commit:** <https://github.com/alimostafa1789-spec/SmartFleetAndroid/commit/d3b67a4d8be4aa07b5927857e92f39ca0393f702>
- **Successful GitHub Actions build (run #49):** <https://github.com/alimostafa1789-spec/SmartFleetAndroid/actions/runs/48876884322>
- **Android app guide:** <https://github.com/alimostafa1789-spec/SmartFleetAndroid/blob/main/docs/ANDROID_APP_GUIDE.md>
- **Original BLE protocol guide:** <https://github.com/alimostafa1789-spec/SmartFleetAndroid/blob/main/docs/BLE_PROTOCOL.md>
- **OSM/Valhalla implementation notes:** <https://github.com/alimostafa1789-spec/SmartFleetAndroid/blob/main/docs/OSM_VALHALLA_ROAD_INTELLIGENCE.md>
- **Android source:** <https://github.com/alimostafa1789-spec/SmartFleetAndroid/tree/main/app/src/main/java/com/smartfleet/driver>
- **ESP32 DevKit V1 send-only bench firmware:** <https://github.com/alimostafa1789-spec/SmartFleetAndroid/blob/main/firmware/esp32_devkit_v1_send_only/SmartFleet_ESP32_SendOnly.ino>
- **ESP32-C6 BLE bench sketch:** <https://github.com/alimostafa1789-spec/SmartFleetAndroid/tree/main/firmware/esp32c6_smartfleet_ble>

The GitHub Actions run built the `app-debug.apk` artifact successfully from the commit above. Open the Actions run and download the artifact named `smartfleet-driver-debug-apk`.

> **Documentation note:** the root `README.md` and the original `docs/ANDROID_APP_GUIDE.md` / `docs/BLE_PROTOCOL.md` contain the broader target design and some earlier implementation claims. For the exact state of this 1.1.0 build, use this handoff together with the current Kotlin source. In particular, the current `BleManager.kt` is send-only: it does not currently subscribe to LIVE/EVENT or write DRIVER, even though those are required by the full product protocol.

---

## 2. Full-system architecture from the project brief

The original vehicle integration brief describes three main nodes:

```text
Vehicle sensors / CAN / GPS
        |
        v
ESP32-C6 DevKitM (vehicle edge node)
  - Wi-Fi OBD-II / vehicle telemetry
  - GY-91 IMU
  - vehicle GPS (NEO-6M)
  - deterministic vehicle / crash logic
        |
        | UART telemetry
        v
Raspberry Pi 3B+ (edge server + admin backend)
  - live telemetry stream
  - admin rules and custom speed zones
  - restricted / no-go zones
  - AI-assisted crash verification
  - AI assistant / server APIs
        ^
        | Internet / Tailscale HTTPS APIs
        |
Android Driver App <---- BLE ----> ESP32-C6
  - driver identity / assigned vehicle
  - phone GPS fallback
  - phone-use monitoring
  - road context / speed-limit information
  - driver warnings and crash assistance
```

The ESP32-C6 remains the vehicle edge node. It owns the vehicle-side sensor interfaces and deterministic safety behaviour. The Raspberry Pi is the admin/backend node. The Android app is the driver's companion and should not replace vehicle firmware or the Pi's admin functions.

### Important scope of the current work

The Android work in this repository was developed and bench-tested with a spare **ESP32 DevKit V1**, not the production ESP32-C6 DevKitM. There was no Raspberry Pi available in this Android bench-test task, and the production C6 firmware/API contract was not supplied for a safe in-place integration.

Therefore:

- Android app ↔ ESP32 bench receive path: implemented and tested for GPS, app-usage events and road-context packets.
- Android ↔ production ESP32-C6 GATT integration: **not yet confirmed**.
- Android ↔ Raspberry Pi/admin backend: **not yet integrated**.
- Full account, trip, policy, event, crash and production dashboard workflows: **not part of this bench-test build**.

---

## 3. What has been implemented in the Android app

### 3.1 Android project and UI

The project is a native Kotlin Android application.

- Application ID: `com.smartfleet.driver`
- App label: `SmartFleet Driver`
- Minimum Android SDK: 26
- Target SDK: 34
- Compile SDK: 35
- Java/Kotlin target: 17
- Android Gradle Plugin: 8.7.3
- Gradle used by CI: 8.9

The current main screen includes:

- SmartFleet branding and custom app icon.
- Dark and day theme preference.
- Vehicle number field (bench default: `NU-001`).
- Independent switches for GPS location, app usage and OpenStreetMap road intelligence.
- Start sharing / Stop sharing.
- Bluetooth, location and Usage Access permission guidance.
- Road-intelligence card showing the latest posted speed limit (or `unknown`), road name/class when available, and stale state.
- A privacy note explaining the one-way phone-to-ESP32 bench architecture.

All three sharing switches are OFF by default. Collection begins only after the user enables sharing and starts the service.

### 3.2 Foreground service

`SmartFleetService.kt` runs as an Android foreground service with `location|connectedDevice` service types.

It is responsible for:

- Starting and stopping sharing according to the UI switches.
- Scanning for the selected SmartFleet BLE device.
- Starting GPS only when GPS sharing or road intelligence is enabled and the BLE connection is established.
- Polling Android Usage Events when app-usage sharing is enabled and BLE is connected.
- Calling Valhalla for road matching when road intelligence is enabled.
- Writing the compact road packet to BLE on lookup and on a 2.5-second heartbeat.
- Reconnecting by restarting scans at 10-second intervals while sharing remains enabled.

### 3.3 Phone GPS to ESP32

GPS is obtained from Android's `FusedLocationProviderClient` at approximately one-second intervals.

A fix is sent to the GPS characteristic only when:

- BLE is connected;
- GPS sharing is ON; and
- location accuracy is 25 metres or better.

Payload fields:

| Field | Meaning | Units |
|---|---|---|
| `lat` | Latitude | degrees |
| `lon` | Longitude | degrees |
| `acc` | Horizontal accuracy | metres |
| `t` | Location timestamp | Unix seconds |
| `spd` | Phone GPS speed, when available | km/h |
| `crs` | Bearing/course, when available | degrees |
| `alt` | Altitude, when available | metres |

Example:

```json
{
  "lat": 30.0886822,
  "lon": 31.2844328,
  "acc": 22.429,
  "t": 1797024420,
  "spd": 0,
  "alt": 37.3
}
```

The code converts Android's speed from metres/second to km/h. Optional fields are omitted when Android does not provide them.

### 3.4 Phone app-usage monitoring

`ForegroundAppTracker.kt` uses Android `UsageStatsManager` / `UsageEvents` and observes apps that the user actually opens. It does not enumerate or report every installed application.

The current bench event types are:

| Event | Meaning |
|---|---|
| `APP_OPEN` | An app becomes foreground; sent immediately |
| `APP_ACTIVE` | Five-second heartbeat while the app remains foreground |
| `APP_CLOSED` | App leaves the foreground; includes duration |
| `NO_APP_OPEN` | Unlocked phone is showing the launcher / no user app |
| `PHONE_CLOSED` | Screen becomes non-interactive or keyguard is shown |
| `PHONE_OPENED` | Screen becomes interactive / keyguard is hidden |

The Android service sends these as UTF-8 JSON writes over the `PHONE_USAGE` characteristic. The payload includes `car`, `type`, `t` and, for app sessions, fields such as `app`, `label`, `category`, `dur`, `start`, and optionally the last available GPS coordinates.

Privacy boundary: this implementation reports app identity/category and foreground duration/state. It does **not** read message contents, contacts, typed text, photos or call numbers.

**Important difference from the full Android guide:** the current bench implementation does not yet fetch the admin `allowedApps` / `minSpeed` / `minSeconds` policy, does not gate app-use events on the production ESP32 `LIVE` state being `DRIVE`, and does not post phone-use events to the Pi endpoint. It sends the prototype usage events to the ESP32 so the bench receiver can display them. These behaviours must be reconciled with the server contract during full-app integration (see Section 8).

---

## 4. BLE protocol implemented in the Android bench build

### 4.1 GATT service and characteristics

The app scans using the SmartFleet service UUID and then checks the exact advertised device name `SmartFleet-<vehicle number>`.

| Characteristic | UUID suffix | Direction in current app | Use |
|---|---:|---|---|
| Service | `0001` | — | SmartFleet GATT service |
| GPS | `0003` | Android → ESP32 | Phone GPS JSON |
| PHONE_USAGE | `0007` | Android → ESP32 | Phone-use state/session JSON |
| ROAD_CONTEXT | `0008` | Android → ESP32 | Prototype five-byte road packet |

Full UUIDs are defined in `BleProtocol.kt` and the corresponding firmware sketch.

The Android BLE manager:

- Requests MTU 517 after connection.
- Discovers the SmartFleet service.
- Uses GPS `WRITE_TYPE_NO_RESPONSE`.
- Uses response writes for PHONE_USAGE and ROAD_CONTEXT.
- Serializes GATT writes through a queue.
- Does not subscribe to notifications or read vehicle characteristics in this one-way bench version.

### 4.2 Five-byte ROAD_CONTEXT packet

The Android app sends this packet on the prototype `ROAD_CONTEXT` characteristic:

| Byte offset | Field | Encoding |
|---:|---|---|
| 0 | Speed limit low byte | `uint16` little-endian, km/h |
| 1 | Speed limit high byte | `uint16` little-endian, km/h |
| 2 | Limit source | `0` unknown, `1` OSM posted limit, `2` admin override (reserved/not integrated) |
| 3 | Flags | Bit 0 restricted zone; bit 1 overspeed; bit 2 stale |
| 4 | Sequence ID | Rolling `uint8`, 0–255 |

Interpretation:

- Speed limit `0` means **unknown**; it must not be treated as a posted 0 km/h limit.
- Source `1` means the speed limit came from the OSM/Valhalla posted-limit attribute.
- Source `2` is reserved for a future Pi/admin override.
- `restricted` is currently always `NO` because admin geofences are not connected.
- `overspeed` is only evaluated when a posted speed limit is known. The current prototype compares the limit with phone GPS speed, not OBD vehicle speed.
- `stale=NO` means the last road lookup was fresh; it does not guarantee that a posted speed limit was present.

**Production warning:** UUID `0008` is a prototype UUID created for this bench work. The original BLE specification does not define this road-context UUID. The ESP32-C6 owner must agree to expose this UUID and packet contract or provide the production UUID/format and the Android code must be changed to match it.

---

## 5. OpenStreetMap + Valhalla road intelligence

The HERE API dependency was removed in commit `d3b67a4`. The Android app now calls Valhalla's map-matching `trace_attributes` endpoint using OpenStreetMap-derived road data. No HERE account or HERE API key is required.

### 5.1 Current lookup implementation

- Endpoint: `POST https://valhalla1.openstreetmap.de/trace_attributes`
- Request header: `X-Client-Id: SmartFleetAndroid`
- Input: recent phone GPS trace, up to 12 points.
- Map matching mode: `map_snap`.
- Requested edge attributes: `edge.names`, `edge.speed_limit`, `edge.road_class`, `edge.way_id`.
- Add a trace point after approximately 8 metres.
- Request another lookup after at least 35 metres of movement or a heading change of at least 45 degrees.
- Minimum lookup cooldown: 4 seconds.
- In-memory approximate coordinate cache: up to 64 entries, 10-minute TTL.
- A stored road result becomes stale after 30 seconds without a fresh lookup.
- Road-context BLE heartbeat: 2.5 seconds.

### 5.2 Posted speed limit versus estimated road speed

The implementation uses **only Valhalla `edge.speed_limit`** as a posted speed limit. It intentionally does not substitute `edge.speed`.

Valhalla documents `speed_limit` as the posted limit when available. Its separate routing `speed` field can be populated using defaults based on road class/area when an OSM `maxspeed` value is not available.

If the road is successfully matched but no posted limit is present in the map data, the app shows and sends:

```text
Posted speed limit: not mapped
limit = 0
source = 0
stale = NO
```

This is intentional. The app must not invent a legal limit from road class or estimated traffic speed.

### 5.3 Public server caveat

The public FOSSGIS Valhalla demo server is for fair-use evaluation and may apply rate limits. Valhalla asks app publishers who make requests to the public server to notify them via GitHub Discussions and identify requests with an `X-Client-Id` header. It is not an SLA-backed production service.

For production, the team should host Valhalla or select an appropriate hosted service. Valhalla software is open-source, but a production server still requires compute, storage, map updates and maintenance.

### 5.4 OSM coverage and attribution

A posted limit can only be returned when the underlying OSM data contains a speed-limit tag and it is present in the Valhalla tiles. Coverage is not guaranteed on every road or in every region. This should be checked on the actual routes used by the fleet.

Map attribution: **© OpenStreetMap contributors**. OSM data is provided under the Open Database License (ODbL): <https://www.openstreetmap.org/copyright>.

---

## 6. ESP32 bench firmware

There are two different bench sketches in this repository. Do not confuse either with the production vehicle firmware.

### 6.1 Current spare-board test: ESP32 DevKit V1

File:

`firmware/esp32_devkit_v1_send_only/SmartFleet_ESP32_SendOnly.ino`

This is the sketch used for the recent Serial Monitor test.

- Board: ESP32 Dev Module / ESP32 DevKit V1 (not ESP32-C6).
- Framework: Arduino.
- BLE library: NimBLE-Arduino 2.x.
- Serial Monitor: 115200 baud.
- Advertised name: `SmartFleet-NU-001` by default.
- Exposes the service, GPS, PHONE_USAGE and ROAD_CONTEXT characteristics.
- All exposed characteristics are phone-write endpoints.
- It does not send LIVE/EVENT notifications or vehicle telemetry to Android.
- It prints received GPS JSON, app-usage state and decoded five-byte road packets.

Before upload, make sure `CAR_NUMBER` in the sketch matches the vehicle number entered in the Android app.

### 6.2 ESP32-C6 BLE protocol bench sketch

Directory:

`firmware/esp32c6_smartfleet_ble/`

This contains a separate C6-oriented **bench-test** sketch and `PROTOCOL_EXTENSION.md`. It preserves the original GATT UUID set and adds PHONE_USAGE `0007`. It simulates `DRIVE`, `PARK` and `CRASH` commands in Serial Monitor. It has no production OBD-II, IMU, GPS, Pi UART or vehicle safety implementation.

Use it as a protocol reference/bench fixture only. It is not the existing production car firmware.

### 6.3 Bench upload/test procedure

1. Open the correct sketch in Arduino IDE.
2. Select the correct board:
   - Spare ESP32 DevKit V1: `ESP32 Dev Module`.
   - Do not select a C6 target for the DevKit V1.
3. Select the COM port provided by the USB-UART adapter (CP210x driver may be required).
4. Install/select NimBLE-Arduino 2.x if not already available.
5. Upload the sketch.
6. Open Serial Monitor at 115200 baud.
7. Install the current Android APK on a physical Android phone.
8. Enter the same vehicle number (default `NU-001`).
9. Grant Bluetooth and location permissions. Grant Usage Access if app-usage sharing is enabled.
10. Enable the desired switches and press Start sharing.
11. Confirm the BLE connected line, then confirm GPS, app-use and ROAD_CONTEXT writes arrive.
12. Move the phone/board through a real road test for the OSM speed-limit check. Do not use a stationary/home test to conclude road-limit coverage.

---

## 7. Bench-test evidence so far

The latest user-provided Serial Monitor log showed:

- Android successfully connected to the ESP32.
- The ESP32 received phone-use events such as `WhatsApp`, `Maps`, `YouTube`, `APP CLOSED` and `NO APP OPEN`.
- GPS JSON writes arrived, with latitude/longitude, accuracy, timestamp and later speed/course fields.
- ROAD_CONTEXT packets arrived continuously with an incrementing sequence number.
- `stale` changed from `YES` to `NO`, showing that the app had a fresh road result at that point.
- The speed limit remained `UNKNOWN` and source remained `0`, meaning no posted speed limit was available in the result consumed by the app.
- The phone disconnected near the end of the log; the DevKit V1 sketch restarted advertising.

This demonstrates the BLE write path and the app/GPS event path on the spare board. It does **not** yet prove that OSM has a speed limit mapped for the tested road, that all Valhalla responses are parsed correctly in all cases, or that the production ESP32-C6 will accept the prototype `0008` characteristic.

The user was at home during this test and plans to repeat the road-limit test while travelling on a mapped road. A `stale=NO` packet with `UNKNOWN` limit is not a failure by itself: it means a fresh road match can exist without a mapped posted limit.

---

## 8. Work remaining to assemble this with the rest of SmartFleet

This is the integration checklist for the Android, ESP32-C6, Pi/backend and admin teams.

### 8.1 Production ESP32-C6 GATT integration — embedded team

The original `BLE_PROTOCOL.md` defines these production characteristics:

| Name | UUID suffix | Intended direction | Role |
|---|---:|---|---|
| LIVE | `0002` | ESP32 → Android notify/read | Vehicle state, speed, warnings, crash state |
| GPS | `0003` | Android → ESP32 write | Phone GPS fallback |
| DRIVER | `0004` | Android → ESP32 write | Authenticated driver identity |
| EVENT | `0005` | ESP32 → Android notify/read | CRASH / ROLLOVER and other events |
| INFO | `0006` | ESP32 → Android read | Car number, firmware version, protocol version |
| PHONE_USAGE | `0007` | Android → ESP32 write | Added phone-use extension |
| ROAD_CONTEXT | `0008` | Android → ESP32 write | Prototype OSM road context; must be agreed by C6 team |

The current Android bench manager uses only GPS `0003`, PHONE_USAGE `0007` and ROAD_CONTEXT `0008`. It does not write DRIVER or subscribe to LIVE/EVENT, and it does not read INFO.

The embedded team should:

1. Preserve the existing service and original production characteristics.
2. Merge the `PHONE_USAGE` `0007` write callback into the existing C6 GATT server; do not replace the service with the standalone bench server.
3. Review and agree the road-context `0008` UUID and five-byte packet with the Android team.
4. Validate JSON length/content before consuming PHONE_USAGE.
5. Keep the vehicle OBD/GPS/IMU/UART/crash logic unchanged.
6. Implement the firmware-side BLE timeout requirement: if road-context packets stop arriving, revert to the C6's local safe default speed/zone policy.
7. Confirm the real C6 firmware's service UUID, characteristic properties, write permissions, MTU behaviour and firmware version.

### 8.2 Android full-product BLE integration — Android team

Extend `BleManager` to support the original bidirectional protocol:

- Write DRIVER after sign-in and when driver identity changes (`{"id":"...","name":"..."}`).
- Subscribe to LIVE notifications and parse `st`, `spd`, `warn`, `psrc`, `crash`, and other agreed fields.
- Read INFO after service discovery.
- Subscribe to EVENT notifications and process `CRASH` / `ROLLOVER`.
- Keep GPS and PHONE_USAGE write paths.
- Keep reconnect handling and ensure notification subscriptions are restored after reconnect.
- Do not assume the prototype ROAD_CONTEXT UUID is already in production firmware.

The full driver UI should add the screens in `ANDROID_APP_GUIDE.md`: sign-in/account creation, home/assigned cars, GPS, drive/warnings, crash assistance, phone-use transparency and live car page. Driving UI must be non-distracting: no reading or tapping while moving.

### 8.3 Pi/server account and policy integration — backend team + Android team

The original `ANDROID_APP_GUIDE.md` defines the following API family:

| Endpoint | Purpose |
|---|---|
| `POST /api/token` | Sign in; returns token and user |
| `DELETE /api/token` | Sign out |
| `GET /api/me` / `POST /api/me` | Read/update driver profile |
| `POST /api/register` | Create a driver account |
| `GET /api/my` | Assigned cars, trips, score and requests |
| `POST /api/requests` | Request a vehicle |
| `GET /api/cars/<number>/live` | Live car data, warning and limit |
| `GET /api/trips?days=30` | Driver's trips |
| `GET /api/trips/<id>` | Trip details and events |
| `GET /api/phone/policy` | Admin-configured allowed apps, minimum speed and minimum duration |
| `POST /api/phone/events` | Phone-use / phone-not-in-car events |

The current standalone Android bench APK does not implement sign-in, token storage, assigned-car retrieval, policy refresh, server uploads, trip history or offline server-event queueing.

The server team should confirm the base URL (Pi local network or Tailscale Funnel), authentication rules, exact JSON schemas and error responses. Do not put passwords, bearer tokens, device keys or API secrets into source control.

### 8.4 Align phone-use event semantics

The full Android guide expects server events with types such as:

- `PHONE_USE`, with `kind` values `app`, `unlock` or `call`;
- `PHONE_NOT_IN_CAR`, with activity information.

It also specifies that phone-use checks should run only while BLE is connected and the vehicle's LIVE state says `DRIVE` with speed at or above the policy `minSpeed` (default 10 km/h). The admin policy supplies `allowedApps` and `minSeconds` (default guide example: 3 seconds).

The current bench tracker emits `APP_OPEN`, `APP_ACTIVE`, `APP_CLOSED`, `NO_APP_OPEN`, `PHONE_OPENED` and `PHONE_CLOSED` and sends them to the ESP32. It does not yet apply the server allow-list, minimum duration, LIVE driving gate or event upload mapping.

The Android/backend teams must agree the mapping before production:

- Decide whether an app event is uploaded when the app closes (to include its completed duration) or in another server-approved lifecycle.
- Apply `allowedApps`, `minSpeed` and `minSeconds` from `GET /api/phone/policy`.
- Decide how `NO_APP_OPEN`, `PHONE_OPENED` and `PHONE_CLOSED` map to server-supported event types (the guide does not define them as `PHONE_USE` kinds).
- Upload to `POST /api/phone/events` with the required `car`, `t`, `lat`, `lon`, `spd` fields.
- Queue events locally while offline and retry with the original event timestamp as specified by the guide.
- Retain the privacy boundary: no messages, contacts, typed content or call numbers.

### 8.5 Decide the single source of truth for road speed limits

The two supplied project documents describe related but not identical placement of road-limit logic:

- `Android_HERE___BLE_Integration_README.md` describes mapping requests from Android and merging that road result with admin rules from the Pi before sending compact state to the ESP32.
- `ANDROID_APP_GUIDE.md` says the server works out the road speed limit using OpenStreetMap and the app displays `car.limit` from `GET /api/cars/<number>/live`.

The current Android prototype directly calls Valhalla from the phone and sends its road context to the ESP32. It does not send the road result to the Pi or consume `car.limit` from the server.

Before production, the Android, Pi and firmware owners should choose one canonical active-limit source and avoid running conflicting parallel decisions. Recommended rule priority from the original integration brief:

1. Admin speed-zone override from the Pi.
2. Mapped OSM posted road limit.
3. Explicitly configured safe fallback / unknown policy.

If no reliable limit is known, report unknown or apply the vehicle firmware's explicitly defined safe default. Do not silently infer a legal limit from road class or phone GPS speed.

### 8.6 Pi admin zones and geofencing — backend + Android + embedded

The original integration brief requires:

- Circular or polygon restricted/no-go zones.
- Admin-defined speed override zones.
- Entry/exit detection with boundary hysteresis to prevent GPS noise from rapidly toggling zone state.
- Admin override priority over the mapped road limit.
- Compact zone/restriction state in the BLE packet.
- Admin management through the Pi server.

The source brief does not provide a concrete Pi endpoint, authentication method or JSON schema for those zones. The Pi team must define and document those before implementation. The current Android prototype has no zone feed, no polygon/circle rules and always sends `restricted=NO`.

### 8.7 Driver HUD, warnings and crash assistance — Android team

Optional/future UI requirements from the source brief and app guide include:

- Large, readable current speed / active limit / road name.
- BLE connection state and warning band.
- Non-distracting visual/audio speed and geofence warnings.
- On `CRASH` / `ROLLOVER`, full-screen "Are you OK?" screen with a 30-second countdown and a large Call 123 button.
- Arabic and English UI.
- No driver interaction that requires reading/tapping while the vehicle is moving.

The actual crash decision and vehicle protection remain deterministic on the ESP32/edge side. Android is the driver-notification/help surface, not the crash-detection authority.

### 8.8 Production security and privacy

The original protocol guide identifies open GATT as a prototype state and recommends product pairing with a passkey/QR onboarding and encrypted BLE characteristics.

Production readiness should include:

- Authenticated driver identity from `/api/token` / `/api/me`.
- Server-side validation that the authenticated driver is allowed to access the selected car.
- BLE pairing/encryption and a vehicle-specific onboarding process.
- HTTPS for Pi/API communication.
- Secure storage for bearer tokens and device credentials.
- No secrets committed to GitHub.
- Clear driver consent and permission explanations for location and Usage Access.

---

## 9. Build, install and reproduce

### GitHub Actions

The repository workflow is:

`.github/workflows/build-debug-apk.yml`

It runs on pushes to `main`/`master` or manually through Actions. It:

1. Checks out the source.
2. Sets up JDK 17.
3. Sets up Android SDK 35.
4. Sets up Gradle 8.9.
5. Runs `gradle --no-daemon --stacktrace :app:assembleDebug`.
6. Uploads `app-debug.apk` as `smartfleet-driver-debug-apk`.

Latest verified run: **#49**, commit `d3b67a4`, conclusion `success`.

### Local Android Studio build

1. Clone the repository.
2. Open the project root in Android Studio.
3. Use JDK 17.
4. Install Android SDK Platform 35 and Build Tools 35.0.0.
5. Sync Gradle.
6. Run the `app` configuration or build `:app:assembleDebug`.
7. Install the debug APK on a physical Android phone.

Typical APK path:

`app/build/outputs/apk/debug/app-debug.apk`

---

## 10. Integration acceptance test checklist

### Android + bench ESP32 DevKit V1

- [ ] App installs and launches.
- [ ] Vehicle number matches the ESP32 advertised name.
- [ ] Bluetooth permissions granted.
- [ ] Location permission granted when GPS / road lookup is enabled.
- [ ] Usage Access granted when phone-use sharing is enabled.
- [ ] BLE connects to `SmartFleet-<car number>`.
- [ ] GPS JSON is received at approximately one-second intervals when accuracy ≤25 m.
- [ ] App-use events appear on Serial Monitor.
- [ ] Road-context packets arrive every 2.5 seconds while road intelligence is enabled.
- [ ] Sequence ID increments and wraps correctly.
- [ ] Test while moving on an actual road with good GPS accuracy.
- [ ] Record whether the road match contains a posted speed limit; distinguish `UNKNOWN` from stale data.

### Android + production ESP32-C6

- [ ] Production UUIDs and characteristic properties are confirmed by the embedded owner.
- [ ] DRIVER is written after authentication.
- [ ] GPS fallback is accepted by vehicle firmware.
- [ ] PHONE_USAGE `0007` is accepted and forwarded/stored correctly.
- [ ] LIVE notifications update drive state and speed.
- [ ] EVENT notifications trigger the correct driver flow.
- [ ] INFO read validates the vehicle and firmware version.
- [ ] ROAD_CONTEXT UUID and packet layout are agreed and verified.
- [ ] Reconnect occurs after BLE disconnect.
- [ ] Firmware applies its local safe fallback if phone updates stop.

### Full Pi/backend system

- [ ] Driver can sign in and only sees assigned cars.
- [ ] Admin phone-use policy loads and is refreshed.
- [ ] Phone-use checks are gated by LIVE drive state and the configured minimum speed.
- [ ] Allowed-app and minimum-duration policy is applied.
- [ ] Phone-use events reach the Pi/server and survive offline periods.
- [ ] Road-limit source-of-truth is agreed between Pi and Android.
- [ ] Admin speed zones and no-go geofences are synchronized and tested with hysteresis.
- [ ] Admin override takes priority over OSM.
- [ ] Server dashboard receives vehicle state/events from the Pi.
- [ ] Crash verification remains deterministic on the edge hardware.

---

## 11. Known limitations at this handoff

| Area | Current status |
|---|---|
| Android Kotlin build | Implemented; GitHub Actions build #49 succeeded |
| Day/night UI and branding | Implemented |
| Phone GPS → spare ESP32 DevKit V1 | Bench-tested |
| Phone app-use state → spare ESP32 DevKit V1 | Bench-tested |
| OSM/Valhalla road lookup code | Implemented; physical road test still required |
| Mapped speed limit in latest log | Not obtained; packet correctly reported unknown |
| Road-context 5-byte BLE write | Bench-tested on DevKit V1 |
| Production ESP32-C6 BLE integration | Not confirmed |
| Android receiving LIVE/EVENT and writing DRIVER | Not implemented in current one-way bench manager |
| Phone account/server APIs | Not implemented in current standalone bench app |
| Server allow-list / driving gate / offline event queue | Not implemented in current bench app |
| Pi admin speed zones / geofences | Not integrated |
| Production Valhalla hosting / service guarantee | Not provisioned |
| Production pairing/encrypted BLE | Not implemented |
| Full crash/HUD flows | Not implemented |

---

## 12. Reference documents and technical references

Project documents:

- `docs/ANDROID_APP_GUIDE.md`
- `docs/BLE_PROTOCOL.md`
- `docs/OSM_VALHALLA_ROAD_INTELLIGENCE.md`
- Original user-supplied `Android_HERE___BLE_Integration_README.md` (the mapping provider in that brief was later replaced in this Android prototype by OSM/Valhalla).

Technical references:

- Valhalla map matching / `trace_attributes`: <https://valhalla.github.io/valhalla/map-matching/api-reference/>
- Valhalla speed and `speed_limit` versus routing `speed`: <https://valhalla.github.io/valhalla/concepts/speeds/>
- Valhalla public demo server and fair-use note: <https://valhalla.github.io/valhalla/start/introduction/>
- OpenStreetMap speed-limit / `maxspeed` tag: <https://wiki.openstreetmap.org/wiki/Speed_limits>
- OpenStreetMap attribution and licence: <https://www.openstreetmap.org/copyright>

---

## 13. Final handoff summary

The Android module currently proves the phone-side BLE transmit path for GPS, app-usage state and compact OSM road context using a spare ESP32 DevKit V1. The app builds successfully as version 1.1.0. The HERE dependency has been removed in favour of OSM + Valhalla, without an API key.

The next team task is **not to replace the existing ESP32-C6 or Pi systems**. It is to merge the tested phone-side additions into the product's existing GATT/server architecture: preserve the original LIVE/DRIVER/EVENT/INFO contract, add the agreed PHONE_USAGE and ROAD_CONTEXT extensions, connect the Android app to the Pi account/policy/admin APIs, and complete a real-vehicle integration test.