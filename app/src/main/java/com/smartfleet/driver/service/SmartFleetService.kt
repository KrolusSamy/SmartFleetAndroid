package com.smartfleet.driver.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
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
    @Volatile private var shareGps = false
    @Volatile private var shareUsage = false
    private var carNumber = "NU-001"
    private var lastLocation: Location? = null
    private var reconnectJob: Job? = null
    private var usageJob: Job? = null
    private var locationStarted = false

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            lastLocation = location
            if (connected && shareGps && location.accuracy <= 25f) {
                ble.sendGps(GpsPayload.from(location))
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        readSharingSettings()
        startForegroundWithSharingTypes("Preparing one-way sharing")
        tracker = ForegroundAppTracker(this)
        ble = BleManager(
            context = this,
            onStatus = { message ->
                saveStatus(message)
                updateNotification(message)
            },
            onConnection = { isConnected ->
                connected = isConnected
                if (isConnected) {
                    if (shareGps) startLocation()
                    saveStatus("Connected to " + carNumber + " • phone → ESP32 only")
                    updateNotification("Connected to " + carNumber)
                } else {
                    stopLocation()
                    lastLocation = null
                    saveStatus("Searching for SmartFleet-" + carNumber)
                    updateNotification("Searching for SmartFleet-" + carNumber)
                }
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_UPDATE_SETTINGS) {
            carNumber = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CAR, "NU-001") ?: "NU-001"
            applySharingSettings()
            if (!shareGps && !shareUsage) return START_NOT_STICKY
            if (!hasBluetoothPermissions()) {
                saveStatus("Bluetooth permission missing")
                stopSelf()
                return START_NOT_STICKY
            }
            if (shareGps && !hasLocationPermission()) {
                saveStatus("GPS sharing is ON, but location permission is missing")
                return START_STICKY
            }
            if (shareUsage && !UsageAccess.isGranted(this)) {
                saveStatus("App usage sharing is ON, but Usage Access is missing")
            }
            if (reconnectJob?.isActive != true) connectLoop()
            if (usageJob?.isActive != true) {
                tracker.reset()
                usageLoop()
            }
            return START_STICKY
        }

        carNumber = intent?.getStringExtra(EXTRA_CAR_NUMBER)
            ?: getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CAR, "NU-001")
            ?: "NU-001"
        applySharingSettings()

        if (!shareGps && !shareUsage) {
            saveStatus("Sharing is off. Enable GPS or App usage in the app.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!hasBluetoothPermissions()) {
            saveStatus("Bluetooth permission missing")
            stopSelf()
            return START_NOT_STICKY
        }
        if (shareGps && !hasLocationPermission()) {
            saveStatus("GPS sharing is enabled, but location permission is missing")
            stopSelf()
            return START_NOT_STICKY
        }
        if (shareUsage && !UsageAccess.isGranted(this)) {
            saveStatus("App usage sharing is enabled, but Usage Access is missing")
            stopSelf()
            return START_NOT_STICKY
        }

        tracker.reset()
        connectLoop()
        usageLoop()
        saveStatus("Searching for SmartFleet-" + carNumber)
        return START_STICKY
    }

    private fun readSharingSettings() {
        val preferences = getSharedPreferences(PREFS, MODE_PRIVATE)
        shareGps = preferences.getBoolean(KEY_SHARE_GPS, false)
        shareUsage = preferences.getBoolean(KEY_SHARE_USAGE, false)
    }

    private fun applySharingSettings() {
        readSharingSettings()
        startForegroundWithSharingTypes("Updating sharing settings")
        if (shareGps && connected) {
            if (!hasLocationPermission()) {
                saveStatus("GPS sharing is ON, but location permission is missing")
            } else {
                startLocation()
            }
        } else {
            stopLocation()
            if (!shareGps) lastLocation = null
        }
        if (!shareGps && !shareUsage) {
            reconnectJob?.cancel()
            usageJob?.cancel()
            ble.close()
            connected = false
            saveStatus("Sharing stopped • both data switches are OFF")
            stopSelf()
        } else {
            if (shareGps && !hasLocationPermission()) {
                saveStatus("GPS sharing paused • location permission required")
            } else if (shareUsage && !UsageAccess.isGranted(this)) {
                saveStatus("App usage sharing paused • Usage Access required")
            }
        }
    }

    private fun connectLoop() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            while (isActive) {
                if (!connected) ble.scanAndConnect("SmartFleet-" + carNumber)
                delay(10_000L)
            }
        }
    }

    private fun usageLoop() {
        usageJob?.cancel()
        usageJob = scope.launch {
            while (isActive) {
                if (connected && shareUsage && UsageAccess.isGranted(this@SmartFleetService)) {
                    tracker.poll().forEach { item ->
                        val json = JSONObject()
                            .put("car", carNumber)
                            .put("type", item.type)
                            .put("t", item.endedAtMillis / 1000L)

                        if (item.packageName.isNotBlank()) {
                            json.put("kind", "app")
                                .put("app", item.packageName)
                                .put("label", item.appLabel)
                                .put("category", item.category)
                                .put("dur", item.durationSeconds)
                                .put("start", item.startedAtMillis / 1000L)
                        }

                        lastLocation?.let { json.put("lat", it.latitude).put("lon", it.longitude) }
                        ble.sendPhoneUsage(json.toString().toByteArray(Charsets.UTF_8))
                    }
                }
                delay(1_000L)
            }
        }
    }

    @Suppress("MissingPermission")
    private fun startLocation() {
        if (locationStarted || !shareGps || !hasLocationPermission()) return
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

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasBluetoothPermissions(): Boolean = Build.VERSION.SDK_INT < 31 ||
        (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
         ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)

    private fun startForegroundWithSharingTypes(message: String) {
        val notification = notification(message)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (shareGps && hasLocationPermission()) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
            startForeground(NOTIFICATION_ID, notification, types)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Smart Fleet sharing", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("Smart Fleet • Sharing")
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
        if (::ble.isInitialized) ble.close()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_SERVICE_ACTIVE, false)
            .putString(KEY_STATUS, "Sharing stopped")
            .apply()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_CAR_NUMBER = "car_number"
        const val PREFS = "smart_fleet_settings"
        const val KEY_CAR = "car_number"
        const val KEY_STATUS = "service_status"
        const val KEY_SHARE_GPS = "share_gps"
        const val KEY_SHARE_USAGE = "share_usage"
        const val KEY_SERVICE_ACTIVE = "service_active"
        const val KEY_DARK_MODE = "dark_mode"
        const val ACTION_UPDATE_SETTINGS = "com.smartfleet.driver.UPDATE_SHARING_SETTINGS"
        private const val CHANNEL = "smart_fleet_sharing"
        private const val NOTIFICATION_ID = 10
    }
}
