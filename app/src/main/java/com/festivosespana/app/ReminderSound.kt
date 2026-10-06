package com.festivosespana.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * Reminder sound chosen in the app settings, played by the app itself (not by the notification channel),
 * so the volume slider works and a chosen melody is used for every reminder.
 *
 * kind: "default" (built-in beep res/raw/reminder_beep.wav) | "system" (phone ringtone picker) | "file" (audio file)
 * volume: 0..100, relative to the phone's alarm volume (alarm stream, so it also sounds in silent mode).
 */
object ReminderSound {
    private const val PREFS = "sound_prefs"
    /** Longest playback; a broadcast receiver must finish well within the system limit. */
    private const val MAX_MS = 8_000L

    private var previewPlayer: MediaPlayer? = null
    private var previewStop: Runnable? = null
    private val handler = Handler(Looper.getMainLooper())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun volume(ctx: Context): Int = prefs(ctx).getInt("volume", 80)

    fun setVolume(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt("volume", v.coerceIn(0, 100)).apply()
    }

    fun setSound(ctx: Context, kind: String, uri: String, name: String) {
        prefs(ctx).edit().putString("kind", kind).putString("uri", uri).putString("name", name).apply()
    }

    fun settingsJson(ctx: Context): String {
        val p = prefs(ctx)
        return JSONObject()
            .put("kind", p.getString("kind", "default"))
            .put("name", p.getString("name", ""))
            .put("volume", volume(ctx))
            .toString()
    }

    private fun defaultUri(ctx: Context): Uri =
        Uri.parse("android.resource://${ctx.packageName}/${R.raw.reminder_beep}")

    private fun chosenUri(ctx: Context): Uri {
        val p = prefs(ctx)
        val uri = p.getString("uri", "") ?: ""
        return if (p.getString("kind", "default") == "default" || uri.isBlank()) defaultUri(ctx) else Uri.parse(uri)
    }

    private fun start(ctx: Context, uri: Uri, vol: Float): MediaPlayer? = try {
        MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            setDataSource(ctx, uri)
            setVolume(vol, vol)
            prepare()
            start()
        }
    } catch (e: Exception) {
        null
    }

    /**
     * Plays the chosen sound once (at most MAX_MS). If it cannot be opened (file deleted, no access),
     * falls back to the built-in beep. [onDone] is always called exactly once.
     */
    fun play(ctx: Context, onDone: () -> Unit): MediaPlayer? {
        val vol = volume(ctx) / 100f
        if (vol <= 0f) { onDone(); return null }
        val mp = start(ctx, chosenUri(ctx), vol) ?: start(ctx, defaultUri(ctx), vol)
        if (mp == null) { onDone(); return null }
        var finished = false
        lateinit var stopper: Runnable
        stopper = Runnable {
            if (finished) return@Runnable
            finished = true
            handler.removeCallbacks(stopper)
            try { mp.stop() } catch (e: Exception) {}
            mp.release()
            onDone()
        }
        mp.setOnCompletionListener { handler.post(stopper) }
        handler.postDelayed(stopper, MAX_MS)
        return mp
    }

    /** "Test sound" button in the settings: stops a running preview and plays again. */
    fun preview(ctx: Context) {
        stopPreview()
        val r = Runnable { previewPlayer = null; previewStop = null }
        previewStop = r
        previewPlayer = play(ctx.applicationContext) { handler.post(r) }
    }

    fun stopPreview() {
        val mp = previewPlayer ?: return
        previewPlayer = null
        try { mp.stop() } catch (e: Exception) {}
        try { mp.release() } catch (e: Exception) {}
    }
}
