package com.richard.btguard

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

internal var C_BG = Color.parseColor("#070B14")
internal var C_PANEL = Color.parseColor("#0B1424")
internal var C_LINE = Color.parseColor("#1B2A44")
internal var C_CYAN = Color.parseColor("#22D3EE")
internal val C_TEXT = Color.parseColor("#E6F4FF")
internal var C_SOFT = Color.parseColor("#9FB6D6")
internal var C_MUTED = Color.parseColor("#4B6A93")
internal val C_GREEN = Color.parseColor("#4ADE80")
internal val C_GREENBG = Color.parseColor("#08180F")
internal val C_RED = Color.parseColor("#F43F5E")
internal val C_AMBER = Color.parseColor("#FBBF24")
internal val C_REDBG = Color.parseColor("#12060B")

class MainActivity : Activity() {

    internal val h = Handler(Looper.getMainLooper())
    private var pending: (() -> Unit)? = null

    private lateinit var subLabel: TextView
    private lateinit var pill: TextView
    private lateinit var radar: RadarView
    private lateinit var cards: LinearLayout
    private lateinit var alertBox: LinearLayout
    private lateinit var alertText: TextView
    private lateinit var alertSub: TextView
    private val statusViews = HashMap<String, TextView>()
    private val lastViews = HashMap<String, TextView>()
    private val cardViews = HashMap<String, View>()
    private val cardState = HashMap<String, Boolean>()
    private lateinit var saverBtn: TextView
    private lateinit var saverDesc: TextView
    private lateinit var moveBtn: TextView
    private lateinit var moveDesc: TextView
    private val alarmViews = HashMap<String, TextView>()

    // ---------------------------------------------------------------- small helpers

    internal fun dp(x: Int): Int = (x * resources.displayMetrics.density).toInt()
    internal fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    internal fun box(fill: Int, stroke: Int, radius: Int, dashed: Boolean = false): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(fill)
        g.cornerRadius = dp(radius).toFloat()
        if (dashed) g.setStroke(dp(1), stroke, dp(4).toFloat(), dp(4).toFloat()) else g.setStroke(dp(1), stroke)
        return g
    }

    internal fun mono(t: String, size: Float, color: Int): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = size
        v.setTextColor(color)
        v.typeface = Typeface.MONOSPACE
        return v
    }

    internal fun ghost(t: String, color: Int, fill: Int = Color.TRANSPARENT, textColor: Int = color, f: () -> Unit): TextView {
        val v = mono(t, 12f, textColor)
        v.gravity = Gravity.CENTER
        v.setPadding(dp(8), dp(12), dp(8), dp(12))
        v.background = box(fill, color, 10)
        v.setOnClickListener { f() }
        v.setOnTouchListener { view, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }
            false
        }
        return v
    }

    internal fun addW(row: LinearLayout, v: View, first: Boolean = false) {
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        if (!first) lp.leftMargin = dp(8)
        row.addView(v, lp)
    }

    internal fun lp(top: Int = 0): LinearLayout.LayoutParams {
        val l = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        l.topMargin = dp(top)
        return l
    }

    private fun themedRadar(): RadarView {
        val r = RadarView(this)
        r.accent = C_CYAN
        r.muted = C_MUTED
        r.lineC = C_LINE
        r.faint = Themes.of(Store.theme(this)).faint
        return r
    }

    internal fun dialog(): AlertDialog.Builder = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    // ---------------------------------------------------------------- screen

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pal = Themes.of(Store.theme(this))
        C_BG = pal.bg
        C_PANEL = pal.panel
        C_LINE = pal.line
        C_CYAN = pal.accent
        C_SOFT = pal.soft
        C_MUTED = pal.muted
        window.statusBarColor = C_BG
        window.navigationBarColor = C_BG

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(18), dp(22), dp(18), dp(32))

        // header
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val left = LinearLayout(this)
        left.orientation = LinearLayout.VERTICAL
        subLabel = mono("FIND MY FATHER // STANDBY", 11f, C_MUTED)
        left.addView(subLabel)
        val title = TextView(this)
        title.text = "Find my Father"
        title.textSize = 27f
        title.setTextColor(C_TEXT)
        left.addView(title)
        head.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        pill = mono("OFFLINE", 12f, C_MUTED)
        pill.setPadding(dp(14), dp(8), dp(14), dp(8))
        pill.setOnClickListener { toggle() }
        val helpBtn = mono("HELP", 12f, C_TEXT)
        helpBtn.gravity = Gravity.CENTER
        helpBtn.setPadding(dp(14), dp(8), dp(14), dp(8))
        helpBtn.background = box(Color.TRANSPARENT, C_SOFT, 18)
        helpBtn.setOnClickListener { showHelp() }
        val helpLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        helpLp.rightMargin = dp(8)
        head.addView(helpBtn, helpLp)
        head.addView(pill)
        root.addView(head)

        // alert banner (hidden until an alarm is sounding)
        alertBox = LinearLayout(this)
        alertBox.orientation = LinearLayout.VERTICAL
        alertBox.gravity = Gravity.CENTER_HORIZONTAL
        alertBox.setPadding(dp(16), dp(18), dp(16), dp(16))
        alertBox.background = box(C_REDBG, C_RED, 16)
        alertBox.visibility = View.GONE
        alertBox.addView(mono("WARNING // LINK LOST", 11f, C_RED))
        alertText = TextView(this)
        alertText.textSize = 20f
        alertText.setTextColor(Color.parseColor("#FFE4EA"))
        alertText.gravity = Gravity.CENTER
        alertText.setPadding(0, dp(8), 0, dp(2))
        alertBox.addView(alertText)
        alertSub = mono("", 12f, Color.parseColor("#B08A93"))
        alertSub.gravity = Gravity.CENTER
        alertBox.addView(alertSub)
        val alertRow = LinearLayout(this)
        alertRow.orientation = LinearLayout.HORIZONTAL
        addW(alertRow, ghost("SILENCE", C_RED, C_RED, C_REDBG) {
            startService(Intent(this, GuardService::class.java).setAction(GuardService.ACTION_STOP_ALARM))
            h.postDelayed({ tickUi() }, 300)
        }, true)
        addW(alertRow, ghost("OPEN MAP", C_RED, Color.TRANSPARENT, Color.parseColor("#FFE4EA")) {
            val a = GuardService.alarmAddr
            val d = Store.devices(this).firstOrNull { it.addr == a }
            if (d != null) showMap(d)
        })
        alertBox.addView(alertRow, lp(14))
        root.addView(alertBox, lp(16))

        // radar
        radar = themedRadar()
        root.addView(radar, lp(8))

        // devices
        cards = LinearLayout(this)
        cards.orientation = LinearLayout.VERTICAL
        root.addView(cards, lp(0))

        val add = ghost("+ ADD DEVICE", C_MUTED) { ensurePerms { pickDevice() } }
        add.background = box(Color.TRANSPARENT, C_MUTED, 12, true)
        root.addView(add, lp(14))
        root.addView(ghost("HOW TO USE / HELP", C_CYAN) { showHelp() }, lp(10))

        root.addView(ghost("CONNECTION REPORT", C_CYAN) { showReport() }, lp(10))
        root.addView(ghost("TEST ALARM SOUND", C_AMBER) { testAlarm() }, lp(10))

        // theme
        root.addView(mono("THEME", 11f, C_MUTED), lp(28))
        val curTheme = Store.theme(this)
        val themeRow1 = LinearLayout(this)
        themeRow1.orientation = LinearLayout.HORIZONTAL
        val themeRow2 = LinearLayout(this)
        themeRow2.orientation = LinearLayout.HORIZONTAL
        for ((i, p) in Themes.ALL.withIndex()) {
            val chip = mono((if (i == curTheme) "* " else "") + p.name, 12f, p.accent)
            chip.gravity = Gravity.CENTER
            chip.setPadding(dp(4), dp(13), dp(4), dp(13))
            chip.background = box(if (i == curTheme) p.panel else Color.TRANSPARENT, p.accent, 10)
            chip.setOnClickListener {
                Store.setTheme(this, i)
                recreate()
            }
            addW(if (i < 3) themeRow1 else themeRow2, chip, i % 3 == 0)
        }
        root.addView(themeRow1, lp(8))
        root.addView(themeRow2, lp(8))

        // battery
        root.addView(mono("POWER", 11f, C_MUTED), lp(28))
        saverBtn = ghost("", C_GREEN) {
            Store.setSaver(this, !Store.saver(this))
            styleSaver()
            if (Store.enabled(this)) GuardService.start(this)
        }
        root.addView(saverBtn, lp(8))
        saverDesc = TextView(this)
        saverDesc.textSize = 13f
        saverDesc.setTextColor(C_SOFT)
        saverDesc.setPadding(0, dp(8), 0, 0)
        root.addView(saverDesc)
        styleSaver()

        moveBtn = ghost("", C_GREEN) {
            Store.setMoveCheck(this, !Store.moveCheck(this))
            styleMove()
            if (Store.enabled(this)) GuardService.start(this)
        }
        root.addView(moveBtn, lp(14))
        moveDesc = TextView(this)
        moveDesc.textSize = 13f
        moveDesc.setTextColor(C_SOFT)
        moveDesc.setPadding(0, dp(8), 0, 0)
        root.addView(moveDesc)
        styleMove()

        addAlarmSettings(root)

        // phone setup
        root.addView(mono("PHONE SETUP", 11f, C_MUTED), lp(28))
        val tip = TextView(this)
        tip.text = phoneTip()
        tip.textSize = 13f
        tip.setTextColor(C_SOFT)
        tip.setPadding(0, dp(6), 0, dp(10))
        root.addView(tip)
        val setupRow = LinearLayout(this)
        setupRow.orientation = LinearLayout.HORIZONTAL
        addW(setupRow, ghost("ALLOW BACKGROUND", C_CYAN) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }, true)
        addW(setupRow, ghost("APP SETTINGS", C_LINE, Color.TRANSPARENT, C_SOFT) {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        })
        root.addView(setupRow)

        val sv = ScrollView(this)
        sv.setBackgroundColor(C_BG)
        sv.addView(root)
        setContentView(sv)

        if (!Store.helpSeen(this)) {
            Store.setHelpSeen(this)
            h.postDelayed({ if (!isFinishing) showHelp() }, 600)
        }
    }

    private fun testAlarm() {
        val sound = Store.sound(this)
        val name = Store.devices(this).firstOrNull()?.name ?: "your device"
        if (sound != 3) Siren.start(this, sound, if (Store.level(this) == 0) 0.5f else 1f) else Siren.maxVolume(this)
        toast("Testing your alarm. If you hear nothing, raise the Alarm volume and check Do Not Disturb.")
        h.postDelayed({
            if (GuardService.alarmName == null) {
                Siren.stop()
                if (Store.voiceOn(this)) VoiceTest.speak(this, Store.message(this, name))
            }
        }, if (sound == 3) 0L else 4000L)
    }

    private fun styleMove() {
        val on = Store.moveCheck(this)
        val col = if (on) C_GREEN else C_CYAN
        moveBtn.text = if (on) "MOVEMENT CHECK: ON" else "MOVEMENT CHECK: OFF"
        moveBtn.setTextColor(col)
        moveBtn.background = box(if (on) C_GREENBG else Color.TRANSPARENT, col, 10)
        moveDesc.text = if (on) {
            "Alarm only if your phone has moved 10 m or more away. Fewer false alarms, but testing at your desk will not ring."
        } else {
            "Alarm as soon as the device has been gone for the delay time. Best for testing."
        }
    }

    private fun styleSaver() {
        val on = Store.saver(this)
        val col = if (on) C_GREEN else C_CYAN
        saverBtn.text = if (on) "BATTERY SAVER: ON" else "BATTERY SAVER: OFF"
        saverBtn.setTextColor(col)
        saverBtn.background = box(if (on) C_GREENBG else Color.TRANSPARENT, col, 10)
        saverDesc.text = if (on) {
            "Long battery life. Checks every 5 seconds. Recommended."
        } else {
            "Fastest and most accurate. Keeps the phone awake with the screen off. Uses more battery."
        }
    }

    private fun showHelp() {
        val steps = arrayOf(
            "1  ADD YOUR DEVICE" to "Pair your watch or tracker in your phone's Bluetooth settings first. " +
                "Then tap + ADD DEVICE and choose the one marked \"paired, recommended\".",
            "2  CHOOSE THE ALERT" to "LINK: alarm when the device disconnects, usually around 10 m. Best for watches " +
                "that are connected to their own app.\n2 M / 5 M / 12 M: alarm by signal strength. " +
                "Only works if the device shows up in scans. A connected watch often hides its signal.",
            "3  ARM IT" to "Tap OFFLINE so it shows ARMED. A green card means the device is connected. " +
                "The alarm only fires after the device was confirmed near you, so there are no false alarms at start.",
            "4  WHEN THE ALARM RINGS" to "You left something behind. SILENCE stops the sound. " +
                "OPEN MAP shows where the device was last with you.",
            "5  LOCATE" to "Tap LOCATE and walk around. The radar shows a rough distance and the beeps get " +
                "faster as you get closer.",
            "6  LAST SEEN" to "Opens your maps app at the place where your phone last had the device in range.",
            "7  KEEP IT RUNNING" to "Tap ALLOW BACKGROUND, then follow the Samsung or Pixel tip under PHONE SETUP. " +
                "Without it, your phone may stop the app when the screen is off.",
            "BATTERY SAVER" to "ON (default): long battery life, checks every 5 seconds. " +
                "OFF: faster and more accurate, but keeps the phone awake and uses more battery.\n" +
                "Each card shows LAST ALARM with the time and the reason, which helps if an alarm seems wrong.",
            "ANY DEVICE" to "Find my Father works with any Bluetooth device: watches, bands, earbuds, trackers, speakers. " +
                "Pick it in + ADD DEVICE. Unnamed devices show up only when they are very close.",
            "CONNECTION REPORT" to "Lists every connect, disconnect and alarm with its time, and counts today's disconnects. " +
                "Tap Share to send it, or Clear to start fresh.",
            "THEME" to "Choose CYBER, MATRIX, PLASMA, SOLAR or MAGENTA. The app restarts its screen to apply it.",
            "WATCH GPS" to "A Bluetooth app cannot read a watch's own GPS. The button opens Google Find Hub or Samsung SmartThings Find, " +
                "which can show the watch's GPS location if it has GPS or LTE and is set up there. " +
                "LAST SEEN always works: it shows where your phone was when it last had the device.",
            "TEST ALARM" to "Plays the siren for 5 seconds so you can check the sound. The siren is built into the app, so it works even if your ringtone is silent. " +
                "Do Not Disturb or a very low Alarm volume can still mute it.",
            "ALARM STATUS" to "Each card says why the alarm is not ringing yet: NOT ARMED (the device must be seen connected first), " +
                "ARMED, LEAVING (countdown), or WAITING (movement check is on and you have not moved 10 m).",
            "ALARM DELAY AND SOUND" to "Choose how long a device must be gone before the alarm rings: 5, 10, 15 or a custom number of seconds. " +
                "Pick the siren style, or voice only.",
            "VOICE MESSAGE" to "The phone's voice says your message, for example \"Your father is away\", between siren bursts. " +
                "Pick a ready message or write your own. Use TEST VOICE to hear it.",
            "MAP" to "SHOW ON MAP opens a map inside the app with the spot where your phone last had the device in range, " +
                "and how far you are from it. You can also open it in your maps app or start navigation.",
            "HEALTH METRICS" to "Shows live heart rate and battery for devices that share them over Bluetooth, such as chest straps and many bands. " +
                "Most smartwatches only share through their own app.",
            "GOOD TO KNOW" to "Distances are rough, walls and pockets change the signal. " +
                "Keep Bluetooth and Location switched on."
        )
        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(20), dp(12), dp(20), dp(8))
        for ((head, text) in steps) {
            body.addView(mono(head, 11f, C_CYAN), lp(14))
            val t = TextView(this)
            t.text = text
            t.textSize = 14f
            t.setTextColor(C_SOFT)
            t.setPadding(0, dp(3), 0, 0)
            body.addView(t)
        }
        val sv = ScrollView(this)
        sv.addView(body)
        dialog().setTitle("How to use Find my Father").setView(sv).setPositiveButton("Got it", null).show()
    }

    private val ticker = object : Runnable {
        override fun run() {
            tickUi()
            h.postDelayed(this, 1000)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (Store.enabled(this) && !GuardService.running && permsOk()) GuardService.start(this)
        h.post(ticker)
    }

    override fun onPause() {
        h.removeCallbacks(ticker)
        super.onPause()
    }

    private fun toggle() {
        if (GuardService.running) {
            Store.setEnabled(this, false)
            GuardService.stop(this)
            h.postDelayed({ tickUi() }, 300)
        } else {
            ensurePerms {
                Store.setEnabled(this, true)
                GuardService.start(this)
                h.postDelayed({ tickUi() }, 500)
            }
        }
    }

    private fun phoneTip(): String {
        val m = Build.MANUFACTURER.lowercase()
        return if (m.contains("samsung")) {
            "Samsung: open Settings > Battery and device care > Battery > Background usage limits > " +
                "Never sleeping apps, and add Find my Father. Also switch off \"Put unused apps to sleep\"."
        } else if (m.contains("google")) {
            "Pixel: open Settings > Apps > Find my Father > App battery usage and choose Unrestricted. " +
                "Allow Nearby devices and Location when asked."
        } else {
            "Set this app's battery use to Unrestricted, and allow Autostart if your phone has that option."
        }
    }

    // ---------------------------------------------------------------- live updates

    private fun tickUi() {
        val running = GuardService.running
        pill.text = if (running) "ARMED" else "OFFLINE"
        val pc = if (running) C_CYAN else C_MUTED
        pill.setTextColor(pc)
        pill.background = box(Color.TRANSPARENT, pc, 18)
        subLabel.text = if (running) "FIND MY FATHER // ONLINE" else "FIND MY FATHER // STANDBY"

        val now = SystemClock.elapsedRealtime()
        val dots = ArrayList<RadarDot>()
        for (d in Store.devices(this)) {
            val seen = GuardService.seenAt[d.addr]
            val r = GuardService.rssi[d.addr]
            var m: Float? = null
            if (seen != null && r != null && now - seen < 8000) {
                m = Math.pow(10.0, (-59.0 - r) / 25.0).toFloat()
            }
            val ang = ((d.addr.hashCode() and 0x7fffffff) % 360).toFloat()
            val lk = GuardService.linked[d.addr] == true
            dots.add(RadarDot(d.name.take(10).uppercase(), m, ang, lk))

            val cv = cardViews[d.addr]
            if (cv != null && cardState[d.addr] != lk) {
                cardState[d.addr] = lk
                cv.background = box(if (lk) C_GREENBG else C_PANEL, if (lk) C_GREEN else C_LINE, 14)
            }

            val st = statusViews[d.addr]
            if (st != null) {
                val since = GuardService.connectedAt[d.addr]
                val sinceTxt = if (since == null) "" else " since " + android.text.format.DateFormat.format("HH:mm", since)
                if (m != null && r != null) {
                    val pre = if (lk) "CONNECTED" + sinceTxt + "\n" else ""
                    st.text = pre + "SIGNAL " + r.toInt() + " dBm   ~" + "%.1f".format(m) + " m"
                    st.setTextColor(C_GREEN)
                } else if (lk) {
                    val tip = if (d.mode != 3) "\nReading distance from the live connection..." else ""
                    st.text = "CONNECTED" + sinceTxt + tip
                    st.setTextColor(C_GREEN)
                } else {
                    st.text = "NO SIGNAL"
                    st.setTextColor(C_MUTED)
                }
            }
            val lv = lastViews[d.addr]
            if (lv != null) lv.text = lastSeenText(d)

            val av = alarmViews[d.addr]
            if (av != null) {
                val s = if (!GuardService.running) "OFF, tap OFFLINE to arm" else (GuardService.alarmStatus[d.addr] ?: "starting...")
                av.text = "ALARM STATUS: " + s
                av.setTextColor(if (s.startsWith("ARMED")) C_GREEN else if (s.startsWith("ALARM")) C_RED else C_AMBER)
            }
        }
        radar.dots = dots

        val an = GuardService.alarmName
        if (an != null) {
            alertBox.visibility = View.VISIBLE
            alertText.text = an + " left behind"
            val a = Devs.find(this, GuardService.alarmAddr)
            alertSub.text = if (a == null) "" else lastSeenText(a).uppercase()
        } else {
            alertBox.visibility = View.GONE
        }
    }

    private fun lastSeenText(d: Dev): String {
        val ls = Store.lastSeen(this, d.addr)
        var s = if (ls == null) "LAST WITH YOU: NOT YET" else "LAST WITH YOU: " +
            DateUtils.getRelativeTimeSpanString(ls.third, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        val al = Store.lastAlarm(this, d.addr)
        if (al != null) {
            s += "\nLAST ALARM: " + android.text.format.DateFormat.format("HH:mm", al.first) + "  " + al.second
        }
        return s
    }

    // ---------------------------------------------------------------- device cards

    private fun refresh() {
        cards.removeAllViews()
        statusViews.clear()
        lastViews.clear()
        alarmViews.clear()
        cardViews.clear()
        cardState.clear()
        val devs = Store.devices(this)
        if (devs.isEmpty()) {
            val t = TextView(this)
            t.text = "No devices yet. Add your watch or tracker to start."
            t.textSize = 14f
            t.setTextColor(C_SOFT)
            t.setPadding(0, dp(14), 0, dp(4))
            cards.addView(t)
        }
        for (d in devs) cards.addView(card(d), lp(12))
        tickUi()
    }

    private fun card(d: Dev): View {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(14), dp(14), dp(14), dp(14))
        c.background = box(C_PANEL, C_LINE, 14)
        cardViews[d.addr] = c

        val name = TextView(this)
        name.text = d.name
        name.textSize = 17f
        name.setTextColor(C_TEXT)
        c.addView(name)
        c.addView(mono("ID ..." + d.addr.takeLast(8), 10f, C_MUTED))

        val st = mono("NO SIGNAL", 11f, C_MUTED)
        st.setPadding(0, dp(2), 0, 0)
        c.addView(st)
        statusViews[d.addr] = st

        val alv = mono("ALARM STATUS: ...", 11f, C_MUTED)
        alv.setPadding(0, dp(2), 0, 0)
        c.addView(alv)
        alarmViews[d.addr] = alv

        val last = mono(lastSeenText(d), 11f, C_MUTED)
        last.setPadding(0, dp(2), 0, dp(12))
        c.addView(last)
        lastViews[d.addr] = last

        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        val labels = arrayOf("2 M", "4 M", "10 M", "12 M", "15 M", "LINK")
        val modeOf = intArrayOf(0, 1, 4, 2, 5, 3)
        for (k in labels.indices) {
            val i = modeOf[k]
            val on = d.mode == i
            val chip = mono(labels[k], 11f, if (on) C_CYAN else C_MUTED)
            chip.gravity = Gravity.CENTER
            chip.setPadding(dp(4), dp(10), dp(4), dp(10))
            chip.background = box(Color.TRANSPARENT, if (on) C_CYAN else C_LINE, 8)
            chip.setOnClickListener {
                val all = Store.devices(this)
                Store.saveDevices(this, all.map { if (it.addr == d.addr) it.copy(mode = i) else it })
                if (Store.enabled(this)) GuardService.start(this)
                refresh()
            }
            addW(chips, chip, k == 0)
        }
        c.addView(chips)

        val hint = mono("Siren and voice start when the device is farther than this. Distance is an estimate. LINK = only when it disconnects.", 10f, C_MUTED)
        hint.setPadding(0, dp(6), 0, dp(12))
        c.addView(hint)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        addW(row, ghost("LIVE", C_CYAN) { finder(d) }, true)
        addW(row, ghost("SHOW ON MAP", C_GREEN, Color.TRANSPARENT, C_GREEN) { showMap(d) })
        addW(row, ghost("REMOVE", C_LINE, Color.TRANSPARENT, C_RED) {
            Store.saveDevices(this, Store.devices(this).filter { it.addr != d.addr })
            if (Store.enabled(this)) GuardService.start(this)
            refresh()
        })
        c.addView(row)
        c.addView(ghost("HEALTH METRICS", C_RED, Color.TRANSPARENT, C_SOFT) { showHealth(d) }, lp(8))
        val gps = ghost("WATCH GPS: FIND ON MAKER APP", C_LINE, Color.TRANSPARENT, C_SOFT) { findOnMaker(d) }
        c.addView(gps, lp(8))
        return c
    }

    private fun findOnMaker(d: Dev) {
        val n = d.name.lowercase()
        val url = if (n.contains("galaxy") || n.contains("samsung")) {
            "https://smartthingsfind.samsung.com"
        } else {
            "https://www.google.com/android/find/"
        }
        toast("Opening your watch maker's Find service. It shows the watch's own GPS if the watch has GPS or LTE and is set up there.")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast("No browser found")
        }
    }

    private fun showReport() {
        val logs = Store.logs(this)
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val dayStart = cal.timeInMillis
        val today = logs.count { it.first >= dayStart && it.third == "DISCONNECTED" }

        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(20), dp(12), dp(20), dp(8))
        body.addView(mono("DISCONNECTS TODAY: " + today, 12f, C_CYAN))
        if (logs.isEmpty()) {
            val t = TextView(this)
            t.text = "No events yet. Every connection, disconnection and alarm will be listed here with its time."
            t.textSize = 14f
            t.setTextColor(C_SOFT)
            t.setPadding(0, dp(12), 0, 0)
            body.addView(t)
        }
        val share = StringBuilder("Find my Father connection report\n")
        for (e in logs.take(150)) {
            val time = android.text.format.DateFormat.format("MMM d  HH:mm:ss", e.first).toString()
            val col = if (e.third == "CONNECTED") C_GREEN else if (e.third == "DISCONNECTED") C_RED else C_AMBER
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.addView(mono(time, 11f, C_MUTED))
            row.addView(mono(e.second.uppercase() + "  " + e.third, 13f, col))
            body.addView(row, lp(10))
            share.append(time).append("  ").append(e.second).append("  ").append(e.third).append("\n")
        }
        val sv = ScrollView(this)
        sv.addView(body)
        dialog()
            .setTitle("Connection report")
            .setView(sv)
            .setPositiveButton("Share") { _, _ ->
                val send = Intent(Intent.ACTION_SEND)
                send.type = "text/plain"
                send.putExtra(Intent.EXTRA_TEXT, share.toString())
                startActivity(Intent.createChooser(send, "Share report"))
            }
            .setNeutralButton("Clear") { _, _ ->
                Store.clearLogs(this)
                toast("Report cleared")
            }
            .setNegativeButton("Close", null)
            .show()
    }

    internal fun openMap(d: Dev) {
        val ls = Store.lastSeen(this, d.addr)
        if (ls == null) {
            toast("No location saved yet. It saves while the device is in range of your phone.")
            return
        }
        val q = "${ls.first},${ls.second}"
        val uri = Uri.parse("geo:$q?q=$q(" + Uri.encode(d.name) + ")")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            toast("No maps app found")
        }
    }

    // ---------------------------------------------------------------- add device

    private fun pickDevice() {
        val ad = BluetoothAdapter.getDefaultAdapter()
        if (ad == null || !ad.isEnabled) {
            toast("Turn Bluetooth on first")
            return
        }
        val found = LinkedHashMap<String, String>()
        val bonded = HashSet<String>()
        try {
            for (b in ad.bondedDevices) {
                found[b.address] = b.name ?: b.address
                bonded.add(b.address)
            }
        } catch (e: SecurityException) {
        }

        val sc = ad.bluetoothLeScanner
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val named = try {
                    result.scanRecord?.deviceName ?: result.device.name
                } catch (e: SecurityException) {
                    null
                }
                val n = named ?: if (result.rssi >= -60) "Unnamed device" else null
                if (n != null && !found.containsKey(result.device.address)) found[result.device.address] = n
            }
        }
        val dlg = dialog()
            .setTitle("Scanning nearby...")
            .setMessage("Keep your watch or tracker close, with its Bluetooth on.")
            .setCancelable(false)
            .show()
        try { sc?.startScan(cb) } catch (e: Exception) {}
        h.postDelayed({
            try { sc?.stopScan(cb) } catch (e: Exception) {}
            if (!isFinishing) {
                dlg.dismiss()
                showPick(found, bonded)
            }
        }, 7000)
    }

    private fun showPick(found: Map<String, String>, bonded: Set<String>) {
        val existing = Store.devices(this).map { it.addr }.toSet()
        val bondedNames = found.filter { it.key in bonded }.values.toSet()
        // hide nearby copies of a device that is already paired, and sort paired devices first
        val items = found
            .filter { it.key !in existing && (it.key in bonded || it.value !in bondedNames) }
            .toList()
            .sortedByDescending { it.first in bonded }
        if (items.isEmpty()) {
            toast("No new devices found. Pair your watch in Bluetooth settings first.")
            return
        }
        val labels = items.map {
            it.second + if (it.first in bonded) "  (paired, recommended)" else "  (nearby " + it.first.takeLast(5) + ")"
        }.toTypedArray()
        dialog()
            .setTitle("Pick your device")
            .setItems(labels) { _, i ->
                val (addr, name) = items[i]
                val mode = if (addr in bonded) 4 else 4
                Store.saveDevices(this, Store.devices(this) + Dev(addr, name, mode))
                if (Store.enabled(this)) GuardService.start(this)
                refresh()
            }
            .show()
    }

    // ---------------------------------------------------------------- locate (hot / cold)

    private fun finder(d: Dev) {
        if (!GuardService.running) {
            Store.setEnabled(this, true)
            GuardService.start(this)
        }
        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(8), dp(8), dp(8), dp(8))
        val fr = themedRadar()
        body.addView(fr, lp())
        val tv = mono("", 13f, C_TEXT)
        tv.gravity = Gravity.CENTER
        tv.setPadding(0, dp(8), 0, dp(8))
        body.addView(tv, lp())

        val posTv = mono("", 11f, C_SOFT)
        posTv.gravity = Gravity.CENTER
        body.addView(posTv, lp())
        body.addView(ghost("SHOW ON MAP", C_GREEN, Color.TRANSPARENT, C_GREEN) { showMap(d) }, lp(8))

        val tone = ToneGenerator(AudioManager.STREAM_ALARM, 100)
        var alive = true
        var prevM = -1f

        val loop = object : Runnable {
            override fun run() {
                if (!alive) return
                val now = SystemClock.elapsedRealtime()
                val seen = GuardService.seenAt[d.addr]
                val r = GuardService.rssi[d.addr]
                var next = 800L
                if (seen == null || r == null || now - seen > 6000) {
                    fr.dots = listOf(RadarDot(d.name.take(12).uppercase(), null, 40f))
                    tv.text = "SEARCHING...\nThe device must be on and nearby.\n" +
                        "A watch linked to its own app may hide from scans."
                } else {
                    val m = Math.pow(10.0, (-59.0 - r) / 25.0).toFloat()
                    fr.dots = listOf(RadarDot(d.name.take(12).uppercase(), m, 40f))
                    val hint = if (r > -60) "VERY CLOSE" else if (r > -75) "GETTING WARMER" else "COLD"
                    val trend = if (prevM < 0f || Math.abs(m - prevM) < 0.4f) "" else if (m < prevM) "   CLOSER" else "   FARTHER"
                    prevM = m
                    tv.text = "~" + "%.1f".format(m) + " m" + trend + "\n" + r.toInt().toString() + " dBm   " + hint
                    try { tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120) } catch (e: Exception) {}
                    next = (150 + (-r - 40).coerceIn(0.0, 60.0) * 14).toLong()
                }
                posTv.text = livePosText(d)
                h.postDelayed(this, next)
            }
        }
        dialog()
            .setTitle("Live: " + d.name)
            .setView(body)
            .setPositiveButton("Close", null)
            .setOnDismissListener {
                alive = false
                h.removeCallbacks(loop)
                tone.release()
            }
            .show()
        h.post(loop)
    }

    // ---------------------------------------------------------------- permissions

    private fun perms(): Array<String> {
        val l = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            l.add(Manifest.permission.BLUETOOTH_SCAN)
            l.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        l.add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l.toTypedArray()
    }

    private fun permsOk(): Boolean = perms().all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED || it == Manifest.permission.POST_NOTIFICATIONS
    }

    private fun ensurePerms(then: () -> Unit) {
        val missing = perms().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            then()
        } else {
            pending = then
            requestPermissions(missing.toTypedArray(), 7)
        }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(code, p, r)
        val ok = r.isNotEmpty() && p.indices.all {
            r[it] == PackageManager.PERMISSION_GRANTED || p[it] == Manifest.permission.POST_NOTIFICATIONS
        }
        if (ok) {
            pending?.invoke()
        } else {
            toast("Allow Nearby devices and Location, or Find my Father cannot work.")
        }
        pending = null
    }
}

private object Devs {
    fun find(c: android.content.Context, addr: String?): Dev? =
        Store.devices(c).firstOrNull { it.addr == addr }
}
