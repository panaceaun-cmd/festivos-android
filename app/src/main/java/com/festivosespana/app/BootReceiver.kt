package com.festivosespana.app

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Re-arms every reminder when the saved alarms may be gone or out of date:
 * phone restart, app update, clock or time zone change, exact-alarm permission change, and once a day.
 * Each alarm is recalculated from the saved reminder (date + time set in the app) with the phone's current clock.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            NotificationScheduler.ACTION_RESYNC -> {
                NotificationScheduler.rescheduleAll(context)
                NotificationScheduler.scheduleDailyResync(context)
                StepCounter.scheduleMidnight(context)
                StepCounter.scheduleTick(context, 60 * 1000L)      // first reading one minute after the start: counts the steps since boot
            }
        }
    }
}
