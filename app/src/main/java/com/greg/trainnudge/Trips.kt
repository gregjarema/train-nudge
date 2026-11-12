package com.greg.trainnudge

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

object Trips {
    private const val DEDUPE_MS = 20 * 60_000L
    private const val REFRESH_FOR_MS = 12 * 60_000L
    const val MAX_REFRESHES = 6
    private val lock = Any()

    /**
     * The one entry point for both triggers (geofence EXIT and Wi-Fi drop).
     * Blocking: call from a background thread.
     * [force] = true skips the enabled / window / dedupe checks (test notification).
     */
    fun trigger(c: Context, trip: Trip, force: Boolean = false) {
        val app = c.applicationContext
        val cfg = TripStore.load(app, trip)
        val now = System.currentTimeMillis()
        if (!force) {
            synchronized(lock) {
                if (!cfg.enabled || !cfg.inWindow(now)) return
                if (now - TripStore.lastTrigger(app, trip) < DEDUPE_MS) return
                TripStore.setLastTrigger(app, trip, now)
            }
        }
        val board = Trains.fetch(app, trip)
        val chosen = Notifier.postTrip(app, trip, board, cfg.walkMin, refresh = false)
        try { NextTrainWidget.updateAll(app) } catch (e: Exception) { }
        scheduleRefresh(app, trip, 1, now + REFRESH_FOR_MS, chosen, ExistingWorkPolicy.REPLACE)
    }

    fun scheduleRefresh(c: Context, trip: Trip, n: Int, until: Long, chosenDue: Long, policy: ExistingWorkPolicy) {
        try {
            val req = OneTimeWorkRequestBuilder<RefreshWorker>()
                .setInitialDelay(2, TimeUnit.MINUTES)
                .setInputData(workDataOf("trip" to trip.key, "n" to n, "until" to until, "chosen" to chosenDue))
                .build()
            WorkManager.getInstance(c).enqueueUniqueWork("refresh_${trip.key}", policy, req)
        } catch (e: Exception) {
            // ignore
        }
    }

    /**
     * The trip that matters right now: the one whose window is active, else the one whose
     * window starts soonest, else Morning.
     */
    fun relevant(c: Context, nowMs: Long = System.currentTimeMillis()): Trip {
        val all = TripStore.loadAll(c).filter { it.enabled }
        all.firstOrNull { it.inWindow(nowMs) }?.let { return it.trip }
        val next = all.mapNotNull { cfg -> Geo.nextStart(cfg, nowMs)?.let { Pair(cfg.trip, it) } }
            .minByOrNull { it.second }
        return next?.first ?: Trip.MORNING
    }

    /** Trips that should be watched by the leave-detection service right now. */
    fun active(c: Context, nowMs: Long = System.currentTimeMillis()): List<TripConfig> =
        TripStore.loadAll(c).filter { it.enabled && it.hasPlace && it.inWindow(nowMs) }
}

/** Re-fetches and updates a trip's live notification every 2 minutes for up to 12 minutes. */
class RefreshWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        try {
            val c = applicationContext
            val trip = Trip.fromKey(inputData.getString("trip")) ?: return Result.success()
            val n = inputData.getInt("n", 1)
            val until = inputData.getLong("until", 0L)
            // Stop if the user swiped the notification away.
            if (!Notifier.isShowing(c, trip.notifId)) return Result.success()
            val cfg = TripStore.load(c, trip)
            val board = Trains.fetch(c, trip)
            val chosen = Notifier.postTrip(c, trip, board, cfg.walkMin, refresh = true)
            try { NextTrainWidget.updateAll(c) } catch (e: Exception) { }
            val now = System.currentTimeMillis()
            if (n < Trips.MAX_REFRESHES && now < until && chosen > now) {
                Trips.scheduleRefresh(c, trip, n + 1, until, chosen, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }
        } catch (e: Exception) {
            // never crash
        }
        return Result.success()
    }
}

/** Keeps the widget's cached departures fresh near trip windows. */
class WidgetRefreshWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        try {
            val c = applicationContext
            val now = System.currentTimeMillis()
            for (cfg in TripStore.loadAll(c)) {
                if (!cfg.enabled || !cfg.nearWindow(now)) continue
                if (now - TripStore.cacheAt(c, cfg.trip) < WidgetWork.STALE_MS) continue
                Trains.fetch(c, cfg.trip)
            }
            NextTrainWidget.updateAll(c)
        } catch (e: Exception) {
            // never crash
        }
        return Result.success()
    }
}

object WidgetWork {
    const val STALE_MS = 10 * 60_000L
    private const val PERIODIC = "widget_refresh"
    private const val ONCE = "widget_fetch"

    private fun netConstraint() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun ensurePeriodic(c: Context) {
        try {
            val req = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(15, TimeUnit.MINUTES)
                .setConstraints(netConstraint())
                .build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        } catch (e: Exception) { }
    }

    fun fetchSoon(c: Context) {
        try {
            val req = OneTimeWorkRequestBuilder<WidgetRefreshWorker>()
                .setConstraints(netConstraint())
                .build()
            WorkManager.getInstance(c).enqueueUniqueWork(ONCE, ExistingWorkPolicy.KEEP, req)
        } catch (e: Exception) { }
    }

    fun cancel(c: Context) {
        try {
            WorkManager.getInstance(c).cancelUniqueWork(PERIODIC)
            WorkManager.getInstance(c).cancelUniqueWork(ONCE)
        } catch (e: Exception) { }
    }
}
