package com.smartfleet.driver.gps

import android.location.Location
import kotlin.math.pow
import kotlin.math.roundToLong
import org.json.JSONObject

object GpsPayload {
    fun from(location: Location): ByteArray {
        val json = JSONObject()
            .put("lat", rounded(location.latitude, 6))
            .put("lon", rounded(location.longitude, 6))
            .put("acc", rounded(location.accuracy.toDouble(), 1))
            .put("t", location.time / 1000L)
        if (location.hasSpeed()) json.put("spd", rounded(location.speed * 3.6, 1))
        if (location.hasBearing()) json.put("crs", rounded(location.bearing.toDouble(), 1))
        if (location.hasAltitude()) json.put("alt", rounded(location.altitude, 1))
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    /** Six digits are 0.1 m. Shorter messages matter: the car unit refuses writes longer than 223 bytes. */
    fun rounded(value: Double, digits: Int): Double {
        val factor = 10.0.pow(digits)
        return (value * factor).roundToLong() / factor
    }
}
