package com.festivosespana.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Fires at 00:00: takes a step-counter reading that closes the day, then arms the next midnight. */
class StepReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val boundary = intent.getLongExtra("boundary", 0L)
        StepCounter.scheduleMidnight(context)
        StepCounter.scheduleTick(context)
        val pending = goAsync()
        try {
            StepCounter.sample(context, boundary) { pending.finish() }
        } catch (e: Exception) {
            pending.finish()
        }
    }
}
