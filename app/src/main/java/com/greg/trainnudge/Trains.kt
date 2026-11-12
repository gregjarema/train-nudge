package com.greg.trainnudge

import android.content.Context
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Talks to the Cloudflare Worker and parses its answer (JSON, or plain text from the old Worker). */
object Trains {

    data class Departure(
        val dueMs: Long,
        val scheduledMs: Long?,
        val status: String,
        val delayMin: Int,
        val cancelled: Boolean,
        val platform: String?
    ) {
        /** Stable identity for a service: scheduled time if known, else due time. */
        val key: Long get() = scheduledMs ?: dueMs
        val delayed: Boolean get() = !cancelled && (delayMin > 0 || status.contains("delay", ignoreCase = true))
    }

    data class Board(
        /** True when the Worker answered with usable JSON. */
        val isJson: Boolean,
        /** Plain-text message (text mode), or null. */
        val text: String?,
        val departures: List<Departure>,
        val alert: String?,
        val fetchedAt: Long,
        val failed: Boolean = false
    ) {
        /** No departure list to work with: show [message] as-is. */
        val textMode: Boolean get() = !isJson || departures.isEmpty()
        val message: String get() = text ?: alert ?: "No departures listed"
    }

    private val PERTH_ZONE: ZoneId = ZoneId.of("Australia/Perth")
    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm", Locale.US).withZone(PERTH_ZONE)

    fun clock(ms: Long): String = CLOCK.format(Instant.ofEpochMilli(ms))

    fun url(trip: Trip): String = Geo.TRAINS_URL + "?stop=" + trip.stop + "&towards=" + trip.towards

    /**
     * Blocking network fetch. Never call on the main thread. Never throws.
     * On success the raw body is cached for the trip. On failure returns the cached board
     * if it still has future departures, otherwise an error board.
     */
    fun fetch(c: Context, trip: Trip): Board {
        return try {
            val body = download(url(trip))
            val now = System.currentTimeMillis()
            TripStore.saveCache(c, trip, body, now)
            parse(body, now)
        } catch (e: Exception) {
            val cached = cached(c, trip)
            val now = System.currentTimeMillis()
            if (cached != null && !cached.textMode && cached.departures.any { it.dueMs > now }) cached
            else Board(false, "Couldn't get train times", emptyList(), null, now, failed = true)
        }
    }

    private fun download(u: String): String {
        val conn = URL(u).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("Accept", "application/json, text/plain;q=0.9")
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }.trim()
        } finally {
            conn.disconnect()
        }
    }

    /** Last cached board for the trip, or null if nothing cached. */
    fun cached(c: Context, trip: Trip): Board? {
        val raw = TripStore.cacheRaw(c, trip) ?: return null
        return parse(raw, TripStore.cacheAt(c, trip))
    }

    fun parse(raw: String, fetchedAt: Long): Board {
        val body = raw.trim()
        if (body.startsWith("{")) {
            try {
                val o = JSONObject(body)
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
                                platform = str(d, "platform")
                            )
                        )
                    }
                }
                list.sortBy { it.dueMs }
                return Board(true, null, list, str(o, "alert"), fetchedAt)
            } catch (e: Exception) {
                // fall through to text mode
            }
        }
        val text = if (body.isEmpty()) "No answer from the train service" else body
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

    /** Departures you can still make: due at least [walkMin] from now and not cancelled. */
    fun catchable(board: Board, walkMin: Int, nowMs: Long = System.currentTimeMillis()): List<Departure> =
        board.departures.filter { !it.cancelled && it.dueMs >= nowMs + walkMin * 60_000L }.sortedBy { it.dueMs }

    /** Whole minutes from now until [dueMs] (never negative). */
    fun minutesUntil(dueMs: Long, nowMs: Long = System.currentTimeMillis()): Int =
        ((dueMs - nowMs) / 60_000L).toInt().coerceAtLeast(0)

    /** "on time", "delayed 2 min", "delayed" or the Worker's own words. */
    fun statusPhrase(d: Departure): String = when {
        d.cancelled -> "cancelled"
        d.delayMin > 0 -> "delayed ${d.delayMin} min"
        d.delayed -> "delayed"
        d.status.isBlank() || d.status.equals("on time", ignoreCase = true) -> "on time"
        else -> d.status.lowercase(Locale.getDefault())
    }
}
