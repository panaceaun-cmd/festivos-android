package com.festivosespana.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import java.text.SimpleDateFormat
import java.util.*

/**
 * Schedules and cancels local reminder notifications using AlarmManager.
 * No server, no internet, no domain needed - everything runs on-device.
 * Scheduled reminders are persisted in SharedPreferences so BootReceiver
 * can re-arm them after the phone restarts (AlarmManager alarms are lost on reboot).
 */
object NotificationScheduler {
    private const val PREFS = "reminders_store"
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(holidayId: String, daysBefore: Int) = "$holidayId|$daysBefore"

    /**
     * Rings at the exact minute. An inexact alarm (setAndAllowWhileIdle) may be postponed by Android to save
     * battery - a 09:00 reminder arrived at 09:45. Exact alarms need SCHEDULE_EXACT_ALARM (Android 12) or
     * USE_EXACT_ALARM (Android 13+, calendar apps); if the system still refuses, the inexact alarm is used.
     */
    internal fun setAlarm(am: AlarmManager, triggerAt: Long, pi: PendingIntent) {
        var exactAllowed = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            exactAllowed = am.canScheduleExactAlarms()
        }
        if (exactAllowed) {
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                return
            } catch (e: SecurityException) {
                // permission withdrawn in the system settings: fall back below
            }
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
    }

    const val ACTION_RESYNC = "com.festivosespana.app.RESYNC"

    /**
     * Once a day (at night, when the phone is awake anyway) every reminder is re-armed from the saved list with the
     * phone's current clock and time zone, so the alarms always match the time set in the app.
     */
    fun scheduleDailyResync(ctx: Context) {
        val intent = Intent(ctx, BootReceiver::class.java).setAction(ACTION_RESYNC)
        val pi = PendingIntent.getBroadcast(
            ctx, 777001, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val first = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 3)
            set(Calendar.MINUTE, 30)
            set(Calendar.SECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setInexactRepeating(AlarmManager.RTC, first.timeInMillis, AlarmManager.INTERVAL_DAY, pi)
    }

    private fun requestCode(holidayId: String, daysBefore: Int): Int =
        key(holidayId, daysBefore).hashCode()

    fun schedule(ctx: Context, holidayId: String, name: String, dateISO: String, daysBefore: Int) {
        val holidayDate = dateFmt.parse(dateISO) ?: return
        val cal = Calendar.getInstance().apply {
            time = holidayDate
            add(Calendar.DAY_OF_YEAR, -daysBefore)
            set(Calendar.HOUR_OF_DAY, 9)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }
        val triggerAt = cal.timeInMillis
        if (triggerAt < System.currentTimeMillis()) return // fecha ya pasada, no programar

        val intent = Intent(ctx, ReminderReceiver::class.java).apply {
            putExtra("holidayName", name)
            putExtra("daysBefore", daysBefore)
        }
        val pi = PendingIntent.getBroadcast(
            ctx, requestCode(holidayId, daysBefore), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        setAlarm(am, triggerAt, pi)

        // Persist so we can re-arm after a device reboot.
        prefs(ctx).edit()
            .putString(key(holidayId, daysBefore), "$name|$dateISO")
            .apply()
    }

    fun cancel(ctx: Context, holidayId: String, daysBefore: Int) {
        val intent = Intent(ctx, ReminderReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, requestCode(holidayId, daysBefore), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pi)
        prefs(ctx).edit().remove(key(holidayId, daysBefore)).apply()
    }

    /** Called by BootReceiver to re-arm every future reminder after a restart. */
    fun rescheduleAll(ctx: Context) {
        val all = prefs(ctx).all
        for ((k, v) in all) {
            val parts = k.split("|")
            if (parts.size != 2) continue
            val holidayId = parts[0]
            val daysBefore = parts[1].toIntOrNull() ?: continue
            val value = (v as? String)?.split("|") ?: continue
            if (value.size != 2) continue
            schedule(ctx, holidayId, value[0], value[1], daysBefore)
        }
        rescheduleAllCustom(ctx)
    }

    // ---------------- Recordatorios propios del usuario (con periodicidad) ----------------

    private const val CUSTOM_PREFS = "custom_reminders_store"
    private fun customPrefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(CUSTOM_PREFS, Context.MODE_PRIVATE)

    /**
     * anchorDateISO = fecha del propio evento (no la fecha del aviso).
     * La hora del aviso se calcula restando advanceDays a esa fecha.
     * recurrence: "none" | "weekly" | "monthly" | "yearly" | "days:N"
     */
    fun scheduleCustom(
        ctx: Context, id: String, title: String, note: String,
        anchorDateISO: String, time: String, recurrence: String, advanceDays: Int
    ) {
        val anchorDate = dateFmt.parse(anchorDateISO) ?: return
        val (hh, mm) = time.split(":").let { Pair(it[0].toIntOrNull() ?: 9, it.getOrNull(1)?.toIntOrNull() ?: 0) }

        val anchorCal = Calendar.getInstance()
        anchorCal.time = anchorDate

        val cal = Calendar.getInstance()
        cal.time = anchorDate
        cal.add(Calendar.DAY_OF_YEAR, -advanceDays)
        cal.set(Calendar.HOUR_OF_DAY, hh)
        cal.set(Calendar.MINUTE, mm)
        cal.set(Calendar.SECOND, 0)

        // Si la próxima ocurrencia ya quedó en el pasado y es recurrente, avanza a la siguiente.
        while (cal.timeInMillis < System.currentTimeMillis() && recurrence != "none") {
            bumpAnchor(anchorCal, recurrence)
            cal.time = anchorCal.time
            cal.add(Calendar.DAY_OF_YEAR, -advanceDays)
            cal.set(Calendar.HOUR_OF_DAY, hh)
            cal.set(Calendar.MINUTE, mm)
            cal.set(Calendar.SECOND, 0)
        }
        if (cal.timeInMillis < System.currentTimeMillis()) return // evento único ya pasado

        val finalAnchorISO = dateFmt.format(anchorCal.time)
        val intent = Intent(ctx, ReminderReceiver::class.java).apply {
            putExtra("mode", "custom")
            putExtra("customId", id)
            putExtra("holidayName", title)
            putExtra("note", note)
            putExtra("anchorDateISO", finalAnchorISO)
            putExtra("time", time)
            putExtra("recurrence", recurrence)
            putExtra("advanceDays", advanceDays)
            putExtra("daysBefore", advanceDays)
        }
        val pi = PendingIntent.getBroadcast(
            ctx, id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        setAlarm(am, cal.timeInMillis, pi)

        customPrefs(ctx).edit()
            .putString(id, "$title|$note|$finalAnchorISO|$time|$recurrence|$advanceDays")
            .apply()
    }

    fun cancelCustom(ctx: Context, id: String) {
        val intent = Intent(ctx, ReminderReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            ctx, id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pi)
        customPrefs(ctx).edit().remove(id).apply()
        timerPrefs(ctx).edit().remove(id).apply()
    }

    /** One step to the next occurrence: weekly / monthly / yearly, or "days:N" = every N days. */
    private fun bumpAnchor(cal: Calendar, recurrence: String) {
        when {
            recurrence == "weekly" -> cal.add(Calendar.DAY_OF_YEAR, 7)
            recurrence == "monthly" -> cal.add(Calendar.MONTH, 1)
            recurrence == "yearly" -> cal.add(Calendar.YEAR, 1)
            recurrence.startsWith("days:") -> cal.add(Calendar.DAY_OF_YEAR, (recurrence.substring(5).toIntOrNull() ?: 1).coerceIn(1, 365))
            else -> cal.add(Calendar.YEAR, 100)   // unknown value: never loops
        }
    }

    /** Tras disparar una alarma recurrente, programa automáticamente la siguiente ocurrencia. */
    fun advanceCustomAfterFiring(ctx: Context, id: String, title: String, note: String, anchorDateISO: String, time: String, recurrence: String, advanceDays: Int) {
        if (recurrence == "none") { customPrefs(ctx).edit().remove(id).apply(); timerPrefs(ctx).edit().remove(id).apply(); return }
        val anchorDate = dateFmt.parse(anchorDateISO) ?: return
        val cal = Calendar.getInstance()
        cal.time = anchorDate
        bumpAnchor(cal, recurrence)
        scheduleCustom(ctx, id, title, note, dateFmt.format(cal.time), time, recurrence, advanceDays)
    }

    fun rescheduleAllCustom(ctx: Context) {
        rescheduleTimers(ctx)
        val all = customPrefs(ctx).all
        for ((id, v) in all) {
            val parts = (v as? String)?.split("|") ?: continue
            if (parts.size != 6) continue
            scheduleCustom(ctx, id, parts[0], parts[1], parts[2], parts[3], parts[4], parts[5].toIntOrNull() ?: 0)
        }
    }

    // ---------------- Exact one-off alarms by absolute time (timers of the clock panel) ----------------

    private const val TIMER_PREFS = "timer_store"
    private fun timerPrefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(TIMER_PREFS, Context.MODE_PRIVATE)

    /** Rings at the exact millisecond timestamp (not rounded to a minute). Survives a reboot via TIMER_PREFS. */
    fun scheduleAt(ctx: Context, id: String, title: String, note: String, triggerAt: Long) {
        if (triggerAt <= System.currentTimeMillis()) { timerPrefs(ctx).edit().remove(id).apply(); return }
        val intent = Intent(ctx, ReminderReceiver::class.java).apply {
            putExtra("mode", "custom")
            putExtra("customId", id)
            putExtra("holidayName", title)
            putExtra("note", note)
            putExtra("anchorDateISO", dateFmt.format(Date(triggerAt)))
            putExtra("time", "00:00")
            putExtra("recurrence", "none")
            putExtra("advanceDays", 0)
            putExtra("daysBefore", 0)
        }
        val pi = PendingIntent.getBroadcast(
            ctx, id.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        setAlarm(am, triggerAt, pi)
        timerPrefs(ctx).edit().putString(id, "$title|$note|$triggerAt").apply()
    }

    private fun rescheduleTimers(ctx: Context) {
        for ((id, v) in timerPrefs(ctx).all) {
            val parts = (v as? String)?.split("|") ?: continue
            if (parts.size != 3) continue
            val at = parts[2].toLongOrNull() ?: continue
            scheduleAt(ctx, id, parts[0], parts[1], at)
        }
    }
}
