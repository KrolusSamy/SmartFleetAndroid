package com.smartfleet.driver.usage

data class UsageEvent(
    val packageName: String,
    val appLabel: String,
    val category: String,
    val durationSeconds: Long,
    val startedAtMillis: Long,
    val endedAtMillis: Long
)
