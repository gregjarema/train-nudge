package com.greg.trainnudge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** After a reboot or an app update: re-register geofences, alarms, the widget and shortcuts. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        val result = goAsync()
        Thread {
            try {
                try { RouteStore.migrate(c) } catch (e: Exception) { }
                Routes.applyAll(c)
                try {
                    if (NextTrainWidget.hasWidgets(c)) WidgetWork.ensurePeriodic(c)
                } catch (e: Exception) { }
                Shortcuts.update(c)
            } catch (e: Exception) {
                // never crash
            } finally {
                result.finish()
            }
            // Fill in stop coordinates / travel times (network, can be slow), then re-sync.
            try { Routes.maintainAsync(c) { Routes.applyAll(c) } } catch (e: Exception) { }
        }.start()
    }
}
