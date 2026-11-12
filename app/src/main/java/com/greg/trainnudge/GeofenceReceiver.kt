package com.greg.trainnudge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = try { GeofencingEvent.fromIntent(intent) } catch (e: Exception) { null } ?: return
        if (event.hasError() || event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_EXIT) return
        // requestId = route id
        val ids = try {
            event.triggeringGeofences.orEmpty().map { it.requestId }.distinct()
        } catch (e: Exception) {
            emptyList()
        }
        if (ids.isEmpty()) return
        val result = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                for (id in ids) {
                    try { Routes.trigger(app, id) } catch (e: Exception) { }
                }
            } finally {
                result.finish()
            }
        }.start()
    }
}
