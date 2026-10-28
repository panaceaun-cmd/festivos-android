package com.festivosespana.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * Repeats of a reminder ("again every N minutes, M times") until the user opens the app.
 * Each repeat is one more alarm that starts [ReminderReceiver] with the original extras plus "attempt".
 */
object ReminderRepeat {
    const val ACTION = "com.festivosespana.app.REPEAT"
    private const val PREFS = "repeat_store"

    private fun repeatIntent(ctx: Context) = Intent(ctx, ReminderReceiver::class.java).setAction(ACTION)

    private fun codes(ctx: Context): MutableSet<String> =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("codes", emptySet())!!.toMutableSet()

    /** Schedules repeat number [attempt] of the alarm that just fired ([source] = its intent) after [gapMin] minutes. */
    fun schedule(ctx: Context, source: Intent, key: String, attempt: Int, gapMin: Int) {
        val code = ("rep|" + key).hashCode()
        val intent = repeatIntent(ctx)
        source.extras?.let { intent.putExtras(it) }
        intent.putExtra("attempt", attempt)
        val pi = PendingIntent.getBroadcast(ctx, code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        NotificationScheduler.setAlarm(am, System.currentTimeMillis() + gapMin.coerceAtLeast(1) * 60_000L, pi)
        val set = codes(ctx); set.add(code.toString())
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet("codes", set).apply()
    }

    /** The app was opened: no more repeats, and a long melody that is still playing stops. */
    fun cancelAll(ctx: Context) {
        val set = codes(ctx)
        if (set.isNotEmpty()) {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            for (c in set) {
                val code = c.toIntOrNull() ?: continue
                val pi = PendingIntent.getBroadcast(
                    ctx, code, repeatIntent(ctx), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (pi != null) { am.cancel(pi); pi.cancel() }
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("codes").apply()
        }
        SoundService.stop(ctx)
    }
}
