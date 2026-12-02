package com.homedroid.cubebridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs(context).autostart) {
            context.startForegroundService(Intent(context, BridgeService::class.java))
        }
    }
}
