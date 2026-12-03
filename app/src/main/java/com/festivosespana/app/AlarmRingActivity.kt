package com.festivosespana.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Pop-up shown when an alarm rings (also over the lock screen): switch off quickly or snooze 5 / 10 / 15 / 30 minutes. */
class AlarmRingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val nid = intent.getIntExtra("nid", 0)
        val id = intent.getStringExtra("customId") ?: ""
        val title = intent.getStringExtra("title") ?: ""
        val note = intent.getStringExtra("note") ?: ""
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun finishWith(snooze: Boolean, mins: Int) { NotifActionReceiver.handle(this, snooze, nid, id, title, note, mins); finish() }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#1b1b24")); setPadding(dp(24), dp(48), dp(24), dp(24))
        }
        root.addView(TextView(this).apply { text = "⏰"; textSize = 56f; gravity = Gravity.CENTER })
        root.addView(TextView(this).apply { text = title; textSize = 28f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(4)) })
        if (note.isNotBlank()) root.addView(TextView(this).apply { text = note; textSize = 18f; setTextColor(Color.parseColor("#cfcfd8")); gravity = Gravity.CENTER })
        root.addView(android.view.View(this), LinearLayout.LayoutParams(1, 0, 1f))
        fun btn(text: String, bg: String, fg: Int, size: Float, h: Int, onClick: () -> Unit) = Button(this).apply {
            this.text = text; textSize = size; isAllCaps = false; setTextColor(fg)
            background = GradientDrawable().apply { setColor(Color.parseColor(bg)); cornerRadius = dp(14).toFloat() }
            setOnClickListener { onClick() }
        }.also { root.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(h)).apply { topMargin = dp(10) }) }
        for (n in intArrayOf(5, 10, 15, 30)) btn(NotifActionReceiver.snoozeLabel(n), "#34344a", Color.WHITE, 18f, 56) { finishWith(true, n) }
        btn(NotifActionReceiver.offLabel(), "#e53935", Color.WHITE, 22f, 72) { finishWith(false, 0) }
        // draw above the system bars (the buttons must not hide under the navigation bar)
        root.setOnApplyWindowInsetsListener { v, ins ->
            @Suppress("DEPRECATION")
            v.setPadding(dp(24) + ins.systemWindowInsetLeft, dp(48) + ins.systemWindowInsetTop, dp(24) + ins.systemWindowInsetRight, dp(24) + ins.systemWindowInsetBottom)
            ins
        }
        setContentView(root)
    }
}
