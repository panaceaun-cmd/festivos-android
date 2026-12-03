package com.festivosespana.app

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Calendar

/**
 * Offline pedometer: reads the phone's hardware step counter (no GPS, no internet).
 * The sensor counts steps since the last reboot even while the app is closed. Every time the app is
 * opened or left, the difference to the previous reading is added to the day(s) in between.
 * An exact alarm at 00:00 wakes StepReceiver, which takes a reading and closes the day: the steps of every
 * day are therefore exact even if the app is never opened. Only if the alarm could not run (phone switched off,
 * alarms blocked) are the steps of the missed days split evenly between them.
 * The hardware counter restarts from zero at every reboot. To lose as little as possible, a reading is also taken
 * every 15 minutes (inexact alarm) and one minute after the phone has started; after a restart the steps counted since
 * boot are ADDED to the day (a restart is detected by the uptime clock going backwards or the counter dropping).
 * Counting starts only after the user has switched the pedometer on in the app (enable()).
 */
object StepCounter {
    private const val PREFS = "steps"
    /** No day can have more steps than this (about 40 km on foot); bigger numbers are errors. */
    private const val MAX_DAY = 60000L

    fun available(ctx: Context): Boolean {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        return sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null
    }

    fun hasPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED

    fun enable(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("on", true).apply()
        scheduleMidnight(ctx)
        scheduleTick(ctx)
    }

    private fun tickIntent(app: Context): PendingIntent =
        PendingIntent.getBroadcast(app, 7302, Intent(app, StepReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** A reading after delayMs (15 min by default); StepReceiver arms the next one, so the chain never stops while the pedometer is on. */
    fun scheduleTick(ctx: Context, delayMs: Long = 15 * 60 * 1000L) {
        if (!enabled(ctx)) return
        val app = ctx.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMs, tickIntent(app)) } catch (e: Exception) { }
    }

    /** Switches the pedometer off: one last reading, then no more alarms and no baseline (it restarts when switched on again). */
    fun disable(ctx: Context) {
        val app = ctx.applicationContext
        stopLive(app)
        sample(app, 0L) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("on", false).remove("last_total").remove("last_ms").remove("last_elapsed").apply()
            val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            try {
                am.cancel(tickIntent(app))
                am.cancel(PendingIntent.getBroadcast(app, 7301, Intent(app, StepReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            } catch (e: Exception) { }
        }
    }

    /** Exact alarm at the next 00:00 (re-armed by StepReceiver itself, by the app and by BootReceiver). */
    fun scheduleMidnight(ctx: Context) {
        if (!enabled(ctx)) return
        val app = ctx.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val c = Calendar.getInstance()
        c.add(Calendar.DAY_OF_MONTH, 1)
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        val at = c.timeInMillis
        val i = Intent(app, StepReceiver::class.java).putExtra("boundary", at)
        val pi = PendingIntent.getBroadcast(app, 7301, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: Exception) { /* alarms not allowed: the readings at app open / close still work */ }
    }

    // while the app is on the screen the sensor is listened to all the time: the numbers are live
    @Volatile private var live = -1f
    private var liveListener: SensorEventListener? = null
    private var lastRec = 0L

    fun startLive(ctx: Context) {
        if (liveListener != null || !enabled(ctx) || !hasPermission(ctx)) return
        val app = ctx.applicationContext
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.values.isEmpty()) return
                live = event.values[0]
                val n = System.currentTimeMillis()
                if (n - lastRec > 10000L) { lastRec = n; record(app, live, 0L) }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        liveListener = l
        sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun stopLive(ctx: Context) {
        val l = liveListener ?: return
        val sm = ctx.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sm.unregisterListener(l)
        liveListener = null
    }

    private fun enabled(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("on", false)

    /**
     * Takes one reading of the sensor (call on the main thread); the result is stored when it arrives.
     * boundary = the midnight (millis) this reading was scheduled for: then the whole difference belongs to the day that just ended.
     */
    fun sample(ctx: Context, boundary: Long = 0L, done: (() -> Unit)? = null) {
        if (!enabled(ctx) || !hasPermission(ctx)) { done?.invoke(); return }
        val app = ctx.applicationContext
        val sm = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        if (sensor == null) { done?.invoke(); return }
        val handler = Handler(Looper.getMainLooper())
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        fun finish() { if (finished.compareAndSet(false, true)) done?.invoke() }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                sm.unregisterListener(this)
                if (event.values.isNotEmpty()) record(app, event.values[0], boundary)
                finish()
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        handler.postDelayed({ sm.unregisterListener(listener); finish() }, 8000)
    }

    private fun dayKey(c: Calendar): String =
        String.format("%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))

    @Synchronized
    private fun record(ctx: Context, total: Float, boundary: Long) {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var now = System.currentTimeMillis()
        // a reading taken by the midnight alarm (up to 30 minutes late) closes the day that has just ended
        val atMidnight = boundary > 0 && now >= boundary && now - boundary < 30 * 60 * 1000L
        val stamp = if (atMidnight) boundary else now
        if (atMidnight) now = boundary - 1
        val hasLast = sp.contains("last_total")
        val lastTotal = sp.getFloat("last_total", 0f)
        var lastMs = sp.getLong("last_ms", now)
        if (lastMs > now) lastMs = now
        var delta = 0L
        val elapsed = SystemClock.elapsedRealtime()
        val lastElapsed = sp.getLong("last_elapsed", 0L)
        val rebooted = sp.contains("last_elapsed") && elapsed < lastElapsed
        if (hasLast) {
            if (rebooted) {
                // a restart: the counter started from zero again, what it shows now was counted since the boot and is added
                delta = total.toLong()
            } else if (total >= lastTotal) {
                delta = (total - lastTotal).toLong()
            } else {
                // the counter went back without a restart (sensor glitch): it is only a new starting point, NOTHING is added
                // (adding the whole counter - weeks of steps - was the cause of absurd distances)
                delta = 0L
            }
            // a person makes 4 steps per second at the very most: more than that cannot be real
            val secs = if (rebooted) elapsed / 1000L else maxOf(0L, (elapsed - lastElapsed) / 1000L)
            val maxDelta = secs * 4L + 50L
            if (delta > maxDelta) delta = maxDelta
        }
        val days = try { JSONObject(sp.getString("days", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }
        if (delta > 0) {
            val keys = ArrayList<String>()
            val c = Calendar.getInstance().apply { timeInMillis = lastMs }
            val end = dayKey(Calendar.getInstance().apply { timeInMillis = now })
            var guard = 0
            while (guard < 400) {
                keys.add(dayKey(c))
                if (dayKey(c) == end) break
                c.add(Calendar.DAY_OF_MONTH, 1); guard++
            }
            val use = if (keys.size > 60) keys.subList(keys.size - 60, keys.size) else keys
            val each = delta / use.size
            val rest = delta - each * use.size
            for ((i, k) in use.withIndex()) {
                val add = each + (if (i == use.size - 1) rest else 0L)
                days.put(k, minOf(MAX_DAY, days.optLong(k, 0L) + add))
            }
        }
        if (!atMidnight) {                                   // today always has an entry (0 at first), so the calendar shows a number from the start
            val tk = dayKey(Calendar.getInstance())
            if (!days.has(tk)) days.put(tk, 0L)
        }
        sp.edit().putFloat("last_total", total).putLong("last_ms", stamp).putLong("last_elapsed", elapsed).putString("days", days.toString()).apply()
    }

    /** Removes days with an impossible number of steps (left by the old counting error), so they are measured anew / stay empty. */
    @Synchronized
    private fun repairDays(sp: android.content.SharedPreferences) {
        try {
            val days = JSONObject(sp.getString("days", "{}") ?: "{}")
            val bad = ArrayList<String>()
            val it = days.keys()
            while (it.hasNext()) { val k = it.next(); if (days.optLong(k, 0L) > MAX_DAY) bad.add(k) }
            if (bad.isEmpty()) return
            for (k in bad) days.remove(k)
            sp.edit().putString("days", days.toString()).apply()
        } catch (e: Exception) { }
    }

    /** {"avail":bool,"perm":bool,"on":bool,"days":{"2026-11-01":1234,...}} */
    fun stateJson(ctx: Context): String {
        if (liveListener != null && live >= 0f && enabled(ctx)) record(ctx.applicationContext, live, 0L)   // fresh value at any moment
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        repairDays(sp)
        val o = JSONObject()
        o.put("avail", available(ctx))
        o.put("perm", hasPermission(ctx))
        o.put("on", sp.getBoolean("on", false))
        o.put("days", try { JSONObject(sp.getString("days", "{}") ?: "{}") } catch (e: Exception) { JSONObject() })
        return o.toString()
    }
}
