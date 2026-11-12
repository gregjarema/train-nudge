package com.greg.trainnudge

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * "Instant mode": runs only during trip windows. Watches for Wi-Fi dropping; if that happens
 * within 300 m of the trip's place, fires the trip straight away (much faster than the geofence).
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
        if (Trips.active(this).isEmpty()) {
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

    private fun registerWifi() {
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    onWifiLost()
                }
            }
            cm.registerNetworkCallback(req, cb)
            callback = cb
        } catch (e: Exception) {
            callback = null // degrade to geofence-only
        }
    }

    private fun onWifiLost() {
        val app = applicationContext
        Thread {
            try {
                val trips = Trips.active(app)
                if (trips.isEmpty()) return@Thread
                val loc = Geo.quickLocation(app) ?: return@Thread
                for (cfg in trips) {
                    val lat = cfg.lat ?: continue
                    val lng = cfg.lng ?: continue
                    if (Geo.distanceM(loc.latitude, loc.longitude, lat, lng) <= Geo.WIFI_RADIUS_M) {
                        Trips.trigger(app, cfg.trip)
                    }
                }
            } catch (e: Exception) {
                // never crash
            }
        }.start()
    }

    /** "Next to Perth: 6 min · 13 min" for the active trip, from cache. */
    private fun statusText(): String {
        return try {
            val cfg = Trips.active(this).firstOrNull() ?: return "Watching for you leaving"
            val board = Trains.cached(this, cfg.trip)
            val watching = "Watching for you leaving ${cfg.trip.placeName.lowercase()}"
            if (board == null || board.textMode) return watching
            val mins = Trains.catchable(board, cfg.walkMin).take(2).map { "${Trains.minutesUntil(it.dueMs)} min" }
            if (mins.isEmpty()) watching else "Next to ${cfg.trip.destination}: ${mins.joinToString(" · ")}"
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
                val active = Trips.active(app)
                if (active.isEmpty()) {
                    handler.post { stopNow() }
                    return@Thread
                }
                val trip = active.first().trip
                if (System.currentTimeMillis() - TripStore.cacheAt(app, trip) > 2 * 60_000L) {
                    Trains.fetch(app, trip)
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
    }
}
