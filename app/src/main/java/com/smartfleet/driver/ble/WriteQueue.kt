package com.smartfleet.driver.ble

/**
 * Android allows one BLE write at a time. This queue keeps the rest in order, never grows without limit, and keeps only
 * the newest GPS fix and road packet, because an old position is of no use to the ESP32.
 * No Android classes here, so it can be tested on a PC: see app/src/test.
 */
class WriteQueue<T>(private val maxWaiting: Int = 60) {
    class Item<T>(val target: T, val bytes: ByteArray, val type: Int, val newestOnly: Boolean)

    private val waiting = ArrayDeque<Item<T>>()
    private var inFlight = false

    @Synchronized
    fun add(item: Item<T>) {
        if (item.newestOnly) waiting.removeAll { it.newestOnly && it.target == item.target }
        while (waiting.size >= maxWaiting) waiting.removeFirst()
        waiting.addLast(item)
    }

    /** The next write, or null when one is still running or nothing waits. */
    @Synchronized
    fun take(): Item<T>? {
        if (inFlight || waiting.isEmpty()) return null
        inFlight = true
        return waiting.removeFirst()
    }

    /** The running write ended: answered, refused or given up. */
    @Synchronized
    fun finished() {
        inFlight = false
    }

    @Synchronized
    fun clear() {
        waiting.clear()
        inFlight = false
    }

    val size: Int @Synchronized get() = waiting.size
}
