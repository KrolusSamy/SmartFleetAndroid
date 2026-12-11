package com.smartfleet.driver.usage

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build

/** Emits completed foreground sessions. Poll every ~2 seconds, and only while carMoving is true. */
class ForegroundAppTracker(private val context: Context) {
    private var activePackage: String? = null
    private var sessionStart = 0L
    private var lastQuery = 0L

    // Navigation and system packages are deliberately excluded from phone-use reports.
    private val allowedPackages = setOf(
        "com.google.android.apps.maps", "com.waze", "com.google.android.projection.gearhead",
        "com.smartfleet.driver", "com.android.systemui", "com.android.launcher3",
        "com.google.android.inputmethod.latin", "com.miui.home",
        "com.mi.android.globallauncher", "com.huawei.android.launcher",
        "com.sec.android.app.launcher", "com.oppo.launcher",
        "com.coloros.launcher", "com.vivo.launcher",
        "com.google.android.apps.nexuslauncher", "com.transsion.XOSLauncher"
    )

    fun reset(now: Long = System.currentTimeMillis()) {
        activePackage = null
        sessionStart = 0L
        lastQuery = now
    }

    fun poll(now: Long = System.currentTimeMillis()): List<UsageEvent> {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val begin = if (lastQuery == 0L) now - 10_000L else lastQuery - 1_000L
        val events = manager.queryEvents(begin, now)
        val event = UsageEvents.Event()
        val completed = mutableListOf<UsageEvent>()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val pkg = event.packageName ?: continue
            val isResume = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                event.eventType == UsageEvents.Event.ACTIVITY_RESUMED
            } else {
                @Suppress("DEPRECATION")
                event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
            }
            val isPause = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                event.eventType == UsageEvents.Event.ACTIVITY_PAUSED || event.eventType == UsageEvents.Event.ACTIVITY_STOPPED
            } else {
                @Suppress("DEPRECATION")
                event.eventType == UsageEvents.Event.MOVE_TO_BACKGROUND
            }
            if (isResume) {
                if (pkg != activePackage) finishSession(event.timeStamp, completed)
                activePackage = pkg
                if (sessionStart == 0L) sessionStart = event.timeStamp
            } else if (isPause && pkg == activePackage) {
                finishSession(event.timeStamp, completed)
            }
        }
        lastQuery = now
        return completed
    }

    private fun finishSession(end: Long, output: MutableList<UsageEvent>) {
        val pkg = activePackage ?: return
        val start = sessionStart
        val duration = ((end - start).coerceAtLeast(0L)) / 1_000L
        if (duration >= 3 && pkg !in allowedPackages && pkg != context.packageName) {
            val label = runCatching {
                val info = context.packageManager.getApplicationInfo(pkg, 0)
                context.packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(pkg)
            val category = runCatching {
                val info = context.packageManager.getApplicationInfo(pkg, 0)
                when (info.category) {
                    android.content.pm.ApplicationInfo.CATEGORY_SOCIAL -> "social"
                    android.content.pm.ApplicationInfo.CATEGORY_VIDEO -> "video"
                    android.content.pm.ApplicationInfo.CATEGORY_AUDIO -> "audio"
                    android.content.pm.ApplicationInfo.CATEGORY_MAPS -> "maps"
                    android.content.pm.ApplicationInfo.CATEGORY_PRODUCTIVITY -> "productivity"
                    android.content.pm.ApplicationInfo.CATEGORY_GAME -> "game"
                    else -> "other"
                }
            }.getOrDefault("other")
            output += UsageEvent(pkg, label, category, duration, start, end)
        }
        activePackage = null
        sessionStart = 0L
    }
}
