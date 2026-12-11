package com.smartfleet.driver.ble

import java.util.UUID

object BleProtocol {
    val SERVICE: UUID = UUID.fromString("6e3c0001-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    val LIVE: UUID = UUID.fromString("6e3c0002-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    val GPS: UUID = UUID.fromString("6e3c0003-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    val DRIVER: UUID = UUID.fromString("6e3c0004-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    val EVENT: UUID = UUID.fromString("6e3c0005-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    val INFO: UUID = UUID.fromString("6e3c0006-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    // Protocol extension agreed for phone-to-car app usage events.
    val PHONE_USAGE: UUID = UUID.fromString("6e3c0007-8b7a-4c1d-9f2e-5a3b1c0d5f01")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}
