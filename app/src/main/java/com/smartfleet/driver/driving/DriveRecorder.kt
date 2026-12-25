package com.smartfleet.driver.driving

import com.smartfleet.driver.valhalla.GeoPoint
import com.smartfleet.driver.valhalla.RoadTracker
import kotlin.math.max
import kotlin.math.roundToInt

/** Adds up one drive: from the first movement until the car has stood still for five minutes. */
class DriveRecorder {
    private var start = 0L
    private var lastMoving = 0L
    private var movingMs = 0L
    private var meters = 0.0
    private var topKmh = 0f
    private var lastPoint: GeoPoint? = null
    private var lastAt = 0L

    val isOpen get() = start > 0L

    /** Every good fix, driving or not. Returns the finished drive when a long stop has ended it. */
    fun onFix(point: GeoPoint, speedKmh: Float?, driving: Boolean, now: Long): Drive? {
        val finished = closeAfterLongStop(now)
        if (driving) {
            if (start == 0L) start = now
            val previous = lastPoint
            if (previous != null && now - lastAt <= MAX_GAP_MS) {
                meters += RoadTracker.distanceMeters(previous, point)
                movingMs += now - lastAt
            }
            topKmh = max(topKmh, speedKmh ?: 0f)
            lastMoving = now
        }
        lastPoint = point
        lastAt = now
        return finished
    }

    fun closeAfterLongStop(now: Long): Drive? = if (isOpen && now - lastMoving >= PARKED_MS) finish() else null

    /** The drive so far, or null when there is none. */
    fun current(): Drive? =
        if (!isOpen) null else Drive(start, lastMoving, movingMs / 1000L, (meters / 10).roundToInt() / 100.0, topKmh.roundToInt())

    /** Sharing stopped, or the car is parked. */
    fun finish(): Drive? {
        val drive = current()
        start = 0L
        movingMs = 0L
        meters = 0.0
        topKmh = 0f
        lastPoint = null
        return drive
    }

    private companion object {
        const val PARKED_MS = 5 * 60_000L
        const val MAX_GAP_MS = 30_000L
    }
}
