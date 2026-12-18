package com.richard.btguard

import android.content.Context

/** A watched device. mode: 0 = 2 m, 1 = 4 m, 2 = 12 m, 3 = only when disconnected, 4 = 10 m, 5 = 15 m */
data class Dev(val addr: String, val name: String, val mode: Int)

object Store {
    val MODES = arrayOf("2 m", "4 m", "12 m", "Only when disconnected", "10 m", "15 m")

    // Signal-strength (dBm) below which the device counts as "too far" for each mode.
    val THRESH = intArrayOf(-67, -74, -86, -100, -84, -89)

    private fun sp(c: Context) = c.getSharedPreferences("btguard", Context.MODE_PRIVATE)

    fun devices(c: Context): List<Dev> =
        (sp(c).getString("devs", "") ?: "").split("\n").mapNotNull { line ->
            val p = line.split("|")
            if (p.size == 3) Dev(p[0], p[1], p[2].toIntOrNull()?.coerceIn(0, 5) ?: 4) else null
        }

    fun saveDevices(c: Context, list: List<Dev>) {
        val s = list.joinToString("\n") {
            it.addr + "|" + it.name.replace("|", " ").replace("\n", " ") + "|" + it.mode
        }
        sp(c).edit().putString("devs", s).apply()
    }

    fun enabled(c: Context): Boolean = sp(c).getBoolean("on", false)

    fun setEnabled(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("on", v).apply()
    }

    /** Battery saver is ON by default: slower checks and low-power scanning. */
    fun saver(c: Context): Boolean = sp(c).getBoolean("saver", true)

    fun setSaver(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("saver", v).apply()
    }

    fun setLastAlarm(c: Context, addr: String, time: Long, reason: String) {
        sp(c).edit().putString("al_$addr", "$time|$reason").apply()
    }

    /** Returns (time in ms, reason) of the last alarm for this device, or null. */
    fun lastAlarm(c: Context, addr: String): Pair<Long, String>? {
        val s = sp(c).getString("al_$addr", null) ?: return null
        val p = s.split("|")
        if (p.size != 2) return null
        val t = p[0].toLongOrNull() ?: return null
        return Pair(t, p[1])
    }

    /** Seconds a device must be gone before the alarm rings. */
    fun delaySec(c: Context): Int = sp(c).getInt("delay", 15)

    fun setDelaySec(c: Context, v: Int) {
        sp(c).edit().putInt("delay", v).apply()
    }

    /** 0 = siren wail, 1 = fast siren, 2 = beep beep, 3 = voice only */
    fun sound(c: Context): Int = sp(c).getInt("sound", 4)

    fun setSound(c: Context, v: Int) {
        sp(c).edit().putInt("sound", v).apply()
    }

    /** 0 = gentle (quiet, rises slowly), 1 = normal, 2 = loud */
    fun level(c: Context): Int = sp(c).getInt("level", 0)

    fun setLevel(c: Context, v: Int) {
        sp(c).edit().putInt("level", v).apply()
    }

    fun voiceOn(c: Context): Boolean = sp(c).getBoolean("voice", true)

    fun setVoiceOn(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("voice", v).apply()
    }

    /** 0 = "Your father is away", 1 = "You left {name} behind", 2 = custom text */
    fun msgIndex(c: Context): Int = sp(c).getInt("msg", 0)

    fun setMsgIndex(c: Context, v: Int) {
        sp(c).edit().putInt("msg", v).apply()
    }

    fun customMsg(c: Context): String = sp(c).getString("custommsg", "Your father is away") ?: "Your father is away"

    fun setCustomMsg(c: Context, v: String) {
        sp(c).edit().putString("custommsg", v).apply()
    }

    fun message(c: Context, name: String): String {
        val raw = when (msgIndex(c)) {
            0 -> "Your father is away"
            1 -> "You left {name} behind"
            else -> customMsg(c)
        }
        return raw.replace("{name}", name)
    }

    /** Movement check is OFF by default so an alarm rings as soon as the delay has passed. */
    fun moveCheck(c: Context): Boolean = sp(c).getBoolean("movecheck", false)

    fun setMoveCheck(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("movecheck", v).apply()
    }

    fun theme(c: Context): Int = sp(c).getInt("theme", 0)

    fun setTheme(c: Context, i: Int) {
        sp(c).edit().putInt("theme", i).apply()
    }

    /** Connection report. Each line is: time|device name|event */
    fun addLog(c: Context, name: String, text: String) {
        val old = sp(c).getString("log", "") ?: ""
        val lines = old.split("\n").filter { it.isNotEmpty() }.toMutableList()
        lines.add(System.currentTimeMillis().toString() + "|" + name.replace("|", " ").replace("\n", " ") + "|" + text)
        val keep = if (lines.size > 300) lines.takeLast(300) else lines
        sp(c).edit().putString("log", keep.joinToString("\n")).apply()
    }

    /** Newest first: (time ms, device name, event). */
    fun logs(c: Context): List<Triple<Long, String, String>> {
        val s = sp(c).getString("log", "") ?: ""
        val out = ArrayList<Triple<Long, String, String>>()
        for (line in s.split("\n")) {
            val p = line.split("|")
            val t = if (p.size == 3) p[0].toLongOrNull() else null
            if (t != null) out.add(Triple(t, p[1], p[2]))
        }
        out.reverse()
        return out
    }

    fun clearLogs(c: Context) {
        sp(c).edit().remove("log").apply()
    }

    fun helpSeen(c: Context): Boolean = sp(c).getBoolean("help_seen", false)

    fun setHelpSeen(c: Context) {
        sp(c).edit().putBoolean("help_seen", true).apply()
    }

    fun setLastSeen(c: Context, addr: String, lat: Double, lon: Double, time: Long) {
        sp(c).edit().putString("ls_$addr", "$lat,$lon,$time").apply()
    }

    /** Returns (latitude, longitude, time in ms) or null. */
    fun lastSeen(c: Context, addr: String): Triple<Double, Double, Long>? {
        val s = sp(c).getString("ls_$addr", null) ?: return null
        val p = s.split(",")
        if (p.size != 3) return null
        val lat = p[0].toDoubleOrNull() ?: return null
        val lon = p[1].toDoubleOrNull() ?: return null
        val t = p[2].toLongOrNull() ?: return null
        return Triple(lat, lon, t)
    }
}
