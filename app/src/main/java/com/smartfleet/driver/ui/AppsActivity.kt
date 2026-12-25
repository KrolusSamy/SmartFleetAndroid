package com.smartfleet.driver.ui

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.smartfleet.driver.driving.AppRules
import com.smartfleet.driver.service.SmartFleetService
import com.smartfleet.driver.usage.ForegroundAppTracker
import kotlin.concurrent.thread

/** Every app on this phone with a switch: may it be open while driving? Only changes to the built-in list are saved. */
class AppsActivity : BaseActivity() {
    private data class Item(val packageName: String, val label: String, val kind: String, val byDefault: Boolean)

    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = createPage()
        page.addView(text("Allowed while driving", 24, color("#F4F7FC"), true))
        page.addView(gap(8))
        page.addView(text(
            "Switch on = no warning while driving. This list is only for this phone, and the report names every change. " +
                "The company has its own list on the dashboard: that one decides about the score.",
            13, color("#9BAAC0"), false
        ))
        page.addView(gap(14))
        val back = secondaryButton("Back to the report")
        back.setOnClickListener { finish() }
        page.addView(back, LinearLayout.LayoutParams(-1, dp(48)))
        page.addView(gap(14))
        list = card()
        list.addView(text("Reading the apps on this phone...", 14, color("#C7D2E2"), false))
        page.addView(list)
        thread {
            val items = installed()
            runOnUiThread { if (!isDestroyed) show(items) }
        }
    }

    /** All apps with an icon on the home screen, except this one: allowed ones first, then by name. */
    @Suppress("DEPRECATION")
    private fun installed(): List<Item> {
        val rules = AppRules()
        val tracker = ForegroundAppTracker(applicationContext)
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, 0).mapNotNull { it.activityInfo?.packageName }
            .distinct().filter { it != packageName }.map { name ->
                val (label, category) = tracker.appDetails(name)
                val group = rules.byDefault(name, category)
                Item(name, label, group.text, group.allowed)
            }.sortedWith(compareBy<Item> { !it.byDefault }.thenBy { it.label.lowercase() })
    }

    private fun show(items: List<Item>) {
        list.removeAllViews()
        for ((index, item) in items.withIndex()) {
            if (index > 0) list.addView(divider())
            val control = SwitchCompat(this).apply {
                isChecked = isAllowed(item)
                contentDescription = "Allow " + item.label
                setOnCheckedChangeListener { _, on -> save(item, on) }
            }
            list.addView(switchRow(item.label, item.kind, control))
        }
    }

    private fun saved(key: String): Set<String> = prefs.getStringSet(key, emptySet()).orEmpty()

    private fun isAllowed(item: Item) = when (item.packageName) {
        in saved(SmartFleetService.KEY_BLOCKED_BY_HAND) -> false
        in saved(SmartFleetService.KEY_ALLOWED_BY_HAND) -> true
        else -> item.byDefault
    }

    private fun save(item: Item, on: Boolean) {
        val allowed = saved(SmartFleetService.KEY_ALLOWED_BY_HAND) - item.packageName
        val blocked = saved(SmartFleetService.KEY_BLOCKED_BY_HAND) - item.packageName
        prefs.edit()
            .putStringSet(SmartFleetService.KEY_ALLOWED_BY_HAND, if (on && !item.byDefault) allowed + item.packageName else allowed)
            .putStringSet(SmartFleetService.KEY_BLOCKED_BY_HAND, if (!on && item.byDefault) blocked + item.packageName else blocked)
            .apply()
        // A running service reads the new list at once.
        if (prefs.getBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, false)) runCatching {
            ContextCompat.startForegroundService(
                this, Intent(this, SmartFleetService::class.java).setAction(SmartFleetService.ACTION_UPDATE_SETTINGS)
            )
        }
    }
}
