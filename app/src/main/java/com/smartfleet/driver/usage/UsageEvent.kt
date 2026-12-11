package com.smartfleet.driver.usage

/**
 * One phone-usage state change sent from Android to the ESP32.
 *
 * APP_OPEN: an application became foreground.
 * APP_ACTIVE: periodic heartbeat while the application remains foreground.
 * APP_CLOSED: the application left the foreground.
 * NO_APP_OPEN: the unlocked phone is showing its launcher/system surface.
 * PHONE_OPENED / PHONE_CLOSED: screen became interactive / locked or non-interactive.
 */
data class UsageEvent(
    val type: String,
    val packageName: String = "",
    val appLabel: String = "",
    val category: String = "other",
    val durationSeconds: Long = 0L,
    val startedAtMillis: Long = 0L,
    val endedAtMillis: Long = 0L
)
