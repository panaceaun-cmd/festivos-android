package com.festivosespana.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Plays a long melody (more than the few seconds a broadcast receiver may take) as a foreground service,
 * for the seconds chosen by the user, and stops by itself, by the "Stop" button, or when the app is opened.
 */
class SoundService : Service() {
    companion object {
        const val ACTION_STOP = "com.festivosespana.app.STOP_SOUND"
        private const val CHANNEL = "festivos_playing"
        private const val NOTIF_ID = 777002

        /**
         * [notif] / [notifId]: the notification of the reminder itself; the service then shows it as its own (same id),
         * so there is one notification instead of two. Without it the service shows its own small notification.
         */
        fun start(ctx: Context, cfg: SoundCfg, title: String, notifId: Int = 0, notif: Notification? = null) {
            val i = Intent(ctx, SoundService::class.java)
                .putExtra("kind", cfg.kind).putExtra("uri", cfg.uri).putExtra("vol", cfg.vol)
                .putExtra("dur", cfg.durSec).putExtra("fade", cfg.fadeSec).putExtra("title", title)
            if (notif != null && notifId != 0) i.putExtra("nid", notifId).putExtra("notif", notif)
            androidx.core.content.ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            try { ctx.stopService(Intent(ctx, SoundService::class.java)) } catch (e: Exception) {}
        }
    }

    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var shownId = 0              // id of the reminder's own notification shown as the foreground one (0 = own small one)
    private var timedOut = false
    private val stopper = Runnable { timedOut = true; stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val title = intent.getStringExtra("title") ?: ""
        @Suppress("DEPRECATION") val own = intent.getParcelableExtra<Notification>("notif")
        goForeground(title, own, intent.getIntExtra("nid", 0))
        val cfg = SoundCfg(
            intent.getStringExtra("kind") ?: "default", intent.getStringExtra("uri") ?: "",
            intent.getIntExtra("vol", 80), intent.getIntExtra("dur", 30).coerceIn(1, 300), 1, 1,
            intent.getIntExtra("fade", 0).coerceIn(0, 100)
        )
        releasePlayer()
        handler.removeCallbacks(stopper)
        player = ReminderSound.openPlayer(this, cfg)
        if (player == null) { stopSelf(); return START_NOT_STICKY }
        handler.postDelayed(stopper, cfg.durSec * 1000L)
        return START_NOT_STICKY
    }

    private fun goForeground(title: String, own: Notification?, ownId: Int) {
        if (own != null && ownId != 0) {
            shownId = ownId
            val t = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            ServiceCompat.startForeground(this, ownId, own, t)
            return
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Recordatorio sonando", NotificationManager.IMPORTANCE_LOW).apply { setSound(null, null) }
            )
        }
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, SoundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle(title.ifBlank { "♪" })
            .setOngoing(true)
            .addAction(0, "■", stopPi)
            .build()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    private fun releasePlayer() {
        val mp = player ?: return
        player = null
        try { mp.stop() } catch (e: Exception) {}
        try { mp.release() } catch (e: Exception) {}
    }

    override fun onDestroy() {
        handler.removeCallbacks(stopper)
        releasePlayer()
        // the melody ended by itself: the reminder stays in the shade; stopped by a button / the app: it goes away with the sound
        if (shownId != 0) ServiceCompat.stopForeground(this, if (timedOut) ServiceCompat.STOP_FOREGROUND_DETACH else ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
