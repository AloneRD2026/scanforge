package com.richard.btguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothProfile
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
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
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

        /** Plain-words reason for the alarm state of each device, shown on its card. */
        val alarmStatus = ConcurrentHashMap<String, String>()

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
        var badSince = 0L      // when the device first looked "too far" (elapsed ms), 0 = fine
        var conn: Boolean? = null
        var wasConn: Boolean? = null
    }

    private val states = HashMap<String, St>()
    private val logged = HashMap<String, Boolean>()
    private val lastSave = HashMap<String, Long>()
    private val h = Handler(Looper.getMainLooper())
    private var devs: List<Dev> = emptyList()
    private var scanner: BluetoothLeScanner? = null
    private var scanRetry = 0
    private var lastLoc: Location? = null
    private var player: MediaPlayer? = null
    private var vib: Vibrator? = null
    private var wl: PowerManager.WakeLock? = null
    private var lastTickAt = 0L
    private var saver = true
    private var moveCheck = false
    private lateinit var lm: LocationManager

    private var graceMs = 15000L
    private val tickMs: Long get() = if (saver && graceMs >= 15000L) 5000L else 2000L
    private val nearMs: Long get() = if (saver) 15000L else 8000L
    private val goneMs: Long get() = if (saver) 20000L else 10000L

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
        initTts()
        lastTickAt = SystemClock.elapsedRealtime()
        h.postDelayed(tick, tickMs)
        h.postDelayed(rssiLoop, 3000)
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == ACTION_STOP_ALARM) {
            stopAlarm()
            return START_STICKY
        }
        goForeground()
        devs = Store.devices(this)
        states.keys.retainAll(devs.map { it.addr }.toSet())
        saver = Store.saver(this)
        moveCheck = Store.moveCheck(this)
        graceMs = Store.delaySec(this) * 1000L
        applyPower()
        startScan()
        startLocation()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        h.removeCallbacksAndMessages(null)
        stopScan()
        for (a in gatts.keys.toList()) closeGatt(a)
        try { unregisterReceiver(acl) } catch (e: Exception) {}
        try { lm.removeUpdates(locL) } catch (e: Exception) {}
        try { if (wl?.isHeld == true) wl?.release() } catch (e: Exception) {}
        wl = null
        stopAlarm()
        try { tts?.shutdown() } catch (e: Exception) {}
        super.onDestroy()
    }

    /** Battery saver OFF keeps the CPU awake so checks keep running with the screen off. */
    private fun applyPower() {
        try {
            if (saver) {
                if (wl?.isHeld == true) wl?.release()
                wl = null
            } else if (wl == null) {
                val pm = getSystemService(PowerManager::class.java)
                val w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "btguard:watch")
                w.acquire()
                wl = w
            }
        } catch (e: Exception) {
        }
    }

    private fun goForeground() {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CH_ONGOING)
            .setContentTitle("Find my Father is watching your devices")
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
            val mode = if (saver) ScanSettings.SCAN_MODE_LOW_POWER else ScanSettings.SCAN_MODE_BALANCED
            val s = ScanSettings.Builder().setScanMode(mode).build()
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
        val smooth = if (old == null || now - last > 20000) r.toDouble() else old * 0.7 + r * 0.3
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

    /**
     * True when the phone has really travelled away from where it last had the device.
     * When location is unknown, old or too rough (indoors), this returns true and only the delay applies.
     */
    private fun movedAway(addr: String): Boolean {
        if (!moveCheck) return true
        val l = lastLoc ?: return true
        if (System.currentTimeMillis() - l.time > 120000) return true
        if (l.hasAccuracy() && l.accuracy > 30f) return true
        val s = Store.lastSeen(this, addr) ?: return true
        val res = FloatArray(1)
        Location.distanceBetween(s.first, s.second, l.latitude, l.longitude, res)
        return res[0] >= 10f
    }

    // ---------------------------------------------------------------- connection events

    private val acl = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            @Suppress("DEPRECATION")
            val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
            val st = states.getOrPut(d.address) { St() }
            st.conn = i.action == BluetoothDevice.ACTION_ACL_CONNECTED
            val dev = devs.firstOrNull { it.addr == d.address }
            if (dev != null) logState(dev, st.conn == true)
        }
    }

    /** Writes CONNECTED / DISCONNECTED to the report, only when the state really changes. */
    private fun logState(d: Dev, on: Boolean) {
        if (!logged.containsKey(d.addr)) {
            val t = Store.logs(this)
                .firstOrNull { it.second == d.name && (it.third == "CONNECTED" || it.third == "DISCONNECTED") }?.third
            if (t != null) logged[d.addr] = (t == "CONNECTED")
        }
        if (logged[d.addr] == on) return
        logged[d.addr] = on
        Store.addLog(this, d.name, if (on) "CONNECTED" else "DISCONNECTED")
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
            h.postDelayed(this, tickMs)
        }
    }

    private fun check() {
        val now = SystemClock.elapsedRealtime()

        // If the phone was asleep, our data is stale: start the grace period again instead of alarming.
        val gap = now - lastTickAt
        lastTickAt = now
        if (gap > tickMs * 3) {
            for (s in states.values) s.badSince = 0L
            return
        }

        if (scanner == null && devs.isNotEmpty() && (++scanRetry % 5 == 0)) startScan()

        for (d in devs) {
            val st = states.getOrPut(d.addr) { St() }
            val th = Store.THRESH[d.mode]
            val seen = seenAt[d.addr]
            val age = if (seen == null) Long.MAX_VALUE else now - seen
            val near = age < nearMs
            val r = rssi[d.addr] ?: -127.0
            val conn: Boolean? = isConnected(d.addr) ?: st.conn
            if (conn != null) {
                linked[d.addr] = conn
                logState(d, conn)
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
                outRange = conn != true && age > goneMs
            }

            var status = ""
            if (inRange) {
                st.badSince = 0L
                st.armed = true
                if (st.alarmed) {
                    st.alarmed = false
                    stopAlarm()
                }
                status = "ARMED: rings " + (graceMs / 1000) + " s after it leaves"
            } else if (outRange) {
                if (st.badSince == 0L) st.badSince = now
                val waited = now - st.badSince
                if (st.armed && !st.alarmed && waited >= graceMs) {
                    if (movedAway(d.addr)) {
                        st.alarmed = true
                        st.armed = false
                        val reason = if (d.mode == 3) "LOST CONNECTION" else if (near) "SIGNAL TOO WEAK" else "OUT OF RANGE"
                        trigger(d, reason)
                        status = "ALARM RINGING"
                    } else {
                        status = "WAITING: move 10 m away, or turn MOVEMENT CHECK off"
                    }
                } else if (st.alarmed) {
                    status = "ALARM RANG: bring the device back to reset"
                } else if (st.armed) {
                    status = "LEAVING: alarm in " + ((graceMs - waited) / 1000 + 1) + " s"
                } else {
                    status = "NOT ARMED: connect the device first"
                }
            } else {
                st.badSince = 0L
                status = if (st.alarmed) "ALARM RANG: bring the device back to reset"
                else if (st.armed) "ARMED: distance unclear"
                else "NOT ARMED: waiting to see the device in range"
            }
            alarmStatus[d.addr] = status
        }
    }

    // ---------------------------------------------------------------- alarm

    private fun notifyConnected(d: Dev) {
        try {
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val n = Notification.Builder(this, CH_STATUS)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(d.name + " connected")
                .setContentText("Connected successfully. Find my Father is protecting it.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(20000)
                .build()
            getSystemService(NotificationManager::class.java).notify(1000 + (d.addr.hashCode() and 0xffff), n)
        } catch (e: Exception) {
        }
    }

    private fun trigger(d: Dev, reason: String) {
        alarmName = d.name
        alarmAddr = d.addr
        Store.setLastAlarm(this, d.addr, System.currentTimeMillis(), reason)
        Store.addLog(this, d.name, "ALARM: " + reason)
        startAlarm(d.name)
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

    private val autoStop = Runnable { stopAlarm() }
    private val cycle = Runnable { runCycle() }
    private val speakStep = Runnable {
        if (alarmActive) {
            Siren.stop()
            speakNow()
        }
    }

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var alarmActive = false
    private var alarmDevName = ""

    private var alarmStartAt = 0L

    /** Gentle starts quiet and rises slowly to half volume; normal rises to full; loud is full at once. */
    private fun currentGain(): Float {
        val sec = (SystemClock.elapsedRealtime() - alarmStartAt) / 1000f
        return when (Store.level(this)) {
            0 -> minOf(0.5f, 0.10f + 0.015f * sec)
            1 -> minOf(1f, 0.4f + 0.03f * sec)
            else -> 1f
        }
    }

    private val ramp = object : Runnable {
        override fun run() {
            if (!alarmActive) return
            Siren.gain = currentGain()
            h.postDelayed(this, 3000)
        }
    }

    // ---------------------------------------------------------------- distance of connected devices

    private val gatts = ConcurrentHashMap<String, BluetoothGatt>()
    private val gattTry = HashMap<String, Long>()

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                try { g.readRemoteRssi() } catch (e: Exception) {}
            } else {
                val a = g.device.address
                h.post { closeGatt(a) }
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) onSeen(g.device.address, rssi)
        }
    }

    private fun closeGatt(addr: String) {
        val g = gatts.remove(addr) ?: return
        try { g.disconnect() } catch (e: Exception) {}
        try { g.close() } catch (e: Exception) {}
    }

    /** A connected watch stops advertising, so ask the live connection for its signal strength instead. */
    private val rssiLoop = object : Runnable {
        override fun run() {
            try {
                val now = SystemClock.elapsedRealtime()
                for (d in devs) {
                    if (d.mode == 3) continue
                    val g = gatts[d.addr]
                    if (linked[d.addr] != true) {
                        if (g != null) closeGatt(d.addr)
                        continue
                    }
                    if (g == null) {
                        if (now - (gattTry[d.addr] ?: 0L) > 30000L) {
                            gattTry[d.addr] = now
                            val ad = BluetoothAdapter.getDefaultAdapter()
                            if (ad != null && ad.isEnabled) {
                                val gg = ad.getRemoteDevice(d.addr).connectGatt(this@GuardService, false, gattCb, BluetoothDevice.TRANSPORT_LE)
                                if (gg != null) gatts[d.addr] = gg
                            }
                        }
                    } else {
                        g.readRemoteRssi()
                    }
                }
            } catch (e: Exception) {
            }
            h.postDelayed(this, if (saver) 3000L else 1500L)
        }
    }

    private fun initTts() {
        try {
            tts = TextToSpeech(applicationContext) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    try {
                        tts?.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        tts?.setLanguage(Locale.getDefault())
                    } catch (e: Exception) {
                    }
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { h.post { afterSpeech() } }
                        override fun onError(utteranceId: String?) { h.post { afterSpeech() } }
                    })
                }
            }
        } catch (e: Exception) {
            ttsReady = false
        }
    }

    /** Siren and voice take turns: siren for 5 seconds, then the spoken message, again and again. */
    private fun startAlarm(name: String) {
        stopSound()
        alarmActive = true
        alarmDevName = name
        try {
            vib = getSystemService(Vibrator::class.java)
            val pat = if (Store.level(this) == 0) longArrayOf(0, 250, 1800) else longArrayOf(0, 700, 400)
            vib?.vibrate(VibrationEffect.createWaveform(pat, 0))
        } catch (e: Exception) {}
        alarmStartAt = SystemClock.elapsedRealtime()
        Siren.gain = currentGain()
        h.removeCallbacks(autoStop)
        h.postDelayed(autoStop, 90000)
        h.removeCallbacks(ramp)
        h.postDelayed(ramp, 3000)
        runCycle()
    }

    private fun runCycle() {
        if (!alarmActive) return
        val sound = Store.sound(this)
        val voice = Store.voiceOn(this) && ttsReady
        if (!voice) {
            Siren.start(this, if (sound == 3) 4 else sound, currentGain())
            return
        }
        if (sound == 3) {
            speakNow()
            return
        }
        Siren.start(this, sound, currentGain())
        h.removeCallbacks(speakStep)
        h.postDelayed(speakStep, 5000)
    }

    private fun speakNow() {
        try {
            Siren.maxVolume(this)
            val p = Bundle()
            p.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM)
            p.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, maxOf(0.3f, currentGain()))
            tts?.speak(Store.message(this, alarmDevName), TextToSpeech.QUEUE_FLUSH, p, "msg")
            h.removeCallbacks(cycle)
            h.postDelayed(cycle, 10000) // safety net if the voice never reports it finished
        } catch (e: Exception) {
            afterSpeech()
        }
    }

    private fun afterSpeech() {
        if (!alarmActive) return
        h.removeCallbacks(cycle)
        h.postDelayed(cycle, 600)
    }

    private fun stopSound() {
        alarmActive = false
        h.removeCallbacks(cycle)
        h.removeCallbacks(speakStep)
        h.removeCallbacks(ramp)
        Siren.stop()
        try { tts?.stop() } catch (e: Exception) {}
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
            val providers = if (saver) listOf(LocationManager.NETWORK_PROVIDER)
            else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            val every = if (saver) 60000L else 30000L
            val dist = if (saver) 25f else 10f
            for (p in providers) {
                if (!lm.isProviderEnabled(p)) continue
                lm.requestLocationUpdates(p, every, dist, locL, Looper.getMainLooper())
                val k = lm.getLastKnownLocation(p)
                val cur = lastLoc
                if (k != null && (cur == null || k.time > cur.time)) lastLoc = k
            }
        } catch (e: SecurityException) {
        } catch (e: Exception) {
        }
    }
}
