package com.smartfleet.driver.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.smartfleet.driver.R
import com.smartfleet.driver.ble.BleManager
import com.smartfleet.driver.driving.AppRules
import com.smartfleet.driver.driving.DriveRecorder
import com.smartfleet.driver.driving.DrivingDetector
import com.smartfleet.driver.driving.DrivingLog
import com.smartfleet.driver.driving.DrivingReport
import com.smartfleet.driver.driving.FrontApp
import com.smartfleet.driver.driving.LogEntry
import com.smartfleet.driver.driving.PhoneUse
import com.smartfleet.driver.driving.PhoneUseMonitor
import com.smartfleet.driver.driving.SpeedFromPositions
import com.smartfleet.driver.driving.Watched
import com.smartfleet.driver.gps.GpsPayload
import com.smartfleet.driver.ui.MainActivity
import com.smartfleet.driver.usage.ForegroundAppTracker
import com.smartfleet.driver.usage.UsageAccess
import com.smartfleet.driver.usage.UsageEvent
import com.smartfleet.driver.valhalla.GeoPoint
import com.smartfleet.driver.valhalla.RoadTracker
import com.smartfleet.driver.valhalla.ValhallaRoadClient
import com.smartfleet.driver.valhalla.ValhallaRoadResult
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Runs GPS, road lookup and app-use tracking from Start until Stop.
 *
 * It works without the car unit: everything is shown on the phone (LiveState). When the ESP32 is found, the same data is
 * also sent to it over BLE. While the car moves it checks which app is in front, warns the driver when that app is not
 * allowed, and writes it into the driving log for the report. Everything in this class runs on the main thread, except the reading of the usage log and
 * the road request.
 */
class SmartFleetService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val valhallaClient by lazy { ValhallaRoadClient() }
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private lateinit var ble: BleManager
    private lateinit var tracker: ForegroundAppTracker
    private val road = RoadTracker()
    private val detector = DrivingDetector()
    private val speedFromPositions = SpeedFromPositions()
    private val phoneUse = PhoneUseMonitor()
    private val drive = DriveRecorder()
    private val log by lazy { DrivingLog(filesDir) }
    private var rules = AppRules()
    private var watchedSince = 0L
    private var watchedUntil = 0L
    private var lastSavedAt = 0L
    private var connected = false
    private var shareGps = false
    private var shareUsage = false
    private var shareRoad = false
    private var carNumber = DEFAULT_CAR
    private var lastLocation: Location? = null
    private var reconnectJob: Job? = null
    private var usageJob: Job? = null
    private var roadHeartbeatJob: Job? = null
    private var locationStarted = false
    private var statusText = "Starting"
    private var endReason = "Sharing stopped"

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            onFix(result.lastLocation ?: return)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        readSharingSettings()
        carNumber = savedCarNumber()
        LiveState.clear()
        LiveState.link = LiveState.Link.SEARCHING
        runCatching {
            log.recoverOpen()
            log.removeOlderThan(System.currentTimeMillis() - KEEP_LOG_MS)
        }.onFailure { Log.w(TAG, "driving log: ${it.message}") }
        countToday()
        tracker = ForegroundAppTracker(this)
        ble = BleManager(
            context = this,
            onStatus = { message -> showStatus(message) },
            onConnection = { isConnected ->
                connected = isConnected
                LiveState.link = if (isConnected) LiveState.Link.CONNECTED else LiveState.Link.SEARCHING
            }
        )
        goForeground()
    }

    /** Called by Start, by every switch, when the app is opened again, and by Android after it had to stop the service. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) return endSharing("Sharing stopped")

        readSharingSettings()
        if (!shareGps && !shareUsage && !shareRoad) {
            return endSharing("Sharing stopped • all data switches are OFF")
        }
        if (!hasBluetoothPermissions()) return endSharing("Sharing stopped • Bluetooth permission missing")
        if (!goForeground()) return endSharing("Sharing stopped • Android did not allow it in the background. Press Start again.")

        val wantedCar = intent?.getStringExtra(EXTRA_CAR_NUMBER) ?: savedCarNumber()
        if (wantedCar != carNumber) {
            carNumber = wantedCar
            ble.close()
            connected = false
            LiveState.link = LiveState.Link.SEARCHING
            reconnectJob?.cancel()
        }
        if (reconnectJob?.isActive != true) connectLoop()

        startLocation()         // all three need it: app use is only judged while the car moves

        rules = AppRules(
            prefs.getStringSet(KEY_ALLOWED_BY_HAND, emptySet()).orEmpty(), prefs.getStringSet(KEY_BLOCKED_BY_HAND, emptySet()).orEmpty()
        )
        if (!shareUsage) {
            usageJob?.cancel()
            endWatching()
            LiveState.currentApp = null
        } else if (usageJob?.isActive != true) {
            tracker.reset()
            usageLoop()
        }

        if (!shareRoad) roadHeartbeatJob?.cancel() else if (roadHeartbeatJob?.isActive != true) roadHeartbeat()
        return START_STICKY
    }

    private fun readSharingSettings() {
        shareGps = prefs.getBoolean(KEY_SHARE_GPS, false)
        shareUsage = prefs.getBoolean(KEY_SHARE_USAGE, false)
        shareRoad = prefs.getBoolean(KEY_SHARE_ROAD, false)
    }

    /** The name typed in the app: the dashboard shows it next to the name of the account that has the car. */
    private fun driverName(): String = prefs.getString(KEY_DRIVER, "").orEmpty().trim().take(40)

    private fun savedCarNumber(): String = prefs.getString(KEY_CAR, DEFAULT_CAR) ?: DEFAULT_CAR

    private fun endSharing(reason: String): Int {
        endReason = reason
        stopSelf()
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------------------------------------- car unit (BLE)

    private fun connectLoop() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            while (isActive) {
                if (!connected) ble.scanAndConnect("SmartFleet-" + carNumber)
                delay(10_000L)
            }
        }
    }

    // ------------------------------------------------------------------------------------------- GPS

    private fun onFix(location: Location) {
        lastLocation = location
        LiveState.gpsProblem = ""
        val now = System.currentTimeMillis()
        val fromPositions = speedFromPositions.onFix(GeoPoint(location.latitude, location.longitude), location.accuracy, now)
        LiveState.fix = LiveState.Fix(
            latitude = location.latitude,
            longitude = location.longitude,
            accuracyMeters = location.accuracy,
            speedKmh = if (location.hasSpeed()) location.speed * 3.6f else fromPositions,
            atMillis = now
        )
        detector.onFix(LiveState.fix?.speedKmh, location.accuracy, now)
        LiveState.driving = detector.isDriving || LiveState.testMode
        if (location.accuracy > MAX_ACCURACY_METERS) return
        if (shareUsage) {
            drive.onFix(GeoPoint(location.latitude, location.longitude), LiveState.fix?.speedKmh, detector.isDriving, now)?.let(::store)
        }
        if (shareGps && connected) ble.sendGps(GpsPayload.from(location))
        if (shareRoad) followRoad(location)
    }

    /** Speed for the overspeed flag and the app list; null when the last good fix is too old to be true now. */
    private fun currentSpeedKmh(): Float? {
        val fix = LiveState.fix ?: return null
        val recent = System.currentTimeMillis() - fix.atMillis <= SPEED_VALID_MS
        return if (recent && fix.accuracyMeters <= MAX_ACCURACY_METERS) fix.speedKmh else null
    }

    @Suppress("MissingPermission")
    private fun startLocation() {
        if (!hasLocationPermission()) {
            stopLocation()
            LiveState.gpsProblem = "Location permission is missing"
            return
        }
        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        if (!LocationManagerCompat.isLocationEnabled(manager)) {
            LiveState.gpsProblem = "Location is switched off on this phone"
        } else if (LiveState.fix == null) {
            LiveState.gpsProblem = "Waiting for the first GPS position"
        }
        if (locationStarted) return
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
            .setMinUpdateIntervalMillis(1_000L)
            .setWaitForAccurateLocation(false)
            .build()
        locationStarted = true
        fused.requestLocationUpdates(request, locationCallback, mainLooper).addOnFailureListener { error ->
            locationStarted = false
            LiveState.gpsProblem = "This phone gives no position (" + (error.message ?: "Google Play services?") + ")"
        }
    }

    private fun stopLocation() {
        if (!locationStarted) return
        fused.removeLocationUpdates(locationCallback)
        locationStarted = false
    }

    // ------------------------------------------------------------------------------------------- road and speed limit

    private fun followRoad(location: Location) {
        val point = GeoPoint(location.latitude, location.longitude)
        val bearing = if (location.hasBearing()) location.bearing else null
        when (val step = road.onFix(point, bearing, System.currentTimeMillis())) {
            is RoadTracker.Step.Wait -> Unit
            is RoadTracker.Step.Known -> {
                saveRoad(step.result)
                sendRoadContext()
            }
            is RoadTracker.Step.Lookup -> scope.launch { lookUpRoad(step) }
        }
    }

    private suspend fun lookUpRoad(step: RoadTracker.Step.Lookup) {
        try {
            val found = valhallaClient.matchLatestRoad(step.points)
            road.onResult(step.key, found, System.currentTimeMillis())
            if (found != null) saveRoad(found) else LiveState.roadStatus = "No mapped road found at this position."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: Exception) {
            road.onFailure(System.currentTimeMillis())
            LiveState.roadStatus = "Road service not reachable. Next try in " + RoadTracker.FAILURE_PAUSE_MS / 1_000L + " s."
        }
        sendRoadContext()
    }

    private fun saveRoad(result: ValhallaRoadResult) {
        LiveState.roadStatus = ""
        prefs.edit()
            .putInt(KEY_ROAD_LIMIT_KMH, result.speedLimitKmh ?: 0)
            .putString(KEY_ROAD_NAME, result.roadName.orEmpty())
            .putString(KEY_ROAD_CLASS, result.roadClass.orEmpty())
            .putBoolean(KEY_ROAD_STALE, false)
            .apply()
    }

    private fun roadHeartbeat() {
        roadHeartbeatJob = scope.launch {
            while (isActive) {
                sendRoadContext()
                delay(ROAD_CONTEXT_HEARTBEAT_MS)
            }
        }
    }

    private fun sendRoadContext() {
        val now = System.currentTimeMillis()
        val stale = road.isStale(now)
        if (prefs.getBoolean(KEY_ROAD_STALE, true) != stale) prefs.edit().putBoolean(KEY_ROAD_STALE, stale).apply()
        if (connected && shareRoad) ble.sendRoadContext(road.nextPacket(currentSpeedKmh(), now).toByteArray())
    }

    // ------------------------------------------------------------------------------------------- app use

    private fun usageLoop() {
        usageJob = scope.launch {
            while (isActive) {
                if (UsageAccess.isGranted(this@SmartFleetService)) {
                    val events = withContext(Dispatchers.Default) { runCatching { tracker.poll() }.getOrDefault(emptyList()) }
                    events.forEach(::onUsage)
                }
                checkPhoneUse()
                delay(1_000L)
            }
        }
    }

    private fun onUsage(item: UsageEvent) {
        when (item.type) {
            "APP_OPEN", "APP_ACTIVE" -> LiveState.currentApp =
                FrontApp(item.packageName, item.appLabel, rules.groupOf(item.packageName, item.category))
            "APP_CLOSED" -> {
                LiveState.currentApp = null
                if (item.durationSeconds >= 1) LiveState.add(
                    LiveState.AppUse(item.appLabel, item.durationSeconds, item.endedAtMillis, currentSpeedKmh())
                )
            }
            else -> LiveState.currentApp = null
        }
        if (!connected) return

        val json = JSONObject()
            .put("car", carNumber).put("by", driverName())
            .put("type", item.type)
            .put("t", item.endedAtMillis / 1000L)
        if (item.packageName.isNotBlank()) {
            json.put("kind", "app")
                .put("app", item.packageName)
                .put("label", item.appLabel)
                .put("category", item.category)
                .put("dur", item.durationSeconds)
                .put("start", item.startedAtMillis / 1000L)
                .put("ok", if (rules.groupOf(item.packageName, item.category).allowed) 1 else 0)
        }
        lastLocation?.let {
            json.put("lat", GpsPayload.rounded(it.latitude, 6)).put("lon", GpsPayload.rounded(it.longitude, 6))
        }
        ble.sendPhoneUsage(json.toString().toByteArray(Charsets.UTF_8))
    }

    // ------------------------------------------------------------------------------------------- phone use while driving

    /** Every second: which app is in front, does the car move, and is that allowed? */
    private fun checkPhoneUse() {
        val now = System.currentTimeMillis()
        val driving = detector.update(now) || LiveState.testMode
        LiveState.driving = driving

        // Without Usage Access or without GPS nobody knows what happens: that time must not look like good driving.
        val gpsWorks = LiveState.fix?.let { now - it.atMillis <= GPS_NEEDED_MS } ?: false
        LiveState.watching = (gpsWorks || LiveState.testMode) && UsageAccess.isGranted(this)
        if (LiveState.watching) {
            if (watchedSince == 0L) watchedSince = now
            watchedUntil = now
        } else {
            closeWatched()
        }

        val place = lastLocation?.let { GeoPoint(it.latitude, it.longitude) }
        for (signal in phoneUse.update(LiveState.currentApp, driving && LiveState.watching, currentSpeedKmh(), place, now)) {
            when (signal) {
                is PhoneUseMonitor.Signal.Warn -> warnDriver(signal.app)
                is PhoneUseMonitor.Signal.Finished -> finished(signal.use)
            }
        }
        drive.closeAfterLongStop(now)?.let(::store)
        if (now - lastSavedAt >= SAVE_OPEN_MS) {
            lastSavedAt = now
            runCatching { log.saveOpen(listOfNotNull(drive.current(), openWatched())) }
        }
    }

    private fun finished(use: PhoneUse) {
        store(use)
        if (use.group.allowed) return
        getSystemService(NotificationManager::class.java).cancel(WARNING_ID)
        if (!connected) return
        // The same message as the server's PHONE_USE event, for a car unit that passes it on.
        val json = JSONObject()
            .put("car", carNumber).put("by", driverName()).put("type", "PHONE_USE").put("t", use.start / 1000L).put("kind", "app")
            .put("app", use.packageName).put("label", use.label).put("category", use.group.text)
            .put("dur", use.seconds).put("spd", use.topKmh)
        if (use.latitude != null && use.longitude != null) {
            json.put("lat", GpsPayload.rounded(use.latitude, 6)).put("lon", GpsPayload.rounded(use.longitude, 6))
        }
        ble.sendPhoneUsage(json.toString().toByteArray(Charsets.UTF_8))
    }

    private fun store(entry: LogEntry) {
        runCatching { log.add(entry) }.onFailure { Log.w(TAG, "driving log: ${it.message}") }
        countToday()
    }

    private fun countToday() {
        val now = System.currentTimeMillis()
        val midnight = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        LiveState.notAllowedToday = runCatching {
            DrivingReport(log.read(midnight, now + 1), midnight, now).notAllowed.size
        }.getOrDefault(0)
    }

    private fun openWatched() = if (watchedSince > 0L) Watched(watchedSince, watchedUntil) else null

    private fun closeWatched() {
        openWatched()?.let(::store)
        watchedSince = 0L
    }

    /** App-use watching ends: write down everything that is still running. */
    private fun endWatching() {
        phoneUse.finish(System.currentTimeMillis())?.let(::finished)
        drive.finish()?.let(::store)
        closeWatched()
        LiveState.watching = false
        runCatching { log.saveOpen(emptyList()) }
    }

    /** A sound, a vibration and a short text. The driver does not have to read or tap anything. */
    private fun warnDriver(app: FrontApp) {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val warning = NotificationCompat.Builder(this, WARNING_CHANNEL)
            .setContentTitle("Put the phone away")
            .setContentText(app.label + " (" + app.group.text + ") is not allowed while driving.")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(WARNING_ID, warning)
    }

    // ------------------------------------------------------------------------------------------- permissions, notification

    private fun hasLocationPermission() = granted(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasBluetoothPermissions(): Boolean = Build.VERSION.SDK_INT < 31 ||
        (granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT))

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Android 14 throws when a type is not allowed at this moment: a permission was taken back, or Android restarted the
     * service while the app was not on the screen (then "location" is refused). Take what is allowed instead of crashing.
     */
    private fun goForeground(): Boolean {
        val notification = notification()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification)
            return true
        }
        val device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val location = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        val choices = if (hasLocationPermission()) listOf(device or location, device, location)
            else listOf(device)
        for (types in choices) {
            try {
                startForeground(NOTIFICATION_ID, notification, types)
                return true
            } catch (exception: RuntimeException) {
                Log.w(TAG, "foreground type $types refused: ${exception.message}")
            }
        }
        return false
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Smart Fleet sharing", NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(WARNING_CHANNEL, "Phone use while driving", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                vibrationPattern = longArrayOf(0L, 400L, 200L, 400L)
            }
        )
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SmartFleetService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("Smart Fleet • Sharing")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentIntent(open)
            .addAction(R.drawable.ic_smartfleet_foreground, "Stop", stop)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    private fun showStatus(message: String) {
        statusText = message
        prefs.edit().putString(KEY_STATUS, message).apply()
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    override fun onDestroy() {
        scope.cancel()
        endWatching()
        getSystemService(NotificationManager::class.java).cancel(WARNING_ID)
        stopLocation()
        ble.close()
        connected = false
        LiveState.clear()
        prefs.edit()
            .putBoolean(KEY_SERVICE_ACTIVE, false)
            .putBoolean(KEY_ROAD_STALE, true)
            .putString(KEY_STATUS, endReason)
            .apply()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_CAR_NUMBER = "car_number"
        const val PREFS = "smart_fleet_settings"
        const val DEFAULT_CAR = "NU-001"
        const val KEY_CAR = "car_number"
        const val KEY_STATUS = "service_status"
        const val KEY_SHARE_GPS = "share_gps"
        const val KEY_SHARE_USAGE = "share_usage"
        const val KEY_SHARE_ROAD = "share_road"
        const val KEY_ROAD_LIMIT_KMH = "osm_road_limit_kmh"
        const val KEY_ROAD_NAME = "osm_road_name"
        const val KEY_ROAD_CLASS = "osm_road_class"
        const val KEY_ROAD_STALE = "osm_road_stale"
        const val KEY_SERVICE_ACTIVE = "service_active"
        const val KEY_DRIVER = "driver_name"
        const val KEY_ALLOWED_BY_HAND = "allowed_apps_by_hand"
        const val KEY_BLOCKED_BY_HAND = "blocked_apps_by_hand"
        const val KEY_DARK_MODE = "dark_mode"
        const val ACTION_UPDATE_SETTINGS = "com.smartfleet.driver.UPDATE_SHARING_SETTINGS"
        const val ACTION_STOP = "com.smartfleet.driver.STOP_SHARING"
        private const val TAG = "SmartFleet"
        private const val CHANNEL = "smart_fleet_sharing"
        private const val WARNING_CHANNEL = "smart_fleet_warning"
        private const val NOTIFICATION_ID = 10
        private const val WARNING_ID = 11
        private const val MAX_ACCURACY_METERS = 25f
        private const val SPEED_VALID_MS = 10_000L
        private const val ROAD_CONTEXT_HEARTBEAT_MS = 2_500L
        private const val GPS_NEEDED_MS = 120_000L
        private const val SAVE_OPEN_MS = 60_000L
        private const val KEEP_LOG_MS = 30L * 24 * 3_600_000L
    }
}
