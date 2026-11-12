package com.greg.trainnudge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError() || event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_EXIT) return
        if (!Geo.inWindow(context)) return
        val result = goAsync()
        Thread {
            try { Geo.fetchAndNotify(context.applicationContext) } finally { result.finish() }
        }.start()
    }
}
