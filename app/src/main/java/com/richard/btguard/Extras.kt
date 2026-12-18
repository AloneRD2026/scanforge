package com.richard.btguard

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

// ===================================================================== shared pieces

internal fun MainActivity.chip(label: String, on: Boolean, f: () -> Unit): TextView {
    val v = mono(label, 12f, if (on) C_CYAN else C_MUTED)
    v.gravity = Gravity.CENTER
    v.setPadding(dp(4), dp(12), dp(4), dp(12))
    v.background = box(if (on) C_PANEL else Color.TRANSPARENT, if (on) C_CYAN else C_LINE, 10)
    v.setOnClickListener { f() }
    return v
}

/** Phone position now, the device's last known spot, and the GPS distance between them. */
internal fun MainActivity.livePosText(d: Dev): String {
    var phone: Location? = null
    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                val k = lm.getLastKnownLocation(p)
                val cur = phone
                if (k != null && (cur == null || k.time > cur.time)) phone = k
            }
        } catch (e: Exception) {
        }
    }
    val sb = StringBuilder()
    val ph = phone
    if (ph != null) sb.append("PHONE  " + "%.5f".format(ph.latitude) + ", " + "%.5f".format(ph.longitude) + "\n")
    else sb.append("PHONE  position unknown\n")
    val ls = Store.lastSeen(this, d.addr)
    if (ls != null) {
        sb.append("DEVICE LAST WITH YOU  " + "%.5f".format(ls.first) + ", " + "%.5f".format(ls.second) + "\n")
        if (ph != null) {
            val res = FloatArray(1)
            Location.distanceBetween(ls.first, ls.second, ph.latitude, ph.longitude, res)
            sb.append("PHONE IS " + res[0].toInt() + " m FROM THAT SPOT")
        }
    } else {
        sb.append("DEVICE SPOT  saved while it is in range")
    }
    return sb.toString()
}

private fun MainActivity.note(t: String): TextView {
    val v = TextView(this)
    v.text = t
    v.textSize = 13f
    v.setTextColor(C_SOFT)
    v.setPadding(0, dp(8), 0, 0)
    return v
}

/** Speaks a test message with the phone's own voice, on the alarm volume. */
object VoiceTest {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null

    fun speak(c: Context, text: String) {
        val app = c.applicationContext
        if (tts != null && ready) {
            say(text)
            return
        }
        pending = text
        if (tts == null) {
            try {
                tts = TextToSpeech(app) { st ->
                    ready = st == TextToSpeech.SUCCESS
                    if (ready) {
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
                        val p = pending
                        if (p != null) say(p)
                    } else {
                        Handler(Looper.getMainLooper()).post {
                            Toast.makeText(app, "No text-to-speech voice found on this phone.", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } catch (e: Exception) {
            }
        }
    }

    private fun say(t: String) {
        try {
            val p = Bundle()
            p.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM)
            tts?.speak(t, TextToSpeech.QUEUE_FLUSH, p, "test")
        } catch (e: Exception) {
        }
    }
}

// ===================================================================== alarm settings

internal fun MainActivity.addAlarmSettings(root: LinearLayout) {
    root.addView(mono("ALARM DELAY", 11f, C_MUTED), lp(28))
    val delayBox = LinearLayout(this)
    delayBox.orientation = LinearLayout.VERTICAL
    root.addView(delayBox, lp(8))
    fillDelay(delayBox)

    root.addView(mono("ALARM STRENGTH", 11f, C_MUTED), lp(28))
    val levelBox = LinearLayout(this)
    levelBox.orientation = LinearLayout.VERTICAL
    root.addView(levelBox, lp(8))
    fillLevel(levelBox)

    root.addView(mono("ALARM SOUND", 11f, C_MUTED), lp(28))
    val soundBox = LinearLayout(this)
    soundBox.orientation = LinearLayout.VERTICAL
    root.addView(soundBox, lp(8))
    fillSound(soundBox)

    root.addView(mono("VOICE MESSAGE", 11f, C_MUTED), lp(28))
    val voiceBox = LinearLayout(this)
    voiceBox.orientation = LinearLayout.VERTICAL
    root.addView(voiceBox, lp(8))
    fillVoice(voiceBox)
}

private fun MainActivity.fillDelay(c: LinearLayout) {
    c.removeAllViews()
    val cur = Store.delaySec(this)
    val presets = intArrayOf(5, 10, 15)
    val row = LinearLayout(this)
    row.orientation = LinearLayout.HORIZONTAL
    for ((i, s) in presets.withIndex()) {
        addW(row, chip(s.toString() + " S", cur == s) { applyDelay(s, c) }, i == 0)
    }
    val custom = cur !in presets
    addW(row, chip(if (custom) "CUSTOM " + cur + "S" else "CUSTOM", custom) { askCustomDelay(c) })
    c.addView(row)
    c.addView(note("The alarm rings when a device has been gone for this long. Very short delays can cause false alarms."))
}

private fun MainActivity.applyDelay(v: Int, c: LinearLayout) {
    Store.setDelaySec(this, v)
    if (Store.enabled(this)) GuardService.start(this)
    fillDelay(c)
}

private fun MainActivity.askCustomDelay(c: LinearLayout) {
    val input = EditText(this)
    input.inputType = InputType.TYPE_CLASS_NUMBER
    input.setText(Store.delaySec(this).toString())
    input.setTextColor(C_TEXT)
    input.setPadding(dp(20), dp(14), dp(20), dp(14))
    dialog()
        .setTitle("Custom delay, 3 to 120 seconds")
        .setView(input)
        .setPositiveButton("Save") { _, _ ->
            val v = input.text.toString().toIntOrNull()
            if (v == null || v < 3 || v > 120) toast("Enter a number from 3 to 120") else applyDelay(v, c)
        }
        .setNegativeButton("Cancel", null)
        .show()
}

private fun MainActivity.fillLevel(c: LinearLayout) {
    c.removeAllViews()
    val cur = Store.level(this)
    val labels = arrayOf("GENTLE", "NORMAL", "LOUD")
    val row = LinearLayout(this)
    row.orientation = LinearLayout.HORIZONTAL
    for (i in labels.indices) {
        addW(row, chip(labels[i], cur == i) {
            Store.setLevel(this, i)
            fillLevel(c)
        }, i == 0)
    }
    c.addView(row)
    c.addView(note("GENTLE starts quiet and slowly gets louder, up to half volume. NORMAL rises to full volume. LOUD is full volume at once."))
}

private fun MainActivity.fillSound(c: LinearLayout) {
    c.removeAllViews()
    val cur = Store.sound(this)
    val labels = arrayOf("SOFT CHIME", "SIREN WAIL", "FAST SIREN", "BEEP BEEP", "VOICE ONLY")
    val ids = intArrayOf(4, 0, 1, 2, 3)
    var r = 0
    while (r < labels.size) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        for (k in 0..1) {
            val j = r + k
            if (j >= labels.size) break
            addW(row, chip(labels[j], cur == ids[j]) {
                Store.setSound(this, ids[j])
                fillSound(c)
            }, k == 0)
        }
        c.addView(row, lp(if (r == 0) 0 else 8))
        r += 2
    }
    c.addView(note("Tap TEST ALARM SOUND near the top to hear your choice."))
}

private fun MainActivity.fillVoice(c: LinearLayout) {
    c.removeAllViews()
    val on = Store.voiceOn(this)
    c.addView(
        ghost(if (on) "VOICE: ON" else "VOICE: OFF", if (on) C_GREEN else C_CYAN, if (on) C_GREENBG else Color.TRANSPARENT) {
            Store.setVoiceOn(this, !Store.voiceOn(this))
            fillVoice(c)
        }
    )
    val cur = Store.msgIndex(this)
    val labels = arrayOf("Your father is away", "You left [device name] behind", "Custom: " + Store.customMsg(this))
    for (i in labels.indices) {
        val sel = cur == i
        val v = TextView(this)
        v.text = labels[i]
        v.textSize = 14f
        v.setTextColor(if (sel) C_GREEN else C_SOFT)
        v.setPadding(dp(12), dp(12), dp(12), dp(12))
        v.background = box(if (sel) C_GREENBG else Color.TRANSPARENT, if (sel) C_GREEN else C_LINE, 10)
        v.setOnClickListener {
            if (i == 2) {
                askCustomMessage(c)
            } else {
                Store.setMsgIndex(this, i)
                fillVoice(c)
            }
        }
        c.addView(v, lp(8))
    }
    c.addView(ghost("TEST VOICE", C_CYAN) {
        val name = Store.devices(this).firstOrNull()?.name ?: "your device"
        VoiceTest.speak(this, Store.message(this, name))
    }, lp(10))
    c.addView(note("The siren plays for 5 seconds, then the phone's voice says the message, and this repeats until you tap SILENCE. Use {name} in a custom message to say the device name."))
}

private fun MainActivity.askCustomMessage(c: LinearLayout) {
    val input = EditText(this)
    input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    input.filters = arrayOf(InputFilter.LengthFilter(120))
    input.setText(Store.customMsg(this))
    input.setTextColor(C_TEXT)
    input.setPadding(dp(20), dp(14), dp(20), dp(14))
    dialog()
        .setTitle("Your spoken message")
        .setView(input)
        .setPositiveButton("Save") { _, _ ->
            val t = input.text.toString().trim()
            if (t.isEmpty()) {
                toast("Type a message first")
            } else {
                Store.setCustomMsg(this, t)
                Store.setMsgIndex(this, 2)
                fillVoice(c)
            }
        }
        .setNegativeButton("Cancel", null)
        .show()
}

// ===================================================================== map

internal fun MainActivity.showMap(d: Dev) {
    val ls = Store.lastSeen(this, d.addr)
    if (ls == null) {
        toast("No location saved yet. It saves while the device is in range of your phone.")
        return
    }
    var phone: Location? = null
    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                val k = lm.getLastKnownLocation(p)
                val cur = phone
                if (k != null && (cur == null || k.time > cur.time)) phone = k
            }
        } catch (e: Exception) {
        }
    }

    var minLat = ls.first
    var maxLat = ls.first
    var minLon = ls.second
    var maxLon = ls.second
    var info = "LAST WITH YOU: " + android.text.format.DateFormat.format("MMM d  HH:mm", ls.third)
    val ph = phone
    if (ph != null) {
        val res = FloatArray(1)
        Location.distanceBetween(ls.first, ls.second, ph.latitude, ph.longitude, res)
        info += "\nYOU ARE ABOUT " + res[0].toInt() + " m AWAY"
        if (res[0] < 3000f) {
            minLat = minOf(minLat, ph.latitude)
            maxLat = maxOf(maxLat, ph.latitude)
            minLon = minOf(minLon, ph.longitude)
            maxLon = maxOf(maxLon, ph.longitude)
        }
    }
    val pad = 0.0025
    val url = "https://www.openstreetmap.org/export/embed.html?bbox=" +
        (minLon - pad) + "," + (minLat - pad) + "," + (maxLon + pad) + "," + (maxLat + pad) +
        "&layer=mapnik&marker=" + ls.first + "," + ls.second

    val body = LinearLayout(this)
    body.orientation = LinearLayout.VERTICAL
    body.setPadding(dp(12), dp(8), dp(12), dp(4))
    body.addView(mono(info, 12f, C_CYAN))
    val web = WebView(this)
    web.settings.javaScriptEnabled = true
    web.webViewClient = WebViewClient()
    web.loadUrl(url)
    body.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(320)).also { it.topMargin = dp(8) })
    body.addView(note("The marker is where your phone last had " + d.name + " in range."))

    dialog()
        .setTitle(d.name)
        .setView(body)
        .setPositiveButton("Maps app") { _, _ -> openMap(d) }
        .setNeutralButton("Navigate") { _, _ ->
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + ls.first + "," + ls.second + "&mode=w")))
            } catch (e: Exception) {
                toast("No navigation app found")
            }
        }
        .setNegativeButton("Close", null)
        .setOnDismissListener { try { web.destroy() } catch (e: Exception) {} }
        .show()
}

// ===================================================================== health

private fun MainActivity.healthTile(parent: LinearLayout, title: String): TextView {
    val tile = LinearLayout(this)
    tile.orientation = LinearLayout.VERTICAL
    tile.setPadding(dp(14), dp(12), dp(14), dp(12))
    tile.background = box(C_PANEL, C_LINE, 12)
    tile.addView(mono(title, 11f, C_MUTED))
    val v = TextView(this)
    v.text = "--"
    v.textSize = 24f
    v.setTextColor(C_TEXT)
    tile.addView(v)
    parent.addView(tile, lp(10))
    return v
}

internal fun MainActivity.showHealth(d: Dev) {
    val body = LinearLayout(this)
    body.orientation = LinearLayout.VERTICAL
    body.setPadding(dp(18), dp(12), dp(18), dp(8))
    body.addView(mono("LIVE BLUETOOTH", 11f, C_CYAN))
    val hrV = healthTile(body, "HEART RATE")
    val batV = healthTile(body, "BATTERY")
    val status = mono("", 12f, C_SOFT)
    status.setPadding(0, dp(10), 0, 0)
    body.addView(status)
    body.addView(note("Only devices that share the standard Bluetooth heart rate or battery service show data here, such as chest straps and many fitness bands."))

    body.addView(mono("HEALTH CONNECT", 11f, C_CYAN), lp(18))
    val stepsV = healthTile(body, "STEPS TODAY")
    val sleepV = healthTile(body, "SLEEP, LAST NIGHT")
    val spoV = healthTile(body, "OXYGEN SPO2")
    val hrcV = healthTile(body, "LATEST HEART RATE")
    val hcStatus = mono("", 12f, C_SOFT)
    hcStatus.setPadding(0, dp(10), 0, 0)
    val act = this
    val loadHc: () -> Unit = {
        hcStatus.text = "Reading..."
        HC.read(act) { m ->
            stepsV.text = m["steps"] ?: "--"
            sleepV.text = m["sleep"] ?: "--"
            spoV.text = m["spo2"] ?: "--"
            hrcV.text = m["hr"] ?: "--"
            hcStatus.text = m["status"] ?: ""
            if (m.containsKey("need")) {
                try { HC.requestAccess(act) } catch (e: Exception) { hcStatus.text = "Could not open the Health Connect permission screen." }
            }
        }
    }
    body.addView(ghost("READ FROM HEALTH CONNECT", C_GREEN, C_GREENBG) { loadHc() }, lp(6))
    body.addView(hcStatus)
    body.addView(note("Health Connect holds data that your watch app (Fitbit, Galaxy Wearable, Pixel Watch and others) syncs to the phone. Only read health data with the owner's knowledge."))

    val live = LiveHealth(this, d.addr) { key, text ->
        when (key) {
            "hr" -> {
                hrV.text = text
                hrV.setTextColor(C_RED)
            }
            "bat" -> {
                batV.text = text
                val pct = text.replace("%", "").trim().toIntOrNull()
                batV.setTextColor(if (pct != null && pct < 20) C_RED else C_GREEN)
            }
            else -> status.text = text
        }
    }

    val sv = ScrollView(this)
    sv.addView(body)
    dialog()
        .setTitle("Health: " + d.name)
        .setView(sv)
        .setNegativeButton("Close", null)
        .setOnDismissListener { live.stop() }
        .show()
    live.start()
}
