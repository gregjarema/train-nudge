package com.greg.trainnudge

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Starts the leave-detection service at the start of each route window and stops it at the end,
 * using one exact alarm for the next window boundary.
 */
object Alarms {
    const val ACTION_BOUNDARY = "com.greg.trainnudge.WINDOW_BOUNDARY"

    private fun pending(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, 100,
        Intent(c, AlarmReceiver::class.java).setAction(ACTION_BOUNDARY),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Next start or end of any enabled route window (with a place and stop set), or null. */
    fun nextBoundary(c: Context, nowMs: Long): Long? =
        RouteStore.loadAll(c)
            .filter { it.enabled && it.hasPlace && it.hasStop && it.days.isNotEmpty() }
            .flatMap { r -> Geo.windowTimes(r, nowMs).flatMap { listOf(it.first, it.second) } }
            .filter { it > nowMs }
            .minOrNull()

    fun canExact(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return try {
            c.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() ?: false
        } catch (e: Exception) {
            false
        }
    }

    fun scheduleAll(c: Context) {
        try {
            val am = c.getSystemService(AlarmManager::class.java) ?: return
            val pi = pending(c)
            am.cancel(pi)
            val next = nextBoundary(c, System.currentTimeMillis()) ?: return
            val at = next + 2_000L
            if (canExact(c)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: Exception) {
            // degrade to geofence-only
        }
    }

    /** Start the watch service if any window is active now, otherwise stop it. */
    fun syncService(c: Context) {
        val intent = Intent(c, WatchService::class.java)
        try {
            if (Routes.active(c).isNotEmpty()) c.startForegroundService(intent) else c.stopService(intent)
        } catch (e: Exception) {
            // e.g. ForegroundServiceStartNotAllowedException: geofence still works
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        Alarms.syncService(c)
        Alarms.scheduleAll(c)
        try { NextTrainWidget.updateAll(c) } catch (e: Exception) { }
    }
}
