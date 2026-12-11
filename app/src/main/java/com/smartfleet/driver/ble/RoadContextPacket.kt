package com.smartfleet.driver.ble

/**
 * Five-byte Android -> ESP32 road-context packet from the OpenStreetMap/Valhalla road-intelligence contract.
 *
 * byte 0..1: active speed limit in km/h, uint16 little-endian (0 = unknown (no mapped posted limit))
 * byte 2:    limit source (0 = unknown, 1 = OSM posted maxspeed, 2 = admin zone)
 * byte 3:    flags bit0 restricted, bit1 overspeed, bit2 stale
 * byte 4:    rolling sequence number, 0..255
 */
data class RoadContextPacket(
    val speedLimitKmh: Int,
    val limitSource: Int,
    val inRestrictedZone: Boolean = false,
    val overspeedWarning: Boolean = false,
    val staleData: Boolean = false,
    val sequenceId: Int
) {
    fun toByteArray(): ByteArray {
        val limit = speedLimitKmh.coerceIn(0, 65_535)
        val flags = (if (inRestrictedZone) 0x01 else 0) or
            (if (overspeedWarning) 0x02 else 0) or
            (if (staleData) 0x04 else 0)
        return byteArrayOf(
            (limit and 0xFF).toByte(),
            ((limit ushr 8) and 0xFF).toByte(),
            limitSource.coerceIn(0, 255).toByte(),
            flags.toByte(),
            (sequenceId and 0xFF).toByte()
        )
    }
}
