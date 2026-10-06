package com.festivosespana.app

import android.app.NotificationChannel
import android.app.NotificationManager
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

        val body = when {
            mode == "custom" && note.isNotBlank() -> note
            daysBefore == 0 -> "¡Es hoy!"
            daysBefore == 1 -> "Mañana"
            else -> "En $daysBefore días"
        }

        // The channel itself is silent: the app plays the sound chosen in its settings (ReminderSound),
        // so the volume slider and the chosen melody apply. A channel's sound cannot be changed after
        // creation, hence a new channel id; the old one is removed.
        val channelId = "festivos_reminders_v2"
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.deleteNotificationChannel("festivos_reminders")
            val channel = NotificationChannel(
                channelId, "Recordatorios", NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(null, null)
                enableVibration(true)
            }
            nm.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(name)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()

        NotificationManagerCompat.from(context).notify((mode + name + daysBefore).hashCode(), notification)

        // Play the reminder sound; goAsync keeps the receiver alive until playback ends (max 8 s).
        val pending = goAsync()
        ReminderSound.play(context.applicationContext) { pending.finish() }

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
