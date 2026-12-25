package com.smartfleet.driver.driving

import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

sealed interface LogEntry { val start: Long }

/** One app in front while the car moved. */
data class PhoneUse(
    override val start: Long,
    val seconds: Long,
    val packageName: String,
    val label: String,
    val group: AppGroup,
    val topKmh: Int,
    val latitude: Double?,
    val longitude: Double?
) : LogEntry

data class Drive(override val start: Long, val end: Long, val movingSeconds: Long, val km: Double, val topKmh: Int) : LogEntry

/** The time in which phone use was really watched. Everything outside it is unknown, and the report says so. */
data class Watched(override val start: Long, val end: Long) : LogEntry

/**
 * The driving log on this phone: one line per entry in a text file, kept for 30 days.
 * What is still running (the drive, the watched time) is saved every minute in a second file, so that it is not lost
 * when Android ends the app or the battery is empty.
 */
class DrivingLog(directory: File) {
    private val file = File(directory, "driving_log.txt")
    private val openFile = File(directory, "driving_log_open.txt")

    fun add(entry: LogEntry) = synchronized(LOCK) { file.appendText(encode(entry) + "\n") }

    fun read(from: Long, to: Long): List<LogEntry> = synchronized(LOCK) {
        (lines(file) + lines(openFile)).mapNotNull(::decode).filter { entry ->
            // Watched time that began before the period still covers a part of it.
            entry.start < to && (if (entry is Watched) entry.end else entry.start) >= from
        }.sortedBy { it.start }
    }

    /** Replaces what is still running. */
    fun saveOpen(entries: List<LogEntry>) = synchronized(LOCK) {
        openFile.writeText(entries.joinToString("") { encode(it) + "\n" })
    }

    /** At the start: what was running when the app was ended becomes part of the log. */
    fun recoverOpen() = synchronized(LOCK) {
        val left = lines(openFile).mapNotNull(::decode)
        left.forEach { file.appendText(encode(it) + "\n") }
        openFile.delete()
        Unit
    }

    fun removeOlderThan(time: Long) = synchronized(LOCK) {
        val all = lines(file)
        val keep = all.filter { line -> decode(line)?.let { it.start >= time } ?: false }
        if (keep.size < all.size) {
            val fresh = File(file.path + ".new")
            fresh.writeText(keep.joinToString("") { it + "\n" })
            if (!fresh.renameTo(file)) throw IOException("could not replace the driving log")
        }
    }

    private fun lines(source: File): List<String> = if (source.exists()) source.readLines().filter { it.isNotBlank() } else emptyList()

    companion object {
        private val LOCK = Any()

        fun encode(entry: LogEntry): String = when (entry) {
            is PhoneUse -> listOf(
                "use", entry.start, entry.seconds, entry.packageName, entry.label, entry.group.name, entry.topKmh,
                entry.latitude ?: "", entry.longitude ?: ""
            )
            is Drive -> listOf("drive", entry.start, entry.end, entry.movingSeconds, entry.km, entry.topKmh)
            is Watched -> listOf("watched", entry.start, entry.end)
        }.joinToString("\t") { URLEncoder.encode(it.toString(), "UTF-8") }

        /** Null for a damaged line, for example when the battery died while it was written. */
        fun decode(line: String): LogEntry? = runCatching {
            val part = line.split("\t").map { URLDecoder.decode(it, "UTF-8") }
            when (part[0]) {
                "use" -> PhoneUse(
                    part[1].toLong(), part[2].toLong(), part[3], part[4], AppGroup.valueOf(part[5]), part[6].toInt(),
                    part[7].toDoubleOrNull(), part[8].toDoubleOrNull()
                )
                "drive" -> Drive(part[1].toLong(), part[2].toLong(), part[3].toLong(), part[4].toDouble(), part[5].toInt())
                "watched" -> Watched(part[1].toLong(), part[2].toLong())
                else -> null
            }
        }.getOrNull()
    }
}
