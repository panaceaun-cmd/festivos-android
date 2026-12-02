package com.festivosespana.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller

/** Result of the PackageInstaller session: asks the user to confirm when Android requires it. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1) == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION")
            val i = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
            if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); try { ctx.startActivity(i) } catch (e: Exception) {} }
        }
    }
}
