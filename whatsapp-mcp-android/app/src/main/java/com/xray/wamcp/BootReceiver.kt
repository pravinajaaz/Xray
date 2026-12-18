package com.xray.wamcp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts the server after a reboot or app update if it was on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs(context).serverEnabled) {
            try { McpService.start(context) } catch (_: Exception) {}
        }
    }
}
