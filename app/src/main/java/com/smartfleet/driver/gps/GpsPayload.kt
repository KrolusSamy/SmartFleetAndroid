package com.smartfleet.driver.gps

import android.location.Location
import org.json.JSONObject

object GpsPayload {
    fun from(location: Location): ByteArray {
        val json = JSONObject()
            .put("lat", location.latitude)
            .put("lon", location.longitude)
            .put("acc", location.accuracy.toDouble())
            .put("t", location.time / 1000L)
        if (location.hasSpeed()) json.put("spd", location.speed * 3.6)
        if (location.hasBearing()) json.put("crs", location.bearing.toDouble())
        if (location.hasAltitude()) json.put("alt", location.altitude)
        return json.toString().toByteArray(Charsets.UTF_8)
    }
}
