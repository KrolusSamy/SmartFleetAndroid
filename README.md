# Smart Fleet Driver Android app

Native Android/Kotlin implementation for the Smart Fleet phone-side BLE client.

## What is implemented

- Runtime location and Android 12+ BLE permission flow.
- Explicit Usage Access settings handoff.
- Start/Stop foreground service (`location|connectedDevice`).
- BLE scan filtered by the Smart Fleet service UUID and exact assigned name `SmartFleet-<car number>`.
- MTU request (517), service discovery, LIVE/EVENT notification subscription, and DRIVER write when a driver ID is entered.
- GPS location updates at 1 second **only while connected to the assigned BLE car**; fixes worse than 25 m are not transmitted.
- LIVE-based driving gate: app monitoring runs only while connected and `st == DRIVE` and `spd >= minSpeed` (default 10 km/h).
- Foreground application session tracking using `UsageStatsManager`/`UsageEvents`; sends one completed session with package, app label, category, duration, and timestamp.
- GPS writes use Write Without Response; app-usage writes use Write with Response. GATT writes are serialized.
- BLE reconnect scan loop at 10-second intervals while sharing is enabled.
- PHONE_USAGE characteristic UUID ending in `0007`.

## Build the APK

Open this folder in Android Studio (JDK 17 recommended), allow Gradle sync, then choose:

`Build > Build Bundle(s) / APK(s) > Build APK(s)`

The APK output is normally:

`app/build/outputs/apk/debug/app-debug.apk`

Command line, from this folder:

`gradle :app:assembleDebug`

This source package has not been compiled in the current execution environment: it has Java/Kotlin but no Android SDK, Android Gradle Plugin cache, Gradle installation/wrapper, or network access to download them. Do not treat it as a verified APK until built and installed on a physical Android phone.

## First phone setup

1. Install the debug APK on a physical Android phone (not an emulator).
2. Enter the car number exactly as configured in the ESP32 firmware (bench firmware defaults to `NU-001`).
3. Tap **Grant location and Bluetooth permissions**.
4. Tap **Enable Usage Access** and enable Smart Fleet Driver in Android Settings.
5. Tap **START GPS + BLE + APP MONITORING**.
6. Keep the foreground notification visible. Tracking stops when Stop is pressed or the service is stopped.

Location and app-usage collection are not started until the user presses Start. GPS collection starts only after the BLE car connection is established. App-use monitoring is gated by the ESP32 LIVE `DRIVE` state and the minimum speed threshold.

## BLE protocol extension

Existing UUIDs and JSON fields are retained from `BLE_PROTOCOL.md`. The added characteristic is:

- `PHONE_USAGE`: `6e3c0007-8b7a-4c1d-9f2e-5a3b1c0d5f01`
- Properties: Write + Write Without Response
- Direction: Android phone -> ESP32-C6
- Payload: one UTF-8 JSON object per write, e.g.

```json
{"car":"NU-001","type":"PHONE_USE","kind":"app","app":"com.whatsapp","label":"WhatsApp","category":"social","dur":18,"t":1765212345,"spd":52,"lat":30.0105,"lon":30.9867}
```

The payload is normally well below the negotiated MTU. The ESP32 should validate the JSON, retain the original event timestamp, and handle writes only after the GATT connection is established.

## ESP32 bench test firmware

`firmware/esp32c6_smartfleet_ble/` contains a PlatformIO Arduino sketch using NimBLE-Arduino 2.x. It exposes all six original characteristics plus PHONE_USAGE. It prints received GPS, DRIVER, and PHONE_USAGE JSON to Serial Monitor.

**This is a bench-test peripheral, not a replacement for the existing vehicle firmware.** It simulates LIVE state: type `DRIVE` or `PARK` in the serial monitor. `DRIVE` publishes 25 km/h so app-use monitoring can be tested. Type `CRASH` to emit a sample crash event. Before using the car's actual firmware, merge the new PHONE_USAGE characteristic and its write callback into the existing firmware while preserving OBD, GPS, and safety logic. The original ESP32 firmware source was not included with the two Android protocol documents, so a safe in-place patch of that firmware cannot be produced from those documents alone.

## Test sequence

1. Flash the bench sketch to the ESP32-C6; set `CAR_NUMBER` to the car number entered in the app.
2. Open Serial Monitor at 115200 baud.
3. Install and start the Android app; wait for `BLE connected` in its status/notification.
4. The ESP32 prints phone GPS JSON approximately once per second (when fix accuracy is <=25 m).
5. Type `DRIVE`; open a non-allowed app (e.g. WhatsApp) for at least 3 seconds, then switch away. The ESP32 should print a `PHONE USAGE JSON` record with its duration.
6. Type `PARK`; app-use reports should stop. GPS transmission continues while BLE remains connected, as specified by the GPS screen sharing mode.
7. Type `CRASH` to test the EVENT notification path.

## Known limitations / pre-field-test work

- This is a local BLE demo; server sign-in, server policy refresh, and account-to-car authorization are not implemented in this standalone app.
- Driver ID/name are optional manual bench-test fields. In the production app, populate them from `/api/me` or `/api/token` as specified in `ANDROID_APP_GUIDE.md`.
- App-use tracking reports completed foreground sessions. Android OEM behavior, multi-window mode, and permission restrictions must be validated on the target handset.
- The sample ESP32 firmware is not integrated with the vehicle's actual OBD/GPS/event logic.
- Physical-device testing is required for BLE MTU behavior, background execution, battery optimization, and OEM-specific Usage Access behavior.

## Build APK with GitHub Actions

This repository includes `.github/workflows/build-debug-apk.yml`. Push the project to a GitHub repository on `main`/`master`, or open **Actions → Build Smart Fleet debug APK → Run workflow**. When the workflow completes successfully, download the `smartfleet-driver-debug-apk` artifact from that run. The artifact contains `app-debug.apk`.

The workflow is a remote build path; it does not mean an APK has already been compiled or tested. A successful CI build must still be installed and tested on the target Android phone and ESP32-C6 hardware.
