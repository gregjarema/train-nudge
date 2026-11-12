package com.greg.trainnudge

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicBoolean

/** Reading the name (SSID) of the Wi-Fi network the phone is connected to. Needs precise location. */
object Wifi {
    private const val UNKNOWN = "<unknown ssid>"

    /** Strip surrounding quotes; null for blank or "<unknown ssid>" (no location permission). */
    fun clean(raw: String?): String? {
        if (raw == null) return null
        var s = raw.trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length - 1)
        if (s.isBlank() || s.equals(UNKNOWN, ignoreCase = true) || s == "0x") return null
        return s
    }

    /** SSID from network capabilities (API 29+; on 31+ only if the callback asked for location info). */
    fun ssidFrom(caps: NetworkCapabilities?): String? {
        if (caps == null || Build.VERSION.SDK_INT < 29) return null
        return try {
            clean((caps.transportInfo as? WifiInfo)?.ssid)
        } catch (e: Exception) {
            null
        }
    }

    /** Old way (deprecated in API 31, still works below it). */
    @Suppress("DEPRECATION")
    fun legacySsid(c: Context): String? = try {
        val wm = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        clean(wm?.connectionInfo?.ssid)
    } catch (e: Exception) {
        null
    }

    /** NetworkCallback that receives SSIDs on API 31+ (FLAG_INCLUDE_LOCATION_INFO). */
    @RequiresApi(31)
    private fun callbackWithLocation(capsCb: (Network, NetworkCapabilities) -> Unit, lostCb: (Network) -> Unit):
        ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                capsCb(network, networkCapabilities)
            }

            override fun onLost(network: Network) {
                lostCb(network)
            }
        }

    private fun callbackPlain(
        c: Context, capsCb: (Network, NetworkCapabilities) -> Unit, lostCb: (Network) -> Unit
    ): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                capsCb(network, networkCapabilities)
            }

            override fun onLost(network: Network) {
                lostCb(network)
            }
        }

    /** A Wi-Fi NetworkCallback that can see SSIDs where the OS allows it. */
    fun makeCallback(
        c: Context, capsCb: (Network, NetworkCapabilities) -> Unit, lostCb: (Network) -> Unit
    ): ConnectivityManager.NetworkCallback =
        if (Build.VERSION.SDK_INT >= 31) callbackWithLocation(capsCb, lostCb) else callbackPlain(c, capsCb, lostCb)

    fun wifiRequest(): NetworkRequest =
        NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()

    /**
     * Find the SSID of the Wi-Fi the phone is connected to now. [done] runs on the main thread
     * within about 3 seconds, with null if not connected or not allowed (needs precise location).
     */
    fun currentSsid(c: Context, done: (String?) -> Unit) {
        val app = c.applicationContext
        val main = Handler(Looper.getMainLooper())
        if (!Geo.hasFine(app)) {
            main.post { done(null) }
            return
        }
        if (Build.VERSION.SDK_INT < 31) {
            Thread {
                val s = legacySsid(app)
                main.post { done(s) }
            }.start()
            return
        }
        val cm = app.getSystemService(ConnectivityManager::class.java)
        if (cm == null) {
            main.post { done(null) }
            return
        }
        val finished = AtomicBoolean(false)
        var cbRef: ConnectivityManager.NetworkCallback? = null
        fun finish(s: String?) {
            if (!finished.compareAndSet(false, true)) return
            try { cbRef?.let { cm.unregisterNetworkCallback(it) } } catch (e: Exception) { }
            main.post { done(s) }
        }
        val cb = makeCallback(app, { _, caps -> ssidFrom(caps)?.let { finish(it) } }, { _ -> })
        cbRef = cb
        try {
            cm.registerNetworkCallback(wifiRequest(), cb)
        } catch (e: Exception) {
            finish(null)
            return
        }
        main.postDelayed({ finish(null) }, 3000L)
    }
}
