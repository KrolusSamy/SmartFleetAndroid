package com.smartfleet.driver.service

import com.smartfleet.driver.driving.FrontApp

/**
 * What the running service knows right now, for the screen. It lives only in memory and never leaves the phone;
 * it is gone when sharing stops.
 */
object LiveState {
    enum class Link { OFF, SEARCHING, CONNECTED }

    data class Fix(
        val latitude: Double,
        val longitude: Double,
        val accuracyMeters: Float,
        val speedKmh: Float?,
        val atMillis: Long
    )

    data class AppUse(val label: String, val seconds: Long, val endedAtMillis: Long, val speedKmh: Float?)

    @Volatile var link = Link.OFF
    @Volatile var fix: Fix? = null
    /** Why there is no position, in words for the driver; empty when everything is fine. */
    @Volatile var gpsProblem = ""
    @Volatile var roadStatus = ""
    @Volatile var currentApp: FrontApp? = null
    /** The car moves faster than 10 km/h. */
    @Volatile var driving = false
    /** Usage Access and GPS both work, so phone use while driving is really being watched. */
    @Volatile var watching = false
    /** For a test at a desk: treat the phone as if the car were moving. It ends with Stop. */
    @Volatile var testMode = false
    @Volatile var notAllowedToday = 0
    @Volatile var recentApps: List<AppUse> = emptyList()
        private set

    fun add(use: AppUse) {
        recentApps = (listOf(use) + recentApps).take(MAX_RECENT)
    }

    fun clear() {
        link = Link.OFF
        fix = null
        gpsProblem = ""
        roadStatus = ""
        currentApp = null
        driving = false
        watching = false
        testMode = false
        recentApps = emptyList()
    }

    private const val MAX_RECENT = 6
}
