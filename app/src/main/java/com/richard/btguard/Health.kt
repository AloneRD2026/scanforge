package com.richard.btguard

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.UUID

/**
 * Reads the standard Bluetooth heart rate and battery services, for devices that share them
 * (chest straps, many bands and trackers). Results come back as (key, text) on the main thread:
 * key is "hr", "bat" or "status".
 */
class LiveHealth(
    private val ctx: Context,
    private val addr: String,
    private val cb: (String, String) -> Unit
) {
    private val h = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var hrChar: BluetoothGattCharacteristic? = null
    private var gotData = false
    private var stopped = false

    private val HR_SVC = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
    private val HR_CHR = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
    private val BAT_SVC = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    private val BAT_CHR = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    private val CCC = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private fun post(key: String, text: String) {
        h.post { if (!stopped) cb(key, text) }
    }

    fun start() {
        try {
            val ad = BluetoothAdapter.getDefaultAdapter()
            if (ad == null || !ad.isEnabled) {
                post("status", "Turn Bluetooth on to read live data.")
                return
            }
            post("status", "Connecting to the device...")
            val dev = ad.getRemoteDevice(addr)
            gatt = dev.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
            h.postDelayed({
                if (!gotData && !stopped) {
                    post(
                        "status",
                        "No live data yet. The device may be busy with its own app, or it does not share " +
                            "heart rate or battery over Bluetooth."
                    )
                }
            }, 15000)
        } catch (e: Exception) {
            post("status", "Could not start: " + (e.message ?: "unknown error"))
        }
    }

    fun stop() {
        stopped = true
        h.removeCallbacksAndMessages(null)
        try { gatt?.disconnect() } catch (e: Exception) {}
        try { gatt?.close() } catch (e: Exception) {}
        gatt = null
    }

    private fun enableHr(g: BluetoothGatt) {
        try {
            val c = hrChar ?: return
            g.setCharacteristicNotification(c, true)
            val d = c.getDescriptor(CCC) ?: return
            d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            g.writeDescriptor(d)
        } catch (e: Exception) {
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                post("status", "Connected, looking for health data...")
                try { g.discoverServices() } catch (e: Exception) {}
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                post("status", "Disconnected from the device.")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val hr = g.getService(HR_SVC)?.getCharacteristic(HR_CHR)
            val bat = g.getService(BAT_SVC)?.getCharacteristic(BAT_CHR)
            hrChar = hr
            if (hr == null) post("hr", "Not shared")
            if (bat == null) post("bat", "Not shared")
            if (hr == null && bat == null) {
                post("status", "This device does not share heart rate or battery over standard Bluetooth. Try Health Connect below.")
                return
            }
            post("status", "Reading live data...")
            try {
                if (bat != null) g.readCharacteristic(bat) else enableHr(g)
            } catch (e: Exception) {
            }
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            val v = c.value
            if (c.uuid == BAT_CHR && v != null && v.isNotEmpty()) {
                gotData = true
                post("bat", (v[0].toInt() and 0xFF).toString() + " %")
            }
            enableHr(g)
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val v = c.value
            if (c.uuid == HR_CHR && v != null && v.size >= 2) {
                val flags = v[0].toInt()
                val bpm = if ((flags and 1) == 0) {
                    v[1].toInt() and 0xFF
                } else if (v.size >= 3) {
                    (v[1].toInt() and 0xFF) or ((v[2].toInt() and 0xFF) shl 8)
                } else {
                    0
                }
                gotData = true
                post("hr", bpm.toString() + " bpm")
            }
        }
    }
}
