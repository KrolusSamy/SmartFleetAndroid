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
import com.smartfleet.driver.BuildConfig
import com.smartfleet.driver.ble.BleManager
import com.smartfleet.driver.ble.RoadContextPacket
import com.smartfleet.driver.gps.GpsPayload
import com.smartfleet.driver.here.GeoPoint
import com.smartfleet.driver.here.HereRoadResult
import com.smartfleet.driver.here.HereSpeedLimitClient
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
    private val hereClient by lazy { HereSpeedLimitClient(BuildConfig.HERE_API_KEY) }
    private lateinit var ble: BleManager
    private lateinit var tracker: ForegroundAppTracker
    private var connected = false
    @Volatile private var shareGps = false
    @Volatile private var shareUsage = false
    @Volatile private var shareRoad = false
    private var carNumber = "NU-001"
    private var lastLocation: Location? = null
    private var reconnectJob: Job? = null
    private var usageJob: Job? = null
    private var roadHeartbeatJob: Job? = null
    private var locationStarted = false
    private val roadTrace = mutableListOf<GeoPoint>()
    private val roadCache = linkedMapOf<String, Pair<HereRoadResult, Long>>()
    private var lastRoadLookupLocation: Location? = null
    private var lastRoadLookupAt = 0L
    private var lastRoadResult: HereRoadResult? = null
    private var lastRoadResultAt = 0L
    private var roadSequence = 0
    private var roadLookupInFlight = false

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            lastLocation = location
            if (connected && location.accuracy <= 25f) {
                if (shareGps) ble.sendGps(GpsPayload.from(location))
                if (shareRoad) collectRoadTraceAndResolve(location)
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
                    if (shareGps || shareRoad) startLocation()
                    if (shareRoad) startRoadHeartbeat()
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
            if (!shareGps && !shareUsage && !shareRoad) return START_NOT_STICKY
            if (!hasBluetoothPermissions()) {
                saveStatus("Bluetooth permission missing")
                stopSelf()
                return START_NOT_STICKY
            }
            if ((shareGps || shareRoad) && !hasLocationPermission()) {
                saveStatus("Location permission is required for GPS or HERE road intelligence")
                return START_STICKY
            }
            if (shareRoad && !hereClient.isConfigured) {
                shareRoad = false
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SHARE_ROAD, false).apply()
                saveStatus("HERE road intelligence disabled • HERE_API_KEY is not configured")
            }
            if (shareUsage && !UsageAccess.isGranted(this)) {
                saveStatus("App usage sharing is ON, but Usage Access is missing")
            }
            if (!shareGps && !shareUsage && !shareRoad) {
                stopSelf()
                return START_NOT_STICKY
            }
            if (reconnectJob?.isActive != true) connectLoop()
            if (usageJob?.isActive != true && shareUsage && UsageAccess.isGranted(this)) {
                tracker.reset()
                usageLoop()
            }
            if (shareRoad) startRoadHeartbeat() else roadHeartbeatJob?.cancel()
            return START_STICKY
        }

        carNumber = intent?.getStringExtra(EXTRA_CAR_NUMBER)
            ?: getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CAR, "NU-001")
            ?: "NU-001"
        applySharingSettings()

        if (shareRoad && !hereClient.isConfigured) {
            saveStatus("HERE road intelligence is unavailable • configure HERE_API_KEY")
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_SHARE_ROAD, false).apply()
            shareRoad = false
        }
        if (!shareGps && !shareUsage && !shareRoad) {
            saveStatus("Sharing is off. Enable GPS, App usage, or HERE road intelligence in the app.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!hasBluetoothPermissions()) {
            saveStatus("Bluetooth permission missing")
            stopSelf()
            return START_NOT_STICKY
        }
        if ((shareGps || shareRoad) && !hasLocationPermission()) {
            saveStatus("Location permission is required for GPS or HERE road intelligence")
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
        if (shareUsage) usageLoop()
        if (shareRoad) startRoadHeartbeat()
        if (shareGps || shareRoad) startLocation()
        saveStatus("Searching for SmartFleet-" + carNumber)
        return START_STICKY
    }

    private fun readSharingSettings() {
        val preferences = getSharedPreferences(PREFS, MODE_PRIVATE)
        shareGps = preferences.getBoolean(KEY_SHARE_GPS, false)
        shareUsage = preferences.getBoolean(KEY_SHARE_USAGE, false)
        shareRoad = preferences.getBoolean(KEY_SHARE_ROAD, false)
    }

    private fun applySharingSettings() {
        readSharingSettings()
        startForegroundWithSharingTypes("Updating sharing settings")
        if ((shareGps || shareRoad) && connected) {
            if (!hasLocationPermission()) {
                saveStatus("Location permission is required for GPS or HERE road intelligence")
            } else {
                startLocation()
            }
        } else {
            stopLocation()
            if (!shareGps && !shareRoad) lastLocation = null
        }
        if (!shareGps && !shareUsage && !shareRoad) {
            reconnectJob?.cancel()
            usageJob?.cancel()
            roadHeartbeatJob?.cancel()
            ble.close()
            connected = false
            saveStatus("Sharing stopped • both data switches are OFF")
            stopSelf()
        } else {
            if (shareRoad) startRoadHeartbeat() else roadHeartbeatJob?.cancel()
            if ((shareGps || shareRoad) && !hasLocationPermission()) {
                saveStatus("Location sharing paused • location permission required")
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

    private fun collectRoadTraceAndResolve(location: Location) {
        if (!shareRoad || !hereClient.isConfigured || roadLookupInFlight) return

        val point = GeoPoint(location.latitude, location.longitude)
        val previousPoint = roadTrace.lastOrNull()
        if (previousPoint == null) {
            roadTrace += point
            return
        }

        val deltaLocation = Location("smartfleet-road-trace").apply {
            latitude = previousPoint.latitude
            longitude = previousPoint.longitude
        }
        val movementFromLastPoint = deltaLocation.distanceTo(location)
        if (movementFromLastPoint >= 8f) {
            roadTrace += point
            if (roadTrace.size > 12) roadTrace.removeAt(0)
        }

        if (roadTrace.size < 2) return
        val now = System.currentTimeMillis()
        val previousLookup = lastRoadLookupLocation
        val distanceSinceLookup = previousLookup?.distanceTo(location) ?: run {
            val first = roadTrace.first()
            Location("smartfleet-road-start").apply {
                latitude = first.latitude
                longitude = first.longitude
            }.distanceTo(location)
        }
        val headingChanged = previousLookup != null &&
            location.hasBearing() && previousLookup.hasBearing() &&
            headingDifference(location.bearing, previousLookup.bearing) >= 45f
        val cooldownElapsed = now - lastRoadLookupAt >= ROAD_LOOKUP_COOLDOWN_MS
        if (!cooldownElapsed || (distanceSinceLookup < ROAD_LOOKUP_MOVEMENT_METERS && !headingChanged)) return

        val cacheKey = String.format(
            java.util.Locale.US, "%.3f,%.3f",
            location.latitude, location.longitude
        )
        val cached = roadCache[cacheKey]
        if (cached != null && now - cached.second <= ROAD_CACHE_TTL_MS) {
            lastRoadResult = cached.first
            lastRoadResultAt = cached.second
            lastRoadLookupLocation = Location(location)
            lastRoadLookupAt = now
            sendRoadContext(location)
            return
        }

        lastRoadLookupLocation = Location(location)
        lastRoadLookupAt = now
        val traceSnapshot = roadTrace.toList()
        roadLookupInFlight = true
        scope.launch {
            try {
                val result = hereClient.resolveApplicableSpeedLimit(traceSnapshot)
                if (result != null) {
                    lastRoadResult = result
                    lastRoadResultAt = System.currentTimeMillis()
                    roadCache[cacheKey] = result to lastRoadResultAt
                    while (roadCache.size > 64) roadCache.remove(roadCache.keys.first())
                    val preferences = getSharedPreferences(PREFS, MODE_PRIVATE)
                    preferences.edit()
                        .putInt(KEY_HERE_LIMIT_KMH, result.speedLimitKmh)
                        .putString(KEY_HERE_ROAD_NAME, result.roadName.orEmpty())
                        .putString(KEY_HERE_ROAD_TYPE, result.roadType.orEmpty())
                        .putBoolean(KEY_HERE_STALE, false)
                        .apply()
                    saveStatus(
                        "HERE: " + result.speedLimitKmh + " km/h" +
                            (result.roadName?.let { " • " + it } ?: "")
                    )
                } else if (lastRoadResult == null) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putBoolean(KEY_HERE_STALE, true).apply()
                    saveStatus("HERE has no mapped speed limit • using unknown fallback")
                }
                sendRoadContext(location)
            } catch (exception: Exception) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean(KEY_HERE_STALE, true).apply()
                saveStatus("HERE lookup unavailable • retaining last result as stale")
                sendRoadContext(location)
            } finally {
                roadLookupInFlight = false
            }
        }
    }

    private fun headingDifference(a: Float, b: Float): Float {
        val difference = kotlin.math.abs(a - b) % 360f
        return kotlin.math.min(difference, 360f - difference)
    }

    private fun startRoadHeartbeat() {
        if (roadHeartbeatJob?.isActive == true || !shareRoad) return
        roadHeartbeatJob = scope.launch {
            while (isActive) {
                if (connected && shareRoad) sendRoadContext(lastLocation)
                delay(ROAD_CONTEXT_HEARTBEAT_MS)
            }
        }
    }

    private fun sendRoadContext(location: Location?) {
        if (!connected || !shareRoad) return
        val result = lastRoadResult
        val hasKnownLimit = result != null
        val stale = !hasKnownLimit || System.currentTimeMillis() - lastRoadResultAt > ROAD_STALE_AFTER_MS
        val limit = result?.speedLimitKmh ?: 0
        val currentSpeedKmh = if (location != null && location.hasSpeed() && location.accuracy <= 25f)
            location.speed * 3.6f else null
        val overspeed = hasKnownLimit && currentSpeedKmh != null && currentSpeedKmh > limit
        val packet = RoadContextPacket(
            speedLimitKmh = limit,
            limitSource = if (hasKnownLimit) 1 else 0,
            inRestrictedZone = false,
            overspeedWarning = overspeed,
            staleData = stale,
            sequenceId = roadSequence
        )
        ble.sendRoadContext(packet.toByteArray())
        roadSequence = (roadSequence + 1) and 0xFF
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_HERE_STALE, stale).apply()
    }

    @Suppress("MissingPermission")
    private fun startLocation() {
        if (locationStarted || (!shareGps && !shareRoad) || !hasLocationPermission()) return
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
            if ((shareGps || shareRoad) && hasLocationPermission()) {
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
        roadHeartbeatJob?.cancel()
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
        const val KEY_SHARE_ROAD = "share_road"
        const val KEY_HERE_LIMIT_KMH = "here_limit_kmh"
        const val KEY_HERE_ROAD_NAME = "here_road_name"
        const val KEY_HERE_ROAD_TYPE = "here_road_type"
        const val KEY_HERE_STALE = "here_stale"
        const val KEY_SERVICE_ACTIVE = "service_active"
        const val KEY_DARK_MODE = "dark_mode"
        const val ACTION_UPDATE_SETTINGS = "com.smartfleet.driver.UPDATE_SHARING_SETTINGS"
        private const val CHANNEL = "smart_fleet_sharing"
        private const val NOTIFICATION_ID = 10
        private const val ROAD_LOOKUP_MOVEMENT_METERS = 35f
        private const val ROAD_LOOKUP_COOLDOWN_MS = 4_000L
        private const val ROAD_CACHE_TTL_MS = 10 * 60 * 1_000L
        private const val ROAD_STALE_AFTER_MS = 30_000L
        private const val ROAD_CONTEXT_HEARTBEAT_MS = 2_500L
    }
}
