package com.richard.btguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import java.util.concurrent.ConcurrentHashMap

class GuardService : Service() {

    companion object {
        const val ACTION_STOP_ALARM = "com.richard.btguard.STOP_ALARM"
        private const val CH_ONGOING = "ongoing"
        private const val CH_ALERT = "alert"
        private const val CH_STATUS = "status"

        /** Smoothed signal strength (dBm) per device address, read by the Find screen. */
        val rssi = ConcurrentHashMap<String, Double>()
        val seenAt = ConcurrentHashMap<String, Long>()

        @Volatile
        var running = false

        /** Set while an alarm is sounding so the app can show the alert banner. */
        @Volatile
        var alarmName: String? = null

        @Volatile
        var alarmAddr: String? = null

        /** Last known connection state per device address. */
        val linked = ConcurrentHashMap<String, Boolean>()

        /** Time (ms since epoch) each device last became connected. */
        val connectedAt = ConcurrentHashMap<String, Long>()

        fun start(c: Context) {
            c.startForegroundService(Intent(c, GuardService::class.java))
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, GuardService::class.java))
        }
    }

    private class St {
        var armed = false      // device was confirmed in range, so leaving it should alarm
        var alarmed = false
        var bad = 0            // consecutive "too far" checks
        var conn: Boolean? = null
        var wasConn: Boolean? = null
    }

    private val states = HashMap<String, St>()
    private val lastSave = HashMap<String, Long>()
    private val h = Handler(Looper.getMainLooper())
    private var devs: List<Dev> = emptyList()
    private var scanner: BluetoothLeScanner? = null
    private var scanRetry = 0
    private var lastLoc: Location? = null
    private var player: MediaPlayer? = null
    private var vib: Vibrator? = null
    private lateinit var lm: LocationManager

    // ---------------------------------------------------------------- lifecycle

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_ONGOING, "Protection running", NotificationManager.IMPORTANCE_LOW)
        )
        val alert = NotificationChannel(CH_ALERT, "Left-behind alerts", NotificationManager.IMPORTANCE_HIGH)
        alert.setSound(null, null) // the service plays its own alarm sound
        nm.createNotificationChannel(alert)
        val status = NotificationChannel(CH_STATUS, "Connection status", NotificationManager.IMPORTANCE_DEFAULT)
        status.setSound(null, null)
        nm.createNotificationChannel(status)

        val f = IntentFilter()
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(acl, f, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(acl, f)
        }
        h.post(tick)
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == ACTION_STOP_ALARM) {
            stopAlarm()
            return START_STICKY
        }
        goForeground()
        devs = Store.devices(this)
        states.keys.retainAll(devs.map { it.addr }.toSet())
        startScan()
        startLocation()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        h.removeCallbacksAndMessages(null)
        stopScan()
        try { unregisterReceiver(acl) } catch (e: Exception) {}
        try { lm.removeUpdates(locL) } catch (e: Exception) {}
        stopAlarm()
        super.onDestroy()
    }

    private fun goForeground() {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CH_ONGOING)
            .setContentTitle("BT Guard is watching your devices")
            .setContentText("Tap to open")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    1, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(1, n)
            }
        } catch (e: Exception) {
            // Location type can be refused when restarted in the background; retry without it.
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                } else {
                    startForeground(1, n)
                }
            } catch (e2: Exception) {
                stopSelf()
            }
        }
    }

    // ---------------------------------------------------------------- scanning

    private fun startScan() {
        stopScan()
        if (devs.isEmpty()) return
        try {
            val ad = BluetoothAdapter.getDefaultAdapter() ?: return
            if (!ad.isEnabled) return
            val sc = ad.bluetoothLeScanner ?: return
            val filters = devs.map { ScanFilter.Builder().setDeviceAddress(it.addr).build() }
            val s = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
            sc.startScan(filters, s, scanCb)
            scanner = sc
        } catch (e: Exception) {
            scanner = null
        }
    }

    private fun stopScan() {
        try { scanner?.stopScan(scanCb) } catch (e: Exception) {}
        scanner = null
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            onSeen(result.device.address, result.rssi)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (r in results) onSeen(r.device.address, r.rssi)
        }
    }

    private fun onSeen(addr: String, r: Int) {
        val now = SystemClock.elapsedRealtime()
        val old = rssi[addr]
        val last = seenAt[addr] ?: 0L
        val smooth = if (old == null || now - last > 10000) r.toDouble() else old * 0.7 + r * 0.3
        rssi[addr] = smooth
        seenAt[addr] = now

        val d = devs.firstOrNull { it.addr == addr } ?: return
        if (smooth >= Store.THRESH[d.mode]) saveSpot(addr, now)
    }

    /** Remember where the phone was while the device was in range = where the device was last with you. */
    private fun saveSpot(addr: String, now: Long) {
        val l = lastLoc ?: return
        if (now - (lastSave[addr] ?: 0L) < 15000) return
        lastSave[addr] = now
        Store.setLastSeen(this, addr, l.latitude, l.longitude, System.currentTimeMillis())
    }

    // ---------------------------------------------------------------- connection events

    private val acl = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            @Suppress("DEPRECATION")
            val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
            val st = states.getOrPut(d.address) { St() }
            st.conn = i.action == BluetoothDevice.ACTION_ACL_CONNECTED
        }
    }

    private fun isConnected(addr: String): Boolean? {
        try {
            val ad = BluetoothAdapter.getDefaultAdapter() ?: return null
            val d = ad.getRemoteDevice(addr)
            return BluetoothDevice::class.java.getMethod("isConnected").invoke(d) as? Boolean
        } catch (e: Throwable) {
            return null
        }
    }

    // ---------------------------------------------------------------- main check loop

    private val tick = object : Runnable {
        override fun run() {
            try { check() } catch (e: Exception) {}
            h.postDelayed(this, 2000)
        }
    }

    private fun check() {
        val now = SystemClock.elapsedRealtime()
        if (scanner == null && devs.isNotEmpty() && (++scanRetry % 5 == 0)) startScan()

        for (d in devs) {
            val st = states.getOrPut(d.addr) { St() }
            val th = Store.THRESH[d.mode]
            val seen = seenAt[d.addr]
            val age = if (seen == null) Long.MAX_VALUE else now - seen
            val near = age < 8000
            val r = rssi[d.addr] ?: -127.0
            val conn: Boolean? = isConnected(d.addr) ?: st.conn
            if (conn != null) {
                linked[d.addr] = conn
                if (conn && st.wasConn != true) {
                    connectedAt[d.addr] = System.currentTimeMillis()
                    notifyConnected(d)
                } else if (!conn) {
                    connectedAt.remove(d.addr)
                }
                st.wasConn = conn
            }

            val inRange: Boolean
            val outRange: Boolean
            if (d.mode == 3) {
                inRange = conn == true
                outRange = conn == false
            } else if (near) {
                inRange = r >= th + 5
                outRange = r < th
            } else {
                // Not advertising: a connected device is in range but we cannot measure how far.
                inRange = conn == true
                outRange = conn != true && age > 10000
            }

            if (inRange) {
                st.bad = 0
                st.armed = true
                if (st.alarmed) {
                    st.alarmed = false
                    stopAlarm()
                }
            } else if (outRange) {
                st.bad++
                if (st.bad >= 3 && st.armed && !st.alarmed) {
                    st.alarmed = true
                    st.armed = false
                    trigger(d)
                }
            } else {
                st.bad = 0
            }
        }
    }

    // ---------------------------------------------------------------- alarm

    private fun trigger(d: Dev) {
        alarmName = d.name
        alarmAddr = d.addr
        startAlarm()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 1,
            Intent(this, GuardService::class.java).setAction(ACTION_STOP_ALARM),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CH_ALERT)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("You left " + d.name + " behind!")
            .setContentText("Tap to see where it was last seen")
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop alarm", stopPi)
            .build()
        getSystemService(NotificationManager::class.java).notify(2, n)
    }

    private fun notifyConnected(d: Dev) {
        try {
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val n = Notification.Builder(this, CH_STATUS)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(d.name + " connected")
                .setContentText("Connected successfully. BT Guard is protecting it.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(20000)
                .build()
            getSystemService(NotificationManager::class.java).notify(1000 + (d.addr.hashCode() and 0xffff), n)
        } catch (e: Exception) {
        }
    }

    private val autoStop = Runnable { stopAlarm() }

    private fun startAlarm() {
        stopSound()
        try {
            val am = getSystemService(AudioManager::class.java)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (e: Exception) {}
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            mp.setDataSource(this, uri)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            player = mp
        } catch (e: Exception) {}
        try {
            vib = getSystemService(Vibrator::class.java)
            vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 400), 0))
        } catch (e: Exception) {}
        h.removeCallbacks(autoStop)
        h.postDelayed(autoStop, 60000)
    }

    private fun stopSound() {
        try { player?.stop() } catch (e: Exception) {}
        try { player?.release() } catch (e: Exception) {}
        player = null
        try { vib?.cancel() } catch (e: Exception) {}
    }

    private fun stopAlarm() {
        alarmName = null
        alarmAddr = null
        h.removeCallbacks(autoStop)
        stopSound()
        try { getSystemService(NotificationManager::class.java).cancel(2) } catch (e: Exception) {}
    }

    // ---------------------------------------------------------------- phone location

    private val locL = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            lastLoc = location
        }

        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private fun startLocation() {
        try {
            lm.removeUpdates(locL)
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                if (!lm.isProviderEnabled(p)) continue
                lm.requestLocationUpdates(p, 30000L, 10f, locL, Looper.getMainLooper())
                val k = lm.getLastKnownLocation(p)
                val cur = lastLoc
                if (k != null && (cur == null || k.time > cur.time)) lastLoc = k
            }
        } catch (e: SecurityException) {
        } catch (e: Exception) {
        }
    }
}
