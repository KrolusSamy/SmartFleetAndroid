package com.smartfleet.driver.usage

enum class RawType { RESUMED, PAUSED, SCREEN_OFF, KEYGUARD_SHOWN, SCREEN_ON, KEYGUARD_HIDDEN }

/** One entry of Android's usage log, without Android classes, so that the rules below can be tested on a PC. */
data class RawEvent(val type: RawType, val packageName: String, val className: String, val timeMillis: Long)

/**
 * Turns Android's usage log into app sessions.
 *
 * App opens are emitted immediately. APP_ACTIVE is emitted every five seconds while an app remains foreground.
 * App close, home-screen idle, and screen-off are distinct. No Android classes here: see app/src/test.
 */
class AppSessions(
    private val isNoAppSurface: (String) -> Boolean,
    private val isTransient: (String) -> Boolean,
    /** package name -> readable label and category */
    private val details: (String) -> Pair<String, String>
) {
    private var activePackage: String? = null
    private var activeClass = ""
    private var activeLabel = ""
    private var activeCategory = "other"
    private var sessionStart = 0L
    private var lastHeartbeat = 0L
    private var pendingPauseAt = 0L
    private var phoneClosed = false
    private var noAppReported = false
    /** Entries already handled: the log is read with a one-second overlap, so the newest ones come twice. */
    private var seen = emptySet<RawEvent>()

    fun reset(now: Long) {
        activePackage = null
        activeClass = ""
        activeLabel = ""
        activeCategory = "other"
        sessionStart = 0L
        lastHeartbeat = now
        pendingPauseAt = 0L
        phoneClosed = false
        noAppReported = false
        seen = emptySet()
    }

    /** [log]: everything Android reported since the last call; entries of the last call may be repeated. */
    fun update(log: List<RawEvent>, now: Long): List<UsageEvent> {
        val output = mutableListOf<UsageEvent>()
        for (event in log) {
            if (event in seen) continue
            when (event.type) {
                RawType.SCREEN_OFF, RawType.KEYGUARD_SHOWN -> {
                    closeActive(event.timeMillis, output)
                    emitPhoneClosed(event.timeMillis, output)
                }
                RawType.SCREEN_ON, RawType.KEYGUARD_HIDDEN -> emitPhoneOpened(event.timeMillis, output)
                RawType.RESUMED -> if (event.packageName.isNotBlank()) handleResume(event, output)
                // Only the screen that is in front counts. Inside one app Android first shows the new screen and
                // then reports the old one as gone; that must not end the session.
                RawType.PAUSED -> if (event.packageName == activePackage && event.className == activeClass) {
                    pendingPauseAt = event.timeMillis
                }
            }
        }
        seen = log.toSet()

        // If an app paused and no new app resumed, close it after a short transition window.
        if (activePackage != null && pendingPauseAt > 0L && now - pendingPauseAt >= APP_TRANSITION_GRACE_MS) {
            val pausedAt = pendingPauseAt
            closeActive(pausedAt, output)
            emitNoAppOpen(pausedAt, output)
        }

        // Periodic state heartbeat proves that the app is still in the foreground.
        val pkg = activePackage
        if (pkg != null && !phoneClosed && now - lastHeartbeat >= APP_HEARTBEAT_MS) {
            output += UsageEvent(
                type = "APP_ACTIVE",
                packageName = pkg,
                appLabel = activeLabel,
                category = activeCategory,
                durationSeconds = (now - sessionStart).coerceAtLeast(0L) / 1_000L,
                startedAtMillis = sessionStart,
                endedAtMillis = now
            )
            lastHeartbeat = now
        }
        return output
    }

    private fun handleResume(event: RawEvent, output: MutableList<UsageEvent>) {
        val packageName = event.packageName
        if (packageName == activePackage) {
            activeClass = event.className
            pendingPauseAt = 0L
            return
        }
        if (isTransient(packageName)) {
            pendingPauseAt = 0L     // a permission question on top of the app: the app is still in use
            return
        }

        closeActive(event.timeMillis, output)
        if (isNoAppSurface(packageName)) {
            emitNoAppOpen(event.timeMillis, output)
            return
        }

        emitPhoneOpened(event.timeMillis, output)
        val (label, category) = details(packageName)
        activePackage = packageName
        activeClass = event.className
        activeLabel = label
        activeCategory = category
        sessionStart = event.timeMillis
        lastHeartbeat = event.timeMillis
        pendingPauseAt = 0L
        noAppReported = false

        // Immediate foreground notification: the ESP32 gets the app name as soon as it opens.
        output += UsageEvent(
            type = "APP_OPEN",
            packageName = packageName,
            appLabel = label,
            category = category,
            durationSeconds = 0L,
            startedAtMillis = event.timeMillis,
            endedAtMillis = event.timeMillis
        )
    }

    private fun closeActive(timestamp: Long, output: MutableList<UsageEvent>) {
        val pkg = activePackage ?: return
        output += UsageEvent(
            type = "APP_CLOSED",
            packageName = pkg,
            appLabel = activeLabel,
            category = activeCategory,
            durationSeconds = (timestamp - sessionStart).coerceAtLeast(0L) / 1_000L,
            startedAtMillis = sessionStart,
            endedAtMillis = timestamp
        )
        activePackage = null
        activeClass = ""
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

    private companion object {
        const val APP_HEARTBEAT_MS = 5_000L
        const val APP_TRANSITION_GRACE_MS = 1_500L
    }
}
