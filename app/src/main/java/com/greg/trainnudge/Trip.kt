package com.greg.trainnudge

import android.content.Context
import android.content.SharedPreferences
import java.util.Calendar

/** The two journeys the app knows about. */
enum class Trip(
    val key: String,
    /** Geofence requestId for this trip's place. */
    val fenceId: String,
    /** Notification id for this trip's live train notification. */
    val notifId: Int,
    /** Worker query params. */
    val stop: String,
    val towards: String,
    val station: String,
    /** Where the train is heading, for "7:42 to Perth". */
    val destination: String,
    /** Short "to" name for route labels, e.g. "City West → Home". */
    val routeTo: String,
    val placeName: String,
    val label: String,
    /** Title used in text mode (old Worker). */
    val textTitle: String,
    val defaultStartMin: Int,
    val defaultEndMin: Int
) {
    MORNING(
        "morning", "home", 1, "mosman-park", "perth", "Mosman Park", "Perth", "Perth",
        "Home", "Morning", "Train to Perth", 6 * 60, 10 * 60
    ),
    EVENING(
        "evening", "work", 2, "city-west", "fremantle", "City West", "Fremantle", "Home",
        "Work", "Evening", "Train home", 15 * 60, 19 * 60
    );

    /** e.g. "Mosman Park → Perth". */
    val routeLabel: String get() = "$station → $routeTo"

    /** e.g. "Morning · Home → Perth". */
    val cardTitle: String get() = "$label · $placeName → $routeTo"

    companion object {
        fun fromKey(key: String?): Trip? = entries.firstOrNull { it.key == key }
        fun fromFenceId(id: String?): Trip? = entries.firstOrNull { it.fenceId == id }
    }
}

data class TripConfig(
    val trip: Trip,
    val enabled: Boolean,
    val lat: Double?,
    val lng: Double?,
    val placeLabel: String?,
    val days: Set<Int>,
    val startMin: Int,
    val endMin: Int,
    val walkMin: Int
) {
    val hasPlace: Boolean get() = lat != null && lng != null

    fun inWindow(nowMs: Long = System.currentTimeMillis()): Boolean =
        Geo.inWindow(days, startMin, endMin, nowMs)

    /** In the window now, or within 30 minutes either side of it. */
    fun nearWindow(nowMs: Long = System.currentTimeMillis()): Boolean {
        val half = 30 * 60_000L
        return inWindow(nowMs) || inWindow(nowMs + half) || inWindow(nowMs - half)
    }
}

/** All per-trip settings and caches, in SharedPreferences "trips". */
object TripStore {
    private const val DEFAULT_DAYS = "2,3,4,5,6" // Mon-Fri (Calendar.DAY_OF_WEEK)
    const val DEFAULT_WALK = 5

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences("trips", Context.MODE_PRIVATE)

    private fun k(t: Trip, name: String) = "${t.key}_$name"

    fun load(c: Context, t: Trip): TripConfig {
        val p = prefs(c)
        val days = (p.getString(k(t, "days"), null) ?: DEFAULT_DAYS)
            .split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..7 }
            .toSet()
        return TripConfig(
            trip = t,
            enabled = p.getBoolean(k(t, "enabled"), true),
            lat = p.getString(k(t, "lat"), null)?.toDoubleOrNull(),
            lng = p.getString(k(t, "lng"), null)?.toDoubleOrNull(),
            placeLabel = p.getString(k(t, "placeLabel"), null),
            days = days,
            startMin = p.getInt(k(t, "start"), t.defaultStartMin).coerceIn(0, 1439),
            endMin = p.getInt(k(t, "end"), t.defaultEndMin).coerceIn(0, 1439),
            walkMin = p.getInt(k(t, "walk"), DEFAULT_WALK).coerceIn(1, 30)
        )
    }

    fun loadAll(c: Context): List<TripConfig> = Trip.entries.map { load(c, it) }

    fun setEnabled(c: Context, t: Trip, on: Boolean) {
        prefs(c).edit().putBoolean(k(t, "enabled"), on).apply()
    }

    fun setPlace(c: Context, t: Trip, lat: Double, lng: Double, label: String?) {
        prefs(c).edit()
            .putString(k(t, "lat"), lat.toString())
            .putString(k(t, "lng"), lng.toString())
            .putString(k(t, "placeLabel"), label)
            .apply()
    }

    fun setDays(c: Context, t: Trip, days: Set<Int>) {
        prefs(c).edit().putString(k(t, "days"), days.sorted().joinToString(",")).apply()
    }

    fun setStart(c: Context, t: Trip, min: Int) { prefs(c).edit().putInt(k(t, "start"), min).apply() }
    fun setEnd(c: Context, t: Trip, min: Int) { prefs(c).edit().putInt(k(t, "end"), min).apply() }
    fun setWalk(c: Context, t: Trip, min: Int) { prefs(c).edit().putInt(k(t, "walk"), min.coerceIn(1, 30)).apply() }

    // --- Cache of the last successful Worker response ---
    fun saveCache(c: Context, t: Trip, raw: String, at: Long) {
        prefs(c).edit().putString(k(t, "cacheRaw"), raw).putLong(k(t, "cacheAt"), at).apply()
    }

    fun cacheRaw(c: Context, t: Trip): String? = prefs(c).getString(k(t, "cacheRaw"), null)
    fun cacheAt(c: Context, t: Trip): Long = prefs(c).getLong(k(t, "cacheAt"), 0L)

    // --- Trigger bookkeeping ---
    fun lastTrigger(c: Context, t: Trip): Long = prefs(c).getLong(k(t, "lastTrigger"), 0L)
    fun setLastTrigger(c: Context, t: Trip, at: Long) {
        prefs(c).edit().putLong(k(t, "lastTrigger"), at).commit()
    }

    fun lastStatus(c: Context, t: Trip): String? = prefs(c).getString(k(t, "lastStatus"), null)
    fun setLastStatus(c: Context, t: Trip, s: String) {
        prefs(c).edit().putString(k(t, "lastStatus"), s).apply()
    }

    fun chosenKey(c: Context, t: Trip): Long = prefs(c).getLong(k(t, "chosenKey"), 0L)
    fun setChosenKey(c: Context, t: Trip, key: Long) {
        prefs(c).edit().putLong(k(t, "chosenKey"), key).apply()
    }

    /**
     * One-off move of v1 settings (SharedPreferences "home": lat, lng, days, startMin, endMin)
     * into the Morning trip.
     */
    fun migrate(c: Context) {
        val p = prefs(c)
        if (p.getBoolean("migrated_v2", false)) return
        val old = c.getSharedPreferences("home", Context.MODE_PRIVATE)
        val e = p.edit()
        val m = Trip.MORNING
        val lat = old.getString("lat", null)?.toDoubleOrNull()
        val lng = old.getString("lng", null)?.toDoubleOrNull()
        if (lat != null && lng != null && !p.contains(k(m, "lat"))) {
            e.putString(k(m, "lat"), lat.toString())
            e.putString(k(m, "lng"), lng.toString())
        }
        old.getString("days", null)?.let { e.putString(k(m, "days"), it) }
        if (old.contains("startMin")) e.putInt(k(m, "start"), old.getInt("startMin", m.defaultStartMin))
        if (old.contains("endMin")) e.putInt(k(m, "end"), old.getInt("endMin", m.defaultEndMin))
        e.putBoolean("migrated_v2", true).apply()
    }

    /** Monday-first list for the UI. */
    val WEEK: List<Pair<Int, String>> = listOf(
        Calendar.MONDAY to "M", Calendar.TUESDAY to "T", Calendar.WEDNESDAY to "W",
        Calendar.THURSDAY to "T", Calendar.FRIDAY to "F", Calendar.SATURDAY to "S",
        Calendar.SUNDAY to "S"
    )
}
