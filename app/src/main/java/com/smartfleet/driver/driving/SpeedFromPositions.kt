package com.smartfleet.driver.driving

import com.smartfleet.driver.valhalla.GeoPoint
import com.smartfleet.driver.valhalla.RoadTracker

/**
 * Some phones send positions without a speed. Then the speed is the way of the last seconds divided by the time.
 * A phone that lies still also jumps a few metres: a way shorter than the GPS error counts as standing.
 */
class SpeedFromPositions {
    private class Fix(val point: GeoPoint, val accuracyMeters: Float, val at: Long)

    private val fixes = ArrayDeque<Fix>()

    /** km/h, or null when there is no fix that is old enough to compare with. */
    fun onFix(point: GeoPoint, accuracyMeters: Float, now: Long): Float? {
        while (fixes.isNotEmpty() && now - fixes.first().at > OLDEST_MS) fixes.removeFirst()
        val old = fixes.lastOrNull { now - it.at >= YOUNGEST_MS }
        fixes.addLast(Fix(point, accuracyMeters, now))
        if (old == null) return null
        val meters = RoadTracker.distanceMeters(old.point, point)
        if (meters <= old.accuracyMeters + accuracyMeters) return 0f
        return (meters / (now - old.at) * 3_600.0).toFloat()
    }

    private companion object {
        const val YOUNGEST_MS = 4_000L
        const val OLDEST_MS = 15_000L
    }
}
