package com.smartfleet.driver.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.smartfleet.driver.BuildConfig
import com.smartfleet.driver.service.SmartFleetService
import com.smartfleet.driver.usage.UsageAccess

class MainActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences(SmartFleetService.PREFS, MODE_PRIVATE) }
    private var darkMode = true
    private lateinit var themeButton: Button
    private lateinit var connectionTitle: TextView
    private lateinit var connectionDetail: TextView
    private lateinit var roadLimitTitle: TextView
    private lateinit var roadLimitDetail: TextView
    private lateinit var carInput: EditText
    private lateinit var gpsSwitch: SwitchCompat
    private lateinit var usageSwitch: SwitchCompat
    private lateinit var roadSwitch: SwitchCompat
    private lateinit var permissionSummary: TextView
    private lateinit var actionHint: TextView

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshStatus()
        updateRunningService()
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!isFinishing && ::connectionTitle.isInitialized) {
                refreshStatus()
                window.decorView.postDelayed(this, 1200L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        darkMode = prefs.getBoolean(SmartFleetService.KEY_DARK_MODE, true)
        window.statusBarColor = color("#08101E")
        window.navigationBarColor = color("#08101E")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            window.decorView.systemUiVisibility = if (darkMode) 0 else
                (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(color("#08101E"))
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }
        scroll.addView(page)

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
        val liveDot = TextView(this).apply {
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
        page.addView(gap(14))

        page.addView(sectionTitle("ROAD INTELLIGENCE"))
        val roadCard = card()
        roadLimitTitle = text("Speed limit: unknown", 20, color("#F4F7FC"), true)
        roadLimitDetail = text(
            if (BuildConfig.HERE_API_KEY.isNotBlank()) "Waiting for a mapped road segment."
            else "Add a HERE API key to enable road speed-limit lookup.",
            12, color("#9BAAC0"), false
        ).apply { setPadding(0, dp(5), 0, 0) }
        roadCard.addView(roadLimitTitle)
        roadCard.addView(roadLimitDetail)
        page.addView(roadCard)
        page.addView(gap(18))

        page.addView(sectionTitle("VEHICLE"))
        val vehicleCard = card()
        vehicleCard.addView(text("Assigned vehicle number", 13, color("#C7D2E2"), true))
        carInput = EditText(this).apply {
            setSingleLine(true)
            setText(prefs.getString(SmartFleetService.KEY_CAR, "NU-001"))
            setHint("e.g. NU-001")
            textSize = 16f
            setTextColor(color("#F4F7FC"))
            setHintTextColor(color("#70819A"))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded("#0B1729", 12, "#26364B", 1)
        }
        vehicleCard.addView(carInput, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(9) })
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
            isEnabled = BuildConfig.HERE_API_KEY.isNotBlank()
            contentDescription = "Share HERE road speed-limit context"
        }
        sharingCard.addView(switchRow(
            "GPS location",
            "Send your phone's location to the ESP32 while connected.",
            gpsSwitch
        ))
        sharingCard.addView(divider())
        sharingCard.addView(switchRow(
            "App usage",
            "Send app name and usage duration. Requires Android Usage Access.",
            usageSwitch
        ))
        sharingCard.addView(divider())
        sharingCard.addView(switchRow(
            "HERE road intelligence",
            if (BuildConfig.HERE_API_KEY.isNotBlank())
                "Resolve road speed limits and road class, then send compact context to ESP32."
            else
                "Not configured yet. Add HERE_API_KEY to GitHub repository Actions secrets.",
            roadSwitch
        ))
        page.addView(sharingCard)
        page.addView(gap(9))
        page.addView(text("All sharing switches are OFF by default. HERE road intelligence also requires a HERE API key.", 12, color("#8091A8"), false))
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
        privacyCard.addView(text("PHONE  →  ESP32 ONLY", 11, color("#42D6B2"), true))
        privacyCard.addView(text(
            "SmartFleet sends only the data you enable above. The phone does not read vehicle status, receive LIVE updates, or receive vehicle events.",
            12, color("#9BAAC0"), false
        ).apply { setPadding(0, dp(7), 0, 0) })
        page.addView(privacyCard)

        setContentView(scroll)

        gpsSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(SmartFleetService.KEY_SHARE_GPS, checked).apply()
            if (checked && !hasLocationPermission()) requestRuntimePermissions()
            updateRunningService()
            refreshStatus()
        }
        usageSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(SmartFleetService.KEY_SHARE_USAGE, checked).apply()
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
        window.decorView.post(refreshRunnable)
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
        if ((shareGps || shareRoad) && !hasLocationPermission()) {
            actionHint.text = "Location permission is required for GPS or HERE road intelligence."
            requestRuntimePermissions()
            return
        }
        if (shareRoad && BuildConfig.HERE_API_KEY.isBlank()) {
            actionHint.text = "HERE is not configured. Add HERE_API_KEY to GitHub Actions secrets and install the rebuilt APK."
            return
        }
        if (shareUsage && !UsageAccess.isGranted(this)) {
            actionHint.text = "Grant Usage Access because App usage sharing is enabled."
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            return
        }
        val car = carInput.text.toString().trim().ifBlank { "NU-001" }
        prefs.edit()
            .putString(SmartFleetService.KEY_CAR, car)
            .putBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, true)
            .apply()
        val intent = Intent(this, SmartFleetService::class.java)
            .putExtra(SmartFleetService.EXTRA_CAR_NUMBER, car)
        ContextCompat.startForegroundService(this, intent)
        actionHint.text = "Starting secure, one-way phone-to-ESP32 sharing…"
        refreshStatus()
    }

    private fun stopSharing() {
        prefs.edit().putBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, false).apply()
        stopService(Intent(this, SmartFleetService::class.java))
        prefs.edit().putString(SmartFleetService.KEY_STATUS, "Sharing stopped").apply()
        actionHint.text = "Data sharing is stopped."
        refreshStatus()
    }

    private fun updateRunningService() {
        if (prefs.getBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, false)) {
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
        if (gpsSwitch.isChecked || roadSwitch.isChecked) {
            requested += Manifest.permission.ACCESS_FINE_LOCATION
            requested += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33) requested += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(requested.distinct().toTypedArray())
    }

    private fun refreshStatus() {
        val locationGranted = hasLocationPermission()
        val bluetoothGranted = hasBluetoothPermissions()
        val usageGranted = UsageAccess.isGranted(this)
        permissionSummary.text = "Bluetooth: " + granted(bluetoothGranted) +
            "\nLocation: " + (if (gpsSwitch.isChecked || roadSwitch.isChecked) granted(locationGranted) else "Not required (GPS sharing OFF)") +
            "\nHERE API: " + (if (BuildConfig.HERE_API_KEY.isNotBlank()) "Configured" else "Not configured") +
            "\nUsage Access: " + (if (usageSwitch.isChecked) granted(usageGranted) else "Not required (App usage OFF)")

        val status = prefs.getString(SmartFleetService.KEY_STATUS, "Not connected") ?: "Not connected"
        connectionTitle.text = when {
            status.contains("Connected", true) || status.contains("Ready", true) -> "Connected"
            status.contains("Searching", true) || status.contains("Looking", true) -> "Searching for ESP32"
            status.contains("Sharing stopped", true) -> "Sharing stopped"
            else -> status
        }
        connectionDetail.text = status

        val speedLimit = prefs.getInt(SmartFleetService.KEY_HERE_LIMIT_KMH, 0)
        val roadName = prefs.getString(SmartFleetService.KEY_HERE_ROAD_NAME, "").orEmpty()
        val roadType = prefs.getString(SmartFleetService.KEY_HERE_ROAD_TYPE, "").orEmpty()
        val roadStale = prefs.getBoolean(SmartFleetService.KEY_HERE_STALE, true)
        roadLimitTitle.text = if (speedLimit > 0) {
            "Speed limit: " + speedLimit + " km/h" + if (roadStale) "  •  STALE" else ""
        } else {
            "Speed limit: unknown"
        }
        val roadDetails = listOf(roadName, roadType).filter { it.isNotBlank() }.joinToString(" • ")
        roadLimitDetail.text = when {
            roadDetails.isNotBlank() -> roadDetails
            !BuildConfig.HERE_API_KEY.isNotBlank() -> "Add HERE_API_KEY to GitHub Actions secrets to enable HERE."
            roadStale -> "No fresh road match yet. Move at least 35 m to request a new lookup."
            else -> "Road attributes received."
        }

        actionHint.text = if (prefs.getBoolean(SmartFleetService.KEY_SERVICE_ACTIVE, false)) {
            "Sharing service is active. Switches below control each data stream."
        } else if (actionHint.text.isNullOrBlank()) {
            "Sharing is currently off."
        } else actionHint.text
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasBluetoothPermissions(): Boolean = Build.VERSION.SDK_INT < 31 ||
        (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
         ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)

    private fun granted(value: Boolean) = if (value) "Granted" else "Not granted"

    private fun switchRow(title: String, description: String, control: SwitchCompat): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(text(title, 16, color("#F4F7FC"), true))
        copy.addView(text(description, 12, color("#91A2B9"), false).apply {
            setPadding(0, dp(4), dp(8), 0)
        })
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(control)
        return row
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(17), dp(16), dp(17), dp(16))
        background = rounded("#111F32", 18, "#1E3048", 1)
    }

    private fun sectionTitle(value: String) = text(value, 11, color("#42D6B2"), true).apply {
        letterSpacing = 0.12f
        setPadding(dp(2), 0, 0, dp(9))
    }

    private fun text(value: String, size: Int, tint: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(tint)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = true
        }

    private fun primaryButton(label: String) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 16f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(color("#06151A"))
        background = rounded("#42D6B2", 15)
    }

    private fun secondaryButton(label: String) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setTextColor(color("#DCE6F2"))
        background = rounded("#172941", 13, "#2A3D56", 1)
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(color("#26374D"))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    private fun gap(height: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(height))
    }

    private fun rounded(fill: String, radius: Int, stroke: String? = null, strokeWidth: Int = 0) =
        GradientDrawable().apply {
            setColor(color(fill))
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(strokeWidth), color(stroke))
        }

    private fun color(hex: String): Int {
        if (darkMode) return Color.parseColor(hex)
        val light = when (hex.uppercase()) {
            "#08101E" -> "#F2F6FA"
            "#42D6B2" -> "#087F70"
            "#F4F7FC" -> "#17283B"
            "#9BAAC0" -> "#5C6C80"
            "#F4B860" -> "#B87520"
            "#111F32" -> "#FFFFFF"
            "#1E3048" -> "#DCE5EE"
            "#C7D2E2" -> "#26384D"
            "#0B1729" -> "#F5F8FC"
            "#70819A" -> "#8594A6"
            "#26364B" -> "#D1DCE7"
            "#8091A8" -> "#63758B"
            "#06151A" -> "#FFFFFF"
            "#172941" -> "#E8EEF5"
            "#DCE6F2" -> "#26384D"
            "#2A3D56" -> "#D1DCE7"
            "#26374D" -> "#DCE5EE"
            "#0D1D2C" -> "#E6F5F1"
            "#91A2B9" -> "#66788E"
            else -> hex
        }
        return Color.parseColor(light)
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        if (::connectionTitle.isInitialized) {
            refreshStatus()
            updateRunningService()
        }
    }

    override fun onDestroy() {
        if (::connectionTitle.isInitialized) window.decorView.removeCallbacks(refreshRunnable)
        super.onDestroy()
    }
}
