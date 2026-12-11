package com.smartfleet.driver.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.smartfleet.driver.service.SmartFleetService
import com.smartfleet.driver.usage.UsageAccess

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var carInput: EditText
    private lateinit var driverIdInput: EditText
    private lateinit var driverNameInput: EditText

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refreshStatus() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(24))
        }
        val title = TextView(this).apply { text = "SMART FLEET"; textSize = 27f; setTextColor(0xFF102A43.toInt()) }
        val subtitle = TextView(this).apply { text = "Driver companion • ESP32-C6 BLE"; textSize = 15f }
        status = TextView(this).apply { textSize = 16f; setPadding(0, dp(16), 0, dp(16)) }
        carInput = field("Assigned car number", "NU-001")
        driverIdInput = field("Driver ID (optional for bench test)", "")
        driverNameInput = field("Driver name (optional)", "")
        val permissions = Button(this).apply { text = "1. Grant location and Bluetooth permissions"; setOnClickListener { requestRuntimePermissions() } }
        val usage = Button(this).apply { text = "2. Enable Usage Access"; setOnClickListener { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } }
        val start = Button(this).apply { text = "START GPS + BLE + APP MONITORING"; setOnClickListener { startTracking() } }
        val stop = Button(this).apply { text = "STOP TRACKING"; setOnClickListener { stopService(Intent(this@MainActivity, SmartFleetService::class.java)); status.text = "Tracking stopped"; refreshStatus() } }
        val note = TextView(this).apply {
            text = "Privacy: GPS and app-usage monitoring run only after you start sharing. App usage is reported only while the ESP32 is connected and LIVE reports DRIVE at or above 10 km/h."
            textSize = 13f
            setPadding(0, dp(18), 0, 0)
        }
        root.addView(title); root.addView(subtitle); root.addView(status)
        root.addView(carInput); root.addView(driverIdInput); root.addView(driverNameInput)
        root.addView(permissions); root.addView(usage); root.addView(start); root.addView(stop); root.addView(note)
        setContentView(ScrollView(this).apply { addView(root) })
        refreshStatus()
    }

    private fun field(hintText: String, value: String) = EditText(this).apply {
        hint = hintText
        setText(value)
        textSize = 16f
        isSingleLine = true
    }

    private fun requestRuntimePermissions() {
        val requested = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) {
            requested += Manifest.permission.BLUETOOTH_SCAN
            requested += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= 33) requested += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(requested.toTypedArray())
    }

    private fun startTracking() {
        val locationGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val bluetoothGranted = Build.VERSION.SDK_INT < 31 ||
            (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
             ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
        if (!locationGranted || !bluetoothGranted) {
            status.text = "Grant location and Bluetooth permissions first."
            requestRuntimePermissions()
            return
        }
        if (!UsageAccess.isGranted(this)) {
            status.text = "Enable Usage Access in Android Settings first."
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            return
        }
        val car = carInput.text.toString().trim().ifBlank { "NU-001" }
        getSharedPreferences(SmartFleetService.PREFS, MODE_PRIVATE).edit().putString(SmartFleetService.KEY_CAR, car).apply()
        val service = Intent(this, SmartFleetService::class.java)
            .putExtra(SmartFleetService.EXTRA_CAR_NUMBER, car)
            .putExtra(SmartFleetService.EXTRA_DRIVER_ID, driverIdInput.text.toString().trim())
            .putExtra(SmartFleetService.EXTRA_DRIVER_NAME, driverNameInput.text.toString().trim())
        ContextCompat.startForegroundService(this, service)
        status.text = "Starting service. Looking for SmartFleet-$car …"
    }

    private fun refreshStatus() {
        val location = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val ble = Build.VERSION.SDK_INT < 31 ||
            (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
             ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
        val usage = UsageAccess.isGranted(this)
        val serviceStatus = getSharedPreferences(SmartFleetService.PREFS, MODE_PRIVATE).getString(SmartFleetService.KEY_STATUS, "Not started")
        status.text = "Location: ${granted(location)}\nBluetooth: ${granted(ble)}\nUsage Access: ${granted(usage)}\n\nConnection: $serviceStatus"
    }

    override fun onResume() { super.onResume(); if (::status.isInitialized) refreshStatus() }
    private fun granted(value: Boolean) = if (value) "Granted" else "Not granted"
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
