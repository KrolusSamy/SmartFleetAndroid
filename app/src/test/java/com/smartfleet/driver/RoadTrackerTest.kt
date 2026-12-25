package com.smartfleet.driver

import com.smartfleet.driver.valhalla.GeoPoint
import com.smartfleet.driver.valhalla.RoadTracker
import com.smartfleet.driver.valhalla.RoadTracker.Step
import com.smartfleet.driver.valhalla.ValhallaRoadResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadTrackerTest {
    private val road = RoadTracker()
    private val limit60 = ValhallaRoadResult(60, "Ring Road", "Primary road", 1L)

    /** A point [meters] north of the start; one second per 15 m = 54 km/h. */
    private fun at(meters: Double) = GeoPoint(30.0105 + meters / 111_195.0, 30.9867)

    private fun drive(from: Int, to: Int, bearing: Float? = 0f, answer: (Step.Lookup, Long) -> Unit): Int {
        var lookups = 0
        for (second in from..to) {
            val now = second * 1000L
            val step = road.onFix(at(second * 15.0), bearing, now)
            if (step is Step.Lookup) { lookups++; answer(step, now) }
        }
        return lookups
    }

    @Test fun distanceIsRight() {
        assertEquals(100.0, RoadTracker.distanceMeters(at(0.0), at(100.0)), 0.5)
        assertEquals(20f, RoadTracker.headingDifference(350f, 10f), 0.01f)
    }

    @Test fun standingStillNeverAsks() {
        for (second in 0..60) assertEquals(Step.Wait, road.onFix(at(second % 2 * 3.0), null, second * 1000L))
        assertTrue(road.isStale(60_000L))
    }

    @Test fun drivingAsksAtMostEveryFourSeconds() {
        val lookups = drive(0, 60) { step, now -> assertTrue(step.points.size in 2..12); road.onResult(step.key, limit60, now) }
        assertTrue("$lookups lookups", lookups in 12..15)
        assertFalse(road.isStale(60_000L))
        assertEquals(60, road.result?.speedLimitKmh)
    }

    @Test fun onlyOneRequestAtATime() {
        assertEquals(1, drive(0, 30) { _, _ -> })            // the answer never comes
    }

    @Test fun afterAFailureItWaitsAndThenTriesAgain() {
        val times = mutableListOf<Long>()
        drive(0, 100) { _, now -> times += now; road.onFailure(now) }
        assertTrue("$times", times.size in 3..4 && times.zipWithNext().all { (a, b) -> b - a >= RoadTracker.FAILURE_PAUSE_MS })
    }

    @Test fun theLimitGetsStaleAfterThirtySeconds() {
        drive(0, 10) { step, now -> road.onResult(step.key, limit60, now) }
        assertFalse(road.isStale(35_000L))
        assertTrue(road.isStale(45_000L))
    }

    @Test fun noRoadFoundKeepsTheLastOneUntilItIsStale() {
        drive(0, 10) { step, now -> road.onResult(step.key, limit60, now) }
        drive(11, 50) { step, now -> road.onResult(step.key, null, now) }
        assertEquals(60, road.result?.speedLimitKmh)
        assertTrue(road.isStale(50_000L))
    }

    @Test fun theSamePlaceIsRememberedButNotInTheOtherDirection() {
        var step = Step.Wait as Step
        for (second in 0..3) step = road.onFix(at(second * 15.0), 0f, second * 1000L)
        road.onResult((step as Step.Lookup).key, limit60, 3_000L)
        val place = at(45.0)
        road.onFix(at(200.0), 0f, 10_000L).also { road.onResult((it as Step.Lookup).key, limit60.copy(speedLimitKmh = 90), 10_000L) }
        assertEquals(Step.Known(limit60), road.onFix(place, 0f, 60_000L))
        assertFalse("a remembered road is current, not stale", road.isStale(61_000L))
        road.onFix(at(200.0), 0f, 70_000L)
        assertTrue("other direction: ask again", road.onFix(place, 180f, 80_000L) is Step.Lookup)
    }

    @Test fun packetForTheEsp32() {
        assertArrayEquals(byteArrayOf(0, 0, 0, 4, 0), road.nextPacket(50f, 0L).toByteArray())              // unknown, stale
        drive(0, 5) { step, now -> road.onResult(step.key, limit60, now) }
        assertArrayEquals(byteArrayOf(60, 0, 1, 0, 1), road.nextPacket(50f, 6_000L).toByteArray())         // 60, OSM, fresh
        assertArrayEquals(byteArrayOf(60, 0, 1, 2, 2), road.nextPacket(72f, 6_000L).toByteArray())         // overspeed
        assertArrayEquals(byteArrayOf(60, 0, 1, 0, 3), road.nextPacket(null, 6_000L).toByteArray())        // speed not known
        repeat(252) { road.nextPacket(null, 6_000L) }
        assertEquals(0, road.nextPacket(null, 6_000L).sequenceId)                                          // 255 -> 0
    }
}
