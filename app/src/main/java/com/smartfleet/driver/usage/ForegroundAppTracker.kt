package com.smartfleet.driver.usage

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Observes Android foreground-activity and screen-state events.
 *
 * App opens are emitted immediately. APP_ACTIVE is emitted every five seconds while
 * an app remains foreground. App close, home-screen idle, and screen-off are distinct.
 * This tracker observes apps actually opened; it does not enumerate installed apps.
 */
class ForegroundAppTracker(private val context: Context) {
    private var activePackage: String? = null
    private var activeLabel: String = ""
    private var activeCategory: String = "other"
    private var sessionStart = 0L
    private var lastHeartbeat = 0L
    private var lastQuery = 0L
    private var pendingPauseAt = 0L
    private var phoneClosed = false
    private var noAppReported = false

    private val knownHomePackages = setOf(
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.miui.home",
        "com.mi.android.globallauncher",
        "com.huawei.android.launcher",
        "com.sec.android.app.launcher",
        "com.oppo.launcher",
        "com.coloros.launcher",
        "com.vivo.launcher",
        "com.transsion.XOSLauncher"
    )

    private val transientPackages = setOf(
        "com.google.android.inputmethod.latin",
        "com.android.inputmethod.latin",
        "com.samsung.android.honeyboard",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller"
    )

    private val homePackages: Set<String> by lazy {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentActivities(
                homeIntent,
                PackageManager.MATCH_DEFAULT_ONLY
            ).mapNotNull { it.activityInfo?.packageName }.toSet()
        }.getOrDefault(emptySet()) + knownHomePackages
    }

    fun reset(now: Long = System.currentTimeMillis()) {
        activePackage = null
        activeLabel = ""
        activeCategory = "other"
        sessionStart = 0L
        lastHeartbeat = now
        // Read a short overlap so the service can reconstruct the currently visible app.
        lastQuery = now - 10_000L
        pendingPauseAt = 0L
        phoneClosed = false
        noAppReported = false
    }

    fun poll(now: Long = System.currentTimeMillis()): List<UsageEvent> {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val begin = if (lastQuery == 0L) now - 10_000L else (lastQuery - 1_000L).coerceAtLeast(0L)
        val events = manager.queryEvents(begin, now)
        val output = mutableListOf<UsageEvent>()

        if (events != null) {
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val timestamp = event.timeStamp
                val packageName = event.packageName.orEmpty()
                when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        event.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                        closeActive(timestamp, output)
                        emitPhoneClosed(timestamp, output)
                    }

                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        event.eventType == UsageEvents.Event.KEYGUARD_SHOWN -> {
                        closeActive(timestamp, output)
                        emitPhoneClosed(timestamp, output)
                    }

                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        event.eventType == UsageEvents.Event.SCREEN_INTERACTIVE -> {
                        emitPhoneOpened(timestamp, output)
                    }

                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                        event.eventType == UsageEvents.Event.KEYGUARD_HIDDEN -> {
                        emitPhoneOpened(timestamp, output)
                    }

                    isResumeEvent(event.eventType) && packageName.isNotBlank() -> {
                        handleResume(packageName, timestamp, output)
                    }

                    isPauseEvent(event.eventType) && packageName == activePackage -> {
                        // Wait briefly for the next activity-resumed event. This avoids
                        // treating an activity change inside the same app as app closure.
                        pendingPauseAt = timestamp
                    }
                }
            }
        }

        lastQuery = now

        // If an app paused and no new app resumed, close it after a short transition window.
        if (activePackage != null && pendingPauseAt > 0L &&
            now - pendingPauseAt >= APP_TRANSITION_GRACE_MS
        ) {
            closeActive(pendingPauseAt, output)
            emitNoAppOpen(pendingPauseAt, output)
        }

        // Periodic state heartbeat proves that the app is still in the foreground.
        val pkg = activePackage
        if (pkg != null && !phoneClosed && now - lastHeartbeat >= APP_HEARTBEAT_MS) {
            output += UsageEvent(
                type = "APP_ACTIVE",
                packageName = pkg,
                appLabel = activeLabel,
                category = activeCategory,
                durationSeconds = ((now - sessionStart).coerceAtLeast(0L)) / 1_000L,
                startedAtMillis = sessionStart,
                endedAtMillis = now
            )
            lastHeartbeat = now
        }

        return output
    }

    private fun handleResume(
        packageName: String,
        timestamp: Long,
        output: MutableList<UsageEvent>
    ) {
        if (packageName == activePackage) {
            pendingPauseAt = 0L
            return
        }

        if (isTransientPackage(packageName)) return

        closeActive(timestamp, output)

        if (isNoAppSurface(packageName)) {
            emitNoAppOpen(timestamp, output)
            return
        }

        emitPhoneOpened(timestamp, output)
        val details = appDetails(packageName)
        activePackage = packageName
        activeLabel = details.first
        activeCategory = details.second
        sessionStart = timestamp
        lastHeartbeat = timestamp
        pendingPauseAt = 0L
        noAppReported = false

        // Immediate foreground notification: the ESP32 gets the app name as soon as it opens.
        output += UsageEvent(
            type = "APP_OPEN",
            packageName = packageName,
            appLabel = activeLabel,
            category = activeCategory,
            durationSeconds = 0L,
            startedAtMillis = timestamp,
            endedAtMillis = timestamp
        )
    }

    private fun appDetails(packageName: String): Pair<String, String> {
        return runCatching {
            val info = context.packageManager.getApplicationInfo(packageName, 0)
            val label = context.packageManager.getApplicationLabel(info).toString()
                .takeIf { it.isNotBlank() } ?: packageName
            val category = when (info.category) {
                android.content.pm.ApplicationInfo.CATEGORY_SOCIAL -> "social"
                android.content.pm.ApplicationInfo.CATEGORY_VIDEO -> "video"
                android.content.pm.ApplicationInfo.CATEGORY_AUDIO -> "audio"
                android.content.pm.ApplicationInfo.CATEGORY_MAPS -> "maps"
                android.content.pm.ApplicationInfo.CATEGORY_PRODUCTIVITY -> "productivity"
                android.content.pm.ApplicationInfo.CATEGORY_GAME -> "game"
                else -> "other"
            }
            label to category
        }.getOrElse { packageName to "other" }
    }

    private fun isNoAppSurface(packageName: String): Boolean {
        return packageName == context.packageName ||
            packageName == "com.android.systemui" ||
            packageName == "com.android.keyguard" ||
            packageName in homePackages
    }

    private fun isTransientPackage(packageName: String): Boolean {
        return packageName in transientPackages ||
            packageName.startsWith("com.android.inputmethod.") ||
            packageName.startsWith("com.google.android.inputmethod.")
    }

    private fun isResumeEvent(type: Int): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            type == UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            @Suppress("DEPRECATION")
            type == UsageEvents.Event.MOVE_TO_FOREGROUND
        }

    private fun isPauseEvent(type: Int): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            type == UsageEvents.Event.ACTIVITY_PAUSED ||
                type == UsageEvents.Event.ACTIVITY_STOPPED
        } else {
            @Suppress("DEPRECATION")
            type == UsageEvents.Event.MOVE_TO_BACKGROUND
        }

    private fun closeActive(timestamp: Long, output: MutableList<UsageEvent>) {
        val pkg = activePackage ?: return
        val duration = ((timestamp - sessionStart).coerceAtLeast(0L)) / 1_000L
        output += UsageEvent(
            type = "APP_CLOSED",
            packageName = pkg,
            appLabel = activeLabel,
            category = activeCategory,
            durationSeconds = duration,
            startedAtMillis = sessionStart,
            endedAtMillis = timestamp
        )
        activePackage = null
        activeLabel = ""
        activeCategory = "other"
        sessionStart = 0L
        lastHeartbeat = 0L
        pendingPauseAt = 0L
    }

    private fun emitNoAppOpen(timestamp: Long, output: MutableList<UsageEvent>) {
        if (phoneClosed || noAppReported) return
        output += UsageEvent(type = "NO_APP_OPEN", endedAtMillis = timestamp)
        noAppReported = true
    }

    private fun emitPhoneClosed(timestamp: Long, output: MutableList<UsageEvent>) {
        if (phoneClosed) return
        output += UsageEvent(type = "PHONE_CLOSED", endedAtMillis = timestamp)
        phoneClosed = true
        noAppReported = true
    }

    private fun emitPhoneOpened(timestamp: Long, output: MutableList<UsageEvent>) {
        if (!phoneClosed) return
        output += UsageEvent(type = "PHONE_OPENED", endedAtMillis = timestamp)
        phoneClosed = false
        noAppReported = false
    }

    companion object {
        private const val APP_HEARTBEAT_MS = 5_000L
        private const val APP_TRANSITION_GRACE_MS = 1_500L
    }
}
