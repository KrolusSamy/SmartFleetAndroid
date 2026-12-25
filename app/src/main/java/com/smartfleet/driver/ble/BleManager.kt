package com.smartfleet.driver.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid

/**
 * One-way BLE client: Android writes GPS and phone-use events to the ESP32.
 * This class deliberately does not subscribe to notifications or read any ESP32 values.
 *
 * Android calls the GATT callbacks on its own thread. Here everything is moved to the main thread first, so the rest of
 * the app never sees two threads at once.
 */
class BleManager(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onConnection: (Boolean) -> Unit
) {
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter get() = manager?.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var ready = false
    private var discovering = false
    private var scanCallback: ScanCallback? = null
    private var targetName = ""

    private var gps: BluetoothGattCharacteristic? = null
    private var phoneUsage: BluetoothGattCharacteristic? = null
    private var roadContext: BluetoothGattCharacteristic? = null
    private val writes = WriteQueue<BluetoothGattCharacteristic>()

    private val scanTimeout = Runnable {
        stopScan()
        onStatus("ESP32 not found • retrying")
    }
    private val connectTimeout = Runnable {
        if (!ready) drop("ESP32 did not answer • retrying")
    }
    private val writeTimeout = Runnable {
        writes.finished()
        drainWrites()
    }

    val isBluetoothOn: Boolean get() = runCatching { adapter?.isEnabled == true }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    fun scanAndConnect(expectedName: String) {
        targetName = expectedName
        if (gatt != null || scanCallback != null) return
        val scanner = if (isBluetoothOn) adapter?.bluetoothLeScanner else null
        if (scanner == null) {
            onStatus("Bluetooth is unavailable or disabled")
            return
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (gatt != null || scanCallback !== this) return       // results can still arrive after stopScan
                val advertisedName = result.scanRecord?.deviceName
                    ?: runCatching { result.device.name }.getOrNull()
                if (advertisedName == targetName) {
                    stopScan()
                    onStatus("Found " + targetName + " • connecting")
                    gatt = result.device.connectGatt(
                        context, false, gattCallback, BluetoothDevice.TRANSPORT_LE
                    )
                    mainHandler.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                mainHandler.removeCallbacks(scanTimeout)
                scanCallback = null
                onStatus("Bluetooth scan failed (" + errorCode + ")")
            }
        }

        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(BleProtocol.SERVICE)).build()
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanCallback = callback
        try {
            scanner.startScan(filters, settings, callback)
        } catch (exception: RuntimeException) {      // Bluetooth was switched off, or the permission was taken back
            scanCallback = null
            onStatus("Bluetooth is unavailable or disabled")
            return
        }
        mainHandler.removeCallbacks(scanTimeout)
        mainHandler.postDelayed(scanTimeout, 8_000L)
        onStatus("Searching for " + targetName)
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        mainHandler.removeCallbacks(scanTimeout)
        val callback = scanCallback ?: return
        scanCallback = null
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) =
            onMain(g) { connectionChanged(g, status, newState) }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = onMain(g) { discover(g) }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = onMain(g) { servicesFound(g, status) }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) = onMain(g) {
            mainHandler.removeCallbacks(writeTimeout)
            writes.finished()
            if (status != BluetoothGatt.GATT_SUCCESS) onStatus("BLE data write failed (" + status + ")")
            drainWrites()
        }
    }

    /** Runs [block] on the main thread, unless this connection has been replaced in the meantime. */
    private fun onMain(g: BluetoothGatt, block: () -> Unit) {
        mainHandler.post { if (g === gatt) block() }
    }

    @SuppressLint("MissingPermission")
    private fun connectionChanged(g: BluetoothGatt, status: Int, newState: Int) {
        if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
            onStatus("Found " + targetName + " • discovering phone-to-ESP32 endpoints")
            if (!g.requestMtu(517)) discover(g)
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
            drop("ESP32 disconnected • searching again")
        }
    }

    @SuppressLint("MissingPermission")
    private fun discover(g: BluetoothGatt) {
        if (discovering || ready) return
        discovering = true
        g.discoverServices()
    }

    private fun servicesFound(g: BluetoothGatt, status: Int) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            drop("GATT service discovery failed")
            return
        }
        val service = g.getService(BleProtocol.SERVICE)
        if (service == null) {
            drop("SmartFleet BLE service not found")
            return
        }

        gps = service.getCharacteristic(BleProtocol.GPS)
        phoneUsage = service.getCharacteristic(BleProtocol.PHONE_USAGE)
        roadContext = service.getCharacteristic(BleProtocol.ROAD_CONTEXT)
        val available = mutableListOf<String>()
        if (gps != null) available += "GPS"
        if (phoneUsage != null) available += "App usage"
        if (roadContext != null) available += "Road context"
        if (available.isEmpty()) {
            drop("ESP32 has no outbound data characteristics")
            return
        }

        ready = true
        mainHandler.removeCallbacks(connectTimeout)
        onConnection(true)
        onStatus(targetName + " accepts: " + available.joinToString(" + "))
    }

    fun sendGps(payload: ByteArray) =
        enqueue(gps, payload, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE, newestOnly = true)

    fun sendPhoneUsage(payload: ByteArray) =
        enqueue(phoneUsage, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT, newestOnly = false)

    fun sendRoadContext(payload: ByteArray) =
        enqueue(roadContext, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT, newestOnly = true)

    private fun enqueue(
        characteristic: BluetoothGattCharacteristic?,
        payload: ByteArray,
        type: Int,
        newestOnly: Boolean
    ) {
        if (characteristic == null) return
        writes.add(WriteQueue.Item(characteristic, payload, type, newestOnly))
        drainWrites()
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun drainWrites() {
        val activeGatt = gatt ?: return
        val next = writes.take() ?: return

        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            activeGatt.writeCharacteristic(next.target, next.bytes, next.type) == BluetoothGatt.GATT_SUCCESS
        } else {
            next.target.writeType = next.type
            next.target.value = next.bytes
            activeGatt.writeCharacteristic(next.target)
        }

        // The answer normally frees the queue. If it never comes, or Android was busy, go on after a moment.
        mainHandler.removeCallbacks(writeTimeout)
        mainHandler.postDelayed(writeTimeout, if (accepted) WRITE_TIMEOUT_MS else WRITE_RETRY_MS)
    }

    /** Ends the connection, tells the service, and leaves everything ready for the next search. */
    private fun drop(reason: String) {
        close()
        onConnection(false)
        onStatus(reason)
    }

    @SuppressLint("MissingPermission")
    fun close() {
        stopScan()
        mainHandler.removeCallbacks(connectTimeout)
        mainHandler.removeCallbacks(writeTimeout)
        val old = gatt
        gatt = null
        ready = false
        discovering = false
        gps = null
        phoneUsage = null
        roadContext = null
        writes.clear()
        runCatching {
            old?.disconnect()
            old?.close()
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val WRITE_TIMEOUT_MS = 5_000L
        const val WRITE_RETRY_MS = 500L
    }
}
