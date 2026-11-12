package com.greg.trainnudge

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

object Geo {
    const val TRAINS_URL = "https://round-paper-dece.greg-jarema.workers.dev/"
    const val RADIUS_M = 100f
    /** How close to home/work you must be when Wi-Fi drops for it to count as leaving. */
    const val WIFI_RADIUS_M = 300f

    val PERTH: TimeZone = TimeZone.getTimeZone("Australia/Perth")

    fun formatCoords(lat: Double, lng: Double): String =
        String.format(Locale.US, "%.5f, %.5f", lat, lng)

    fun formatTime(min: Int): String = String.format(Locale.US, "%02d:%02d", min / 60, min % 60)

    /**
     * True when [nowMs] (Perth time) is inside the days/times window.
     * Days are java.util.Calendar.DAY_OF_WEEK ints (SUNDAY = 1 .. SATURDAY = 7).
     * A window whose end is not after its start runs overnight.
     */
    fun inWindow(days: Set<Int>, start: Int, end: Int, nowMs: Long): Boolean {
        val now = Calendar.getInstance(PERTH)
        now.timeInMillis = nowMs
        val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val today = now.get(Calendar.DAY_OF_WEEK)
        val yesterday = if (today == Calendar.SUNDAY) Calendar.SATURDAY else today - 1
        return if (start < end) {
            today in days && minute >= start && minute < end
        } else {
            // Overnight window, e.g. 22:00-02:00: the part after midnight belongs to yesterday.
            (today in days && minute >= start) || (yesterday in days && minute < end)
        }
    }

    /** Start and end times (ms) of every window occurrence from yesterday to ~a week ahead. */
    fun windowTimes(r: Route, nowMs: Long): List<Pair<Long, Long>> = windowTimes(r.days, r.startMin, r.endMin, nowMs)

    fun windowTimes(days: Set<Int>, startMin: Int, endMin: Int, nowMs: Long): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        val cal = Calendar.getInstance(PERTH)
        cal.timeInMillis = nowMs
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        cal.add(Calendar.DAY_OF_YEAR, -1)
        for (i in 0 until 9) {
            if (cal.get(Calendar.DAY_OF_WEEK) in days) {
                val midnight = cal.timeInMillis
                val s = midnight + startMin * 60_000L
                val e = if (endMin > startMin) endMin else endMin + 1440
                out.add(Pair(s, midnight + e * 60_000L))
            }
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return out
    }

    /** Next time (ms) after [nowMs] that this route's window starts, or null. */
    fun nextStart(r: Route, nowMs: Long): Long? =
        windowTimes(r, nowMs).map { it.first }.filter { it > nowMs }.minOrNull()

    /** e.g. "Mon–Fri 06:30–08:30" or "Every day 06:00–22:00". */
    fun describeWindow(days: Set<Int>, start: Int, end: Int): String {
        val order = listOf(
            Calendar.MONDAY to "Mon", Calendar.TUESDAY to "Tue", Calendar.WEDNESDAY to "Wed",
            Calendar.THURSDAY to "Thu", Calendar.FRIDAY to "Fri", Calendar.SATURDAY to "Sat",
            Calendar.SUNDAY to "Sun"
        )
        val weekdays = setOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY)
        val dayText = when {
            days.isEmpty() -> "No days"
            days.size == 7 -> "Every day"
            days == weekdays -> "Mon–Fri"
            days == setOf(Calendar.SATURDAY, Calendar.SUNDAY) -> "Sat–Sun"
            else -> order.filter { it.first in days }.joinToString(" ") { it.second }
        }
        return "$dayText ${formatTime(start)}–${formatTime(end)}"
    }

    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Float {
        val out = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, out)
        return out[0]
    }

    fun hasFine(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasAnyLocation(c: Context) = hasFine(c) ||
        c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun pending(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, 0, Intent(c, GeofenceReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    )

    /** (Re)register a 100 m EXIT geofence (requestId = route id) at every route's place. */
    @SuppressLint("MissingPermission")
    fun registerAll(c: Context, onDone: (String) -> Unit = {}) {
        try {
            if (!hasFine(c)) { onDone("Location permission missing"); return }
            val fences = RouteStore.loadAll(c).filter { it.hasPlace && it.enabled && it.usesGeofence }.take(90).map { r ->
                Geofence.Builder()
                    .setRequestId(r.id)
                    .setCircularRegion(r.placeLat!!, r.placeLng!!, RADIUS_M)
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
                    .build()
            }
            val client = LocationServices.getGeofencingClient(c)
            client.removeGeofences(pending(c)).addOnCompleteListener {
                if (fences.isEmpty()) { onDone("No places set yet"); return@addOnCompleteListener }
                val request = GeofencingRequest.Builder()
                    .setInitialTrigger(0)
                    .addGeofences(fences)
                    .build()
                try {
                    client.addGeofences(request, pending(c))
                        .addOnSuccessListener { onDone("Geofence active") }
                        .addOnFailureListener { onDone("Geofence failed: ${it.message}") }
                } catch (e: Exception) {
                    onDone("Geofence failed: ${e.message}")
                }
            }
        } catch (e: Exception) {
            onDone("Geofence failed: ${e.message}")
        }
    }

    /** Blocking quick location fix. Call from a background thread. Null if unavailable. */
    @SuppressLint("MissingPermission")
    fun quickLocation(c: Context): Location? {
        if (!hasAnyLocation(c)) return null
        return try {
            val client = LocationServices.getFusedLocationProviderClient(c)
            val current: Location? = try {
                Tasks.await(
                    client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, CancellationTokenSource().token),
                    20, TimeUnit.SECONDS
                )
            } catch (e: Exception) {
                null
            }
            current ?: try {
                Tasks.await(client.lastLocation, 5, TimeUnit.SECONDS)
            } catch (e: Exception) {
                null
            }
        } catch (e: Exception) {
            null
        }
    }
}
