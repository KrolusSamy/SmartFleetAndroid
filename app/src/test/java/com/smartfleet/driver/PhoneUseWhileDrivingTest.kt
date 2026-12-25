package com.smartfleet.driver

import com.smartfleet.driver.driving.AppGroup
import com.smartfleet.driver.driving.AppRules
import com.smartfleet.driver.driving.Drive
import com.smartfleet.driver.driving.DriveRecorder
import com.smartfleet.driver.driving.DrivingDetector
import com.smartfleet.driver.driving.DrivingLog
import com.smartfleet.driver.driving.DrivingReport
import com.smartfleet.driver.driving.FrontApp
import com.smartfleet.driver.driving.PhoneUse
import com.smartfleet.driver.driving.PhoneUseMonitor
import com.smartfleet.driver.driving.PhoneUseMonitor.Signal
import com.smartfleet.driver.driving.SpeedFromPositions
import com.smartfleet.driver.driving.Watched
import com.smartfleet.driver.valhalla.GeoPoint
import java.io.File
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneUseWhileDrivingTest {
    private val folder = File.createTempFile("smartfleet", "log").let { it.delete(); it.mkdirs(); it }
    private val rules = AppRules()

    @After fun clean() { folder.deleteRecursively() }

    private fun app(packageName: String, category: String = "other") =
        FrontApp(packageName, packageName.substringAfterLast('.'), rules.groupOf(packageName, category))

    private val whatsapp = app("com.whatsapp")
    private val maps = app("com.google.android.apps.maps")

    // ---- which app is fine

    @Test fun mapsCallsAndMusicAreFine() {
        for (name in listOf("com.google.android.apps.maps", "com.waze", "com.samsung.android.incallui", "com.spotify.music"))
            assertTrue(name, rules.groupOf(name, "other").allowed)
        assertTrue("an unknown navigation app", rules.groupOf("com.new.navigation", "maps").allowed)
    }

    @Test fun chatSocialVideoGamesAndTheRestAreNot() {
        assertEquals(AppGroup.CHAT, rules.groupOf("com.whatsapp", "social"))
        assertEquals(AppGroup.SOCIAL, rules.groupOf("com.instagram.android", "other"))
        assertEquals(AppGroup.SOCIAL, rules.groupOf("com.facebook.katana", "other"))
        assertEquals(AppGroup.VIDEO, rules.groupOf("com.google.android.youtube", "video"))
        assertEquals(AppGroup.GAME, rules.groupOf("com.some.game", "game"))
        for (group in listOf(AppGroup.CHAT, AppGroup.SOCIAL, AppGroup.VIDEO, AppGroup.GAME, AppGroup.INTERNET, AppGroup.OTHER))
            assertFalse(group.text, group.allowed)
        assertFalse("an unknown app is not allowed", rules.groupOf("com.unknown", "other").allowed)
    }

    @Test fun anAppCanBeForbiddenByHand() {
        val mine = AppRules(setOf("com.whatsapp"), setOf("com.spotify.music"))
        assertEquals(AppGroup.BLOCKED, mine.groupOf("com.spotify.music", "audio"))
        assertEquals(false, mine.groupOf("com.spotify.music", "audio").allowed)
        assertEquals(true, mine.groupOf("com.whatsapp", "social").allowed)
        assertEquals("the built-in list does not change", AppGroup.CHAT, mine.byDefault("com.whatsapp", "social"))
    }

    @Test fun anAppCanBeAllowedByHand() =
        assertEquals(AppGroup.BY_HAND, AppRules(setOf("com.careem.captain")).groupOf("com.careem.captain", "other"))

    // ---- does the car move

    @Test fun walkingAndOneGpsJumpAreNotDriving() {
        val detector = DrivingDetector()
        for (second in 1..30L) detector.onFix(if (second == 15L) 90f else 5.5f, 8f, second * 1000)
        assertFalse(detector.isDriving)
        detector.onFix(80f, 200f, 31_000); detector.onFix(80f, 200f, 32_000)
        assertFalse("bad GPS does not count", detector.isDriving)
    }

    @Test fun aPhoneThatSendsNoSpeedStillShowsTheDrive() {
        val speed = SpeedFromPositions()
        val detector = DrivingDetector()
        fun at(second: Int, meters: Double) = speed.onFix(GeoPoint(30.0105 + meters / 111_195.0, 30.9867), 5f, second * 1000L)
        assertNull("one position says nothing", at(0, 0.0))
        for (second in 1..60) {     // lying still: the position jumps up to 8 m
            val kmh = at(second, if (second % 2 == 0) 0.0 else 8.0)
            detector.onFix(kmh, 5f, second * 1000L)
            assertTrue(kmh == null || kmh == 0f)
        }
        assertFalse(detector.isDriving)
        var last: Float? = null
        for (second in 61..80) { last = at(second, (second - 60) * 15.0); detector.onFix(last, 5f, second * 1000L) }
        assertEquals(54f, last!!, 1f)
        assertTrue(detector.isDriving)
        assertNull("after a tunnel the old position does not count", at(200, 3000.0))
    }

    @Test fun drivingTrafficLightAndTunnel() {
        val detector = DrivingDetector()
        detector.onFix(12f, 8f, 1_000); detector.onFix(30f, 8f, 2_000)
        assertTrue(detector.isDriving)
        for (second in 3..12L) detector.onFix(7f, 8f, second * 1000)
        assertTrue("slow traffic is still driving", detector.isDriving)
        for (second in 13..20L) detector.onFix(0f, 8f, second * 1000)
        assertTrue("a short stop", detector.isDriving)
        for (second in 21..24L) detector.onFix(0f, 8f, second * 1000)
        assertFalse("standing at a traffic light", detector.isDriving)
        detector.onFix(20f, 8f, 30_000); detector.onFix(25f, 8f, 31_000)
        assertTrue(detector.update(50_000))
        assertFalse("no GPS for 30 s", detector.update(62_000))
    }

    // ---- what is reported

    private fun watch(until: Int, front: (Int) -> FrontApp?, driving: (Int) -> Boolean = { true }): List<Pair<Int, Signal>> {
        val monitor = PhoneUseMonitor()
        return (1..until).flatMap { s ->
            monitor.update(front(s), driving(s), 50f + s, GeoPoint(30.0, 31.0), s * 1000L).map { s to it }
        }
    }

    @Test fun whatsappWhileDrivingWarnsAndIsReported() {
        val signals = watch(60, { if (it in 10..39) whatsapp else maps })
        val warnings = signals.filter { it.second is Signal.Warn }
        assertEquals("after 3 s and 20 s later", listOf(13, 33), warnings.map { it.first })
        val use = signals.mapNotNull { (it.second as? Signal.Finished)?.use }.single { !it.group.allowed }
        assertEquals("whatsapp", use.label); assertEquals(30L, use.seconds); assertEquals(89, use.topKmh)
    }

    @Test fun mapsNeverWarns() {
        val signals = watch(60, { if (it < 50) maps else null })
        assertTrue(signals.none { it.second is Signal.Warn })
        assertTrue((signals.single().second as Signal.Finished).use.group.allowed)
    }

    @Test fun aQuickLookOrAParkedCarIsNotReported() {
        assertEquals("two seconds", emptyList<Any>(), watch(30, { if (it in 10..11) whatsapp else null }))
        assertEquals("parked", emptyList<Any>(), watch(30, { whatsapp }, { false }))
    }

    @Test fun onlyTheMovingTimeCounts() {
        val signals = watch(60, { whatsapp }, { it in 21..40 })
        assertEquals(20L, signals.mapNotNull { (it.second as? Signal.Finished)?.use }.single().seconds)
    }

    // ---- the drive

    @Test fun aDriveIsAddedUpAndEndsAfterFiveMinutes() {
        val recorder = DriveRecorder(); val ended = mutableListOf<Drive>()
        for (s in 0..1000) {
            val moving = s in 10..310
            val point = GeoPoint(30.0 + minOf(maxOf(s - 10, 0), 300) * 15.0 / 111_195.0, 31.0)
            recorder.onFix(point, if (moving) 54f else 0f, moving, s * 1000L)?.let { ended += it }
        }
        val drive = ended.single()
        assertEquals(4.5, drive.km, 0.05); assertEquals(54, drive.topKmh); assertEquals(300.0, drive.movingSeconds.toDouble(), 2.0)
        assertNull(recorder.finish())
    }

    // ---- the log and the report

    private val hour = 3_600_000L
    private val use = PhoneUse(9 * hour, 45, "com.whatsapp", "واتساب\tWhatsApp", AppGroup.CHAT, 62, 30.0105, 30.9867)

    @Test fun theLogSurvivesDamageAndRestart() {
        val log = DrivingLog(folder)
        log.add(use); log.add(Drive(8 * hour, 10 * hour, 3000, 42.5, 98))
        File(folder, "driving_log.txt").appendText("use\t123\tbroken\n%%%\n")
        log.saveOpen(listOf(Watched(8 * hour, 11 * hour)))
        val same = DrivingLog(folder)
        assertEquals(3, same.read(0, 24 * hour).size)
        same.recoverOpen()
        assertEquals("exactly once after the restart", 3, same.read(0, 24 * hour).size)
        assertEquals("text comes back unchanged", use, same.read(0, 24 * hour).filterIsInstance<PhoneUse>().single())
        assertEquals("watched time that began before the period", 1, same.read(10 * hour, 24 * hour).size)
        same.removeOlderThan(9 * hour)
        assertEquals(listOf(use), same.read(0, 24 * hour))
    }

    private val utc = TimeZone.getTimeZone("UTC")

    @Test fun theReportSaysWhatHappened() {
        val entries = listOf(
            Watched(8 * hour, 11 * hour), Drive(8 * hour, 10 * hour, 3000, 42.5, 98), use.copy(label = "WhatsApp"),
            use.copy(label = "WhatsApp", start = 9 * hour + 600_000, seconds = 30),
            PhoneUse(9 * hour, 1860, "com.waze", "Waze", AppGroup.MAPS, 98, null, null)
        )
        val text = DrivingReport(entries, 0, 12 * hour, utc).text("NU-001", "Ahmed", emptyList())
        for (part in listOf(
            "Car NU-001, driver Ahmed", "Phone used 2 times in a way that is not allowed while driving, 1 min 15 s in total.",
            "Driving: 1 trip, 42.5 km, 50 min moving", "- WhatsApp (chat): 2 times, 1 min 15 s", "- Waze (maps): 1 time, 31 min",
            "- 1 Jan 09:00  WhatsApp (chat), 45 s, up to 62 km/h, https://maps.google.com/?q=30.01050,30.98670",
            "Monitoring was on: 1 Jan 08:00 to 11:00"
        )) assertTrue("missing: $part\n$text", part in text)
    }

    @Test fun theReportNeverCallsUnwatchedTimeGood() {
        assertEquals("Nothing was monitored in this period.", DrivingReport(emptyList(), 0, hour, utc).verdict())
        assertEquals("No driving in the monitored time.", DrivingReport(listOf(Watched(0, hour)), 0, hour, utc).verdict())
        assertTrue(DrivingReport(listOf(Watched(0, hour), Drive(0, hour, 60, 1.0, 40)), 0, hour, utc).verdict().startsWith("Good"))
    }
}
