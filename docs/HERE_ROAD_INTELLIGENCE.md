# HERE Road Intelligence Prototype

This document describes the first Android-to-ESP32 implementation of the HERE integration note.

## Implemented in the Android app

- HERE Map Attributes API v8 path lookup using the \`APPLICABLE_SPEED_LIMIT\` layer.
- The same path request asks for road geometry name and link functional class.
- Flexible Polyline v1 encoding is generated from the recent phone GPS trace.
- Lookups require an accurate GPS fix (25 m or better), at least 35 m of movement or a 45-degree heading change, and a 4-second minimum cooldown.
- Recent approximate coordinate cells are cached for 10 minutes to avoid repeated lookups caused by GPS jitter.
- A lookup result is marked stale after 30 seconds without a fresh result.
- The app dashboard shows speed limit, road name, road class, and stale state.
- HERE lookup is independently enabled by the "HERE road intelligence" switch. GPS permission is required. The GPS-sharing switch can remain off; then coordinates are used only for HERE and are not sent through the GPS characteristic.

## HERE API key configuration

Do not put the HERE API key in source code.

For a local build, add this to the project's untracked \`local.properties\` or pass a Gradle property:

\`\`\`properties
HERE_API_KEY=YOUR_HERE_API_KEY
\`\`\`

For GitHub Actions, add a repository Actions secret named \`HERE_API_KEY\`. The workflow passes it to Gradle at build time. With no key, the APK still builds, but the road-intelligence switch remains disabled.

The app uses:

\`https://smap.hereapi.com/v8/maps/attributes/path\`

Requested attributes:
- \`APPLICABLE_SPEED_LIMIT(*)\`
- \`ROAD_GEOM_FCn(NAME)\`
- \`LINK_ATTRIBUTE_FCn(FUNCTIONAL_CLASS,URBAN)\`

The implementation uses vehicle type \`car\`, weight class 2000 kg, and non-commercial defaults. Confirm these defaults match the actual fleet vehicle policy before production use.

## Prototype BLE road-context characteristic

The README specifies a five-byte payload but does not specify the production ESP32-C6 GATT UUID. For the current DevKit V1 bench firmware only, this repository assigns the following prototype characteristic UUID:

\`6e3c0008-8b7a-4c1d-9f2e-5a3b1c0d5f01\`

The service UUID remains:

\`6e3c0001-8b7a-4c1d-9f2e-5a3b1c0d5f01\`

### Payload layout

| Byte | Field | Encoding |
|---|---|---|
| 0-1 | \`active_speed_limit_kmh\` | uint16 little-endian; 0 means unknown/fallback |
| 2 | \`limit_source\` | 0 fallback, 1 HERE, 2 admin zone |
| 3 | \`zone_flags\` | bit 0 restricted zone, bit 1 overspeed warning, bit 2 stale |
| 4 | \`sequence_id\` | uint8 rolling counter |

The app sends this packet every 2.5 seconds while HERE road intelligence and BLE are active, and immediately after a successful lookup. The prototype bench firmware prints decoded values to Serial Monitor.

The production ESP32-C6 firmware must expose the same UUID and byte layout or the Android UUID must be changed to match the C6 GATT server. The current prototype UUID is not claimed to be the existing production C6 UUID.

## Not yet connected

The uploaded README does not specify:
- Raspberry Pi base URL, authentication, or JSON schema for admin speed zones and no-go geofences.
- The ESP32-C6 production service/characteristic UUIDs and its existing firmware packet handler.
- The fleet vehicle attributes if the vehicle is not a standard non-commercial car.

Therefore this prototype currently has no admin-zone feed; \`in_restricted_zone\` remains false and the admin-zone priority level is not active. HERE speed limits are advisory and must not replace deterministic ECU/edge safety rules.

## Verification notes

- GitHub Actions compilation verifies Android source and resource compilation only.
- Live HERE responses require a valid \`HERE_API_KEY\`, network access, and API entitlement for the selected HERE service.
- Real road matching, map coverage, speed-limit correctness, and the C6 production BLE link must be tested on the target vehicle and hardware.
