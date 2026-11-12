package com.greg.trainnudge

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/** One user-defined journey: a train station or bus stop, a start place and a days/times window. */
data class Route(
    val id: String,
    val name: String,
    /** [MODE_TRAIN] or [MODE_BUS]. */
    val mode: String,
    /** Train: the live feed's station name, e.g. "Mosman Park Stn". */
    val stationName: String,
    /** Bus: 5-digit stop number, e.g. "10144". */
    val stopCode: String,
    val stopLabel: String,
    val stopLat: Double?,
    val stopLng: Double?,
    /** Train: destinations to count, e.g. {"Perth"}. Bus: route numbers, e.g. {"38"}. Empty = all. */
    val include: Set<String>,
    val placeLabel: String?,
    val placeLat: Double?,
    val placeLng: Double?,
    /** [TRAVEL_WALK] or [TRAVEL_BIKE]. */
    val travelMode: String,
    /** Worked out from the place to the stop (minutes). */
    val travelMinAuto: Int,
    /** User's ± adjustment in minutes (can be negative). */
    val travelAdjust: Int,
    /** Distance in metres for [travelMinAuto] (display only, 0 = unknown). */
    val travelDistM: Int,
    /** [travelKey] that [travelMinAuto] was worked out for ("" = needs working out). */
    val travelFor: String,
    /** java.util.Calendar.DAY_OF_WEEK ints. */
    val days: Set<Int>,
    val startMin: Int,
    val endMin: Int,
    val enabled: Boolean,
    /** [LEAVE_BOTH] (Wi-Fi + location backup), [LEAVE_WIFI] or [LEAVE_LOCATION]. */
    val leaveMode: String = LEAVE_BOTH,
    /** Up to 3 Wi-Fi network names at the place; leaving them counts as leaving. */
    val wifiSsids: Set<String> = emptySet()
) {
    /** Register a geofence for this route (not for "Wi-Fi only"). */
    val usesGeofence: Boolean get() = leaveMode != LEAVE_WIFI
    /** Let the Wi-Fi watcher fire this route (not for "Location only"). */
    val usesWifi: Boolean get() = leaveMode != LEAVE_LOCATION

    fun hasSsid(ssid: String?): Boolean = ssid != null && wifiSsids.any { it.equals(ssid, ignoreCase = false) }

    val isBus: Boolean get() = mode == MODE_BUS
    val isBike: Boolean get() = travelMode == TRAVEL_BIKE
    val hasPlace: Boolean get() = placeLat != null && placeLng != null
    val hasStop: Boolean get() = if (isBus) stopCode.isNotBlank() else stationName.isNotBlank()
    val hasStopCoords: Boolean get() = stopLat != null && stopLng != null

    /** Effective minutes to get from the place to the stop. */
    val travelMin: Int get() = (travelMinAuto + travelAdjust).coerceAtLeast(0)

    /** Stable notification id for this route's live notification (never clashes with WATCH_ID). */
    val notifId: Int get() = 1000 + (id.hashCode() and 0x7fffffff) % 1_000_000

    /** Identifies the live board this route reads (shared by routes using the same stop). */
    val stopKey: String get() = if (isBus) "bus:$stopCode" else "train:$stationName"

    /** "Mosman Park" from "Mosman Park Stn". */
    val stationShort: String get() = stationName.removeSuffix(" Stn").trim()

    fun includes(d: Trains.Departure): Boolean {
        if (include.isEmpty()) return true
        val v = (if (isBus) d.route else d.dest)?.trim() ?: return false
        return include.any { it.equals(v, ignoreCase = true) }
    }

    fun inWindow(nowMs: Long = System.currentTimeMillis()): Boolean =
        Geo.inWindow(days, startMin, endMin, nowMs)

    /** In the window now, or within 30 minutes either side of it. */
    fun nearWindow(nowMs: Long = System.currentTimeMillis()): Boolean {
        val half = 30 * 60_000L
        return inWindow(nowMs) || inWindow(nowMs + half) || inWindow(nowMs - half)
    }

    /** "Mosman Park → Perth" or "Bus 38 · Stop 10144". */
    fun lineLabel(): String {
        if (!hasStop) return if (isBus) "Bus stop not set" else "Station not set"
        return if (isBus) {
            val buses = if (include.isEmpty()) "Any bus" else "Bus " + include.sortedWith(NUMERIC).joinToString("/")
            "$buses · Stop $stopCode"
        } else {
            val to = if (include.isEmpty()) "All trains" else include.sorted().joinToString(", ")
            "$stationShort → $to"
        }
    }

    /** Key of the inputs that decide [travelMinAuto]; "" when it can't be worked out yet. */
    fun travelKey(): String {
        if (placeLat == null || placeLng == null || stopLat == null || stopLng == null) return ""
        return String.format(Locale.US, "%.5f,%.5f>%.5f,%.5f:%s", placeLat, placeLng, stopLat, stopLng, travelMode)
    }

    val travelUpToDate: Boolean get() = travelKey().let { it.isEmpty() || it == travelFor }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("name", name)
        o.put("mode", mode)
        o.put("stationName", stationName)
        o.put("stopCode", stopCode)
        o.put("stopLabel", stopLabel)
        if (stopLat != null && stopLng != null) {
            o.put("stopLat", stopLat)
            o.put("stopLng", stopLng)
        }
        val inc = JSONArray()
        include.sorted().forEach { inc.put(it) }
        o.put("include", inc)
        if (placeLabel != null) o.put("placeLabel", placeLabel)
        if (placeLat != null && placeLng != null) {
            o.put("placeLat", placeLat)
            o.put("placeLng", placeLng)
        }
        o.put("travelMode", travelMode)
        o.put("travelMinAuto", travelMinAuto)
        o.put("travelAdjust", travelAdjust)
        o.put("travelDistM", travelDistM)
        o.put("travelFor", travelFor)
        val d = JSONArray()
        days.sorted().forEach { d.put(it) }
        o.put("days", d)
        o.put("startMin", startMin)
        o.put("endMin", endMin)
        o.put("enabled", enabled)
        o.put("leaveMode", leaveMode)
        val w = JSONArray()
        wifiSsids.sorted().forEach { w.put(it) }
        o.put("wifiSsids", w)
        return o
    }

    companion object {
        const val MODE_TRAIN = "train"
        const val MODE_BUS = "bus"
        const val TRAVEL_WALK = "walk"
        const val TRAVEL_BIKE = "bike"
        const val LEAVE_BOTH = "both"
        const val LEAVE_WIFI = "wifi"
        const val LEAVE_LOCATION = "location"
        const val MAX_SSIDS = 3
        val WEEKDAYS: Set<Int> = setOf(
            Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY
        )

        /** Sorts "38" before "930" and "100" after "38". */
        val NUMERIC: Comparator<String> = Comparator { a, b ->
            val x = a.toIntOrNull()
            val y = b.toIntOrNull()
            if (x != null && y != null) x.compareTo(y) else a.compareTo(b)
        }

        fun newRoute(): Route = Route(
            id = UUID.randomUUID().toString(),
            name = "",
            mode = MODE_TRAIN,
            stationName = "",
            stopCode = "",
            stopLabel = "",
            stopLat = null,
            stopLng = null,
            include = emptySet(),
            placeLabel = null,
            placeLat = null,
            placeLng = null,
            travelMode = TRAVEL_WALK,
            travelMinAuto = 5,
            travelAdjust = 0,
            travelDistM = 0,
            travelFor = "",
            days = WEEKDAYS,
            startMin = 7 * 60,
            endMin = 9 * 60,
            enabled = true
        )

        private fun optDouble(o: JSONObject, k: String): Double? {
            if (!o.has(k) || o.isNull(k)) return null
            val v = o.optDouble(k, Double.NaN)
            return if (v.isNaN()) null else v
        }

        private fun optStr(o: JSONObject, k: String): String? {
            if (!o.has(k) || o.isNull(k)) return null
            return o.optString(k, "")
        }

        fun fromJson(o: JSONObject): Route? {
            return try {
                val id = optStr(o, "id")?.takeIf { it.isNotBlank() } ?: return null
                val inc = HashSet<String>()
                o.optJSONArray("include")?.let { a ->
                    for (i in 0 until a.length()) {
                        val s = a.optString(i, "").trim()
                        if (s.isNotEmpty()) inc.add(s)
                    }
                }
                val days = HashSet<Int>()
                o.optJSONArray("days")?.let { a ->
                    for (i in 0 until a.length()) {
                        val d = a.optInt(i, 0)
                        if (d in 1..7) days.add(d)
                    }
                }
                val ssids = LinkedHashSet<String>()
                o.optJSONArray("wifiSsids")?.let { a ->
                    for (i in 0 until a.length()) {
                        val s = a.optString(i, "").trim()
                        if (s.isNotEmpty() && ssids.size < MAX_SSIDS) ssids.add(s)
                    }
                }
                val leave = when (optStr(o, "leaveMode")) {
                    LEAVE_WIFI -> LEAVE_WIFI
                    LEAVE_LOCATION -> LEAVE_LOCATION
                    else -> LEAVE_BOTH
                }
                val mode = if (optStr(o, "mode") == MODE_BUS) MODE_BUS else MODE_TRAIN
                val travel = if (optStr(o, "travelMode") == TRAVEL_BIKE) TRAVEL_BIKE else TRAVEL_WALK
                Route(
                    id = id,
                    name = optStr(o, "name") ?: "",
                    mode = mode,
                    stationName = optStr(o, "stationName") ?: "",
                    stopCode = optStr(o, "stopCode") ?: "",
                    stopLabel = optStr(o, "stopLabel") ?: "",
                    stopLat = optDouble(o, "stopLat"),
                    stopLng = optDouble(o, "stopLng"),
                    include = inc,
                    placeLabel = optStr(o, "placeLabel")?.takeIf { it.isNotBlank() },
                    placeLat = optDouble(o, "placeLat"),
                    placeLng = optDouble(o, "placeLng"),
                    travelMode = travel,
                    travelMinAuto = o.optInt("travelMinAuto", 5).coerceIn(0, 600),
                    travelAdjust = o.optInt("travelAdjust", 0).coerceIn(-120, 120),
                    travelDistM = o.optInt("travelDistM", 0).coerceAtLeast(0),
                    travelFor = optStr(o, "travelFor") ?: "",
                    days = days,
                    startMin = o.optInt("startMin", 7 * 60).coerceIn(0, 1439),
                    endMin = o.optInt("endMin", 9 * 60).coerceIn(0, 1439),
                    enabled = o.optBoolean("enabled", true),
                    leaveMode = leave,
                    wifiSsids = ssids
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

/**
 * Routes are stored as one JSON array in SharedPreferences "routes".
 * Per-route caches and bookkeeping live in "route_state", keyed by route id.
 */
object RouteStore {
    private const val PREFS = "routes"
    private const val STATE = "route_state"
    private const val KEY_LIST = "list"
    private val lock = Any()

    @Volatile private var memRaw: String? = null
    @Volatile private var memList: List<Route> = emptyList()

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun state(c: Context): SharedPreferences = c.getSharedPreferences(STATE, Context.MODE_PRIVATE)

    fun loadAll(c: Context): List<Route> {
        val raw = prefs(c).getString(KEY_LIST, null) ?: return emptyList()
        if (raw == memRaw) return memList
        val list = ArrayList<Route>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                Route.fromJson(o)?.let { r -> if (list.none { it.id == r.id }) list.add(r) }
            }
        } catch (e: Exception) {
            // corrupt: treat as empty
        }
        memList = list
        memRaw = raw
        return list
    }

    fun load(c: Context, id: String?): Route? {
        if (id == null) return null
        return loadAll(c).firstOrNull { it.id == id }
    }

    private fun writeAll(c: Context, list: List<Route>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(c).edit().putString(KEY_LIST, arr.toString()).commit()
    }

    /** Add a new route (at the end) or replace an existing one with the same id. */
    fun upsert(c: Context, r: Route) {
        synchronized(lock) {
            val list = ArrayList(loadAll(c))
            val i = list.indexOfFirst { it.id == r.id }
            if (i >= 0) list[i] = r else list.add(r)
            writeAll(c, list)
        }
    }

    /** Atomic read-modify-write of one route. [f] returning null leaves it unchanged. */
    fun update(c: Context, id: String, f: (Route) -> Route?): Route? {
        synchronized(lock) {
            val list = ArrayList(loadAll(c))
            val i = list.indexOfFirst { it.id == id }
            if (i < 0) return null
            val updated = f(list[i]) ?: return list[i]
            list[i] = updated
            writeAll(c, list)
            return updated
        }
    }

    fun setEnabled(c: Context, id: String, on: Boolean) {
        update(c, id) { if (it.enabled == on) null else it.copy(enabled = on) }
    }

    fun delete(c: Context, id: String) {
        synchronized(lock) {
            writeAll(c, loadAll(c).filter { it.id != id })
        }
        try {
            val st = state(c)
            val e = st.edit()
            for (k in st.all.keys) if (k.startsWith("${id}_")) e.remove(k)
            e.apply()
        } catch (e: Exception) { }
    }

    // --- Cache of the last good Worker response, per route ---
    private fun k(id: String, name: String) = "${id}_$name"

    fun saveCache(c: Context, id: String, raw: String, at: Long) {
        state(c).edit().putString(k(id, "cacheRaw"), raw).putLong(k(id, "cacheAt"), at).apply()
    }

    fun cacheRaw(c: Context, id: String): String? = state(c).getString(k(id, "cacheRaw"), null)
    fun cacheAt(c: Context, id: String): Long = state(c).getLong(k(id, "cacheAt"), 0L)

    // --- Rate limiting, per stop (several routes may share a stop) ---
    fun lastFetch(c: Context, stopKey: String): Long = state(c).getLong("fetch|$stopKey", 0L)
    fun setLastFetch(c: Context, stopKey: String, at: Long) {
        state(c).edit().putLong("fetch|$stopKey", at).apply()
    }

    // --- Trigger bookkeeping ---
    fun lastTrigger(c: Context, id: String): Long = state(c).getLong(k(id, "lastTrigger"), 0L)
    fun setLastTrigger(c: Context, id: String, at: Long) {
        state(c).edit().putLong(k(id, "lastTrigger"), at).commit()
    }

    fun lastStatus(c: Context, id: String): String? = state(c).getString(k(id, "lastStatus"), null)
    fun setLastStatus(c: Context, id: String, s: String) {
        state(c).edit().putString(k(id, "lastStatus"), s).apply()
    }

    fun chosenKey(c: Context, id: String): Long = state(c).getLong(k(id, "chosenKey"), 0L)
    fun setChosenKey(c: Context, id: String, key: Long) {
        state(c).edit().putLong(k(id, "chosenKey"), key).apply()
    }

    /** Monday-first list for the UI. */
    val WEEK: List<Pair<Int, String>> = listOf(
        Calendar.MONDAY to "M", Calendar.TUESDAY to "T", Calendar.WEDNESDAY to "W",
        Calendar.THURSDAY to "T", Calendar.FRIDAY to "F", Calendar.SATURDAY to "S",
        Calendar.SUNDAY to "S"
    )

    private fun parseDays(s: String?): Set<Int>? = s?.split(",")
        ?.mapNotNull { it.trim().toIntOrNull() }
        ?.filter { it in 1..7 }
        ?.toSet()

    /**
     * First v3 run: turn the two v2 trips (SharedPreferences "trips", keys like "morning_lat") into
     * two Routes, keeping place, days, times and on/off. Also picks up v1 settings
     * (SharedPreferences "home") if v2 never ran. Fresh installs get the same two routes, no place.
     * Travel times are worked out afterwards in the background ([Routes.maintain]).
     */
    fun migrate(c: Context) {
        if (prefs(c).contains(KEY_LIST)) return
        synchronized(lock) {
            if (prefs(c).contains(KEY_LIST)) return
            val v2 = c.getSharedPreferences("trips", Context.MODE_PRIVATE)
            val v1 = c.getSharedPreferences("home", Context.MODE_PRIVATE)
            val v1Pending = !v2.getBoolean("migrated_v2", false)
            val morning = fromV2(
                v2, if (v1Pending) v1 else null, "morning", "Morning", "Mosman Park Stn", "Perth",
                Route.TRAVEL_WALK, 6 * 60, 10 * 60, "Home"
            )
            val evening = fromV2(
                v2, null, "evening", "Evening", "City West Stn", "Fremantle",
                Route.TRAVEL_BIKE, 15 * 60, 19 * 60, "Work"
            )
            // The owner's normal way home: bus from Charles St (same place as Evening = work).
            val officeBus = Route.newRoute().copy(
                name = "Office bus",
                mode = Route.MODE_BUS,
                stopCode = "12594",
                stopLabel = "Charles St After Angove St",
                stopLat = -31.92881,
                stopLng = 115.85264,
                include = emptySet(),
                placeLabel = evening.placeLabel,
                placeLat = evening.placeLat,
                placeLng = evening.placeLng,
                travelMode = Route.TRAVEL_WALK,
                travelMinAuto = 5,
                travelFor = "",
                days = Route.WEEKDAYS,
                startMin = 15 * 60,
                endMin = 19 * 60,
                enabled = true
            )
            writeAll(c, listOf(morning, officeBus, evening))
        }
    }

    /** Move a route up ([delta] = -1) or down (+1) in the list. Returns true if it moved. */
    fun move(c: Context, id: String, delta: Int): Boolean {
        synchronized(lock) {
            val list = ArrayList(loadAll(c))
            val i = list.indexOfFirst { it.id == id }
            val j = i + delta
            if (i < 0 || j < 0 || j >= list.size) return false
            val r = list.removeAt(i)
            list.add(j, r)
            writeAll(c, list)
            return true
        }
    }

    fun indexOf(c: Context, id: String): Int = loadAll(c).indexOfFirst { it.id == id }

    private fun fromV2(
        v2: SharedPreferences, v1: SharedPreferences?, key: String, name: String, station: String,
        dest: String, travel: String, defStart: Int, defEnd: Int, placeName: String
    ): Route {
        fun k2(n: String) = "${key}_$n"
        var lat: Double? = null
        var lng: Double? = null
        var days: Set<Int>? = null
        var start = defStart
        var end = defEnd
        var enabled = true
        var walk = 5
        try {
            lat = v2.getString(k2("lat"), null)?.toDoubleOrNull()
            lng = v2.getString(k2("lng"), null)?.toDoubleOrNull()
            days = parseDays(v2.getString(k2("days"), null))
            if (v2.contains(k2("start"))) start = v2.getInt(k2("start"), defStart)
            if (v2.contains(k2("end"))) end = v2.getInt(k2("end"), defEnd)
            enabled = v2.getBoolean(k2("enabled"), true)
            walk = v2.getInt(k2("walk"), 5)
        } catch (e: Exception) { }
        if (v1 != null) {
            try {
                if (lat == null || lng == null) {
                    lat = v1.getString("lat", null)?.toDoubleOrNull()
                    lng = v1.getString("lng", null)?.toDoubleOrNull()
                }
                if (days == null) days = parseDays(v1.getString("days", null))
                if (!v2.contains(k2("start")) && v1.contains("startMin")) start = v1.getInt("startMin", defStart)
                if (!v2.contains(k2("end")) && v1.contains("endMin")) end = v1.getInt("endMin", defEnd)
            } catch (e: Exception) { }
        }
        if (lat == null || lng == null) { lat = null; lng = null }
        return Route(
            id = UUID.randomUUID().toString(),
            name = name,
            mode = Route.MODE_TRAIN,
            stationName = station,
            stopCode = "",
            stopLabel = station,
            stopLat = null, // filled from the bundled stops list by Routes.maintain
            stopLng = null,
            include = setOf(dest),
            placeLabel = if (lat != null) placeName else null,
            placeLat = lat,
            placeLng = lng,
            travelMode = travel,
            travelMinAuto = walk.coerceIn(0, 60),
            travelAdjust = 0,
            travelDistM = 0,
            travelFor = "",
            days = days ?: Route.WEEKDAYS,
            startMin = start.coerceIn(0, 1439),
            endMin = end.coerceIn(0, 1439),
            enabled = enabled
        )
    }
}
