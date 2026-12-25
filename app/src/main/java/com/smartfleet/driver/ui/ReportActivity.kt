package com.smartfleet.driver.ui

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import com.smartfleet.driver.driving.DrivingLog
import com.smartfleet.driver.driving.DrivingReport
import com.smartfleet.driver.driving.PhoneUse
import com.smartfleet.driver.service.SmartFleetService
import java.util.Calendar

/** Phone use while driving: today, the last 7 days or the last 30 days. It can be sent with any app. */
class ReportActivity : BaseActivity() {
    private var days = 1
    private lateinit var page: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        days = savedInstanceState?.getInt(STATE_DAYS) ?: 1
        page = createPage()
        show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_DAYS, days)
    }

    private fun show() {
        page.removeAllViews()
        val now = System.currentTimeMillis()
        val from = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, 1 - days)
        }.timeInMillis
        val report = DrivingReport(DrivingLog(filesDir).read(from, now + 1), from, now)
        val byHand = changedByHand()

        page.addView(text("Phone use while driving", 24, color("#F4F7FC"), true))
        page.addView(gap(14))
        val periods = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, count) in listOf("Today" to 1, "7 days" to 7, "30 days" to 30)) {
            val button = if (count == days) primaryButton(label) else secondaryButton(label)
            button.setOnClickListener { days = count; show() }
            periods.addView(button, LinearLayout.LayoutParams(0, dp(46), 1f).apply { if (count > 1) leftMargin = dp(8) })
        }
        page.addView(periods)
        page.addView(gap(14))

        val result = card()
        result.addView(text(report.verdict(), 17, color(if (report.notAllowed.isEmpty()) "#F4F7FC" else "#FF7B72"), true))
        result.addView(line(report.drivingLine()))
        page.addView(result)

        section("NOT ALLOWED WHILE DRIVING", report.notAllowedApps.map(report::totalLine), "None")
        section("OK WHILE DRIVING", report.allowedApps.map(report::totalLine), "None")
        if (report.notAllowed.isNotEmpty()) section("DETAILS", report.notAllowed.takeLast(50).reversed().map(report::useLine), "")
        page.addView(gap(12))
        page.addView(line(report.watchedLine()))
        if (byHand.isNotEmpty()) page.addView(line("Changed by hand on this phone: " + byHand.joinToString(", ")))
        page.addView(gap(18))

        val send = primaryButton("Send the report")
        send.setOnClickListener {
            val content = report.text(
                prefs.getString(SmartFleetService.KEY_CAR, SmartFleetService.DEFAULT_CAR).orEmpty(),
                prefs.getString(SmartFleetService.KEY_DRIVER, "").orEmpty(), byHand
            )
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "SmartFleet phone use report").putExtra(Intent.EXTRA_TEXT, content)
            startActivity(Intent.createChooser(intent, "Send the report"))
        }
        page.addView(send, LinearLayout.LayoutParams(-1, dp(54)))
        val allow = secondaryButton("Choose the allowed apps")
        allow.setOnClickListener { startActivity(Intent(this, AppsActivity::class.java)) }
        page.addView(allow, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
        val back = secondaryButton("Back")
        back.setOnClickListener { finish() }
        page.addView(back, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
    }

    private fun section(title: String, lines: List<String>, empty: String) {
        page.addView(gap(16))
        page.addView(sectionTitle(title))
        val box = card()
        if (lines.isEmpty()) box.addView(line(empty)) else lines.forEach { box.addView(line(it)) }
        page.addView(box)
    }

    private fun line(value: String) = text(value, 14, color("#C7D2E2"), false).apply { setPadding(0, dp(4), 0, dp(4)) }

    /** Names of the apps that were changed on this phone. The report shows them, so nobody can hide an app this way. */
    private fun changedByHand(): List<String> {
        val labels = DrivingLog(filesDir).read(0L, Long.MAX_VALUE).filterIsInstance<PhoneUse>().associate { it.packageName to it.label }
        fun names(key: String, word: String) = prefs.getStringSet(key, emptySet()).orEmpty().map { (labels[it] ?: nameOf(it)) + " (" + word + ")" }
        return (names(SmartFleetService.KEY_ALLOWED_BY_HAND, "allowed") + names(SmartFleetService.KEY_BLOCKED_BY_HAND, "not allowed")).sorted()
    }

    @Suppress("DEPRECATION")
    private fun nameOf(packageName: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    /** Back from the list of apps: the names may have changed. */
    override fun onRestart() {
        super.onRestart()
        show()
    }

    private companion object {
        const val STATE_DAYS = "days"
    }
}
