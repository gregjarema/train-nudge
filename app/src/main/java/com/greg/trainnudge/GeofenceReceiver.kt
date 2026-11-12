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
        // "home" -> Morning, "work" -> Evening
        val trips = event.triggeringGeofences.orEmpty().mapNotNull { Trip.fromFenceId(it.requestId) }.distinct()
        if (trips.isEmpty()) return
        val result = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                for (t in trips) {
                    try { Trips.trigger(app, t) } catch (e: Exception) { }
                }
            } finally {
                result.finish()
            }
        }.start()
    }
}
