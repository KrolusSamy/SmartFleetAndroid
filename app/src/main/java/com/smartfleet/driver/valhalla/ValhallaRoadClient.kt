package com.smartfleet.driver.valhalla

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

data class GeoPoint(val latitude: Double, val longitude: Double)

data class ValhallaRoadResult(
    /** Posted OSM maxspeed in km/h; null means no posted limit is mapped for this edge. */
    val speedLimitKmh: Int?,
    val roadName: String?,
    val roadClass: String?,
    val osmWayId: Long?
)

/**
 * Map-matches a short phone GPS trace with Valhalla and returns the latest matched edge.
 * Only edge.speed_limit is a posted limit; edge.speed can be inferred from road class.
 */
class ValhallaRoadClient(private val baseUrl: String = PUBLIC_VALHALLA_BASE_URL) {
    suspend fun matchLatestRoad(points: List<GeoPoint>): ValhallaRoadResult? =
        withContext(Dispatchers.IO) {
            val trace = points.takeLast(MAX_TRACE_POINTS)
            if (trace.size < 2) return@withContext null
            val shape = JSONArray().apply {
                trace.forEach { put(JSONObject().put("lat", it.latitude).put("lon", it.longitude)) }
            }
            val filters = JSONObject().put("action", "include")
                .put("attributes", JSONArray().put("edge.names").put("edge.speed_limit")
                    .put("edge.road_class").put("edge.way_id"))
            val payload = JSONObject().put("shape", shape).put("costing", "auto")
                .put("shape_match", "map_snap")
                .put("trace_options", JSONObject().put("gps_accuracy", 15)
                    .put("search_radius", 50).put("breakage_distance", 200))
                .put("filters", filters).put("units", "kilometers")
                .toString().toByteArray(Charsets.UTF_8)

            val connection = (URL(baseUrl.trimEnd('/') + "/trace_attributes")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-Client-Id", "SmartFleetAndroid")
                setRequestProperty("User-Agent", "SmartFleetAndroid/1.3")
                setFixedLengthStreamingMode(payload.size)
            }
            try {
                connection.outputStream.use { it.write(payload) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                // 429 and 5xx: the free service is busy. The other errors mean that no road was found for this trace.
                if (status == 429 || status >= 500) throw java.io.IOException("road service busy ($status)")
                if (status !in 200..299 || body.isBlank()) return@withContext null
                val edges = JSONObject(body).optJSONArray("edges") ?: return@withContext null
                if (edges.length() == 0) return@withContext null
                val edge = edges.optJSONObject(edges.length() - 1) ?: return@withContext null
                val rawLimit = edge.opt("speed_limit")
                val rawNumber = when (rawLimit) {
                    is Number -> rawLimit.toDouble()
                    is String -> rawLimit.toDoubleOrNull()
                    else -> null
                }
                val limit = rawNumber?.takeIf { it.isFinite() && it > 0.0 && it < 1000.0 }?.roundToInt()
                val names = edge.optJSONArray("names")
                val name = names?.let { array ->
                    (0 until array.length()).asSequence().map { array.optString(it).trim() }
                        .firstOrNull { it.isNotBlank() }
                }
                val rawClass = edge.optString("road_class").takeIf { it.isNotBlank() }
                val roadClass = rawClass?.let(::humanRoadClass)
                val wayId = edge.optLong("way_id", 0L).takeIf { it > 0L }
                ValhallaRoadResult(limit, name, roadClass, wayId)
            } finally {
                connection.disconnect()
            }
        }

    private fun humanRoadClass(value: String): String = when (value.lowercase()) {
        "motorway" -> "Motorway"
        "trunk" -> "Trunk road"
        "primary" -> "Primary road"
        "secondary" -> "Secondary road"
        "tertiary" -> "Tertiary road"
        "unclassified" -> "Unclassified road"
        "residential" -> "Residential road"
        "service_other" -> "Service road"
        else -> value.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    companion object {
        const val PUBLIC_VALHALLA_BASE_URL = "https://valhalla1.openstreetmap.de"
        private const val MAX_TRACE_POINTS = 12
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 8_000
    }
}
