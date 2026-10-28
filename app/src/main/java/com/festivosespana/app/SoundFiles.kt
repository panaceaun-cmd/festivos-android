package com.festivosespana.app

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * A melody picked from the phone, the SD card or Google Drive is copied into the app's own storage, so it still
 * plays when the original is offline, moved, or the permission to read it is gone.
 */
object SoundFiles {
    private const val MAX_BYTES = 25L * 1024 * 1024
    private const val KEEP_MS = 24L * 60 * 60 * 1000

    private fun dir(ctx: Context) = File(ctx.filesDir, "sounds").apply { mkdirs() }

    /** Returns the file:// uri of the copy, or null if it could not be read or is bigger than 25 MB. */
    fun importAudio(ctx: Context, src: Uri, name: String): String? {
        val ext = name.substringAfterLast('.', "").filter { it.isLetterOrDigit() }.take(5).ifEmpty { "audio" }
        val out = File(dir(ctx), "s${System.currentTimeMillis()}.$ext")
        try {
            val input = ctx.contentResolver.openInputStream(src) ?: return null
            var total = 0L
            input.use { ins ->
                out.outputStream().use { os ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) { out.delete(); return null }
                        os.write(buf, 0, n)
                    }
                }
            }
            if (total == 0L) { out.delete(); return null }
            return Uri.fromFile(out).toString()
        } catch (e: Exception) {
            out.delete()
            return null
        }
    }

    /** Deletes copies that no saved melody uses; files younger than a day stay (a form may still be open). */
    fun purgeOld(ctx: Context) {
        try {
            val used = ReminderSound.usedUris(ctx).mapNotNull { Uri.parse(it).path }.toSet()
            val now = System.currentTimeMillis()
            dir(ctx).listFiles()?.forEach { f ->
                if (f.absolutePath !in used && now - f.lastModified() > KEEP_MS) f.delete()
            }
        } catch (e: Exception) {}
    }
}
