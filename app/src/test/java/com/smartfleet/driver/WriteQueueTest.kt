package com.smartfleet.driver

import com.smartfleet.driver.ble.WriteQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WriteQueueTest {
    private val queue = WriteQueue<String>(maxWaiting = 5)
    private fun add(target: String, value: Int, newestOnly: Boolean = false) =
        queue.add(WriteQueue.Item(target, byteArrayOf(value.toByte()), 2, newestOnly))
    private fun next() = queue.take()?.let { it.target + it.bytes[0] }

    @Test fun oneWriteAtATimeInOrder() {
        add("usage", 1); add("usage", 2)
        assertEquals("usage1", next())
        assertNull("the first one is still running", next())
        queue.finished()
        assertEquals("usage2", next())
    }

    @Test fun onlyTheNewestPositionIsKept() {
        add("gps", 1, true); add("usage", 7); add("road", 5, true); add("gps", 2, true); add("gps", 3, true)
        val sent = generateSequence { next().also { queue.finished() } }.toList()
        assertEquals(listOf("usage7", "road5", "gps3"), sent)
    }

    @Test fun itNeverGrowsWithoutLimit() {
        for (i in 1..100) add("usage", i)
        assertEquals(5, queue.size)
        assertEquals("usage96", next())
    }

    @Test fun clearFreesARunningWrite() {
        add("usage", 1); next(); queue.clear(); add("usage", 2)
        assertEquals("usage2", next())
    }
}
