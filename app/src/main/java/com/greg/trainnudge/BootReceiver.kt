package com.greg.trainnudge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        TripStore.migrate(c)
        Geo.registerAll(c)
        Alarms.scheduleAll(c)
        Alarms.syncService(c)
        try {
            if (NextTrainWidget.hasWidgets(c)) WidgetWork.ensurePeriodic(c)
            NextTrainWidget.updateAll(c)
        } catch (e: Exception) { }
    }
}
