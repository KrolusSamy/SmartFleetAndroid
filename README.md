# Smart Fleet Driver Android app

Native Android/Kotlin app for the driver's phone. **It works on its own**: speed, position, road speed limit and used apps are
shown on the phone. When the car unit (ESP32) is near, the app also sends it this data over Bluetooth (BLE).

Version 1.3.2, 25 December 2026. What changed: see "Changes" at the end.

## Phone use while driving

While the car moves faster than 10 km/h (GPS speed), the app checks which app is in front:

| Fine | Not allowed: warning + report |
|---|---|
| maps and navigation (Google Maps, Waze...), Android Auto, phone calls, music | chat (WhatsApp, Messenger, Telegram, SMS, e-mail), social media (Facebook, Instagram, TikTok...), video, games, internet, every other app |

- After 3 seconds the driver gets a sound, a vibration and "Put the phone away", again every 20 seconds.
- Each use goes into the log on the phone: app, kind, time, seconds, highest speed, place. It is kept for 30 days.
- **Open the report** shows today, 7 or 30 days: what was not allowed, what was fine, the drives, and *when monitoring was on*. **Send the report** sends it as text with WhatsApp, e-mail or any other app.
- Standing at a traffic light or parked does not count. The limits (10 km/h, 3 s) are the same as on the Smart Fleet server.
- **Choose the allowed apps** is for an app that the driver needs for work, or one that must not be used. The report always names these changes.

What it cannot do: tell a driver from a passenger; see a reply that is typed in a notification without opening the app; know
whether a call is hands-free; send the report by itself (somebody presses Send; it is not connected to the server yet).

## What is implemented

- Runtime location and Android 12+ BLE permission flow.
- Explicit Usage Access settings handoff.
- Start/Stop foreground service (`location|connectedDevice`).
- BLE scan filtered by the Smart Fleet service UUID and exact assigned name `SmartFleet-<car number>`.
- MTU request (517) and service discovery. The app only sends: it does not read LIVE/EVENT and does not write DRIVER.
- GPS location updates at 1 second from Start until Stop, shown on the screen. They are sent only while connected to the car unit; fixes worse than 25 m are shown but not sent.
- Road name and posted speed limit from OpenStreetMap through the public Valhalla service (needs internet, no key).
- App-use tracking from Start until Stop. The list on the screen shows the GPS speed at that time. Apps are judged only while the car moves (see above).
- Foreground application session tracking using `UsageStatsManager`/`UsageEvents`; sends APP_OPEN, APP_ACTIVE (every 5 s), APP_CLOSED with the duration, NO_APP_OPEN, PHONE_OPENED and PHONE_CLOSED, and PHONE_USE for each use that is not allowed while driving.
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

Unit tests (they run on a PC, no phone needed): `gradle :app:testDebugUnitTest`

Without Android Studio: push to GitHub. The workflow `Build Smart Fleet debug APK` builds the APK and offers it
as the artifact `smartfleet-driver-debug-apk`. From 1.3.1 on, builds of the same fork keep the same test signature, so an update installs over the old app. An app from another fork, or 1.3.0 and older, must be uninstalled first (this also deletes its driving log).

The workflow also installs the APK on a virtual Android 14 phone, plays a drive with invented GPS (`tools/phone_test.py`) and
publishes the screenshots as the release `phone-test`. The app is published only when this test passes.

Download of the newest version: https://github.com/george-ashraf-88/SmartFleetAndroid/releases/latest/download/SmartFleet-Driver.apk

## First phone setup

1. Install the debug APK on a physical Android phone (not an emulator).
2. Enter the car number exactly as configured in the ESP32 firmware (bench firmware defaults to `NU-001`).
3. Tap **Grant location and Bluetooth permissions**.
4. Tap **Enable Usage Access** and enable Smart Fleet Driver in Android Settings.
5. Turn on the switches you want and tap **Start sharing**.
6. Keep the foreground notification visible. Tracking stops when Stop is pressed or the service is stopped.

Location and app-usage collection are not started until the user presses Start, and stop with Stop. The car unit is not needed. For the speed limit, the last positions (up to 12) are sent to the public Valhalla service.

## BLE protocol extension

Existing UUIDs and JSON fields are retained from `BLE_PROTOCOL.md`. The added characteristic is:

- `PHONE_USAGE`: `6e3c0007-8b7a-4c1d-9f2e-5a3b1c0d5f01`
- Properties: Write + Write Without Response
- Direction: Android phone -> ESP32-C6
- Payload: one UTF-8 JSON object per write, e.g.

```json
{"car":"NU-001","type":"APP_CLOSED","t":1765212363,"kind":"app","app":"com.whatsapp","label":"WhatsApp","category":"social","dur":18,"start":1765212345,"lat":30.010512,"lon":30.986712}
```

The payload is normally well below the negotiated MTU. The ESP32 should validate the JSON, retain the original event timestamp, and handle writes only after the GATT connection is established.

## ESP32 bench test firmware

`firmware/esp32c6_smartfleet_ble/` contains a PlatformIO Arduino sketch using NimBLE-Arduino 2.x. It exposes all six original characteristics plus PHONE_USAGE. It prints received GPS, DRIVER, and PHONE_USAGE JSON to Serial Monitor.

**This is a bench-test peripheral, not a replacement for the existing vehicle firmware.** It simulates LIVE state: type `DRIVE` or `PARK` in the serial monitor. `DRIVE` publishes 25 km/h so app-use monitoring can be tested. Type `CRASH` to emit a sample crash event. Before using the car's actual firmware, merge the new PHONE_USAGE characteristic and its write callback into the existing firmware while preserving OBD, GPS, and safety logic. The original ESP32 firmware source was not included with the two Android protocol documents, so a safe in-place patch of that firmware cannot be produced from those documents alone.

## Test sequence

1. Flash the bench sketch to the ESP32-C6; set `CAR_NUMBER` to the car number entered in the app.
2. Open Serial Monitor at 115200 baud.
3. Install and start the Android app; wait for **Connected** on its first card.
4. The ESP32 prints phone GPS JSON approximately once per second (when fix accuracy is <=25 m).
5. Open an app (e.g. WhatsApp) for a few seconds, then switch away. The ESP32 should print `APP_OPEN` and then `APP_CLOSED` with its duration.
6. `DRIVE`, `PARK` and `CRASH` in the sketch are for a later app that reads LIVE and EVENT; this version ignores them.

## Known limitations / pre-field-test work

- This is a local BLE demo; server sign-in, server policy refresh, and account-to-car authorization are not implemented in this standalone app.
- Sign-in, driver identity, assigned cars, trips, score, crash screen and warnings from the car are not part of this version (see `docs/ANDROID_APP_GUIDE.md`).
- The production car unit accepts GPS (`0003`) from this app. It does not know `0007` (app use) and `0008` (road) yet, so these two are then shown on the phone only.

## Changes

### 1.3.2

**Choose the allowed apps** (report page): every app on the phone with a switch, to allow it or to forbid it while driving. The report
names every change. The phone also tells the car unit whether it allowed the open app (`ok`), so the dashboard's own list still counts.

### 1.3.1

**Test mode (car standing)**, a button on the card "Phone use while driving": the app then warns, vibrates and reports as if the car
were moving, also at 0 km/h and without GPS. It ends with the button or with Stop. These uses are counted like real ones (0 km/h).
The name typed in the app is sent with the app use, so the dashboard shows it. The privacy text now says that the company sees the open app on its dashboard. The normal limit stays 10 km/h.

### 1.3.0

New: phone use while driving is judged, warned about and reported (see the top); report page; driver name; automatic test on a
virtual phone. The switch "App usage" now also needs the location permission, to know whether the car moves. New BLE message
`PHONE_USE` with the fields of the server's event; the other messages did not change.

### 1.2.0

**Works without the car unit.** Position, speed, road limit and used apps are shown on the new card "ON THIS PHONE" and on the road card.
In 1.1.0 nothing was shown until an ESP32 was connected.

**Fixed:**

| Problem in 1.1.0 | Now |
|---|---|
| The screen said "Connected" on a new install and after the link was lost | the real link state is shown, with a coloured dot |
| An app session ended as soon as another screen of the same app opened (WhatsApp list to chat) | the session lasts until the app is really left |
| Quick app switches were reported twice | once |
| Connecting late sent all old app events at once | only new events are sent |
| Android 14: possible crash when a permission was taken back or Android restarted the service | it takes what is allowed or ends with a reason |
| Changing the car number while connected kept the old car | it disconnects and searches for the new one |
| One lost BLE answer could block all sending | the queue goes on after 5 s, keeps only the newest position and never grows without limit |
| A unit that does not answer blocked the search | given up after 20 s |
| The remembered speed limit could belong to a neighbouring road, and was shown as stale | remembered per place (11 m) and direction, and counted as current |
| No internet: a new request every few seconds | a pause of 30 s |
| Android 11 and older: the ESP32 was never found when only app usage was on | the app asks for the location permission that Android needs for this |
| Texts still named HERE maps | corrected |

**New:** Stop button in the notification, tap on the notification opens the app, unit tests (`app/src/test`).

The BLE UUIDs, the message types and fields, and the five-byte road packet did not change.
