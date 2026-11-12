package com.greg.trainnudge

import android.app.Activity
import android.location.Address
import android.location.Geocoder
import android.os.Build
import java.util.Locale

/** Turns "an address" or "lat, lng" into coordinates. */
object Places {
    data class Found(val lat: Double, val lng: Double, val label: String)

    private val coordRegex =
        Regex("""^\s*([-+]?\d{1,3}(?:\.\d+)?)\s*,\s*([-+]?\d{1,3}(?:\.\d+)?)\s*$""")

    /** "lat, lng" typed by hand, or null if it isn't coordinates. Out-of-range values give null too. */
    fun parseCoords(text: String): Found? {
        val m = coordRegex.matchEntire(text) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lng = m.groupValues[2].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return Found(lat, lng, Geo.formatCoords(lat, lng))
    }

    fun looksLikeCoords(text: String): Boolean = coordRegex.matches(text)

    /**
     * Look up [text] (an address, or "lat, lng"). [done] runs on the UI thread with the result,
     * or null if nothing was found.
     */
    fun lookup(a: Activity, text: String, done: (Found?) -> Unit) {
        val t = text.trim()
        if (looksLikeCoords(t)) {
            done(parseCoords(t))
            return
        }
        if (!Geocoder.isPresent()) {
            done(null)
            return
        }
        val geocoder = Geocoder(a, Locale("en", "AU"))
        // Search inside the Perth area first, then "<text>, Western Australia, Australia".
        // Anything that still lands outside the Perth area is rejected (an overseas "Charles St"
        // once put a start place 18,000 km away).
        Thread {
            val found = try {
                toFound(geocodeBlocking(geocoder, t, bounded = true))
                    ?: toFound(geocodeBlocking(geocoder, "$t, Western Australia, Australia", bounded = false))
            } catch (e: Exception) {
                null
            }
            a.runOnUiThread { done(found) }
        }.start()
    }

    // Rough Perth metro box (Two Rocks/Yanchep to Mandurah, coast to the hills).
    private const val S_LAT = -32.70
    private const val N_LAT = -31.40
    private const val W_LNG = 115.40
    private const val E_LNG = 116.35

    fun inPerthArea(lat: Double, lng: Double): Boolean = lat in S_LAT..N_LAT && lng in W_LNG..E_LNG

    /** Blocking geocode, any API level. Call off the main thread. */
    @Suppress("DEPRECATION")
    private fun geocodeBlocking(geocoder: Geocoder, text: String, bounded: Boolean): Address? {
        if (Build.VERSION.SDK_INT >= 33) {
            val latch = java.util.concurrent.CountDownLatch(1)
            var result: Address? = null
            val listener = object : Geocoder.GeocodeListener {
                override fun onGeocode(addresses: MutableList<Address>) {
                    result = addresses.firstOrNull()
                    latch.countDown()
                }

                override fun onError(errorMessage: String?) {
                    latch.countDown()
                }
            }
            if (bounded) geocoder.getFromLocationName(text, 1, S_LAT, W_LNG, N_LAT, E_LNG, listener)
            else geocoder.getFromLocationName(text, 1, listener)
            latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
            return result
        }
        return if (bounded) geocoder.getFromLocationName(text, 1, S_LAT, W_LNG, N_LAT, E_LNG)?.firstOrNull()
        else geocoder.getFromLocationName(text, 1)?.firstOrNull()
    }

    private fun toFound(a: Address?): Found? {
        if (a == null || !a.hasLatitude() || !a.hasLongitude()) return null
        if (!inPerthArea(a.latitude, a.longitude)) return null
        val line = if (a.maxAddressLineIndex >= 0) a.getAddressLine(0) else null
        return Found(a.latitude, a.longitude, line ?: Geo.formatCoords(a.latitude, a.longitude))
    }
}
