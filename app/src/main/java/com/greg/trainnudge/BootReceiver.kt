package com.greg.trainnudge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Geo.homeSet(context)) Geo.register(context.applicationContext)
    }
}
