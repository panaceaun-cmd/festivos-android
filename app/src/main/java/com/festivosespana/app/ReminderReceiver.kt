package com.festivosespana.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val mode = intent.getStringExtra("mode") ?: "holiday"
        val name = intent.getStringExtra("holidayName") ?: "Recordatorio"
        val daysBefore = intent.getIntExtra("daysBefore", 0)
        val note = intent.getStringExtra("note") ?: ""
        // "Silent mode" of a section: the page marks the alarm id with "~q" -> pop-up only, no sound, no vibration
        val silent = (intent.getStringExtra("customId") ?: "").endsWith("~q")

        val body = when {
            mode == "custom" && note.isNotBlank() -> note
            daysBefore == 0 -> "¡Es hoy!"
            daysBefore == 1 -> "Mañana"
            else -> "En $daysBefore días"
        }

        // The channel itself is silent: the app plays the sound chosen in its settings (ReminderSound),
        // so the volume slider and the chosen melody apply. A channel's sound cannot be changed after
        // creation, hence a new channel id; the old one is removed.
        val channelId = if (silent) "festivos_reminders_silent" else "festivos_reminders_v2"
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.deleteNotificationChannel("festivos_reminders")
            val channel = NotificationChannel(
                channelId, if (silent) "Recordatorios silenciosos" else "Recordatorios", NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(null, null)
                enableVibration(!silent)
            }
            nm.createNotificationChannel(channel)
        }

        // Tap on the notification opens the app on this reminder (own reminder: edit form; holiday: that day's sheet)
        val notifId = (mode + name + daysBefore).hashCode()
        val open = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_REMINDER
            putExtra("openId", intent.getStringExtra("customId") ?: "")
            putExtra("openDate", intent.getStringExtra("anchorDateISO") ?: "")
            putExtra("openTitle", name)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentPi = PendingIntent.getActivity(
            context, notifId, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(name)
            .setContentText(body)
            // expanded notification shows the whole text instead of one cut line
            .setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(name).bigText(body))
            .setContentIntent(contentPi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            // no setSilent(): it would also stop the pop-up; the silent channel already has no sound and no vibration
            .build()

        NotificationManagerCompat.from(context).notify(notifId, notification)

        // Play the reminder sound; goAsync keeps the receiver alive until playback ends (max 8 s).
        if (!silent) {
            val pending = goAsync()
            ReminderSound.play(context.applicationContext) { pending.finish() }
        }

        if (mode == "custom") {
            val customId = intent.getStringExtra("customId") ?: return
            val anchorDateISO = intent.getStringExtra("anchorDateISO") ?: return
            val time = intent.getStringExtra("time") ?: "09:00"
            val recurrence = intent.getStringExtra("recurrence") ?: "none"
            NotificationScheduler.advanceCustomAfterFiring(
                context, customId, name, note, anchorDateISO, time, recurrence, daysBefore
            )
        }
    }
}
