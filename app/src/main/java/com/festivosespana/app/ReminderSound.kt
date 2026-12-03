package com.festivosespana.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject

/** One melody setup: what to play, how loud, for how long, and how often to repeat it. */
data class SoundCfg(
    val kind: String,      // "default" | "builtin" | "system" | "file"
    val uri: String,
    val vol: Int,          // 0..100
    val durSec: Int,       // 0 = play once (as before, at most MAX_MS); 1..300 = keep playing (looping) for that many seconds
    val rep: Int,          // 1..100 notifications in total (1 = no repeat)
    val gapMin: Int,       // 1..100 minutes between the repeats
    val fadeSec: Int = 0   // 0 = full volume at once; 1..100 = the volume rises from 0 to [vol] over that many seconds
)

/**
 * Reminder sound chosen in the app settings, played by the app itself (not by the notification channel),
 * so the volume slider works and a chosen melody is used for every reminder. A reminder, a plan or a section
 * can have its own melody (see [setItem] / [cfgFor]); then its alarms use that setup instead of the settings one.
 *
 * kind: "default" (built-in beep res/raw/reminder_beep.wav) | "builtin" (one of the melodies of the app, [BUILTIN]; uri = its name) | "system" (phone ringtone picker) | "file" (audio file,
 * copied into the app's own storage by [SoundFiles], so a file from the phone or Google Drive keeps working)
 * volume: 0..100, relative to the phone's alarm volume (alarm stream, so it also sounds in silent mode).
 */
object ReminderSound {
    private const val PREFS = "sound_prefs"
    private const val ITEM_PREFS = "sound_items"
    /** Longest playback inside the broadcast receiver; longer melodies are played by [SoundService]. */
    const val MAX_MS = 8_000L

    /** Melodies shipped inside the app (res/raw): name used by the page -> resource. */
    private val BUILTIN: Map<String, Int> = mapOf(
        "spanish_vibe" to R.raw.spanish_vibe,
        "sporty_vibe" to R.raw.sporty_vibe,
        "winning_vibe" to R.raw.winning_vibe,
        "successful_vibe" to R.raw.successful_vibe,
        "promising_vibe" to R.raw.promising_vibe
    )

    private var previewPlayer: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun itemPrefs(ctx: Context) = ctx.getSharedPreferences(ITEM_PREFS, Context.MODE_PRIVATE)

    fun volume(ctx: Context): Int = prefs(ctx).getInt("volume", 80)

    fun setVolume(ctx: Context, v: Int) {
        prefs(ctx).edit().putInt("volume", v.coerceIn(0, 100)).apply()
    }

    fun setSound(ctx: Context, kind: String, uri: String, name: String) {
        prefs(ctx).edit().putString("kind", kind).putString("uri", uri).putString("name", name).apply()
        SoundFiles.purgeOld(ctx)
    }

    /** dur: 0 or 1..300 seconds, rep: 1..100 times, gap: 1..100 minutes */
    fun setTiming(ctx: Context, dur: Int, rep: Int, gap: Int) {
        prefs(ctx).edit()
            .putInt("dur", if (dur <= 0) 0 else dur.coerceIn(1, 300))
            .putInt("rep", rep.coerceIn(1, 100))
            .putInt("gap", gap.coerceIn(1, 100))
            .apply()
    }

    /** Seconds (0..100) over which the volume rises from 0 to the chosen level; 0 = no fade. */
    fun setFade(ctx: Context, sec: Int) {
        prefs(ctx).edit().putInt("fade", sec.coerceIn(0, 100)).apply()
    }

    fun settingsJson(ctx: Context): String {
        val p = prefs(ctx)
        return JSONObject()
            .put("kind", p.getString("kind", "default"))
            .put("name", p.getString("name", ""))
            .put("volume", volume(ctx))
            .put("dur", p.getInt("dur", 0))
            .put("rep", p.getInt("rep", 1))
            .put("gap", p.getInt("gap", 5))
            .put("fade", p.getInt("fade", 0))
            .put("builtin", if (p.getString("kind", "default") == "builtin") p.getString("uri", "") else "")
            .toString()
    }

    private fun defaultUri(ctx: Context): Uri =
        Uri.parse("android.resource://${ctx.packageName}/${R.raw.reminder_beep}")

    fun globalCfg(ctx: Context): SoundCfg {
        val p = prefs(ctx)
        return SoundCfg(
            p.getString("kind", "default") ?: "default", p.getString("uri", "") ?: "", volume(ctx),
            p.getInt("dur", 0), p.getInt("rep", 1), p.getInt("gap", 5), p.getInt("fade", 0)
        ).fitFade()
    }

    /** A fade longer than the playing time would never reach full volume, so the melody then plays at least that long. */
    private fun SoundCfg.fitFade(): SoundCfg = if (fadeSec > 0 && durSec < fadeSec) copy(durSec = fadeSec) else this

    // ---- own melody of a reminder / plan / section: stored by alarm-id prefix, e.g. "<reminderId>_", "plan_<id>_", "sec_nacional_" ----

    /** json = the page's melody object, or "" to remove it (the settings melody is used again). */
    fun setItem(ctx: Context, prefix: String, json: String) {
        if (prefix.isBlank()) return
        val e = itemPrefs(ctx).edit()
        if (json.isBlank()) e.remove(prefix) else e.putString(prefix, json)
        e.apply()
        SoundFiles.purgeOld(ctx)
    }

    fun parseCfg(json: String, base: SoundCfg): SoundCfg? = try {
        val o = JSONObject(json)
        SoundCfg(
            o.optString("kind", "default"), o.optString("uri", ""), o.optInt("vol", base.vol).coerceIn(0, 100),
            o.optInt("dur", 0).let { if (it <= 0) 0 else it.coerceIn(1, 300) },
            o.optInt("rep", 1).coerceIn(1, 100), o.optInt("gap", 5).coerceIn(1, 100),
            o.optInt("fade", 0).coerceIn(0, 100)
        ).fitFade()
    } catch (e: Exception) { null }

    /** The melody setup for an alarm: its own one (longest matching id prefix) or the one from the settings. */
    fun cfgFor(ctx: Context, alarmId: String): SoundCfg {
        val global = globalCfg(ctx)
        val id = alarmId.removeSuffix("~q")
        if (id.isBlank()) return global
        var bestKey = ""
        var bestJson = ""
        for ((k, v) in itemPrefs(ctx).all) {
            if (v is String && id.startsWith(k) && k.length > bestKey.length) { bestKey = k; bestJson = v }
        }
        // alarm clock without its own melody setup: the "Spanish vibe" melody, rings 1 minute, then again every 10 minutes
        // until it is switched off (up to 100 times)
        if (bestKey.isEmpty() && id.startsWith("alm_")) return SoundCfg("builtin", "spanish_vibe", global.vol, 60, 100, 10, 0)
        return if (bestKey.isEmpty()) global else (parseCfg(bestJson, global) ?: global)
    }

    /** File uris referenced by any saved melody (used to delete copies nobody needs any more). */
    fun usedUris(ctx: Context): Set<String> {
        val out = HashSet<String>()
        prefs(ctx).getString("uri", "")?.let { if (it.isNotBlank()) out.add(it) }
        for ((_, v) in itemPrefs(ctx).all) {
            try { JSONObject(v as String).optString("uri", "").let { if (it.isNotBlank()) out.add(it) } } catch (e: Exception) {}
        }
        return out
    }

    private fun uriOf(ctx: Context, cfg: SoundCfg): Uri {
        if (cfg.kind == "builtin") {
            val res = BUILTIN[cfg.uri]
            return if (res != null) Uri.parse("android.resource://${ctx.packageName}/$res") else defaultUri(ctx)
        }
        return if (cfg.kind == "default" || cfg.uri.isBlank()) defaultUri(ctx) else Uri.parse(cfg.uri)
    }

    /** Raises the volume of [mp] from 0 to [target] over [sec] seconds (stops by itself once the player is released). */
    private fun fadeIn(mp: MediaPlayer, target: Float, sec: Int) {
        val t0 = SystemClock.uptimeMillis()
        val total = sec * 1000f
        val step = object : Runnable {
            override fun run() {
                val f = ((SystemClock.uptimeMillis() - t0) / total).coerceIn(0f, 1f)
                try { mp.setVolume(target * f, target * f) } catch (e: Exception) { return }
                if (f < 1f) handler.postDelayed(this, 100)
            }
        }
        step.run()
    }

    private fun start(ctx: Context, uri: Uri, vol: Float, loop: Boolean, fadeSec: Int): MediaPlayer? = try {
        MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            setDataSource(ctx, uri)
            setVolume(if (fadeSec > 0) 0f else vol, if (fadeSec > 0) 0f else vol)
            isLooping = loop
            prepare()
            start()
            if (fadeSec > 0) fadeIn(this, vol, fadeSec)
        }
    } catch (e: Exception) {
        null
    }

    /** Opens the melody of [cfg]; if it cannot be opened (file deleted, no access) the built-in beep is used. */
    fun openPlayer(ctx: Context, cfg: SoundCfg): MediaPlayer? {
        val vol = cfg.vol / 100f
        if (vol <= 0f) return null
        val loop = cfg.durSec > 0
        return start(ctx, uriOf(ctx, cfg), vol, loop, cfg.fadeSec) ?: start(ctx, defaultUri(ctx), vol, loop, cfg.fadeSec)
    }

    /**
     * Plays a melody: once (at most MAX_MS) when durSec is 0, otherwise looping for durSec seconds
     * (callers use this inside the receiver only for durSec <= 8; longer ones go to [SoundService]).
     * [onDone] is always called exactly once.
     */
    fun play(ctx: Context, cfg: SoundCfg, onDone: () -> Unit): MediaPlayer? {
        val mp = openPlayer(ctx, cfg)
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
        val limit = if (cfg.durSec > 0) cfg.durSec * 1000L else MAX_MS
        handler.postDelayed(stopper, limit)
        return mp
    }

    fun play(ctx: Context, onDone: () -> Unit): MediaPlayer? = play(ctx, globalCfg(ctx), onDone)

    /** "Test sound" button: stops a running preview and plays the settings melody (or [cfg]) again, at most 10 s. */
    fun preview(ctx: Context, cfg: SoundCfg? = null) {
        stopPreview()
        // the test plays 10 s at most, so a long fade is shortened to fit and can be heard
        val c = (cfg ?: globalCfg(ctx)).let { if (it.durSec > 10) it.copy(durSec = 10) else it }
            .let { if (it.fadeSec > 8) it.copy(fadeSec = 8) else it }
        previewPlayer = play(ctx.applicationContext, c) { handler.post { previewPlayer = null } }
    }

    fun stopPreview() {
        val mp = previewPlayer ?: return
        previewPlayer = null
        try { mp.stop() } catch (e: Exception) {}
        try { mp.release() } catch (e: Exception) {}
    }
}
