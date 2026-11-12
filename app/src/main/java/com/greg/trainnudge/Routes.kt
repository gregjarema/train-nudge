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

object Routes {
    private const val DEDUPE_MS = 20 * 60_000L
    private const val REFRESH_FOR_MS = 12 * 60_000L
    const val MAX_REFRESHES = 6
    private val lock = Any()
    private val maintainLock = Any()

    /**
     * The one entry point for both triggers (geofence EXIT and Wi-Fi drop).
     * Blocking: call from a background thread.
     * [force] = true skips the enabled / window / dedupe checks (test notification).
     */
    fun trigger(c: Context, routeId: String, force: Boolean = false) {
        val app = c.applicationContext
        val route = RouteStore.load(app, routeId) ?: return
        val now = System.currentTimeMillis()
        if (!force && (!route.enabled || !route.hasStop || !route.inWindow(now))) return
        val members: List<Route> = synchronized(lock) {
            if (!force && now - RouteStore.lastTrigger(app, route.id) < DEDUPE_MS) {
                emptyList()
            } else {
                val g = group(app, route, now, force)
                // Dedupe per group: the other routes' geofences for the same place won't fire again.
                if (!force) g.forEach { RouteStore.setLastTrigger(app, it.id, now) }
                g
            }
        }
        if (members.isEmpty()) return
        val items = members.map { Pair(it, Trains.fetch(app, it)) }
        val chosen = Notifier.postGroup(app, items, refresh = false)
        try { NextTrainWidget.updateAll(app) } catch (e: Exception) { }
        scheduleRefresh(app, members.map { it.id }, 1, now + REFRESH_FOR_MS, chosen, ExistingWorkPolicy.REPLACE)
    }

    /** Routes within this distance of each other's place count as leaving from the same place. */
    private const val SAME_PLACE_M = 150f

    /**
     * Routes that fire together with [lead]: enabled routes (in list order) whose place is within
     * 150 m of [lead]'s place and whose window is active ([force]: ignore the window).
     */
    fun group(c: Context, lead: Route, nowMs: Long, force: Boolean = false): List<Route> {
        val lat = lead.placeLat ?: return listOf(lead)
        val lng = lead.placeLng ?: return listOf(lead)
        val out = RouteStore.loadAll(c).filter { r ->
            if (r.id == lead.id) return@filter true
            val rLat = r.placeLat ?: return@filter false
            val rLng = r.placeLng ?: return@filter false
            r.enabled && r.hasStop && (force || r.inWindow(nowMs)) &&
                Geo.distanceM(lat, lng, rLat, rLng) <= SAME_PLACE_M
        }
        return if (out.isEmpty()) listOf(lead) else out
    }

    /** Refresh work for a group is keyed by its first route (the notification id owner). */
    fun scheduleRefresh(c: Context, ids: List<String>, n: Int, until: Long, chosenDue: Long, policy: ExistingWorkPolicy) {
        val leadId = ids.firstOrNull() ?: return
        try {
            val req = OneTimeWorkRequestBuilder<RefreshWorker>()
                .setInitialDelay(2, TimeUnit.MINUTES)
                .setInputData(
                    workDataOf(
                        "route" to leadId, "members" to ids.joinToString(","),
                        "n" to n, "until" to until, "chosen" to chosenDue
                    )
                )
                .build()
            WorkManager.getInstance(c).enqueueUniqueWork("refresh_$leadId", policy, req)
        } catch (e: Exception) {
            // ignore
        }
    }

    /**
     * The route that matters right now: one whose window is active, else the one whose window
     * starts soonest, else the first enabled route, else the first route. Null if there are none.
     */
    fun relevant(c: Context, nowMs: Long = System.currentTimeMillis()): Route? {
        val all = RouteStore.loadAll(c)
        val on = all.filter { it.enabled && it.hasStop }
        on.firstOrNull { it.inWindow(nowMs) }?.let { return it }
        val next = on.mapNotNull { r -> Geo.nextStart(r, nowMs)?.let { Pair(r, it) } }.minByOrNull { it.second }
        return next?.first ?: on.firstOrNull() ?: all.firstOrNull()
    }

    /** Routes that should be watched by the leave-detection service right now. */
    fun active(c: Context, nowMs: Long = System.currentTimeMillis()): List<Route> =
        RouteStore.loadAll(c).filter { it.enabled && it.hasPlace && it.hasStop && it.inWindow(nowMs) }

    /** Re-sync geofences, alarms, the watch service and the widget after any change. Main thread OK. */
    fun applyAll(c: Context) {
        val app = c.applicationContext
        try { Geo.registerAll(app) } catch (e: Exception) { }
        Alarms.scheduleAll(app)
        Alarms.syncService(app)
        try { NextTrainWidget.updateAll(app) } catch (e: Exception) { }
    }

    /** Remove everything that belongs to a deleted route. */
    fun cleanUp(c: Context, r: Route) {
        val app = c.applicationContext
        try {
            app.getSystemService(android.app.NotificationManager::class.java)?.cancel(r.notifId)
        } catch (e: Exception) { }
        try { WorkManager.getInstance(app).cancelUniqueWork("refresh_${r.id}") } catch (e: Exception) { }
    }

    /**
     * Background housekeeping (blocking, network): fill in stop coordinates from the bundled list
     * and work out travel times that are missing or out of date. Never throws.
     */
    fun maintain(c: Context) {
        val app = c.applicationContext
        synchronized(maintainLock) {
            try {
                for (r0 in RouteStore.loadAll(app)) {
                    var r = r0
                    if (r.hasStop && !r.hasStopCoords) {
                        val s = if (r.isBus) Stops.busStop(app, r.stopCode) else Stops.station(app, r.stationName)
                        if (s != null) {
                            r = RouteStore.update(app, r.id) {
                                if (it.hasStopCoords) null else it.copy(stopLat = s.lat, stopLng = s.lng)
                            } ?: continue
                        }
                    }
                    val key = r.travelKey()
                    if (key.isEmpty() || key == r.travelFor) continue
                    val res = Travel.compute(r.placeLat!!, r.placeLng!!, r.stopLat!!, r.stopLng!!, r.isBike)
                    RouteStore.update(app, r.id) {
                        // Only if nothing relevant changed while we were working it out.
                        if (it.travelKey() != key) null
                        else it.copy(travelMinAuto = res.minutes, travelDistM = res.distM, travelFor = key)
                    }
                }
                try { NextTrainWidget.updateAll(app) } catch (e: Exception) { }
            } catch (e: Exception) {
                // never crash
            }
        }
    }

    /** True if [maintain] has anything to do (cheap, no network, no stops list). */
    fun needsMaintain(c: Context): Boolean =
        RouteStore.loadAll(c).any { (it.hasStop && !it.hasStopCoords) || !it.travelUpToDate }

    fun maintainAsync(c: Context, then: (() -> Unit)? = null) {
        val app = c.applicationContext
        if (!needsMaintain(app)) return
        Thread {
            maintain(app)
            try { then?.invoke() } catch (e: Exception) { }
        }.start()
    }
}

/** Re-fetches and updates a route's live notification every 2 minutes for up to 12 minutes. */
class RefreshWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        try {
            val c = applicationContext
            val lead = RouteStore.load(c, inputData.getString("route")) ?: return Result.success()
            val n = inputData.getInt("n", 1)
            val until = inputData.getLong("until", 0L)
            // Stop if the user swiped the notification away.
            if (!Notifier.isShowing(c, lead.notifId)) return Result.success()
            val ids = (inputData.getString("members") ?: lead.id).split(",").filter { it.isNotBlank() }
            val members = ids.mapNotNull { RouteStore.load(c, it) }.ifEmpty { listOf(lead) }
            val items = members.map { Pair(it, Trains.fetch(c, it)) }
            val chosen = Notifier.postGroup(c, items, refresh = true)
            try { NextTrainWidget.updateAll(c) } catch (e: Exception) { }
            val now = System.currentTimeMillis()
            if (n < Routes.MAX_REFRESHES && now < until && chosen > now) {
                Routes.scheduleRefresh(c, members.map { it.id }, n + 1, until, chosen, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }
        } catch (e: Exception) {
            // never crash
        }
        return Result.success()
    }
}

/** Keeps the widget's cached departures fresh near route windows. */
class WidgetRefreshWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        try {
            val c = applicationContext
            val now = System.currentTimeMillis()
            for (r in RouteStore.loadAll(c)) {
                if (!r.enabled || !r.hasStop || !r.nearWindow(now)) continue
                if (now - RouteStore.cacheAt(c, r.id) < WidgetWork.STALE_MS) continue
                Trains.fetch(c, r, background = true)
            }
            NextTrainWidget.updateAll(c)
        } catch (e: Exception) {
            // never crash
        }
        return Result.success()
    }
}

object WidgetWork {
    /** Background refresh when the cache is older than this (bus routes: never more than every 5 min). */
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
