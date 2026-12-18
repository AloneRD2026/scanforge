package com.richard.btguard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Reads steps, sleep, oxygen and heart rate that the watch app has synced into Health Connect. */
object HC {
    const val REQ = 4711
    private const val PKG = "com.google.android.apps.healthdata"

    val PERMS = arrayOf(
        "android.permission.health.READ_STEPS",
        "android.permission.health.READ_SLEEP",
        "android.permission.health.READ_OXYGEN_SATURATION",
        "android.permission.health.READ_HEART_RATE"
    )

    /** Asks for access. On Android 14 and newer this is a normal permission prompt. */
    fun requestAccess(a: Activity) {
        if (Build.VERSION.SDK_INT >= 34) {
            a.requestPermissions(PERMS, REQ)
        } else {
            val i = Intent("androidx.health.ACTION_REQUEST_PERMISSIONS")
            i.putExtra("androidx.health.EXTRA_REQUEST_PERMISSIONS_KEY", PERMS)
            i.setPackage(PKG)
            a.startActivityForResult(i, REQ)
        }
    }

    /** Runs on a background thread. cb gets keys: status, steps, sleep, spo2, hr, need (true when permission is missing). */
    fun read(ctx: Context, cb: (Map<String, String>) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            val out = LinkedHashMap<String, String>()
            try {
                val client = HealthConnectClient.getOrCreate(ctx)
                runBlocking {
                    val granted = client.permissionController.getGrantedPermissions()
                    if (!granted.containsAll(PERMS.toList())) {
                        out["need"] = "1"
                    }
                    val zone = ZoneId.systemDefault()
                    val now = Instant.now()
                    val dayStart = LocalDate.now().atStartOfDay(zone).toInstant()

                    try {
                        val r = client.aggregate(
                            AggregateRequest(setOf(StepsRecord.COUNT_TOTAL), TimeRangeFilter.between(dayStart, now))
                        )
                        val n = r[StepsRecord.COUNT_TOTAL]
                        out["steps"] = if (n != null) n.toString() else "No data"
                    } catch (e: Exception) {
                        out["steps"] = "No access"
                    }

                    try {
                        val r = client.readRecords(
                            ReadRecordsRequest(
                                SleepSessionRecord::class,
                                TimeRangeFilter.between(now.minus(Duration.ofHours(30)), now)
                            )
                        )
                        var mins = 0L
                        for (s in r.records) mins += Duration.between(s.startTime, s.endTime).toMinutes()
                        out["sleep"] = if (mins > 0) (mins / 60).toString() + " h " + (mins % 60) + " min" else "No data"
                    } catch (e: Exception) {
                        out["sleep"] = "No access"
                    }

                    try {
                        val r = client.readRecords(
                            ReadRecordsRequest(
                                OxygenSaturationRecord::class,
                                TimeRangeFilter.between(now.minus(Duration.ofDays(7)), now),
                                emptySet(),
                                false,
                                1
                            )
                        )
                        val last = r.records.firstOrNull()
                        out["spo2"] = if (last != null) last.percentage.value.toInt().toString() + " %" else "No data"
                    } catch (e: Exception) {
                        out["spo2"] = "No access"
                    }

                    try {
                        val r = client.readRecords(
                            ReadRecordsRequest(
                                HeartRateRecord::class,
                                TimeRangeFilter.between(now.minus(Duration.ofDays(2)), now),
                                emptySet(),
                                false,
                                1
                            )
                        )
                        val rec = r.records.firstOrNull()
                        val smp = rec?.samples?.lastOrNull()
                        out["hr"] = if (smp != null) smp.beatsPerMinute.toString() + " bpm" else "No data"
                    } catch (e: Exception) {
                        out["hr"] = "No access"
                    }
                }
                out["status"] = if (out.containsKey("need"))
                    "Allow access, then tap the button again."
                else
                    "Shows what the watch app last synced to Health Connect. It can be minutes or hours behind."
            } catch (t: Throwable) {
                out["status"] = "Health Connect is not available on this phone. Install it from Google Play, or update it in Settings."
            }
            main.post { cb(out) }
        }.start()
    }
}
