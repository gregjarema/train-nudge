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
        val geocoder = Geocoder(a, Locale.getDefault())
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                geocoder.getFromLocationName(t, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        val found = toFound(addresses.firstOrNull())
                        a.runOnUiThread { done(found) }
                    }

                    override fun onError(errorMessage: String?) {
                        a.runOnUiThread { done(null) }
                    }
                })
            } catch (e: Exception) {
                done(null)
            }
        } else {
            Thread {
                val found = try {
                    toFound(geocodeLegacy(geocoder, t))
                } catch (e: Exception) {
                    null
                }
                a.runOnUiThread { done(found) }
            }.start()
        }
    }

    @Suppress("DEPRECATION")
    private fun geocodeLegacy(geocoder: Geocoder, text: String): Address? =
        geocoder.getFromLocationName(text, 1)?.firstOrNull()

    private fun toFound(a: Address?): Found? {
        if (a == null || !a.hasLatitude() || !a.hasLongitude()) return null
        val line = if (a.maxAddressLineIndex >= 0) a.getAddressLine(0) else null
        return Found(a.latitude, a.longitude, line ?: Geo.formatCoords(a.latitude, a.longitude))
    }
}
