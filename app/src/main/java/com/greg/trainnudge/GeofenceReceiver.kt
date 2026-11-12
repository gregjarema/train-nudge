package com.greg.trainnudge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import java.util.Calendar
import java.util.TimeZone

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError() || event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_EXIT) return
        val hour = Calendar.getInstance(TimeZone.getTimeZone("Australia/Perth")).get(Calendar.HOUR_OF_DAY)
        if (hour < 6 || hour >= 22) return
        val result = goAsync()
        Thread {
            try { Geo.fetchAndNotify(context.applicationContext) } finally { result.finish() }
        }.start()
    }
}
