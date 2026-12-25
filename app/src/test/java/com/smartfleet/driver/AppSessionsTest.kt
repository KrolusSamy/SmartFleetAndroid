package com.smartfleet.driver

import com.smartfleet.driver.usage.AppSessions
import com.smartfleet.driver.usage.RawEvent
import com.smartfleet.driver.usage.RawType
import com.smartfleet.driver.usage.RawType.PAUSED
import com.smartfleet.driver.usage.RawType.RESUMED
import com.smartfleet.driver.usage.RawType.SCREEN_OFF
import com.smartfleet.driver.usage.RawType.SCREEN_ON
import org.junit.Assert.assertEquals
import org.junit.Test

/** Plays Android's usage log second by second, with the same one-second overlap as ForegroundAppTracker. */
class AppSessionsTest {
    private val home = "launcher"

    private fun e(second: Double, type: RawType, app: String = "", screen: String = "Main") =
        RawEvent(type, app, screen, (second * 1000).toLong())

    private fun play(until: Int, vararg log: RawEvent, heartbeats: Boolean = false): List<String> {
        val sessions = AppSessions({ it == home }, { it == "permission" }, { it to "other" })
        sessions.reset(0L)
        val out = mutableListOf<String>()
        for (second in 1..until) {
            val now = second * 1000L
            sessions.update(log.filter { it.timeMillis in (now - 2000L) until now }, now)
                .filter { heartbeats || it.type != "APP_ACTIVE" }
                .forEach { out += (it.type + " " + it.packageName + " " + it.durationSeconds).trim() }
        }
        return out
    }

    @Test fun oneAppOpenedAndClosed() = assertEquals(
        listOf("APP_OPEN whatsapp 0", "APP_CLOSED whatsapp 10", "NO_APP_OPEN  0"),
        play(20, e(2.0, RESUMED, "whatsapp"), e(12.0, PAUSED, "whatsapp"), e(12.1, RESUMED, home))
    )

    @Test fun openingAChatInsideTheAppDoesNotEndTheSession() = assertEquals(
        listOf("APP_OPEN whatsapp 0", "APP_CLOSED whatsapp 30", "NO_APP_OPEN  0"),
        play(
            40, e(1.2, RESUMED, "whatsapp", "Home"), e(6.0, PAUSED, "whatsapp", "Home"),
            e(6.05, RESUMED, "whatsapp", "Chat"), e(31.3, PAUSED, "whatsapp", "Chat"), e(31.4, RESUMED, home)
        )
    )

    @Test fun aLatePauseOfTheOldScreenIsIgnored() = assertEquals(
        listOf("APP_OPEN whatsapp 0"),
        play(20, e(1.2, RESUMED, "whatsapp", "Home"), e(6.0, RESUMED, "whatsapp", "Chat"), e(6.6, PAUSED, "whatsapp", "Home"))
    )

    @Test fun quickSwitchIsCountedOnce() = assertEquals(
        listOf("APP_OPEN maps 0", "APP_CLOSED maps 0", "APP_OPEN youtube 0"),
        play(10, e(3.1, RESUMED, "maps"), e(3.65, PAUSED, "maps"), e(3.7, RESUMED, "youtube"))
    )

    @Test fun permissionQuestionDoesNotEndTheApp() = assertEquals(
        listOf("APP_OPEN maps 0", "APP_CLOSED maps 18", "NO_APP_OPEN  0"),
        play(
            30, e(2.0, RESUMED, "maps"), e(5.0, PAUSED, "maps"), e(5.1, RESUMED, "permission"),
            e(9.0, PAUSED, "permission"), e(9.1, RESUMED, "maps"), e(20.0, PAUSED, "maps"), e(20.1, RESUMED, home)
        )
    )

    @Test fun screenOffEndsTheApp() = assertEquals(
        listOf("APP_OPEN maps 0", "APP_CLOSED maps 6", "PHONE_CLOSED  0", "PHONE_OPENED  0", "APP_OPEN maps 0"),
        play(30, e(2.0, RESUMED, "maps"), e(8.0, SCREEN_OFF), e(15.0, SCREEN_ON), e(15.5, RESUMED, "maps"))
    )

    @Test fun heartbeatEveryFiveSeconds() = assertEquals(
        listOf("APP_OPEN maps 0", "APP_ACTIVE maps 5", "APP_ACTIVE maps 10", "APP_ACTIVE maps 15"),
        play(18, e(2.0, RESUMED, "maps"), heartbeats = true)
    )
}
