# Android app: what to build (for the phone team)

The phone is the **driver's** device. The admin uses the website, which also works in a phone browser.
Start from the existing v1 app (Kotlin, token sign-in) or a new Kotlin project. The server API is the same
style as in v1. Read this together with [BLE_PROTOCOL.md](BLE_PROTOCOL.md).

## 1. How the app fits with the car unit (ESP32-C6) and the server

```
 car unit (ESP32-C6) --BLE--> driver's phone --internet--> server (Raspberry Pi / Tailscale address)
   - knows the car is moving    - sends its GPS to the unit      - driver account, score, events
     (engine speed from OBD)    - says who is driving            - allowed-apps policy
   - LIVE every 1 s: st, spd,   - shows warnings and crash help  - speed limit of the road
     warn, crash                - watches phone use while moving   (automatic, OpenStreetMap)
```

- **The car unit is the judge of "driving".** The app treats the car as moving when the BLE LIVE message
  says `st` = `DRIVE` and `spd` is at least `minSpeed` from the policy (default 10 km/h). The engine's speed
  is better than the phone's GPS indoors, in tunnels and at walking pace. If BLE is lost, the app falls back
  to its own GPS speed above 15 km/h for at most 2 minutes, then stops checking.
- **BLE in range means the phone is in the car.** BLE reaches about 10–30 m, so a connected phone is
  physically with the car. That is what makes the phone checks fair: they only run while connected.
- **Phone events go to the server, not to the unit.** `POST /api/phone/events` uses the phone's own
  internet. If there is no internet, keep the events in a small local queue (Room / SQLite) and send them
  later with their original time `t`.

## 2. Screens, in order of priority

| # | Screen | What it shows / does | Needs |
|---|---|---|---|
| 1 | **Sign in / create account** | `POST /api/token {email,password,label:"android"}`; keep the token and send `Authorization: Bearer <token>` on every call | server |
| 2 | **Home** | my cars, my last trips, my score (`GET /api/my`); request a car with `POST /api/requests {carNumber, note}` | server |
| 3 | **GPS screen with Start / Stop button** | see section 3 | phone GPS + BLE |
| 4 | **Drive screen** (shown while driving) | big current speed, the road's speed limit (`car.limit` from `GET /api/cars/<n>/live` every 10 s when online), a colour band for `warn` = `SPEED` / `GEOFENCE` from LIVE plus a short sound. Nothing to read or tap while moving | BLE + server |
| 5 | **Crash screen** | from the BLE EVENT `CRASH` / `ROLLOVER`: full-screen "Are you OK?", a 30 s countdown and a big "Call 123" (Egypt ambulance) button | BLE |
| 6 | **My phone use** | the driver's own phone-use events (time, app, seconds, speed), the same list the admin sees (transparency): `GET /api/trips/<id>` events of type `PHONE_USE` | server |
| 7 | **Live car page** | a WebView of `https://<server>/car/<number>` after sign-in, or drawn from `GET /api/cars/<number>/live` | server |

Rules for a driver app: nothing that needs reading or tapping while the car moves, big text, Arabic and
English, and no location or phone checks when not connected to an assigned car (privacy).

## 3. The GPS screen (with the Start / Stop button)

| Item | Content |
|---|---|
| Big button | **Start sharing GPS** / **Stop sharing GPS**. Start begins the foreground service (section 4); Stop ends it, and then nothing is collected. The choice is remembered: if sharing was on, it starts again by itself when the assigned car is found |
| Car link | "Connected to NU-001" / "Searching for NU-001…" / "Not assigned to a car" |
| Phone GPS | latitude, longitude, accuracy (m), speed (km/h), heading, satellites used / in view (`GnssStatus`), age of the last fix |
| Sent to the car | "Last sent 0.8 s ago, 1 per second". A fix worse than 25 m is shown in grey, because the unit ignores it |
| Car's position source | `psrc` from LIVE: **GPS** = the car's own NEO-6M is in use, **PHONE** = this phone is being used, **DR** = dead reckoning (no GPS at all) |
| Small map | the phone's position (osmdroid, or Leaflet in a WebView with OpenStreetMap tiles) |

## 4. Background work (foreground service)

Android stops background apps, so everything runs in **one foreground service** with a notification
("Smart Fleet: connected to NU-001 – sharing GPS"). Its type is `location|connectedDevice`.

| Job | How | When |
|---|---|---|
| BLE link | scan with a filter on the service UUID, connect to `SmartFleet-<assigned car>`, request MTU 517, write DRIVER once, subscribe to LIVE and EVENT; when disconnected, scan again every 10 s | while sharing is on |
| GPS to the unit | `FusedLocationProviderClient` at 1 s, high accuracy, written to the GPS characteristic ("write without response") | while connected |
| Phone-use watch | section 5 | only while connected **and** the car is moving |
| Activity check | Activity Recognition Transition API: IN_VEHICLE / WALKING / ON_FOOT / STILL (section 6) | while sharing is on |
| Event queue | send to the server; keep and retry when offline | always |

## 5. Phone use while driving (with an allowed-apps filter)

At start, and every 30 minutes, the app reads the rules from the server:
`GET /api/phone/policy` → `{"allowedApps":["com.google.android.apps.maps","com.waze",…],"minSpeed":10,"minSeconds":3}`.
The admin edits them on the website (Settings → Driver phone rules).

Checks run only while the car is moving (section 1):

| What | How to detect it | Reported as | Not reported when |
|---|---|---|---|
| **App in front** | `UsageStatsManager.queryEvents()` every 2 s (`ACTIVITY_RESUMED` / `ACTIVITY_PAUSED`). Needs the "Usage access" permission, which the driver turns on once in Android Settings (show a screen explaining why) | one event per app session: `kind:"app"`, package, app name, category, seconds in front | the package is in `allowedApps` (**Google Maps, Waze, Android Auto…**); it is this Smart Fleet app; it is the launcher, a keyboard (IME) or System UI; it was in front less than `minSeconds` |
| **Screen unlocked** | `ACTION_USER_PRESENT` broadcast (registered in the service) | `kind:"unlock"` | the next app opened is an allowed navigation app (then nothing is sent) |
| **Hand-held call** | `TelephonyCallback.CallStateListener` (OFFHOOK) + is a Bluetooth headset / the car's hands-free connected (`AudioManager` communication device = Bluetooth SCO / car) | `kind:"call"`, `handsfree:0`, seconds | hands-free (`handsfree:1` is ignored by the server too) |

The app category comes from `ApplicationInfo.category` (Android 8+: `CATEGORY_SOCIAL`, `VIDEO`, `AUDIO`,
`MAPS`, `PRODUCTIVITY`…). `MAPS` apps can be treated as allowed even when not in the list.

**Example:** the driver opens WhatsApp at 52 km/h for 18 s, then goes back to Google Maps. The app sends
one event:

```json
{"car":"NU-001","type":"PHONE_USE","kind":"app","app":"com.whatsapp","label":"WhatsApp","category":"social",
 "dur":18,"t":1765212345,"lat":30.0105,"lon":30.9867,"spd":52}
```

The time in Google Maps is not reported. On the website it reads "Phone use while driving – used WhatsApp,
18 s, 52 km/h". It lowers the trip score (−4 per use, see the trip page).

**Privacy:** only the package name, the app's name and how long it was in front are sent. Never content,
messages, contacts or call numbers, and nothing at all when the car is not moving or the phone is not
connected to the car.

## 6. Activity checks (Activity Recognition)

| Situation | Rule | Result |
|---|---|---|
| Driver gets in | IN_VEHICLE enter while sharing is on | connect BLE straight away (faster than waiting for the 10 s scan) |
| Phone not with the car | BLE was lost while LIVE last said `DRIVE`, the server still shows the car moving (`GET /api/cars/<n>/live`, `state` = `DRIVE`), and the phone says WALKING / ON_FOOT / STILL for 2 minutes | `{"type":"PHONE_NOT_IN_CAR","activity":"WALKING",…}`: someone else may be driving the car |
| Driver gets out | WALKING after IN_VEHICLE exit and the car's ignition is off | stop the phone checks; keep BLE scanning only while sharing is on |

## 7. Server API used by the app

Base address: the Tailscale Funnel address (e.g. `https://smartfleet.tail882589.ts.net`) or the Pi's local
address. JSON both ways. Errors are `{"error": "text people can read"}` with 400 / 401 / 403 / 404 / 409.

| Call | Body / answer |
|---|---|
| `POST /api/token` | `{email, password, label}` → `{token, user}` |
| `DELETE /api/token` | sign out (Bearer) |
| `GET /api/me` / `POST /api/me` | `{user, company}` / `{name, phone}` |
| `POST /api/me/password` | `{current, new}` |
| `POST /api/register` | `{name, email, password}` (creates a driver; then call `/api/token`) |
| `GET /api/my` | `{cars:[…], trips:[…], score:{score, km, trips, harsh_brake, phone_use, …}, requests:[…]}` |
| `POST /api/requests` | `{carNumber, note}` |
| `GET /api/cars/<number>/live` | `{car:{…, state, spd, warn, limit:{limit, road, source}}, rec:{…}, track:[…], events:[…], health:{…}}` |
| `GET /api/trips?days=30` / `GET /api/trips/<id>` | the driver's own trips / `{trip, points[], events[], scoreRules}` |
| `GET /api/phone/policy` | `{allowedApps:[…], minSpeed, minSeconds}` |
| `POST /api/phone/events` | `PHONE_USE` (`kind`: `unlock` / `app` / `call`, `app`, `label`, `category`, `dur`, `handsfree`) or `PHONE_NOT_IN_CAR` (`activity`), plus `car, t, lat, lon, spd`. Answer `{ok, id, ignored}`: `ignored:true` = an allowed app or a hands-free call |

## 8. Android permissions

`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` (Android 12+), `ACCESS_FINE_LOCATION`, `FOREGROUND_SERVICE`,
`FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`,
`ACTIVITY_RECOGNITION`, `READ_PHONE_STATE` (call state only), `PACKAGE_USAGE_STATS` (special "Usage
access", granted by the driver in Settings), `INTERNET`.

`ACCESS_BACKGROUND_LOCATION` is not needed while the foreground service runs. Ask for each permission on
the screen that needs it, with one sentence saying why.

## 9. Testing

1. **BLE without the app:** nRF Connect (Android) or `system/tools/ble_phone_test.py` on a laptop (see
   [BLE_PROTOCOL.md](BLE_PROTOCOL.md)).
2. **Filter:** with the car (or the unit on the bench reporting `DRIVE`):
   - open Google Maps for 20 s → nothing on the website;
   - open WhatsApp for 10 s → one "used WhatsApp, 10 s" event;
   - unlock the phone, then stay on the home screen → one "screen unlocked" event.
3. **Policy:** add `com.whatsapp` to the allowed apps on the website, wait for the app to refresh (or
   restart it) → WhatsApp is no longer reported.
4. **Offline:** turn the phone's mobile data off, use an app while driving, turn data on → the event arrives
   with its original time.

## Lite tier (later)

In the Lite tier there is no Pi in the car. The phone would also upload the unit's data to `POST /api/ingest`
with the car's device key (from the car's QR code). This is not needed for the current demo: in the Plus
tier, the Pi uploads.
