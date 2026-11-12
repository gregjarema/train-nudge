package com.greg.trainnudge

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.app.Notification
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import java.net.HttpURLConnection
import java.net.URL

object Geo {
    const val TRAINS_URL = "https://round-paper-dece.greg-jarema.workers.dev/"
    const val RADIUS_M = 100f

    fun prefs(c: Context) = c.getSharedPreferences("home", Context.MODE_PRIVATE)

    fun homeSet(c: Context) = prefs(c).contains("lat")

    fun saveHome(c: Context, lat: Double, lng: Double) {
        prefs(c).edit().putString("lat", lat.toString()).putString("lng", lng.toString()).apply()
    }

    private fun pending(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, 0, Intent(c, GeofenceReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    )

    @SuppressLint("MissingPermission")
    fun register(c: Context, onDone: (String) -> Unit = {}) {
        val p = prefs(c)
        val lat = p.getString("lat", null)?.toDoubleOrNull()
        val lng = p.getString("lng", null)?.toDoubleOrNull()
        if (lat == null || lng == null) { onDone("No home location saved"); return }
        if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            onDone("Location permission missing"); return
        }
        val geofence = Geofence.Builder()
            .setRequestId("home")
            .setCircularRegion(lat, lng, RADIUS_M)
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
            .build()
        val request = GeofencingRequest.Builder()
            .setInitialTrigger(0)
            .addGeofence(geofence)
            .build()
        val client = LocationServices.getGeofencingClient(c)
        client.removeGeofences(pending(c)).addOnCompleteListener {
            client.addGeofences(request, pending(c))
                .addOnSuccessListener { onDone("Geofence active") }
                .addOnFailureListener { onDone("Geofence failed: ${it.message}") }
        }
    }

    /** Blocking. Call from a background thread. */
    fun fetchAndNotify(c: Context) {
        val text = try {
            val conn = URL(TRAINS_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.inputStream.bufferedReader().use { it.readText() }.trim()
        } catch (e: Exception) {
            "Couldn't get train times"
        }
        notify(c, text)
    }

    private fun notify(c: Context, text: String) {
        if (c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("trains", "Train times", NotificationManager.IMPORTANCE_HIGH)
        )
        val n = Notification.Builder(c, "trains")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Train to Perth")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        nm.notify(1, n)
    }
}
