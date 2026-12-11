package com.smartfleet.driver.ble

import java.util.UUID

/** Phone-to-ESP32 GATT endpoints only. No vehicle-to-phone characteristics are used. */
object BleProtocol {
    val SERVICE: UUID = UUID.fromString("6e3c0001-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    val GPS: UUID = UUID.fromString("6e3c0003-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    val PHONE_USAGE: UUID = UUID.fromString("6e3c0007-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    // Project-assigned prototype UUID; the production ESP32-C6 firmware must expose the same UUID.
    val ROAD_CONTEXT: UUID = UUID.fromString("6e3c0008-8b7a-4c1d-9f2e-5a3b1c0d5f01")
}
