package com.smartfleet.driver.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.smartfleet.driver.ble.BleManager
import com.smartfleet.driver.gps.GpsPayload
import com.smartfleet.driver.usage.ForegroundAppTracker
import com.smartfleet.driver.usage.UsageAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

class SmartFleetService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private lateinit var ble: BleManager
    private lateinit var tracker: ForegroundAppTracker
    private var connected = false
    @Volatile private var carMoving = false
    private var carNumber = "NU-001"
    private var driverId = ""
    private var driverName = ""
    private var minSpeed = 10.0
    private var lastSpeed = 0.0
    private var lastLocation: Location? = null
    private var reconnectJob: Job? = null
    private var usageJob: Job? = null
    private var locationStarted = false

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            lastLocation = location
            if (connected && location.accuracy <= 25f) ble.sendGps(GpsPayload.from(location))
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Preparing Smart Fleet"))
        tracker = ForegroundAppTracker(this)
        ble = BleManager(
            context = this,
            onStatus = { updateNotification(it); saveStatus(it) },
            onLive = { live ->
                val state = live.optString("st", "")
                lastSpeed = live.optDouble("spd", 0.0)
                minSpeed = getSharedPreferences(PREFS, MODE_PRIVATE).getFloat(KEY_MIN_SPEED, 10f).toDouble()
                val wasMoving = carMoving
                carMoving = state == "DRIVE" && lastSpeed >= minSpeed
                if (wasMoving != carMoving) tracker.reset()
                saveStatus("${if (carMoving) "Driving" else state.ifBlank { "Connected" }} • ${lastSpeed.toInt()} km/h")
            },
            onEvent = { event -> handleCarEvent(event) },
            onConnection = { isConnected ->
                connected = isConnected
                if (isConnected) startLocation() else {
                    carMoving = false
                    tracker.reset()
                    stopLocation()
                    lastLocation = null
                }
                updateNotification(if (isConnected) "Connected to $carNumber" else "Searching for $carNumber")
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        carNumber = intent?.getStringExtra(EXTRA_CAR_NUMBER)
            ?: getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CAR, "NU-001") ?: "NU-001"
        driverId = intent?.getStringExtra(EXTRA_DRIVER_ID).orEmpty()
        driverName = intent?.getStringExtra(EXTRA_DRIVER_NAME).orEmpty()
        if (!hasLocationPermission()) { saveStatus("Location permission missing"); stopSelf(); return START_NOT_STICKY }
        if (!hasBluetoothPermissions()) { saveStatus("Bluetooth permission missing"); stopSelf(); return START_NOT_STICKY }
        connectLoop()
        usageLoop()
        return START_STICKY
    }

    private fun connectLoop() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            while (isActive) {
                if (!connected) ble.scanAndConnect("SmartFleet-$carNumber", driverId, driverName)
                delay(10_000L)
            }
        }
    }

    private fun usageLoop() {
        usageJob?.cancel()
        usageJob = scope.launch {
            while (isActive) {
                if (connected && carMoving && UsageAccess.isGranted(this@SmartFleetService)) {
                    tracker.poll().forEach { item ->
                        val json = JSONObject()
                            .put("car", carNumber)
                            .put("type", "PHONE_USE")
                            .put("kind", "app")
                            .put("app", item.packageName)
                            .put("label", item.appLabel)
                            .put("category", item.category)
                            .put("dur", item.durationSeconds)
                            .put("t", item.endedAtMillis / 1000L)
                            .put("spd", lastSpeed)
                        lastLocation?.let { json.put("lat", it.latitude).put("lon", it.longitude) }
                        ble.sendPhoneUsage(json.toString().toByteArray(Charsets.UTF_8))
                    }
                }
                delay(2_000L)
            }
        }
    }

    @Suppress("MissingPermission")
    private fun startLocation() {
        if (locationStarted || !hasLocationPermission()) return
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
            .setMinUpdateIntervalMillis(1_000L)
            .setWaitForAccurateLocation(false)
            .build()
        fused.requestLocationUpdates(request, locationCallback, mainLooper)
        locationStarted = true
    }

    private fun stopLocation() {
        if (!locationStarted) return
        fused.removeLocationUpdates(locationCallback)
        locationStarted = false
    }

    private fun handleCarEvent(event: JSONObject) {
        val type = event.optString("type", "")
        if (type == "CRASH" || type == "ROLLOVER") {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(CRASH_NOTIFICATION_ID, NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("Smart Fleet emergency event")
                .setContentText("$type detected. Check the driver immediately.")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setAutoCancel(true).build())
        }
    }

    private fun hasLocationPermission() = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    private fun hasBluetoothPermissions(): Boolean = Build.VERSION.SDK_INT < 31 ||
        (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
         ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Smart Fleet tracking", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification(message: String): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setContentTitle("Smart Fleet")
        .setContentText(message)
        .setSmallIcon(android.R.drawable.ic_menu_mylocation)
        .setOngoing(true)
        .build()

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(message))
    }

    private fun saveStatus(message: String) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_STATUS, message).apply()
    }

    override fun onDestroy() {
        reconnectJob?.cancel()
        usageJob?.cancel()
        stopLocation()
        ble.close()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_CAR_NUMBER = "car_number"
        const val EXTRA_DRIVER_ID = "driver_id"
        const val EXTRA_DRIVER_NAME = "driver_name"
        const val PREFS = "smart_fleet_settings"
        const val KEY_CAR = "car_number"
        const val KEY_STATUS = "service_status"
        const val KEY_MIN_SPEED = "min_speed"
        private const val CHANNEL = "smart_fleet_tracking"
        private const val NOTIFICATION_ID = 10
        private const val CRASH_NOTIFICATION_ID = 11
    }
}
