# ESP32-C6 PHONE_USAGE extension

Add the characteristic below to the existing SmartFleet GATT service:

- UUID: `6e3c0007-8b7a-4c1d-9f2e-5a3b1c0d5f01`
- Properties: `WRITE | WRITE_NR`
- Direction: phone -> ESP32
- Format: UTF-8 JSON object, one event per write.

Do not replace the existing service or existing GPS/DRIVER/LIVE/EVENT/INFO characteristics. In the vehicle firmware's characteristic write callback, route writes for UUID `0007` to the phone-use event handler. Validate length and JSON before consuming. The phone's event fields are `car`, `type`, `kind`, `app`, `label`, `category`, `dur`, `t`, and optional `spd`, `lat`, `lon`.

The standalone `src.ino` in this directory is a bench-test implementation. It simulates DRIVE/PARK and prints received messages; it is not the production car firmware.
