# OpenStreetMap + Valhalla Road Intelligence

SmartFleet uses OpenStreetMap road data and Valhalla's `trace_attributes` map-matching API. No HERE account or API key is required for this prototype.

## Android implementation

- Fused Location Provider supplies the recent phone GPS trace.
- Up to 12 accurate points are retained; a point is added after about 8 metres of movement.
- Lookup starts after at least 35 metres of movement or a 45-degree heading change, with a 4-second minimum cooldown.
- Results are cached for 10 minutes per place (about 11 m) and direction (maximum 64 entries).
- When the service cannot be reached or is busy, the app waits 30 seconds before it asks again.
- Since 1.2.0 the lookup also runs without the ESP32; the rules are in `RoadTracker.kt` and tested in `RoadTrackerTest.kt`.
- Previous results become stale after 30 seconds without a fresh response.
- Requested attributes: `edge.names`, `edge.speed_limit`, `edge.road_class`, and `edge.way_id`.
- **Only `edge.speed_limit` is treated as a posted speed limit.** The app never substitutes `edge.speed`, which Valhalla may derive from road class/defaults when posted maxspeed is absent.
- When OSM has no mapped posted limit, SmartFleet sends an unknown limit (0).
- Road lookup is independent of the GPS-sharing switch. If GPS sharing is OFF, coordinates are used internally and are not sent through the GPS BLE characteristic.

## Public Valhalla endpoint (prototype)

`POST https://valhalla1.openstreetmap.de/trace_attributes`

The client includes `X-Client-Id: SmartFleetAndroid`. The FOSSGIS demo server is subject to fair-use policy/rate limits and has no SLA. Valhalla maintainers ask application publishers to notify them via GitHub Discussions and identify requests with an `X-Client-Id`. This is for low-volume evaluation, not a production availability guarantee.

For production, self-host Valhalla or arrange an appropriate hosted service. Software is open-source, but compute, storage, map updates, uptime and operations can still cost money.

## OSM coverage and attribution

A posted speed limit is available only where OSM data contains a `maxspeed` tag and the Valhalla tiles include it. Coverage varies across roads and regions, including Egypt. Missing data is shown as unknown, never inferred from road class.

Attribution: **© OpenStreetMap contributors**. Data is under the Open Database License (ODbL): https://www.openstreetmap.org/copyright.

## Five-byte BLE packet

| Byte | Field | Encoding |
|---|---|---|
| 0-1 | `active_speed_limit_kmh` | uint16 little-endian; 0 means unknown |
| 2 | `limit_source` | 0 unknown, 1 OSM posted maxspeed, 2 admin zone (not integrated) |
| 3 | `flags` | bit 0 restricted zone, bit 1 overspeed warning, bit 2 stale |
| 4 | `sequence_id` | uint8 rolling counter |

Sent every 2.5 seconds while road lookup is on and the ESP32 is connected, and immediately after a lookup. DevKit V1 firmware decodes the packet. Prototype road-context UUID: `6e3c0008-8b7a-4c1d-9f2e-5a3b1c0d5f01`; not confirmed as production ESP32-C6 UUID.

## Not integrated / not verified

- Raspberry Pi admin speed zones and no-go geofences are not connected; `in_restricted_zone` remains false.
- Production ESP32-C6 UUID and firmware packet handler are not confirmed.
- Egypt road coverage and live matching need field testing.
- Phone GPS speed is advisory only, not vehicle/OBD speed.
- CI verifies compilation and APK packaging; it does not prove live Valhalla availability or speed-limit coverage.
