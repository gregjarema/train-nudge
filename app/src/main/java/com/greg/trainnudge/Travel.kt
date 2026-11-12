package com.greg.trainnudge

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.ceil

/**
 * Walking / cycling time from a place to a stop, using the FOSSGIS OSRM servers
 * (routing.openstreetmap.de). Falls back to straight-line distance if they can't be reached.
 */
object Travel {
    data class Result(val minutes: Int, val distM: Int, val routed: Boolean)

    private const val USER_AGENT = "TrainNudge/3.0 (personal app)"
    private const val DETOUR = 1.35
    private const val WALK_M_PER_MIN = 4800.0 / 60.0
    private const val BIKE_M_PER_MIN = 15000.0 / 60.0
    /** Extra minute on a bike for locking / unlocking. */
    private const val BIKE_EXTRA_MIN = 1

    private fun url(bike: Boolean, lat1: Double, lng1: Double, lat2: Double, lng2: Double): String {
        val profile = if (bike) "routed-bike" else "routed-foot"
        return String.format(
            Locale.US,
            "https://routing.openstreetmap.de/%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=false",
            profile, lng1, lat1, lng2, lat2
        )
    }

    /** Blocking. Never call on the main thread. Never throws. */
    fun compute(fromLat: Double, fromLng: Double, toLat: Double, toLng: Double, bike: Boolean): Result {
        try {
            val conn = URL(url(bike, fromLat, fromLng, toLat, toLng)).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 8000
                conn.readTimeout = 10000
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", "application/json")
                val code = conn.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val o = JSONObject(body)
                if (o.optString("code", "") != "Ok") throw IOException("No route")
                val r = o.optJSONArray("routes")?.optJSONObject(0) ?: throw IOException("No route")
                val seconds = r.optDouble("duration", Double.NaN)
                val metres = r.optDouble("distance", Double.NaN)
                if (seconds.isNaN() || metres.isNaN() || seconds < 0) throw IOException("Bad route")
                var min = ceil(seconds / 60.0).toInt()
                if (bike) min += BIKE_EXTRA_MIN
                return Result(min.coerceIn(0, 600), metres.toInt(), true)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            return fallback(fromLat, fromLng, toLat, toLng, bike)
        }
    }

    /** Straight line × 1.35 at 4.8 km/h walking or 15 km/h cycling. */
    fun fallback(fromLat: Double, fromLng: Double, toLat: Double, toLng: Double, bike: Boolean): Result {
        val metres = try {
            Geo.distanceM(fromLat, fromLng, toLat, toLng) * DETOUR
        } catch (e: Exception) {
            0.0
        }
        val speed = if (bike) BIKE_M_PER_MIN else WALK_M_PER_MIN
        var min = ceil(metres / speed).toInt()
        if (bike) min += BIKE_EXTRA_MIN
        return Result(min.coerceIn(0, 600), metres.toInt(), false)
    }

    /** "1.3 km" / "450 m". */
    fun formatDistance(m: Int): String =
        if (m >= 1000) String.format(Locale.US, "%.1f km", m / 1000.0) else "$m m"
}
