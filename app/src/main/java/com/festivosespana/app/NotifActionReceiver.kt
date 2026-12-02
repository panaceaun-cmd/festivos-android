package com.festivosespana.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

/** Buttons of a reminder notification: "Snooze 10 min" re-arms the same reminder, "Done" just closes it and stops the sound. */
class NotifActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        handle(context, intent.action == ACTION_SNOOZE, intent.getIntExtra("nid", 0), intent.getStringExtra("customId") ?: "",
            intent.getStringExtra("title") ?: "", intent.getStringExtra("note") ?: "", intent.getIntExtra("mins", 10))
    }

    companion object {
        /** Closes the notification and the sound; with snooze = true re-arms the same reminder in `mins` minutes. Also used by the alarm pop-up. */
        fun handle(context: Context, snooze: Boolean, nid: Int, raw: String, title: String, note: String, mins: Int) {
            val app = context.applicationContext
            NotificationManagerCompat.from(app).cancel(nid)
            ReminderRepeat.cancelAll(app)                    // no more "remind again" repeats
            try { SoundService.stop(app) } catch (e: Exception) {}
            if (!snooze) return
            // the id keeps its "~q" (silent) ending, so a snoozed silent reminder stays silent
            val silent = raw.endsWith("~q")
            val base = raw.removeSuffix("~q").ifEmpty { "snooze_$nid" }
            val id = (if (base.contains("~snz")) base else base + "~snz") + (if (silent) "~q" else "")
            NotificationScheduler.scheduleAt(app, id, title, note, System.currentTimeMillis() + mins * 60_000L)
        }

        /** Language code of the phone; old Java codes are mapped to the ones used in the tables (Hebrew, Indonesian, Norwegian, Filipino). */
        fun phoneLang(): String = when (val l = java.util.Locale.getDefault().language) { "iw" -> "he"; "in" -> "id"; "no" -> "nb"; "fil" -> "tl"; else -> l }

        /** "Turn off" (alarm clock) in the language of the phone. */
        fun offLabel(): String = when (phoneLang()) {
            "ar" -> "إيقاف"
            "az" -> "Söndür"
            "bg" -> "Изключи"
            "bn" -> "বন্ধ করুন"
            "ca" -> "Atura"
            "cs" -> "Vypnout"
            "da" -> "Sluk"
            "de" -> "Ausschalten"
            "el" -> "Απενεργοποίηση"
            "es" -> "Apagar"
            "et" -> "Lülita välja"
            "eu" -> "Itzali"
            "fa" -> "خاموش کردن"
            "fi" -> "Sammuta"
            "fr" -> "Éteindre"
            "gl" -> "Apagar"
            "he" -> "כבה"
            "hi" -> "बंद करें"
            "hr" -> "Isključi"
            "hu" -> "Kikapcsolás"
            "hy" -> "Անջատել"
            "id" -> "Matikan"
            "it" -> "Spegni"
            "ja" -> "オフにする"
            "ka" -> "გამორთვა"
            "ko" -> "끄기"
            "lt" -> "Išjungti"
            "lv" -> "Izslēgt"
            "ms" -> "Matikan"
            "nb" -> "Slå av"
            "nl" -> "Uitzetten"
            "pa" -> "ਬੰਦ ਕਰੋ"
            "pl" -> "Wyłącz"
            "pt" -> "Desligar"
            "ro" -> "Oprește"
            "ru" -> "Выключить"
            "sk" -> "Vypnúť"
            "sl" -> "Izklopi"
            "sq" -> "Fik"
            "sr" -> "Искључи"
            "sv" -> "Stäng av"
            "sw" -> "Zima"
            "th" -> "ปิด"
            "tl" -> "I-off"
            "tr" -> "Kapat"
            "uk" -> "Вимкнути"
            "ur" -> "بند کریں"
            "vi" -> "Tắt"
            "zh" -> "关闭"
            else -> "Turn off"
        }

        /** "Snooze N min" in the language of the phone. */
        fun snoozeLabel(n: Int): String = (when (phoneLang()) {
            "ar" -> "تأجيل {n} دقيقة"
            "az" -> "{n} dəq təxirə sal"
            "bg" -> "Отложи с {n} мин"
            "bn" -> "{n} মিনিট স্নুজ করুন"
            "ca" -> "Posposa {n} min"
            "cs" -> "Odložit o {n} min"
            "da" -> "Udsæt {n} min"
            "de" -> "{n} Min. schlummern"
            "el" -> "Αναβολή {n} λεπτά"
            "es" -> "Posponer {n} min"
            "et" -> "Lükka {n} min edasi"
            "eu" -> "Atzeratu {n} min"
            "fa" -> "به تعویق {n} دقیقه"
            "fi" -> "Torkku {n} min"
            "fr" -> "Reporter de {n} min"
            "gl" -> "Aprazar {n} min"
            "he" -> "דחה ב-{n} דקות"
            "hi" -> "{n} मिनट के लिए टालें"
            "hr" -> "Odgodi {n} min"
            "hu" -> "Szundi {n} perc"
            "hy" -> "Հետաձգել {n} րոպեով"
            "id" -> "Tunda {n} menit"
            "it" -> "Posticipa di {n} min"
            "ja" -> "{n}分後に再通知"
            "ka" -> "გადადება {n} წთ-ით"
            "ko" -> "{n}분 후 다시 알림"
            "lt" -> "Atidėti {n} min."
            "lv" -> "Atlikt par {n} min"
            "ms" -> "Tunda {n} min"
            "nb" -> "Utsett {n} min"
            "nl" -> "Snooze {n} min"
            "pa" -> "{n} ਮਿੰਟ ਲਈ ਟਾਲੋ"
            "pl" -> "Drzemka {n} min"
            "pt" -> "Adiar {n} min"
            "ro" -> "Amână {n} min"
            "ru" -> "Отложить на {n} мин"
            "sk" -> "Odložiť o {n} min"
            "sl" -> "Odloži za {n} min"
            "sq" -> "Shtyje {n} min"
            "sr" -> "Одложи за {n} мин"
            "sv" -> "Slumra {n} min"
            "sw" -> "Ahirisha dakika {n}"
            "th" -> "เลื่อนปลุก {n} นาที"
            "tl" -> "I-snooze ng {n} min"
            "tr" -> "{n} dk ertele"
            "uk" -> "Відкласти на {n} хв"
            "ur" -> "{n} منٹ کے لیے مؤخر کریں"
            "vi" -> "Báo lại sau {n} phút"
            "zh" -> "推迟 {n} 分钟"
            else -> "Snooze {n} min"
        }).replace("{n}", n.toString())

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
