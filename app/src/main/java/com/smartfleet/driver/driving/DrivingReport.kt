package com.smartfleet.driver.driving

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Adds up the log for one period. No Android classes here: see app/src/test. */
class DrivingReport(
    entries: List<LogEntry>,
    private val from: Long,
    private val to: Long,
    private val zone: TimeZone = TimeZone.getDefault()
) {
    data class AppTotal(val label: String, val group: AppGroup, val times: Int, val seconds: Long)

    val drives = entries.filterIsInstance<Drive>()
    val km = drives.sumOf { it.km }
    val movingSeconds = drives.sumOf { it.movingSeconds }
    private val uses = entries.filterIsInstance<PhoneUse>()
    val notAllowed = uses.filter { !it.group.allowed }
    val notAllowedSeconds = notAllowed.sumOf { it.seconds }
    val notAllowedApps = totals(notAllowed)
    val allowedApps = totals(uses.filter { it.group.allowed })
    val watched = entries.filterIsInstance<Watched>()

    private fun totals(list: List<PhoneUse>) = list.groupBy { it.packageName }.values
        .map { same -> AppTotal(same.last().label, same.last().group, same.size, same.sumOf { it.seconds }) }
        .sortedByDescending { it.seconds }

    /** The result in one sentence. It never says "fine" when nothing was watched. */
    fun verdict(): String = when {
        watched.isEmpty() -> "Nothing was monitored in this period."
        notAllowed.isNotEmpty() ->
            "Phone used " + times(notAllowed.size) + " in a way that is not allowed while driving, " + duration(notAllowedSeconds) + " in total."
        drives.isEmpty() -> "No driving in the monitored time."
        else -> "Good: no forbidden app was used while driving."
    }

    fun drivingLine(): String =
        if (drives.isEmpty()) "Driving: none" else
            "Driving: " + drives.size + (if (drives.size == 1) " trip, " else " trips, ") +
                String.format(Locale.US, "%.1f km, ", km) + duration(movingSeconds) + " moving"

    fun useLine(use: PhoneUse): String =
        format("d MMM HH:mm", use.start) + "  " + use.label + " (" + use.group.text + "), " + duration(use.seconds) + ", up to " + use.topKmh + " km/h"

    fun totalLine(app: AppTotal): String = app.label + " (" + app.group.text + "): " + times(app.times) + ", " + duration(app.seconds)

    fun watchedLine(): String = if (watched.isEmpty()) "Monitoring was off." else
        "Monitoring was on: " + watched.joinToString(", ") { format("d MMM HH:mm", it.start) + " to " + format("HH:mm", it.end) } +
            ". Phone use outside these times is not known."

    /** The whole report as text, to send with any app. */
    fun text(car: String, driver: String, allowedByHand: List<String>): String = buildString {
        appendLine("SmartFleet phone use report")
        appendLine("Car " + car + ", driver " + driver.ifBlank { "not entered" })
        appendLine(format("d MMM yyyy", from) + " to " + format("d MMM yyyy HH:mm", to))
        appendLine()
        appendLine(verdict())
        appendLine(drivingLine())
        if (notAllowedApps.isNotEmpty()) {
            appendLine()
            appendLine("NOT ALLOWED WHILE DRIVING")
            notAllowedApps.forEach { appendLine("- " + totalLine(it)) }
        }
        if (allowedApps.isNotEmpty()) {
            appendLine()
            appendLine("OK WHILE DRIVING")
            allowedApps.forEach { appendLine("- " + totalLine(it)) }
        }
        if (notAllowed.isNotEmpty()) {
            appendLine()
            appendLine("DETAILS")
            notAllowed.takeLast(MAX_DETAILS).forEach { use ->
                append("- " + useLine(use))
                if (use.latitude != null && use.longitude != null) {
                    append(String.format(Locale.US, ", https://maps.google.com/?q=%.5f,%.5f", use.latitude, use.longitude))
                }
                appendLine()
            }
            if (notAllowed.size > MAX_DETAILS) appendLine("(the newest " + MAX_DETAILS + " of " + notAllowed.size + ")")
        }
        appendLine()
        appendLine(watchedLine())
        if (allowedByHand.isNotEmpty()) appendLine("Allowed by hand on this phone: " + allowedByHand.joinToString(", "))
        append("An app counts after 3 seconds in front while the phone moves faster than 10 km/h. ")
        append("The phone cannot tell a driver from a passenger.")
    }

    private fun format(pattern: String, time: Long) =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = zone }.format(Date(time))

    companion object {
        private const val MAX_DETAILS = 50

        fun times(count: Int) = if (count == 1) "1 time" else "$count times"

        fun duration(seconds: Long): String = when {
            seconds < 60 -> "$seconds s"
            seconds < 3600 -> "${seconds / 60} min" + if (seconds % 60 > 0) " ${seconds % 60} s" else ""
            else -> "${seconds / 3600} h ${seconds % 3600 / 60} min"
        }
    }
}
