package com.smartfleet.driver.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.smartfleet.driver.driving.DrivingReport
import com.smartfleet.driver.service.LiveState
import com.smartfleet.driver.service.SmartFleetService
import com.smartfleet.driver.usage.UsageAccess
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : BaseActivity() {
    private lateinit var themeButton: Button
    private lateinit var liveDot: TextView
    private lateinit var connectionTitle: TextView
    private lateinit var connectionDetail: TextView
    private lateinit var phoneTitle: TextView
    private lateinit var phoneDetail: TextView
    private lateinit var appsTitle: TextView
    private lateinit var appsDetail: TextView
    private lateinit var roadLimitTitle: TextView
    private lateinit var roadLimitDetail: TextView
    private lateinit var carInput: EditText
    private lateinit var driverInput: EditText
    private lateinit var checkTitle: TextView
    private lateinit var testButton: Button
    private lateinit var checkDetail: TextView
    private var askedForNotifications = false
    private lateinit var gpsSwitch: SwitchCompat
    private lateinit var usageSwitch: SwitchCompat
    private lateinit var roadSwitch: SwitchCompat
    private lateinit var permissionSummary: TextView
    private lateinit var actionHint: TextView

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { answers ->
        // After two refusals Android does not ask again and the button would do nothing: open the app's settings instead.
        val blocked = answers.filterValues { !it }.keys.any {
            it != Manifest.permission.POST_NOTIFICATIONS && !ActivityCompat.shouldShowRequestPermissionRationale(this, it)
        }
        if (blocked) {
            actionHint.text = "If Android did not ask, open Permissions on the page that just appeared and allow it there."
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        refreshStatus()
        updateRunningService()
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshStatus()
            window.decorView.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = createPage()

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandIcon = android.widget.ImageView(this).apply {
            setImageResource(com.smartfleet.driver.R.drawable.ic_smartfleet_foreground)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }
        header.addView(brandIcon, LinearLayout.LayoutParams(dp(48), dp(48)))
        val brandCopy = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
            addView(text("SMART FLEET", 15, color("#F4F7FC"), true))
            addView(text("DRIVER COMPANION", 10, color("#42D6B2"), true))
        }
        header.addView(brandCopy, LinearLayout.LayoutParams(0, -2, 1f))
        themeButton = secondaryButton(if (darkMode) "☀ Day" else "☾ Night").apply {
            setOnClickListener {
                darkMode = !darkMode
                prefs.edit().putBoolean(SmartFleetService.KEY_DARK_MODE, darkMode).apply()
                recreate()
            }
        }
        header.addView(themeButton, LinearLayout.LayoutParams(dp(94), dp(42)))
        page.addView(header)
        page.addView(text("Your drive,\nyour data.", 32, color("#F4F7FC"), true).apply {
            setPadding(0, dp(9), 0, dp(6))
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        })
        page.addView(text("Choose exactly what your phone shares with the vehicle unit.", 14, color("#9BAAC0"), false))
        page.addView(gap(22))

        val connectionCard = card()
        val connectionTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        liveDot = TextView(this).apply {
            text = "●"
            textSize = 16f
            setTextColor(color("#F4B860"))
        }
        connectionTop.addView(liveDot)
        connectionTop.addView(text("  VEHICLE CONNECTION", 11, color("#9BAAC0"), true))
        connectionCard.addView(connectionTop)
        connectionTitle = text("Not connected", 20, color("#F4F7FC"), true).apply {
            setPadding(0, dp(12), 0, dp(3))
        }
        connectionDetail = text("Looking for your SmartFleet unit when sharing starts.", 13, color("#9BAAC0"), false)
        connectionCard.addView(connectionTitle)
        connectionCard.addView(connectionDetail)
        page.addView(connectionCard)
        page.addView(gap(18))

        page.addView(sectionTitle("PHONE USE WHILE DRIVING"))
        val checkCard = card()
        checkTitle = text("Not monitoring", 20, color("#F4F7FC"), true)
        checkDetail = text("", 13, color("#9BAAC0"), false).apply { setPadding(0, dp(5), 0, 0) }
        checkCard.addView(checkTitle)
        checkCard.addView(checkDetail)
        val reportButton = secondaryButton("Open the report")
        reportButton.setOnClickListener { startActivity(Intent(this, ReportActivity::class.java)) }
        checkCard.addView(reportButton, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(14) })
        testButton = secondaryButton("Test mode")
        testButton.setOnClickListener {
            LiveState.testMode = !LiveState.testMode
            refreshCheckCard()
        }
        checkCard.addView(testButton, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(9) })
        page.addView(checkCard)
        page.addView(gap(18))

        page.addView(sectionTitle("ON THIS PHONE"))
        val phoneCard = card()
        phoneTitle = text("No position yet", 20, color("#F4F7FC"), true)
        phoneDetail = text("", 12, color("#9BAAC0"), false).apply { setPadding(0, dp(5), 0, dp(12)) }
        appsTitle = text("", 14, color("#C7D2E2"), true).apply { setPadding(0, dp(12), 0, 0) }
        appsDetail = text("", 12, color("#9BAAC0"), false).apply { setPadding(0, dp(5), 0, 0) }
        phoneCard.addView(phoneTitle)
        phoneCard.addView(phoneDetail)
        phoneCard.addView(divider())
        phoneCard.addView(appsTitle)
        phoneCard.addView(appsDetail)
        page.addView(phoneCard)
        page.addView(gap(18))

        page.addView(sectionTitle("ROAD INTELLIGENCE"))
        val roadCard = card()
        roadLimitTitle = text("Speed limit: unknown", 20, color("#F4F7FC"), true)
        roadLimitDetail = text(
            "Waiting for an OpenStreetMap road match. Only mapped posted limits are displayed.",
            12, color("#9BAAC0"), false
        ).apply { setPadding(0, dp(5), 0, 0) }
        roadCard.addView(roadLimitTitle)
        roadCard.addView(roadLimitDetail)
        page.addView(roadCard)
        page.addView(text("Map data © OpenStreetMap contributors • Road matching by Valhalla", 10, color("#8091A8"), false).apply {
            setPadding(dp(3), dp(7), 0, 0)
        })
        page.addView(gap(18))

        page.addView(sectionTitle("VEHICLE"))
        val vehicleCard = card()
        vehicleCard.addView(text("Assigned vehicle number", 13, color("#C7D2E2"), true))
        carInput = inputField(prefs.getString(SmartFleetService.KEY_CAR, SmartFleetService.DEFAULT_CAR).orEmpty(), "e.g. NU-001")
        vehicleCard.addView(carInput, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(9) })
        vehicleCard.addView(text("Driver name (report and dashboard)", 13, color("#C7D2E2"), true).apply { setPadding(0, dp(14), 0, 0) })
        driverInput = inputField(prefs.getString(SmartFleetService.KEY_DRIVER, "").orEmpty(), "e.g. Ahmed Ali")
        vehicleCard.addView(driverInput, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(9) })
        page.addView(vehicleCard)
        page.addView(gap(18))

        page.addView(sectionTitle("DATA SHARING"))
        val sharingCard = card()
        gpsSwitch = SwitchCompat(this).apply {
            isChecked = prefs.getBoolean(SmartFleetService.KEY_SHARE_GPS, false)
            contentDescription = "Share GPS location"
        }
        usageSwitch = SwitchCompat(this).apply {
            isChecked = prefs.getBoolean(SmartFleetService.KEY_SHARE_USAGE, false)
            contentDescription = "Share app usage"
        }
        roadSwitch = SwitchCompat(this).apply {
            isChecked = prefs.getBoolean(SmartFleetService.KEY_SHARE_ROAD, false)
            isEnabled = true
            contentDescription = "Share OpenStreetMap road speed-limit context"
        }
        sharingCard.addView(switchRow(
            "GPS location",
            "Show your position and speed here, and send them to the ESP32 while it is connected.",
            gpsSwitch
        ))
        sharingCard.addView(divider())
        sharingCard.addView(switchRow(
            "App usage",
            "Check which app is in front while the car moves. Maps, calls and music are fine. Chat, social media, video, games and other apps give a warning and go into the report. Requires Usage Access and location.",
            usageSwitch
        ))
        sharingCard.addView(divider())
        sharingCard.addView(switchRow(
            "OpenStreetMap road intelligence",
            "Match your GPS trace to an OSM road and show its posted speed limit when mapped; otherwise the limit is unknown. Needs internet.",
            roadSwitch
        ))
        page.addView(sharingCard)
        page.addView(gap(9))
        page.addView(text("All sharing switches are OFF by default. Road names and limits are free data of OpenStreetMap.", 12, color("#8091A8"), false))
        page.addView(gap(20))

        page.addView(sectionTitle("ANDROID PERMISSIONS"))
        val permissionCard = card()
        permissionSummary = text("", 13, color("#C7D2E2"), false)
        permissionCard.addView(permissionSummary)
        val permissionButton = secondaryButton("Grant location & Bluetooth")
        permissionButton.setOnClickListener { requestRuntimePermissions() }
        permissionCard.addView(permissionButton, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(14) })
        val usagePermissionButton = secondaryButton("Open Usage Access settings")
        usagePermissionButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        permissionCard.addView(usagePermissionButton, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(9) })
        page.addView(permissionCard)
        page.addView(gap(20))

        val startButton = primaryButton("Start sharing")
        startButton.setOnClickListener { startSharing() }
        page.addView(startButton, LinearLayout.LayoutParams(-1, dp(54)))
        val stopButton = secondaryButton("Stop sharing")
        stopButton.setOnClickListener { stopSharing() }
        page.addView(stopButton, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })

        actionHint = text("", 12, color("#9BAAC0"), false).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(14), dp(12), 0)
        }
        page.addView(actionHint)
        page.addView(gap(12))
        val privacyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(14), dp(15), dp(14))
            background = rounded("#0D1D2C", 14)
        }
        privacyCard.addView(text("WHO SEES YOUR DATA", 11, color("#42D6B2"), true))
        privacyCard.addView(text(
            "The app works on its own. When the car unit (ESP32) is near, it gets only the data you switch on above, and the company sees it on its dashboard. The open app is shown there while the car moves; in a break only that the phone is connected. For the speed limit, your last positions are sent to the public Valhalla road service.",
            12, color("#9BAAC0"), false
        ).apply { setPadding(0, dp(7), 0, 0) })
        page.addView(privacyCard)

        gpsSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(SmartFleetService.KEY_SHARE_GPS, checked).apply()
            if (checked && !hasLocationPermission()) requestRuntimePermissions()
            updateRunningService()
            refreshStatus()
        }
        usageSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(SmartFleetService.KEY_SHARE_USAGE, checked).apply()
            if (checked && !hasLocationPermission()) requestRuntimePermissions()
            if (checked && !UsageAccess.isGranted(this)) {
                actionHint.text = "Allow Usage Access in Android settings to enable app-usage sharing."
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
            updateRunningService()
            refreshStatus()
        }
        roadSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(SmartFleetService.KEY_SHARE_ROAD, checked).apply()
            if (checked && !hasLocationPermission()) requestRuntimePermissions()
            updateRunningService()
            refreshStatus()
        }
        refreshStatus()
    }

    private fun startSharing() {
        val shareGps = gpsSwitch.isChecked
        val shareUsage = usageSwitch.isChecked
        val shareRoad = roadSwitch.isChecked
        if (!shareGps && !shareUsage && !shareRoad) {
            actionHint.text = "Turn on at least one sharing option before starting."
            return
        }
        if (!hasBluetoothPermissions()) {
            actionHint.text = "Bluetooth permission is required to connect to the ESP32."
            requestRuntimePermissions()
            return
        }
        if (needsLocationPermission() && !hasLocationPermission()) {
            actionHint.text = if (shareGps || shareRoad || shareUsage) "Location permission is required, also to know whether the car is moving."
                else "Android 11 and older need the location permission to find the ESP32 over Bluetooth."
            requestRuntimePermissions()
            return
        }
        if (shareUsage && !UsageAccess.isGranted(this)) {
            actionHint.text = "Grant Usage Access because App usage sharing is enabled."
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            return
        }
        val car = typedCarNumber()
        prefs.edit()
            .putString(SmartFleetService.KEY_CAR, car)
            .putString(SmartFleetService.KEY_DRIVER, driverInput.text.toString().trim())
            .putBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, true)
            .apply()
        val intent = Intent(this, SmartFleetService::class.java)
            .putExtra(SmartFleetService.EXTRA_CAR_NUMBER, car)
        ContextCompat.startForegroundService(this, intent)
        actionHint.text = "Starting one-way sharing. The app also works without the ESP32."
        // The warning "Put the phone away" is a notification.
        if (Build.VERSION.SDK_INT >= 33 && !askedForNotifications &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedForNotifications = true
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        refreshStatus()
    }

    private fun stopSharing() {
        prefs.edit().putBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, false).apply()
        stopService(Intent(this, SmartFleetService::class.java))
        prefs.edit().putString(SmartFleetService.KEY_STATUS, "Sharing stopped").apply()
        actionHint.text = "Data sharing is stopped."
        refreshStatus()
    }

    private fun typedCarNumber() = carInput.text.toString().trim().ifBlank { SmartFleetService.DEFAULT_CAR }

    private fun updateRunningService() {
        if (prefs.getBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, false)) {
            // Android 14 stops an app that starts this service without the Bluetooth permission.
            if (!hasBluetoothPermissions()) {
                stopSharing()
                actionHint.text = "Sharing stopped: the Bluetooth permission was taken back. Allow it and press Start."
                return
            }
            val intent = Intent(this, SmartFleetService::class.java).setAction(SmartFleetService.ACTION_UPDATE_SETTINGS)
            ContextCompat.startForegroundService(this, intent)
        }
    }

    private fun requestRuntimePermissions() {
        val requested = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            requested += Manifest.permission.BLUETOOTH_SCAN
            requested += Manifest.permission.BLUETOOTH_CONNECT
        } else {
            requested += Manifest.permission.ACCESS_FINE_LOCATION
            requested += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (needsLocationPermission()) {
            requested += Manifest.permission.ACCESS_FINE_LOCATION
            requested += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33) requested += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(requested.distinct().toTypedArray())
    }

    /** GPS and road lookup need it, and app use is only judged while the car moves. Android 11 and older also need it for a Bluetooth search. */
    private fun needsLocationPermission() =
        gpsSwitch.isChecked || roadSwitch.isChecked || usageSwitch.isChecked || Build.VERSION.SDK_INT < 31

    private fun refreshStatus() {
        val locationGranted = hasLocationPermission()
        val bluetoothGranted = hasBluetoothPermissions()
        val usageGranted = UsageAccess.isGranted(this)
        permissionSummary.text = "Bluetooth: " + granted(bluetoothGranted) +
            "\nLocation: " + (if (needsLocationPermission()) granted(locationGranted) else "Not required (all switches OFF)") +
            "\nRoad lookup: ready, needs internet" +
            "\nUsage Access: " + (if (usageSwitch.isChecked) granted(usageGranted) else "Not required (App usage OFF)")

        val status = prefs.getString(SmartFleetService.KEY_STATUS, "Not connected") ?: "Not connected"
        connectionTitle.text = when (LiveState.link) {
            LiveState.Link.CONNECTED -> "Connected"
            LiveState.Link.SEARCHING -> "Searching for ESP32"
            LiveState.Link.OFF -> if (status.contains("Sharing stopped", true)) "Sharing stopped" else "Not connected"
        }
        liveDot.setTextColor(color(when (LiveState.link) {
            LiveState.Link.CONNECTED -> "#42D6B2"
            LiveState.Link.SEARCHING -> "#F4B860"
            LiveState.Link.OFF -> "#70819A"
        }))
        connectionDetail.text = if (LiveState.link == LiveState.Link.SEARCHING)
            status + "\nThe app keeps working on this phone without it." else status
        refreshPhoneCard()
        refreshCheckCard()

        val speedLimit = prefs.getInt(SmartFleetService.KEY_ROAD_LIMIT_KMH, 0)
        val roadName = prefs.getString(SmartFleetService.KEY_ROAD_NAME, "").orEmpty()
        val roadType = prefs.getString(SmartFleetService.KEY_ROAD_CLASS, "").orEmpty()
        val roadStale = prefs.getBoolean(SmartFleetService.KEY_ROAD_STALE, true)
        roadLimitTitle.text = when {
            speedLimit > 0 -> "Posted speed limit: " + speedLimit + " km/h" + if (roadStale) "  •  STALE" else ""
            roadStale -> "Posted speed limit: unknown"
            else -> "Posted speed limit: not mapped"
        }
        val roadDetails = listOf(roadName, roadType).filter { it.isNotBlank() }.joinToString(" • ")
        roadLimitDetail.text = when {
            LiveState.roadStatus.isNotBlank() -> listOf(LiveState.roadStatus, roadDetails).filter { it.isNotBlank() }.joinToString("\n")
            roadDetails.isNotBlank() -> roadDetails
            roadStale -> "No fresh road match yet. Move at least 35 m to request a new lookup."
            speedLimit == 0 -> "The road was matched, but no posted speed limit is mapped in OSM."
            else -> "OSM road attributes received."
        }

        actionHint.text = if (prefs.getBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, false)) {
            "Sharing is active. The switches above control each data stream."
        } else if (actionHint.text.isNullOrBlank()) {
            "Sharing is currently off."
        } else actionHint.text
    }

    private fun refreshPhoneCard() {
        val running = LiveState.link != LiveState.Link.OFF
        val fix = LiveState.fix
        phoneTitle.text = when {
            !running -> "Press Start sharing"
            fix == null -> "No position yet"
            fix.speedKmh == null -> "Position found"
            else -> fix.speedKmh.roundToInt().toString() + " km/h"
        }
        phoneDetail.text = when {
            !running -> "Your speed, position and used apps appear here."
            fix != null -> String.format(
                Locale.US, "%.5f, %.5f  •  ±%.0f m  •  %d s ago",
                fix.latitude, fix.longitude, fix.accuracyMeters,
                ((System.currentTimeMillis() - fix.atMillis) / 1000L).coerceAtLeast(0L)
            )
            else -> LiveState.gpsProblem
        }
        val recent = LiveState.recentApps
        appsTitle.text = when {
            !usageSwitch.isChecked -> "App usage is switched off"
            LiveState.currentApp != null -> "In front now: " + LiveState.currentApp?.label
            else -> "Apps used since Start"
        }
        appsDetail.text = when {
            !usageSwitch.isChecked -> ""
            recent.isEmpty() -> if (running) "None yet. Open another app for a few seconds and come back." else "None"
            else -> recent.joinToString("\n") { use ->
                clock.format(Date(use.endedAtMillis)) + "  " + use.label + ", " + duration(use.seconds) +
                    (use.speedKmh?.let { ", at " + it.roundToInt() + " km/h" } ?: "")
            }
        }
    }

    private fun refreshCheckCard() {
        val running = LiveState.link != LiveState.Link.OFF
        val app = LiveState.currentApp
        val forbidden = LiveState.driving && app != null && !app.group.allowed
        testButton.isEnabled = running && usageSwitch.isChecked
        testButton.text = when {
            !testButton.isEnabled -> "Test mode: press Start sharing first"
            LiveState.testMode -> "Test mode is ON: tap to end it"
            else -> "Test mode (car standing)"
        }
        checkTitle.text = when {
            !running -> "Not monitoring"
            !usageSwitch.isChecked -> "Switched off (App usage)"
            !LiveState.watching -> "Not monitoring yet"
            forbidden -> "Not allowed now: " + app?.label
            LiveState.testMode -> "TEST: open Chrome or WhatsApp for 5 s"
            LiveState.driving -> "Driving, phone use is OK"
            else -> "Not driving"
        }
        checkTitle.setTextColor(color(if (forbidden) "#FF7B72" else "#F4F7FC"))
        val today = "Not allowed today: " + DrivingReport.times(LiveState.notAllowedToday)
        checkDetail.text = when {
            !running -> "Turn on App usage and press Start sharing before you drive."
            !usageSwitch.isChecked -> "Turn it on to check which app is used while driving."
            !UsageAccess.isGranted(this) -> "Usage Access is missing."
            !LiveState.watching -> "Waiting for GPS, to know whether the car is moving."
            LiveState.driving && app != null -> "In front: " + app.label + " (" + app.group.text + ")\n" + today
            else -> today
        }
    }

    private val clock = SimpleDateFormat("HH:mm", Locale.US)

    private fun duration(seconds: Long) = DrivingReport.duration(seconds)

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasBluetoothPermissions(): Boolean = Build.VERSION.SDK_INT < 31 ||
        (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
         ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)

    private fun granted(value: Boolean) = if (value) "Granted" else "Not granted"

    override fun onResume() {
        super.onResume()
        updateRunningService()
        window.decorView.removeCallbacks(refreshRunnable)
        window.decorView.post(refreshRunnable)
    }

    override fun onPause() {
        window.decorView.removeCallbacks(refreshRunnable)       // nothing to draw while the app is not on the screen
        if (!prefs.getBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, false)) {
            prefs.edit().putString(SmartFleetService.KEY_CAR, typedCarNumber()).apply()     // keep what was typed
        }
        prefs.edit().putString(SmartFleetService.KEY_DRIVER, driverInput.text.toString().trim()).apply()
        super.onPause()
    }
}
