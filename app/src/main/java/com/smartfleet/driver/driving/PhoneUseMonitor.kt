package com.smartfleet.driver.driving

import com.smartfleet.driver.valhalla.GeoPoint
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Watches which app is in front while the car moves. No Android classes here: see app/src/test.
 *
 * An app counts when it was in front for at least three seconds while moving, like on the server. Time at a standstill
 * does not count. One use is reported once, when the app is left or the car stops.
 */
class PhoneUseMonitor {
    sealed interface Signal {
        /** The driver should put the phone away now. Comes after three seconds and again every 20 seconds. */
        data class Warn(val app: FrontApp) : Signal
        data class Finished(val use: PhoneUse) : Signal
    }

    private var app: FrontApp? = null
    private var start = 0L
    private var lastWarning = 0L
    private var topKmh = 0f
    private var place: GeoPoint? = null

    /** Call it every second with the app in front, or null for none (home screen, locked phone). */
    fun update(front: FrontApp?, driving: Boolean, speedKmh: Float?, position: GeoPoint?, now: Long): List<Signal> {
        val signals = mutableListOf<Signal>()
        val watched = if (driving) front else null
        if (watched != app) {
            finish(now)?.let { signals += Signal.Finished(it) }
            if (watched != null) {
                app = watched
                start = now
                lastWarning = 0L
                topKmh = 0f
                place = position
            }
        }
        val running = app ?: return signals
        topKmh = max(topKmh, speedKmh ?: 0f)
        if (place == null) place = position
        val due = if (lastWarning == 0L) now - start >= MIN_USE_MS else now - lastWarning >= WARN_AGAIN_MS
        if (!running.group.allowed && due) {
            lastWarning = now
            signals += Signal.Warn(running)
        }
        return signals
    }

    /** Ends the running use, for example when sharing stops. Null when it was too short to count. */
    fun finish(now: Long): PhoneUse? {
        val ended = app ?: return null
        app = null
        if (now - start < MIN_USE_MS) return null
        return PhoneUse(
            start = start, seconds = (now - start) / 1000L, packageName = ended.packageName, label = ended.label,
            group = ended.group, topKmh = topKmh.roundToInt(), latitude = place?.latitude, longitude = place?.longitude
        )
    }

    companion object {
        const val MIN_USE_MS = 3_000L
        private const val WARN_AGAIN_MS = 20_000L
    }
}
