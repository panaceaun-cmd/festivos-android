package com.festivosespana.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

/** Buttons of a reminder notification: "Snooze 10 min" re-arms the same reminder, "Done" just closes it and stops the sound. */
class NotifActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        NotificationManagerCompat.from(app).cancel(intent.getIntExtra("nid", 0))
        ReminderRepeat.cancelAll(app)                    // no more "remind again" repeats
        try { SoundService.stop(app) } catch (e: Exception) {}
        if (intent.action != ACTION_SNOOZE) return
        val raw = intent.getStringExtra("customId") ?: ""
        val title = intent.getStringExtra("title") ?: ""
        val note = intent.getStringExtra("note") ?: ""
        val nid = intent.getIntExtra("nid", 0)
        // the id keeps its "~q" (silent) ending, so a snoozed silent reminder stays silent
        val silent = raw.endsWith("~q")
        val base = raw.removeSuffix("~q").ifEmpty { "snooze_$nid" }
        val id = (if (base.contains("~snz")) base else base + "~snz") + (if (silent) "~q" else "")
        NotificationScheduler.scheduleAt(app, id, title, note, System.currentTimeMillis() + 10 * 60_000L)
    }

    companion object {
        const val ACTION_SNOOZE = "com.festivosespana.app.SNOOZE"
        const val ACTION_DONE = "com.festivosespana.app.DONE"

        /** Button texts in the language of the phone (50 languages; the notification itself is built natively). */
        fun labels(): Pair<String, String> = when (java.util.Locale.getDefault().language) {
            "ar" -> "غفوة 10 د" to "تم"
            "az" -> "10 dəq təxirə sal" to "Hazırdır"
            "bg" -> "Отложи 10 мин" to "Готово"
            "bn" -> "১০ মিনিট স্নুজ" to "সম্পন্ন"
            "ca" -> "Posposa 10 min" to "Fet"
            "cs" -> "Odložit 10 min" to "Hotovo"
            "da" -> "Udsæt 10 min" to "Færdig"
            "de" -> "10 Min. später" to "Erledigt"
            "el" -> "Αναβολή 10 λ" to "Τέλος"
            "en" -> "Snooze 10 min" to "Done"
            "es" -> "Posponer 10 min" to "Hecho"
            "et" -> "Edasta 10 min" to "Valmis"
            "eu" -> "Atzeratu 10 min" to "Eginda"
            "fa" -> "۱۰ دقیقه بعد" to "انجام شد"
            "fi" -> "Torkku 10 min" to "Valmis"
            "fr" -> "Reporter 10 min" to "Terminé"
            "gl" -> "Pospor 10 min" to "Feito"
            "he", "iw" -> "נודניק 10 דק׳" to "בוצע"
            "hi" -> "10 मिनट बाद" to "हो गया"
            "hr" -> "Odgodi 10 min" to "Gotovo"
            "hu" -> "Késleltet 10 p" to "Kész"
            "hy" -> "Հետաձգել 10 ր" to "Պատրաստ է"
            "id", "in" -> "Tunda 10 mnt" to "Selesai"
            "it" -> "Posticipa 10 min" to "Fatto"
            "ja" -> "10分後に再通知" to "完了"
            "ka" -> "გადადება 10 წთ" to "მზადაა"
            "ko" -> "10분 후 알림" to "완료"
            "lt" -> "Atidėti 10 min." to "Atlikta"
            "lv" -> "Atlikt 10 min" to "Gatavs"
            "ms" -> "Tunda 10 min" to "Selesai"
            "nb", "no", "nn" -> "Utsett 10 min" to "Ferdig"
            "nl" -> "Snooze 10 min" to "Klaar"
            "pa" -> "10 ਮਿੰਟ ਮੁਲਤਵੀ" to "ਹੋ ਗਿਆ"
            "pl" -> "Drzemka 10 min" to "Gotowe"
            "pt" -> "Adiar 10 min" to "Concluído"
            "ro" -> "Amână 10 min" to "Gata"
            "ru" -> "Отложить 10 мин" to "Готово"
            "sk" -> "Odložiť 10 min" to "Hotovo"
            "sl" -> "Odloži 10 min" to "Opravljeno"
            "sq" -> "Shtyje 10 min" to "U krye"
            "sr" -> "Одложи 10 мин" to "Готово"
            "sv" -> "Snooza 10 min" to "Klar"
            "sw" -> "Ahirisha dak 10" to "Imekamilika"
            "th" -> "เลื่อน 10 นาที" to "เสร็จแล้ว"
            "tl", "fil" -> "Ipagpaliban 10 min" to "Tapos na"
            "tr" -> "10 dk ertele" to "Tamam"
            "uk" -> "Відкласти 10 хв" to "Готово"
            "ur" -> "10 منٹ بعد" to "مکمل"
            "vi" -> "Hoãn 10 phút" to "Xong"
            "zh" -> "推迟10分钟" to "完成"
            else -> "Snooze 10 min" to "Done"
        }
    }
}
