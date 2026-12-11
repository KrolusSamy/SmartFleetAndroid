package com.smartfleet.driver.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import org.json.JSONObject
import java.util.ArrayDeque

/** BLE transport for the SmartFleet GATT service. All writes are serialized. */
class BleManager(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onLive: (JSONObject) -> Unit,
    private val onEvent: (JSONObject) -> Unit,
    private val onConnection: (Boolean) -> Unit
) {
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter get() = manager.adapter
    private var gatt: BluetoothGatt? = null
    private var scanCallback: ScanCallback? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanTimeout = Runnable { stopScan(); onStatus("Car not found; retrying scan") }
    private var gps: BluetoothGattCharacteristic? = null
    private var driver: BluetoothGattCharacteristic? = null
    private var live: BluetoothGattCharacteristic? = null
    private var event: BluetoothGattCharacteristic? = null
    private var phoneUsage: BluetoothGattCharacteristic? = null
    private val writes = ArrayDeque<PendingWrite>()
    private val notificationQueue = ArrayDeque<BluetoothGattCharacteristic>()
    private var writeInFlight = false
    private var targetName = ""
    private var driverId = ""
    private var driverName = ""

    private data class PendingWrite(val characteristic: BluetoothGattCharacteristic, val bytes: ByteArray, val type: Int)

    @SuppressLint("MissingPermission")
    fun scanAndConnect(expectedName: String, id: String = "", name: String = "") {
        targetName = expectedName
        driverId = id
        driverName = name
        if (gatt != null) return
        val scanner = adapter?.bluetoothLeScanner ?: run { onStatus("Bluetooth is unavailable or disabled"); return }
        if (scanCallback != null) return
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val advertisedName = result.scanRecord?.deviceName ?: runCatching { result.device.name }.getOrNull()
                if (advertisedName == targetName) {
                    stopScan()
                    onStatus("Found $targetName; connecting")
                    gatt = result.device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                }
            }
            override fun onScanFailed(errorCode: Int) { onStatus("BLE scan failed ($errorCode)"); scanCallback = null }
        }
        scanCallback = callback
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(BleProtocol.SERVICE)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(filters, settings, callback)
        mainHandler.removeCallbacks(scanTimeout)
        mainHandler.postDelayed(scanTimeout, 8_000L)
        onStatus("Searching for $targetName")
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        mainHandler.removeCallbacks(scanTimeout)
        val cb = scanCallback ?: return
        runCatching { adapter?.bluetoothLeScanner?.stopScan(cb) }
        scanCallback = null
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                onConnection(true)
                onStatus("Connected to $targetName; requesting MTU 517")
                if (!g.requestMtu(517)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                clearCharacteristics()
                synchronized(writes) { writes.clear(); writeInFlight = false }
                onConnection(false)
                onStatus("Disconnected from car")
                g.close()
                if (gatt === g) gatt = null
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            onStatus("Connected; MTU ${if (status == BluetoothGatt.GATT_SUCCESS) mtu else 23}")
            g.discoverServices()
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { onStatus("Service discovery failed"); return }
            val service = g.getService(BleProtocol.SERVICE)
            if (service == null) { onStatus("SmartFleet service UUID not found"); return }
            gps = service.getCharacteristic(BleProtocol.GPS)
            driver = service.getCharacteristic(BleProtocol.DRIVER)
            live = service.getCharacteristic(BleProtocol.LIVE)
            event = service.getCharacteristic(BleProtocol.EVENT)
            phoneUsage = service.getCharacteristic(BleProtocol.PHONE_USAGE)
            notificationQueue.clear()
            live?.let { notificationQueue.add(it) }
            event?.let { notificationQueue.add(it) }
            enableNextNotification(g)
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) onStatus("Could not enable BLE notifications ($status)")
            enableNextNotification(g)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            handleNotification(characteristic, characteristic.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            handleNotification(characteristic, value)
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            synchronized(writes) { writeInFlight = false }
            if (status != BluetoothGatt.GATT_SUCCESS) onStatus("BLE write failed ($status)")
            drainWrites()
        }
    }

    private fun handleNotification(characteristic: BluetoothGattCharacteristic, bytes: ByteArray) {
        val text = bytes.toString(Charsets.UTF_8).trim()
        runCatching {
            val json = JSONObject(text)
            when (characteristic.uuid) {
                BleProtocol.LIVE -> onLive(json)
                BleProtocol.EVENT -> onEvent(json)
            }
        }.onFailure { onStatus("Invalid BLE JSON received") }
    }

    @SuppressLint("MissingPermission")
    private fun enableNextNotification(g: BluetoothGatt) {
        val characteristic = if (notificationQueue.isEmpty()) null else notificationQueue.removeFirst()
        if (characteristic == null) {
            if (driverId.isNotBlank()) {
                val body = JSONObject().put("id", driverId).put("name", driverName).toString()
                driver?.let { enqueue(it, body.toByteArray(), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) }
            }
            onStatus(if (phoneUsage == null) "Connected; firmware missing PHONE_USAGE (0007)" else "BLE connected; GPS and usage channel ready")
            return
        }
        if (!g.setCharacteristicNotification(characteristic, true)) {
            enableNextNotification(g)
            return
        }
        val descriptor = characteristic.getDescriptor(BleProtocol.CCCD)
        if (descriptor == null) {
            enableNextNotification(g)
            return
        }
        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (!g.writeDescriptor(descriptor)) enableNextNotification(g)
    }

    fun sendGps(payload: ByteArray) {
        val characteristic = gps ?: return
        enqueue(characteristic, payload, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
    }

    fun sendPhoneUsage(payload: ByteArray) {
        val characteristic = phoneUsage ?: run { onStatus("PHONE_USAGE characteristic missing on ESP32"); return }
        enqueue(characteristic, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
    }

    private fun enqueue(characteristic: BluetoothGattCharacteristic, payload: ByteArray, type: Int) {
        synchronized(writes) { writes.add(PendingWrite(characteristic, payload, type)) }
        drainWrites()
    }

    @SuppressLint("MissingPermission", "DEPRECATION")
    private fun drainWrites() {
        val g = gatt ?: return
        val next = synchronized(writes) {
            if (writeInFlight || writes.isEmpty()) return
            writeInFlight = true
            writes.removeFirst()
        }
        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(next.characteristic, next.bytes, next.type) == BluetoothGatt.GATT_SUCCESS
        } else {
            next.characteristic.writeType = next.type
            next.characteristic.value = next.bytes
            g.writeCharacteristic(next.characteristic)
        }
        if (!accepted) {
            synchronized(writes) { writeInFlight = false }
            onStatus("Could not queue BLE write")
        }
    }

    private fun clearCharacteristics() {
        gps = null; driver = null; live = null; event = null; phoneUsage = null
    }

    @SuppressLint("MissingPermission")
    fun close() {
        stopScan()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        clearCharacteristics()
        synchronized(writes) { writes.clear(); writeInFlight = false }
        notificationQueue.clear()
    }
}
