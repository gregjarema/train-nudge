package com.greg.trainnudge

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Talks to the Cloudflare Worker (train stations and bus stops) and parses its JSON boards. */
object Trains {

    data class Departure(
        val dueMs: Long,
        val scheduledMs: Long?,
        val status: String,
        val delayMin: Int,
        val cancelled: Boolean,
        val platform: String?,
        /** Train destination ("Perth") or bus headsign ("Cloverdale"). */
        val dest: String?,
        /** Bus route number ("38"); null for trains. */
        val route: String?,
        val realtime: Boolean
    ) {
        /** Stable identity for a service: scheduled time if known, else due time. */
        val key: Long get() = scheduledMs ?: dueMs
        val delayed: Boolean get() = !cancelled && (delayMin > 0 || status.contains("delay", ignoreCase = true))
    }

    data class Board(
        /** True when the Worker answered with usable JSON. */
        val isJson: Boolean,
        /** Message to show instead of departures (errors), or null. */
        val text: String?,
        val departures: List<Departure>,
        val alert: String?,
        val fetchedAt: Long,
        val failed: Boolean = false
    ) {
        /** No departure list to work with: show [message] as-is. */
        val textMode: Boolean get() = !isJson || departures.isEmpty()
        val message: String get() = text ?: alert ?: "No departures listed"

        /** Older than [STALE_SHOW_MS]: too old to trust, show "–". */
        fun stale(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs - fetchedAt > STALE_SHOW_MS
    }

    const val STALE_SHOW_MS = 30 * 60_000L
    private const val USER_AGENT = "TrainNudge/3.0 (personal app)"

    // Minimum gap between network fetches of the same stop.
    private const val GAP_BUS_MS = 45_000L           // Transperth's bus API rate-limits hard
    private const val GAP_BUS_BACKGROUND_MS = 5 * 60_000L
    private const val GAP_TRAIN_MS = 15_000L
    private const val GAP_TRAIN_BACKGROUND_MS = 60_000L

    private val PERTH_ZONE: ZoneId = ZoneId.of("Australia/Perth")
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm", Locale.US).withZone(PERTH_ZONE)

    /** Last raw answer per stop, in memory (shared by the editor and routes on the same stop). */
    private val memRaw = HashMap<String, Pair<String, Long>>()

    fun clock(ms: Long): String = CLOCK.format(Instant.ofEpochMilli(ms))

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun stopUrl(isBus: Boolean, id: String): String =
        if (isBus) Geo.TRAINS_URL + "?mode=bus&stop=" + enc(id)
        else Geo.TRAINS_URL + "?mode=train&station=" + enc(id)

    private fun stopKey(isBus: Boolean, id: String) = if (isBus) "bus:$id" else "train:$id"

    private fun gap(isBus: Boolean, background: Boolean): Long = when {
        isBus && background -> GAP_BUS_BACKGROUND_MS
        isBus -> GAP_BUS_MS
        background -> GAP_TRAIN_BACKGROUND_MS
        else -> GAP_TRAIN_MS
    }

    /**
     * Raw JSON for a stop: fresh from the network, or the last answer if we fetched this stop
     * less than the minimum gap ago. Returns (raw, fetchedAt, fresh) or throws.
     */
    private fun rawFor(c: Context, isBus: Boolean, id: String, background: Boolean): Triple<String, Long, Boolean>? {
        val key = stopKey(isBus, id)
        val now = System.currentTimeMillis()
        val since = now - RouteStore.lastFetch(c, key)
        if (since >= 0L && since < gap(isBus, background)) {
            val mem = synchronized(memRaw) { memRaw[key] }
            return if (mem != null) Triple(mem.first, mem.second, false) else null
        }
        RouteStore.setLastFetch(c, key, now)
        val body = download(stopUrl(isBus, id))
        val board = parse(body, now)
        if (!board.isJson) throw IOException("Unexpected answer from the Worker")
        synchronized(memRaw) { memRaw[key] = Pair(body, now) }
        return Triple(body, now, true)
    }

    /**
     * Blocking fetch for a route. Never call on the main thread. Never throws.
     * [background] = widget/watch refreshes (bus stops at most every 5 minutes).
     * On success the raw body is cached for the route. On failure the last good cache is
     * returned (marked failed) if it still has future departures, otherwise an error board.
     */
    fun fetch(c: Context, route: Route, background: Boolean = false): Board {
        val now = System.currentTimeMillis()
        if (!route.hasStop) {
            return Board(false, if (route.isBus) "Pick a bus stop for this route" else "Pick a station for this route",
                emptyList(), null, now, failed = true)
        }
        val id = if (route.isBus) route.stopCode else route.stationName
        return try {
            val got = rawFor(c, route.isBus, id, background)
            val cached = cached(c, route)
            if (got == null) {
                // Rate-limited and nothing in memory: use what we have.
                cached ?: Board(false, "Checked a moment ago, try again shortly", emptyList(), null, now, failed = true)
            } else if (!got.third && cached != null && cached.fetchedAt >= got.second) {
                cached
            } else {
                RouteStore.saveCache(c, route.id, got.first, got.second)
                parse(got.first, got.second)
            }
        } catch (e: Exception) {
            val cached = cached(c, route)
            if (cached != null && !cached.textMode && cached.departures.any { it.dueMs > now }) cached.copy(failed = true)
            else Board(false, if (route.isBus) "Couldn't get bus times" else "Couldn't get train times",
                emptyList(), null, now, failed = true)
        }
    }

    /** Blocking fetch of a stop's whole board (route editor). Never throws. */
    fun fetchStop(c: Context, isBus: Boolean, id: String): Board {
        val now = System.currentTimeMillis()
        return try {
            val got = rawFor(c, isBus, id, false)
                ?: return Board(false, "Checked a moment ago, try again shortly", emptyList(), null, now, failed = true)
            parse(got.first, got.second)
        } catch (e: Exception) {
            Board(false, "Couldn't get live times for this stop", emptyList(), null, now, failed = true)
        }
    }

    private fun download(u: String): String {
        val conn = URL(u).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }.trim()
        } finally {
            conn.disconnect()
        }
    }

    /** Last cached board for the route, or null if nothing cached. */
    fun cached(c: Context, route: Route): Board? {
        val raw = RouteStore.cacheRaw(c, route.id) ?: return null
        val b = parse(raw, RouteStore.cacheAt(c, route.id))
        return if (b.isJson) b else null
    }

    fun parse(raw: String, fetchedAt: Long): Board {
        val body = raw.trim()
        if (body.startsWith("{")) {
            try {
                val o = JSONObject(body)
                if (o.has("error") && !o.has("departures")) {
                    return Board(false, str(o, "error") ?: "Error", emptyList(), null, fetchedAt, failed = true)
                }
                val arr = o.optJSONArray("departures")
                val list = ArrayList<Departure>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val d = arr.optJSONObject(i) ?: continue
                        val due = parseTime(str(d, "due")) ?: parseTime(str(d, "scheduled")) ?: continue
                        val status = str(d, "status") ?: ""
                        list.add(
                            Departure(
                                dueMs = due,
                                scheduledMs = parseTime(str(d, "scheduled")),
                                status = status,
                                delayMin = d.optInt("delayMin", 0),
                                cancelled = d.optBoolean("cancelled", false) ||
                                    status.contains("cancel", ignoreCase = true),
                                platform = str(d, "platform"),
                                dest = str(d, "dest"),
                                route = str(d, "route"),
                                realtime = d.optBoolean("realtime", true)
                            )
                        )
                    }
                }
                list.sortBy { it.dueMs }
                return Board(true, null, list, str(o, "alert"), fetchedAt)
            } catch (e: Exception) {
                // fall through
            }
        }
        val text = if (body.isEmpty()) "No answer from the times service" else "Unexpected answer from the times service"
        return Board(false, text, emptyList(), null, fetchedAt)
    }

    /** optString that treats missing, JSON null and blank as null. */
    private fun str(o: JSONObject, name: String): String? {
        if (!o.has(name) || o.isNull(name)) return null
        val s = o.optString(name, "").trim()
        return if (s.isEmpty()) null else s
    }

    private fun parseTime(s: String?): Long? {
        if (s == null) return null
        return try {
            OffsetDateTime.parse(s).toInstant().toEpochMilli()
        } catch (e: Exception) {
            try {
                Instant.parse(s).toEpochMilli()
            } catch (e2: Exception) {
                null
            }
        }
    }

    /** Departures that pass the route's filter (destinations / bus numbers). */
    fun matching(board: Board, route: Route): List<Departure> =
        board.departures.filter { route.includes(it) }

    /** Departures you can still make: due at least the route's travel time from now, not cancelled, and passing the filter. */
    fun catchable(board: Board, route: Route, nowMs: Long = System.currentTimeMillis()): List<Departure> =
        board.departures.filter {
            !it.cancelled && it.dueMs >= nowMs + route.travelMin * 60_000L && route.includes(it)
        }.sortedBy { it.dueMs }

    /** Whole minutes from now until [dueMs] (never negative). */
    fun minutesUntil(dueMs: Long, nowMs: Long = System.currentTimeMillis()): Int =
        ((dueMs - nowMs) / 60_000L).toInt().coerceAtLeast(0)

    /** Trains: "on time", "delayed 2 min". Buses: "on time", "2 min late". Or the Worker's own words. */
    fun statusPhrase(d: Departure, bus: Boolean = false): String = when {
        d.cancelled -> "cancelled"
        d.delayMin > 0 -> if (bus) "${d.delayMin} min late" else "delayed ${d.delayMin} min"
        d.delayed -> if (bus) "late" else "delayed"
        d.status.isBlank() || d.status.equals("on time", ignoreCase = true) -> "on time"
        else -> d.status.lowercase(Locale.getDefault())
    }

    /** "7:42 to Perth" / "Bus 38 to Cloverdale". */
    fun headline(d: Departure, route: Route): String {
        return if (route.isBus) {
            val num = d.route ?: route.include.singleOrNull()
            val bus = if (num != null) "Bus $num" else "Bus"
            if (d.dest != null) "$bus to ${d.dest}" else "$bus at ${clock(d.dueMs)}"
        } else {
            val to = d.dest ?: route.include.singleOrNull()
            if (to != null) "${clock(d.dueMs)} to $to" else "${clock(d.dueMs)} train"
        }
    }
}
