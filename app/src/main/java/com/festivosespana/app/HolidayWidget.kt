package com.festivosespana.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Home-screen widget "next holiday". The page stores a list of the coming holidays (already named in the user's language)
 * with the words for "today / tomorrow / in N days"; the widget picks the first one that is not past, so it stays right
 * for days even if the app is not opened.
 */
class HolidayWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) { for (id in ids) draw(ctx, mgr, id) }
    override fun onReceive(ctx: Context, intent: Intent) { super.onReceive(ctx, intent) }

    companion object {
        private const val PREFS = "widget_store"
        private val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

        fun save(ctx: Context, json: String) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("data", json).apply()
            updateAll(ctx)
        }

        fun updateAll(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            for (id in mgr.getAppWidgetIds(ComponentName(ctx, HolidayWidget::class.java))) draw(ctx, mgr, id)
        }

        private fun draw(ctx: Context, mgr: AppWidgetManager, id: Int) {
            val v = RemoteViews(ctx.packageName, R.layout.widget_holiday)
            var title = "Súper Calendario Español"; var l1 = ""; var l2 = ""
            try {
                val j = JSONObject(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("data", "{}") ?: "{}")
                title = j.optString("title", title)
                val items = j.optJSONArray("items")
                val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                if (items != null) for (i in 0 until items.length()) {
                    val it = items.getJSONObject(i)
                    val t = fmt.parse(it.getString("d"))?.time ?: continue
                    if (t < today) continue
                    val days = Math.round((t - today) / 86400000.0).toInt()
                    l1 = it.getString("n")
                    l2 = it.optString("f", it.getString("d")) + " · " + when (days) {
                        0 -> j.optString("today", "0")
                        1 -> j.optString("tomorrow", "1")
                        else -> j.optString("in", "%d").replace("{n}", days.toString())
                    }
                    break
                }
            } catch (e: Exception) {}
            v.setTextViewText(R.id.wTitle, title); v.setTextViewText(R.id.wName, l1); v.setTextViewText(R.id.wWhen, l2)
            val open = PendingIntent.getActivity(ctx, 7, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            v.setOnClickPendingIntent(R.id.wRoot, open)
            mgr.updateAppWidget(id, v)
        }
    }
}
