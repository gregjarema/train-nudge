package com.greg.trainnudge

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

/**
 * "Instant mode": runs only during route windows. Watches for Wi-Fi dropping; if that happens
 * within 300 m of a route's place, fires that route straight away (much faster than the geofence).
 */
class WatchService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var refreshing = false

    private val tick = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must go foreground first, every time we are started with startForegroundService.
        if (!goForeground(statusText())) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Routes.active(this).isEmpty()) {
            stopNow()
            return START_NOT_STICKY
        }
        if (callback == null) registerWifi()
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_NOT_STICKY
    }

    private fun goForeground(text: String): Boolean = try {
        val n = Notifier.watching(this, text)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Notifier.WATCH_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notifier.WATCH_ID, n)
        }
        true
    } catch (e: Exception) {
        false
    }

    private fun stopNow() {
        handler.removeCallbacks(tick)
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) { }
        stopSelf()
    }

    /** SSID of each connected Wi-Fi network we know about (callbacks run on a binder thread). */
    private val ssids = ConcurrentHashMap<Network, String>()

    private fun registerWifi() {
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val app = applicationContext
            val cb = Wifi.makeCallback(
                app,
                { network, caps ->
                    val s = Wifi.ssidFrom(caps) ?: if (Build.VERSION.SDK_INT < 31) Wifi.legacySsid(app) else null
                    if (s != null) {
                        ssids[network] = s
                    }
                },
                { network -> onWifiLost(ssids.remove(network)) }
            )
            cm.registerNetworkCallback(Wifi.wifiRequest(), cb)
            callback = cb
        } catch (e: Exception) {
            callback = null // degrade to geofence-only
        }
    }

    /**
     * Wi-Fi dropped. Routes with this SSID assigned: wait 20 s and fire if the phone hasn't
     * reconnected to any of that route's networks (no location check). Routes with no SSID
     * assigned: old behaviour (fire if within 300 m of the place). Location-only routes: ignored.
     */
    private fun onWifiLost(lostSsid: String?) {
        val app = applicationContext
        Thread {
            try {
                val routes = Routes.active(app).filter { it.usesWifi }
                if (routes.isEmpty()) return@Thread
                val bySsid = routes.filter { it.wifiSsids.isNotEmpty() && it.hasSsid(lostSsid) }
                val byLocation = routes.filter { it.wifiSsids.isEmpty() }
                if (bySsid.isNotEmpty()) {
                    try { Thread.sleep(RECONNECT_GRACE_MS) } catch (e: InterruptedException) { }
                    val now = HashSet(ssids.values)
                    for (r in bySsid) {
                        if (r.wifiSsids.none { it in now }) {
                            try { Routes.trigger(app, r.id) } catch (e: Exception) { }
                        }
                    }
                }
                if (byLocation.isNotEmpty()) {
                    val loc = Geo.quickLocation(app) ?: return@Thread
                    for (r in byLocation) {
                        val lat = r.placeLat ?: continue
                        val lng = r.placeLng ?: continue
                        if (Geo.distanceM(loc.latitude, loc.longitude, lat, lng) <= Geo.WIFI_RADIUS_M) {
                            try { Routes.trigger(app, r.id) } catch (e: Exception) { }
                        }
                    }
                }
            } catch (e: Exception) {
                // never crash
            }
        }.start()
    }

    /** "Next to Perth: 6 min · 13 min" / "Next 38: 6 min · 13 min" for the active route, from cache. */
    private fun statusText(): String {
        return try {
            val r = Routes.active(this).firstOrNull() ?: return "Watching for you leaving"
            val board = Trains.cached(this, r)
            val place = r.placeLabel?.takeIf { it.length <= 24 }
            val watching = if (place != null) "Watching for you leaving $place" else "Watching for you leaving · ${r.name}"
            if (board == null || board.textMode || board.stale()) return watching
            val mins = Trains.catchable(board, r).take(2).map { "${Trains.minutesUntil(it.dueMs)} min" }
            if (mins.isEmpty()) return watching
            val what = when {
                r.isBus && r.include.size == 1 -> "Next ${r.include.first()}"
                r.isBus -> "Next bus"
                r.include.size == 1 -> "Next to ${r.include.first()}"
                else -> "Next train"
            }
            "$what: ${mins.joinToString(" · ")}"
        } catch (e: Exception) {
            "Watching for you leaving"
        }
    }

    private fun refreshStatus() {
        if (refreshing) return
        refreshing = true
        val app = applicationContext
        Thread {
            try {
                val active = Routes.active(app)
                if (active.isEmpty()) {
                    handler.post { stopNow() }
                    return@Thread
                }
                val r = active.first()
                // Bus stops: no more than every 5 minutes in the background (Transperth rate-limits).
                val maxAge = if (r.isBus) 5 * 60_000L else 2 * 60_000L
                if (System.currentTimeMillis() - RouteStore.cacheAt(app, r.id) > maxAge) {
                    Trains.fetch(app, r, background = true)
                    try { NextTrainWidget.updateAll(app) } catch (e: Exception) { }
                }
                handler.post {
                    try {
                        getSystemService(NotificationManager::class.java)
                            ?.notify(Notifier.WATCH_ID, Notifier.watching(this, statusText()))
                    } catch (e: Exception) { }
                }
            } catch (e: Exception) {
                // ignore
            } finally {
                refreshing = false
            }
        }.start()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        try {
            callback?.let { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it) }
        } catch (e: Exception) { }
        callback = null
        super.onDestroy()
    }

    companion object {
        private const val REFRESH_MS = 3 * 60_000L
        private const val RECONNECT_GRACE_MS = 20_000L
    }
}
