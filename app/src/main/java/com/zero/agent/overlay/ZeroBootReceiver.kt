package com.zero.agent.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

class ZeroBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val prefs = context.getSharedPreferences("zero_prefs", Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean("overlay_enabled", false)
            if (enabled && Settings.canDrawOverlays(context)) {
                ZeroFloatingService.start(context)
            }
        }
    }
}
