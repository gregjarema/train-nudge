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
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

object Geo {
    const val TRAINS_URL = "https://round-paper-dece.greg-jarema.workers.dev/"
    const val RADIUS_M = 100f

    fun prefs(c: Context) = c.getSharedPreferences("home", Context.MODE_PRIVATE)

    fun homeSet(c: Context) = prefs(c).contains("lat")

    fun saveHome(c: Context, lat: Double, lng: Double) {
        prefs(c).edit().putString("lat", lat.toString()).putString("lng", lng.toString()).apply()
    }

    /** Saved home as (lat, lng), or null if not set. */
    fun home(c: Context): Pair<Double, Double>? {
        val p = prefs(c)
        val lat = p.getString("lat", null)?.toDoubleOrNull() ?: return null
        val lng = p.getString("lng", null)?.toDoubleOrNull() ?: return null
        return Pair(lat, lng)
    }

    fun formatCoords(lat: Double, lng: Double): String =
        String.format(Locale.US, "%.5f, %.5f", lat, lng)

    // --- Notification window (days + times, Perth time) ---
    // Days are java.util.Calendar.DAY_OF_WEEK ints (SUNDAY = 1 .. SATURDAY = 7).
    // Defaults reproduce the original behaviour: every day, 06:00 to 22:00.
    private const val DEFAULT_DAYS = "1,2,3,4,5,6,7"
    const val DEFAULT_START_MIN = 6 * 60
    const val DEFAULT_END_MIN = 22 * 60

    fun days(c: Context): Set<Int> =
        (prefs(c).getString("days", null) ?: DEFAULT_DAYS)
            .split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..7 }
            .toSet()

    fun saveDays(c: Context, days: Set<Int>) {
        prefs(c).edit().putString("days", days.sorted().joinToString(",")).apply()
    }

    fun startMin(c: Context): Int = prefs(c).getInt("startMin", DEFAULT_START_MIN)
    fun endMin(c: Context): Int = prefs(c).getInt("endMin", DEFAULT_END_MIN)
    fun saveStartMin(c: Context, min: Int) { prefs(c).edit().putInt("startMin", min).apply() }
    fun saveEndMin(c: Context, min: Int) { prefs(c).edit().putInt("endMin", min).apply() }

    fun formatTime(min: Int): String = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)

    /** True when now (Perth time) is inside the chosen days/times window. */
    fun inWindow(c: Context): Boolean {
        val now = Calendar.getInstance(TimeZone.getTimeZone("Australia/Perth"))
        val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val today = now.get(Calendar.DAY_OF_WEEK)
        val yesterday = if (today == Calendar.SUNDAY) Calendar.SATURDAY else today - 1
        val days = days(c)
        val start = startMin(c)
        val end = endMin(c)
        return if (start < end) {
            today in days && minute >= start && minute < end
        } else {
            // Overnight window, e.g. 22:00-02:00: the part after midnight belongs to yesterday.
            (today in days && minute >= start) || (yesterday in days && minute < end)
        }
    }

    /** e.g. "Mon-Fri 06:30-08:30" or "Every day 06:00-22:00". */
    fun describeWindow(c: Context): String {
        val d = days(c)
        val order = listOf(
            Calendar.MONDAY to "Mon", Calendar.TUESDAY to "Tue", Calendar.WEDNESDAY to "Wed",
            Calendar.THURSDAY to "Thu", Calendar.FRIDAY to "Fri", Calendar.SATURDAY to "Sat",
            Calendar.SUNDAY to "Sun"
        )
        val weekdays = setOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY)
        val dayText = when {
            d.isEmpty() -> "No days"
            d.size == 7 -> "Every day"
            d == weekdays -> "Mon\u2013Fri"
            d == setOf(Calendar.SATURDAY, Calendar.SUNDAY) -> "Sat\u2013Sun"
            else -> order.filter { it.first in d }.joinToString(" ") { it.second }
        }
        return "$dayText ${formatTime(startMin(c))}\u2013${formatTime(endMin(c))}"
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
