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
 * This class only reads Android's usage log; AppSessions turns it into APP_OPEN, APP_ACTIVE, APP_CLOSED,
 * NO_APP_OPEN, PHONE_OPENED and PHONE_CLOSED.
 * This tracker observes apps actually opened; it does not enumerate installed apps.
 */
class ForegroundAppTracker(private val context: Context) {
    private var lastQuery = 0L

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

    /** Android's own small windows over an app: they do not count as another app. */
    private val transientPackages = setOf(
        "android",                              // "Share with..." and "Open with..."
        "com.android.intentresolver",           // the same since Android 14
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
        }.getOrDefault(emptySet()) + knownHomePackages - "com.android.settings"     // Settings holds a fallback home screen
    }

    private val sessions = AppSessions(::isNoAppSurface, ::isTransientPackage, ::appDetails)

    @Synchronized
    fun reset(now: Long = System.currentTimeMillis()) {
        // Read a short overlap so the service can reconstruct the currently visible app.
        lastQuery = now - 10_000L
        sessions.reset(now)
    }

    @Synchronized
    fun poll(now: Long = System.currentTimeMillis()): List<UsageEvent> {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val begin = if (lastQuery == 0L) now - 10_000L else (lastQuery - 1_000L).coerceAtLeast(0L)
        val log = mutableListOf<RawEvent>()
        val events = manager.queryEvents(begin, now)
        if (events != null) {
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val type = rawType(event.eventType) ?: continue
                log += RawEvent(type, event.packageName.orEmpty(), event.className.orEmpty(), event.timeStamp)
            }
        }
        lastQuery = now
        return sessions.update(log, now)
    }

    /** ACTIVITY_STOPPED is left out on purpose: it comes after the next screen is already in front. */
    @Suppress("DEPRECATION")
    private fun rawType(type: Int): RawType? = when (type) {
        UsageEvents.Event.MOVE_TO_FOREGROUND -> RawType.RESUMED         // same value as ACTIVITY_RESUMED (Android 10+)
        UsageEvents.Event.MOVE_TO_BACKGROUND -> RawType.PAUSED          // same value as ACTIVITY_PAUSED
        else -> if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) null else when (type) {
            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> RawType.SCREEN_OFF
            UsageEvents.Event.KEYGUARD_SHOWN -> RawType.KEYGUARD_SHOWN
            UsageEvents.Event.SCREEN_INTERACTIVE -> RawType.SCREEN_ON
            UsageEvents.Event.KEYGUARD_HIDDEN -> RawType.KEYGUARD_HIDDEN
            else -> null
        }
    }

    /** package name -> readable label and category: maps, audio, social, video, game, productivity or other. */
    fun appDetails(packageName: String): Pair<String, String> {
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
}
