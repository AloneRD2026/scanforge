package com.richard.btguard

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * A siren the app makes itself, so it never depends on the phone's ringtone files.
 * mode 0 = wail, 1 = fast siren, 2 = beep beep.
 */
object Siren {
    private var track: AudioTrack? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    fun maxVolume(c: Context) {
        try {
            val am = c.getSystemService(AudioManager::class.java)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun start(c: Context, mode: Int = 0) {
        stop()
        maxVolume(c)
        try {
            val rate = 22050
            val minBuf = AudioTrack.getMinBufferSize(
                rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, rate))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track = t
            running = true
            t.play()
            val th = Thread {
                try {
                    val buf = ShortArray(2048)
                    var phase = 0.0
                    var n = 0L
                    while (running) {
                        for (i in buf.indices) {
                            val sec = n / rate.toDouble()
                            var v: Double
                            if (mode == 2) {
                                phase += 2 * PI * 1000.0 / rate
                                v = if ((sec % 0.5) < 0.25) sin(phase) else 0.0
                            } else {
                                val period = if (mode == 1) 0.35 else 1.2
                                val sweep = (sec % period) / period
                                val tri = if (mode == 1) sweep else if (sweep < 0.5) sweep * 2 else (1 - sweep) * 2
                                val f = if (mode == 1) 700.0 + 1000.0 * tri else 600.0 + 900.0 * tri
                                phase += 2 * PI * f / rate
                                v = (sin(phase) + 0.5 * sin(2 * phase)) / 1.5
                            }
                            if (phase > 2 * PI) phase -= 2 * PI
                            buf[i] = (v * 32000).toInt().toShort()
                            n++
                        }
                        t.write(buf, 0, buf.size)
                    }
                } catch (e: Exception) {
                }
            }
            thread = th
            th.start()
        } catch (e: Exception) {
            running = false
        }
    }

    @Synchronized
    fun stop() {
        running = false
        try { thread?.join(400) } catch (e: Exception) {}
        try { track?.stop() } catch (e: Exception) {}
        try { track?.release() } catch (e: Exception) {}
        track = null
        thread = null
    }
}
