package com.smartfleet.driver.here

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import kotlin.math.roundToInt

data class HereRoadResult(
    val speedLimitKmh: Int,
    val source: String,
    val speedLimitType: String?,
    val segmentRef: String?,
    val roadName: String?,
    val functionalClass: Int?,
    val roadType: String?
)

/**
 * HERE Map Attributes API client for the APPLICABLE_SPEED_LIMIT layer.
 * The API key is injected at build time and must never be committed to source control.
 */
class HereSpeedLimitClient(private val apiKey: String) {
    val isConfigured: Boolean get() = apiKey.isNotBlank()

    suspend fun resolveApplicableSpeedLimit(
        points: List<GeoPoint>,
        departure: Instant = Instant.now()
    ): HereRoadResult? = withContext(Dispatchers.IO) {
        if (!isConfigured || points.size < 2) return@withContext null

        val polyline = encodeFlexiblePolyline(points.takeLast(12))
        val params = listOf(
            "attributes" to "APPLICABLE_SPEED_LIMIT(*),ROAD_GEOM_FCn(NAME),LINK_ATTRIBUTE_FCn(FUNCTIONAL_CLASS,URBAN)",
            "transportMode" to "car",
            "vehicleWeightClass" to "2000",
            "commercial" to "0",
            "departure" to departure.toString(),
            "flexiblePolyline" to polyline,
            "apiKey" to apiKey
        )
        val query = params.joinToString("&") { pair ->
            pair.first + "=" + URLEncoder.encode(pair.second, Charsets.UTF_8.name())
        }

        val connection = (URL("https://smap.hereapi.com/v8/maps/attributes/path?" + query)
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Accept", "application/json")
        }

        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299 || body.isBlank()) return@withContext null

            val root = JSONObject(body)
            val segments = root.optJSONArray("segments") ?: return@withContext null
            for (index in 0 until segments.length()) {
                val segment = segments.optJSONObject(index) ?: continue
                val attributes = segment.optJSONObject("attributes") ?: continue
                val limits = attributes.optJSONArray("APPLICABLE_SPEED_LIMIT") ?: continue
                for (limitIndex in 0 until limits.length()) {
                    val limit = limits.optJSONObject(limitIndex) ?: continue
                    val raw = limit.optString("APPLICABLE_SPEED_LIMIT", "")
                    val value = raw.toDoubleOrNull() ?: continue
                    val unit = limit.optString("SPEED_LIMIT_UNIT", "K")
                    val kmh = when (unit.uppercase()) {
                        "K" -> value
                        "M" -> value * 1.609344
                        else -> continue
                    }.roundToInt()
                    if (kmh > 0) {
                        val roadName = attributes.optJSONArray("ROAD_GEOM_FCn")
                            ?.optJSONObject(0)?.optString("NAME")?.takeIf { it.isNotBlank() }
                        val link = attributes.optJSONArray("LINK_ATTRIBUTE_FCn")?.optJSONObject(0)
                        val functionalClass = link?.optString("FUNCTIONAL_CLASS")?.toIntOrNull()
                        val roadType = when (functionalClass) {
                            1 -> "Highway / major road"
                            2 -> "Primary arterial"
                            3 -> "Secondary arterial"
                            4 -> "Urban / collector road"
                            5 -> "Local / residential road"
                            else -> null
                        }
                        return@withContext HereRoadResult(
                            speedLimitKmh = kmh,
                            source = limit.optString("SOURCE", "HERE"),
                            speedLimitType = limit.optString("SPEED_LIMIT_TYPE").takeIf { it.isNotBlank() },
                            segmentRef = segment.optString("segmentRef").takeIf { it.isNotBlank() },
                            roadName = roadName,
                            functionalClass = functionalClass,
                            roadType = roadType
                        )
                    }
                }
            }
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun encodeFlexiblePolyline(points: List<GeoPoint>): String {
        require(points.size >= 2) { "At least two points are required" }
        val output = StringBuilder()
        encodeUnsigned(1, output) // Flexible Polyline format version.
        encodeUnsigned(5, output) // Latitude/longitude precision.
        encodeUnsigned(0, output) // No third dimension.
        encodeUnsigned(0, output) // Third-dimension precision.

        var previousLat = 0L
        var previousLon = 0L
        points.forEach { point ->
            val lat = (point.latitude * 100_000.0).roundToInt().toLong()
            val lon = (point.longitude * 100_000.0).roundToInt().toLong()
            encodeSigned(lat - previousLat, output)
            encodeSigned(lon - previousLon, output)
            previousLat = lat
            previousLon = lon
        }
        return output.toString()
    }

    private fun encodeSigned(value: Long, output: StringBuilder) {
        val transformed = if (value < 0) ((-value) shl 1) - 1 else value shl 1
        encodeUnsigned(transformed, output)
    }

    private fun encodeUnsigned(value: Long, output: StringBuilder) {
        var remaining = value
        while (remaining > 0x1f) {
            output.append((((remaining and 0x1f) or 0x20).toInt() + 63).toChar())
            remaining = remaining shr 5
        }
        output.append((remaining.toInt() + 63).toChar())
    }
}

data class GeoPoint(val latitude: Double, val longitude: Double)
