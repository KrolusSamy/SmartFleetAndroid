package com.smartfleet.driver.valhalla

import com.smartfleet.driver.ble.RoadContextPacket
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Decides when the road has to be looked up and what the current road result is worth.
 * No Android classes and no network here, so it can be tested on a PC: see app/src/test.
 */
class RoadTracker {
    sealed interface Step {
        /** Nothing to do for this fix. */
        data object Wait : Step
        /** The same place was looked up a short time ago; [result] is current again. */
        data class Known(val result: ValhallaRoadResult) : Step
        /** Ask the road service, then call [onResult] or [onFailure]. */
        data class Lookup(val points: List<GeoPoint>, val key: String) : Step
    }

    var result: ValhallaRoadResult? = null
        private set
    private var resultAt = 0L
    private val trace = mutableListOf<GeoPoint>()
    private val cache = linkedMapOf<String, Pair<ValhallaRoadResult, Long>>()
    private var lookupPoint: GeoPoint? = null
    private var lookupBearing: Float? = null
    private var nextLookupAt = 0L
    private var inFlight = false
    private var sequence = 0

    /** A good GPS fix. [bearing] in degrees, or null when the phone does not know it (standing still). */
    fun onFix(point: GeoPoint, bearing: Float?, now: Long): Step {
        val previous = trace.lastOrNull()
        if (previous == null || distanceMeters(previous, point) >= TRACE_STEP_METERS) {
            trace += point
            if (trace.size > TRACE_POINTS) trace.removeAt(0)
        }
        if (inFlight || trace.size < 2 || now < nextLookupAt) return Step.Wait

        val moved = distanceMeters(lookupPoint ?: trace.first(), point)
        val lastBearing = lookupBearing
        val turned = bearing != null && lastBearing != null && headingDifference(bearing, lastBearing) >= TURN_DEGREES
        if (moved < LOOKUP_METERS && !turned) return Step.Wait

        lookupPoint = point
        lookupBearing = bearing
        nextLookupAt = now + LOOKUP_COOLDOWN_MS

        val key = cacheKey(point, bearing)
        val cached = cache[key]
        if (cached != null && now - cached.second <= CACHE_TTL_MS) {
            result = cached.first
            resultAt = now
            return Step.Known(cached.first)
        }
        inFlight = true
        return Step.Lookup(trace.toList(), key)
    }

    /** The service answered. null = no road found here; the last road is kept and becomes stale by itself. */
    fun onResult(key: String, found: ValhallaRoadResult?, now: Long) {
        inFlight = false
        if (found == null) return
        result = found
        resultAt = now
        cache.remove(key)
        cache[key] = found to now
        while (cache.size > CACHE_ENTRIES) cache.remove(cache.keys.first())
    }

    /** No internet, or the service is busy: leave it alone for a while instead of asking every few seconds. */
    fun onFailure(now: Long) {
        inFlight = false
        nextLookupAt = now + FAILURE_PAUSE_MS
        lookupPoint = null
    }

    fun isStale(now: Long): Boolean = result == null || now - resultAt > STALE_AFTER_MS

    /** The next five-byte packet for the ESP32. [speedKmh]: phone GPS speed, or null when it is not known. */
    fun nextPacket(speedKmh: Float?, now: Long): RoadContextPacket {
        val limit = result?.speedLimitKmh
        val packet = RoadContextPacket(
            speedLimitKmh = limit ?: 0,
            limitSource = if (limit != null) 1 else 0,          // 1 = OSM posted maxspeed; 0 = unknown
            inRestrictedZone = false,
            overspeedWarning = limit != null && speedKmh != null && speedKmh > limit,
            staleData = isStale(now),
            sequenceId = sequence
        )
        sequence = (sequence + 1) and 0xFF
        return packet
    }

    /** About 11 m and 45 degrees, so that a parallel or crossing road never gets the limit of its neighbour. */
    private fun cacheKey(point: GeoPoint, bearing: Float?): String {
        val direction = if (bearing == null) "-" else (((bearing % 360f + 360f) % 360f) / 45f).toInt().toString()
        return String.format(java.util.Locale.US, "%.4f,%.4f,%s", point.latitude, point.longitude, direction)
    }

    companion object {
        const val STALE_AFTER_MS = 30_000L
        const val FAILURE_PAUSE_MS = 30_000L
        private const val TRACE_STEP_METERS = 8.0
        private const val TRACE_POINTS = 12
        private const val LOOKUP_METERS = 35.0
        private const val TURN_DEGREES = 45f
        private const val LOOKUP_COOLDOWN_MS = 4_000L
        private const val CACHE_TTL_MS = 10 * 60 * 1_000L
        private const val CACHE_ENTRIES = 64

        fun headingDifference(a: Float, b: Float): Float {
            val difference = abs(a - b) % 360f
            return min(difference, 360f - difference)
        }

        fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val h = sin((lat2 - lat1) / 2).pow(2) +
                cos(lat1) * cos(lat2) * sin(Math.toRadians(b.longitude - a.longitude) / 2).pow(2)
            return 2 * 6_371_000.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }
    }
}
