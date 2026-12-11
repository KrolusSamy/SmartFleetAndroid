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
import java.util.ArrayDeque

/**
 * One-way BLE client: Android writes GPS and phone-use events to the ESP32.
 * This class deliberately does not subscribe to notifications or read any ESP32 values.
 */
class BleManager(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onConnection: (Boolean) -> Unit
) {
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter get() = manager.adapter
    private var gatt: BluetoothGatt? = null
    private var scanCallback: ScanCallback? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scanTimeout = Runnable {
        stopScan()
        onStatus("ESP32 not found • retrying")
    }

    private var gps: BluetoothGattCharacteristic? = null
    private var phoneUsage: BluetoothGattCharacteristic? = null
    private var roadContext: BluetoothGattCharacteristic? = null
    private val writes = ArrayDeque<PendingWrite>()
    private var writeInFlight = false
    private var targetName = ""

    private data class PendingWrite(
        val characteristic: BluetoothGattCharacteristic,
        val bytes: ByteArray,
        val type: Int
    )

    @SuppressLint("MissingPermission")
    fun scanAndConnect(expectedName: String) {
        targetName = expectedName
        if (gatt != null || scanCallback != null) return
        val scanner = adapter?.bluetoothLeScanner ?: run {
            onStatus("Bluetooth is unavailable or disabled")
            return
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val advertisedName = result.scanRecord?.deviceName
                    ?: runCatching { result.device.name }.getOrNull()
                if (advertisedName == targetName) {
                    stopScan()
                    onStatus("Found " + targetName + " • connecting")
                    gatt = result.device.connectGatt(
                        context, false, gattCallback, BluetoothDevice.TRANSPORT_LE
                    )
                }
            }

            override fun onScanFailed(errorCode: Int) {
                onStatus("Bluetooth scan failed (" + errorCode + ")")
                scanCallback = null
            }
        }

        scanCallback = callback
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(BleProtocol.SERVICE)).build()
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(filters, settings, callback)
        mainHandler.removeCallbacks(scanTimeout)
        mainHandler.postDelayed(scanTimeout, 8_000L)
        onStatus("Searching for " + targetName)
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        mainHandler.removeCallbacks(scanTimeout)
        val callback = scanCallback ?: return
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
        scanCallback = null
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                onStatus("Connected • discovering phone-to-ESP32 endpoints")
                if (!g.requestMtu(517)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                clearCharacteristics()
                synchronized(writes) {
                    writes.clear()
                    writeInFlight = false
                }
                onConnection(false)
                onStatus("ESP32 disconnected")
                g.close()
                if (gatt === g) gatt = null
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            g.discoverServices()
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                onStatus("GATT service discovery failed")
                g.disconnect()
                return
            }
            val service = g.getService(BleProtocol.SERVICE)
            if (service == null) {
                onStatus("SmartFleet BLE service not found")
                g.disconnect()
                return
            }

            gps = service.getCharacteristic(BleProtocol.GPS)
            phoneUsage = service.getCharacteristic(BleProtocol.PHONE_USAGE)
            roadContext = service.getCharacteristic(BleProtocol.ROAD_CONTEXT)
            if (gps == null && phoneUsage == null && roadContext == null) {
                onStatus("ESP32 has no outbound data characteristics")
                g.disconnect()
                return
            }

            onConnection(true)
            val available = mutableListOf<String>()
            if (gps != null) available += "GPS"
            if (phoneUsage != null) available += "App usage"
            if (roadContext != null) available += "HERE road context"
            onStatus("Connected • sending " + available.joinToString(" + ") + " to ESP32 only")
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            synchronized(writes) { writeInFlight = false }
            if (status != BluetoothGatt.GATT_SUCCESS) onStatus("BLE data write failed (" + status + ")")
            drainWrites()
        }
    }

    fun sendGps(payload: ByteArray) {
        val characteristic = gps ?: return
        enqueue(characteristic, payload, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
    }

    fun sendPhoneUsage(payload: ByteArray) {
        val characteristic = phoneUsage ?: return
        enqueue(characteristic, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
    }

    private fun enqueue(
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
        type: Int
    ) {
        synchronized(writes) {
            writes.add(PendingWrite(characteristic, payload, type))
        }
        drainWrites()
    }

    @SuppressLint("MissingPermission", "DEPRECATION")
    private fun drainWrites() {
        val activeGatt = gatt ?: return
        val next = synchronized(writes) {
            if (writeInFlight || writes.isEmpty()) return
            writeInFlight = true
            writes.removeFirst()
        }

        val accepted = if (Build.VERSION.SDK_INT >= 33) {
            activeGatt.writeCharacteristic(next.characteristic, next.bytes, next.type) ==
                BluetoothGatt.GATT_SUCCESS
        } else {
            next.characteristic.writeType = next.type
            next.characteristic.value = next.bytes
            activeGatt.writeCharacteristic(next.characteristic)
        }

        if (!accepted) {
            synchronized(writes) { writeInFlight = false }
            onStatus("Could not queue outgoing BLE data")
        }
    }

    fun sendRoadContext(payload: ByteArray) {
        val characteristic = roadContext ?: return
        enqueue(characteristic, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
    }

    private fun clearCharacteristics() {
        gps = null
        phoneUsage = null
        roadContext = null
    }

    @SuppressLint("MissingPermission")
    fun close() {
        stopScan()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        clearCharacteristics()
        synchronized(writes) {
            writes.clear()
            writeInFlight = false
        }
    }
}
