package com.greg.trainnudge

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

object Notifier {
    const val CH_TRAINS = "trains"
    const val CH_WATCH = "watching"
    const val WATCH_ID = 10

    fun ensureChannels(c: Context) {
        try {
            val nm = c.getSystemService(NotificationManager::class.java) ?: return
            nm.createNotificationChannel(
                NotificationChannel(CH_TRAINS, "Train times", NotificationManager.IMPORTANCE_HIGH)
            )
            val watch = NotificationChannel(CH_WATCH, "Watching", NotificationManager.IMPORTANCE_LOW)
            watch.description = "Shown while Train Nudge is watching for you leaving home or work"
            watch.setShowBadge(false)
            watch.setSound(null, null)
            watch.enableVibration(false)
            nm.createNotificationChannel(watch)
        } catch (e: Exception) {
            // ignore
        }
    }

    fun canNotify(c: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val nm = c.getSystemService(NotificationManager::class.java) ?: return false
        return nm.areNotificationsEnabled()
    }

    fun isShowing(c: Context, id: Int): Boolean = try {
        c.getSystemService(NotificationManager::class.java)?.activeNotifications?.any { it.id == id } ?: false
    } catch (e: Exception) {
        false
    }

    fun openApp(c: Context, routeId: String?, requestCode: Int): PendingIntent {
        val i = Intent(c, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (routeId != null) i.putExtra(MainActivity.EXTRA_ROUTE, routeId)
        return PendingIntent.getActivity(
            c, requestCode, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Status class of the chosen service, used to decide whether a refresh should alert again. */
    private fun statusClass(board: Trains.Board, route: Route, chosenKey: Long, first: Trains.Departure?): String {
        if (chosenKey != 0L) {
            val same = board.departures.firstOrNull { it.key == chosenKey && route.includes(it) }
            if (same != null) {
                if (same.cancelled) return "cancelled"
                if (same.delayed) return "delayed"
                return "ok"
            }
        }
        return when {
            first == null -> "none"
            first.delayed -> "delayed"
            else -> "ok"
        }
    }

    /**
     * Post (or update) the live notification for [route].
     * [refresh] = true for auto-refresh updates: quiet unless the status became Delayed/Cancelled.
     * Returns the due time (ms) of the chosen service, or 0 if none.
     */
    fun postRoute(c: Context, route: Route, board: Trains.Board, refresh: Boolean): Long {
        if (!canNotify(c)) return 0L
        ensureChannels(c)
        val nm = c.getSystemService(NotificationManager::class.java) ?: return 0L
        val now = System.currentTimeMillis()
        val b = Notification.Builder(c, CH_TRAINS)
            .setSmallIcon(if (route.isBus) R.drawable.ic_bus else R.drawable.ic_train)
            .setContentIntent(openApp(c, route.id, route.notifId))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)

        var chosenDue = 0L
        var alert = !refresh
        val kind = if (route.isBus) "bus" else "train"

        if (board.textMode) {
            val text = board.message
            b.setContentTitle(route.name.ifBlank { route.lineLabel() })
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
        } else {
            val catchable = Trains.catchable(board, route, now)
            val first = catchable.firstOrNull()
            val prevKey = RouteStore.chosenKey(c, route.id)
            val cls = statusClass(board, route, if (refresh) prevKey else 0L, first)
            if (refresh) {
                val prev = RouteStore.lastStatus(c, route.id)
                alert = cls != prev && (cls == "delayed" || cls == "cancelled")
            }
            RouteStore.setLastStatus(c, route.id, cls)

            val lines = ArrayList<String>()
            if (first == null) {
                val next = Trains.matching(board, route).firstOrNull { !it.cancelled && it.dueMs > now }
                val text = if (next != null) "Next $kind ${Trains.clock(next.dueMs)}" else "No departures listed"
                b.setContentTitle(if (route.isBus) "No more buses you can catch soon" else "No more trains you can catch soon")
                    .setContentText(text)
                lines.add(text)
                RouteStore.setChosenKey(c, route.id, 0L)
            } else {
                chosenDue = first.dueMs
                RouteStore.setChosenKey(c, route.id, first.key)
                val title = "${Trains.headline(first, route)} · ${Trains.statusPhrase(first, route.isBus)}"
                val spare = Trains.minutesUntil(first.dueMs, now) - route.travelMin
                val leave = if (spare <= 0) "Leave now" else "Leave now — $spare min spare"
                val second = catchable.getOrNull(1)
                val text = if (second != null) "$leave · then ${Trains.clock(second.dueMs)}" else leave
                b.setContentTitle(title)
                    .setContentText(text)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
                    .setWhen(first.dueMs)
                    .setShowWhen(true)
                    .setTimeoutAfter((first.dueMs - now).coerceAtLeast(0L) + 5 * 60_000L)
                lines.add(text)
                if (route.isBus) lines.add("Departs ${Trains.clock(first.dueMs)} · Stop ${route.stopCode}")
                else if (first.platform != null) lines.add("Platform ${first.platform}")
            }
            // Cancelled services from now until the chosen one (or the next 30 min).
            val until = if (chosenDue > 0L) chosenDue else now + 30 * 60_000L
            Trains.matching(board, route).filter { it.cancelled && it.dueMs >= now - 60_000L && it.dueMs <= until }
                .forEach { lines.add("${Trains.clock(it.key)} cancelled") }
            board.alert?.let { lines.add(it) }
            b.setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n")))
        }
        b.setOnlyAlertOnce(!alert)
        try {
            nm.notify(route.notifId, b.build())
        } catch (e: Exception) {
            // ignore (e.g. permission revoked mid-way)
        }
        return chosenDue
    }

    /**
     * One notification for several routes leaving from the same place (in list order; the first
     * route owns the notification id). Title = the soonest catchable option; one line per route,
     * e.g. "Bus 970 · 6 min (walk 2) — on time". A single route uses [postRoute].
     * Returns the due time (ms) of the soonest catchable service, or 0 if none.
     */
    fun postGroup(c: Context, items: List<Pair<Route, Trains.Board>>, refresh: Boolean): Long {
        if (items.isEmpty()) return 0L
        if (items.size == 1) return postRoute(c, items[0].first, items[0].second, refresh)
        if (!canNotify(c)) return 0L
        ensureChannels(c)
        val nm = c.getSystemService(NotificationManager::class.java) ?: return 0L
        val now = System.currentTimeMillis()
        val lead = items[0].first
        var alert = !refresh

        data class Option(val route: Route, val dep: Trains.Departure, val second: Trains.Departure?)

        val options = ArrayList<Option>()
        val lines = ArrayList<String>()
        for ((r, board) in items) {
            val catchable = if (board.textMode) emptyList<Trains.Departure>() else Trains.catchable(board, r, now)
            val first = catchable.firstOrNull()
            if (!board.textMode) {
                val cls = statusClass(board, r, if (refresh) RouteStore.chosenKey(c, r.id) else 0L, first)
                if (refresh) {
                    val prev = RouteStore.lastStatus(c, r.id)
                    if (cls != prev && (cls == "delayed" || cls == "cancelled")) alert = true
                }
                RouteStore.setLastStatus(c, r.id, cls)
                RouteStore.setChosenKey(c, r.id, first?.key ?: 0L)
            }
            val label = if (r.isBus) {
                val num = first?.route ?: r.include.singleOrNull()
                if (num != null) "Bus $num" else "Bus"
            } else {
                "Train ${r.stationShort}"
            }
            val travel = "${if (r.isBike) "bike" else "walk"} ${r.travelMin}"
            lines.add(
                when {
                    first != null ->
                        "$label · ${Trains.minutesUntil(first.dueMs, now)} min ($travel) — ${Trains.statusPhrase(first, r.isBus)}"
                    board.textMode -> "$label · ${board.message}"
                    else -> "$label · none you can catch soon ($travel)"
                }
            )
            if (first != null) options.add(Option(r, first, catchable.getOrNull(1)))
        }

        val best = options.minByOrNull { it.dep.dueMs }
        val b = Notification.Builder(c, CH_TRAINS)
            .setSmallIcon(if (best?.route?.isBus ?: lead.isBus) R.drawable.ic_bus else R.drawable.ic_train)
            .setContentIntent(openApp(c, (best?.route ?: lead).id, lead.notifId))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
        var chosenDue = 0L
        if (best == null) {
            b.setContentTitle("Nothing you can catch soon")
                .setContentText(lines.firstOrNull() ?: "No departures listed")
        } else {
            chosenDue = best.dep.dueMs
            val title = "${Trains.headline(best.dep, best.route)} · ${Trains.statusPhrase(best.dep, best.route.isBus)}"
            val spare = Trains.minutesUntil(best.dep.dueMs, now) - best.route.travelMin
            val leave = if (spare <= 0) "Leave now" else "Leave now — $spare min spare"
            b.setContentTitle(title)
                .setContentText("$leave · ${lines.size} options")
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setWhen(best.dep.dueMs)
                .setShowWhen(true)
                .setTimeoutAfter((best.dep.dueMs - now).coerceAtLeast(0L) + 5 * 60_000L)
            lines.add(0, leave)
        }
        items.flatMap { (_, board) -> listOfNotNull(board.alert) }.distinct().forEach { lines.add(it) }
        b.setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n")))
        b.setOnlyAlertOnce(!alert)
        try {
            nm.notify(lead.notifId, b.build())
        } catch (e: Exception) {
            // ignore
        }
        return chosenDue
    }

    /** Ongoing, silent notification for the leave-detection service. */
    fun watching(c: Context, text: String): Notification {
        ensureChannels(c)
        return Notification.Builder(c, CH_WATCH)
            .setSmallIcon(R.drawable.ic_train)
            .setContentTitle("Train Nudge")
            .setContentText(text)
            .setContentIntent(openApp(c, null, 50))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }
}
