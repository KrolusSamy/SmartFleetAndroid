package com.smartfleet.driver.driving

/**
 * Is the car moving? From the phone's GPS speed, with the server's limit of 10 km/h (faster than walking).
 * It takes two fast fixes to start, so that one GPS jump is not a drive, and ten slow seconds to end.
 * Standing at a traffic light is not driving; nothing is held against the driver there.
 */
class DrivingDetector {
    var isDriving = false
        private set
    private var fastFixes = 0
    private var slowSince = 0L
    private var lastFixAt = 0L

    /** [speedKmh]: null when the phone does not know it. */
    fun onFix(speedKmh: Float?, accuracyMeters: Float, now: Long) {
        if (speedKmh == null || accuracyMeters > MAX_ACCURACY_METERS) return
        lastFixAt = now
        when {
            speedKmh >= START_KMH -> {
                slowSince = 0L
                if (++fastFixes >= 2) isDriving = true
            }
            speedKmh >= STOP_KMH -> {       // slow traffic: keep the state
                slowSince = 0L
                fastFixes = 0
            }
            else -> {
                fastFixes = 0
                if (slowSince == 0L) slowSince = now
            }
        }
        update(now)
    }

    /** Call it every second: it also ends the drive when the GPS says nothing any more. */
    fun update(now: Long): Boolean {
        val stopped = slowSince > 0L && now - slowSince >= STOP_AFTER_MS
        val noGps = now - lastFixAt > GPS_LOST_MS
        if (stopped || noGps) {
            isDriving = false
            fastFixes = 0
        }
        return isDriving
    }

    companion object {
        const val START_KMH = 10f
        private const val STOP_KMH = 5f
        private const val STOP_AFTER_MS = 10_000L
        private const val GPS_LOST_MS = 30_000L
        const val MAX_ACCURACY_METERS = 25f
    }
}
