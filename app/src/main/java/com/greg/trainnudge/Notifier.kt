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

    fun openApp(c: Context, trip: Trip?): PendingIntent {
        val i = Intent(c, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (trip != null) i.putExtra(MainActivity.EXTRA_TRIP, trip.key)
        return PendingIntent.getActivity(
            c, 50 + (trip?.notifId ?: 0), i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Status class of the chosen train, used to decide whether a refresh should alert again. */
    private fun statusClass(board: Trains.Board, chosenKey: Long, first: Trains.Departure?): String {
        if (chosenKey != 0L) {
            val same = board.departures.firstOrNull { it.key == chosenKey }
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
     * Post (or update) the live train notification for [trip].
     * [refresh] = true for auto-refresh updates: quiet unless the status became Delayed/Cancelled.
     * Returns the due time (ms) of the chosen train, or 0 if none.
     */
    fun postTrip(c: Context, trip: Trip, board: Trains.Board, walkMin: Int, refresh: Boolean): Long {
        if (!canNotify(c)) return 0L
        ensureChannels(c)
        val nm = c.getSystemService(NotificationManager::class.java) ?: return 0L
        val now = System.currentTimeMillis()
        val b = Notification.Builder(c, CH_TRAINS)
            .setSmallIcon(R.drawable.ic_train)
            .setContentIntent(openApp(c, trip))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)

        var chosenDue = 0L
        var alert = !refresh

        if (board.textMode) {
            val text = if (board.isJson) board.message else (board.text ?: "Couldn't get train times")
            b.setContentTitle(trip.textTitle)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
        } else {
            val catchable = Trains.catchable(board, walkMin, now)
            val first = catchable.firstOrNull()
            val prevKey = TripStore.chosenKey(c, trip)
            val cls = statusClass(board, if (refresh) prevKey else 0L, first)
            if (refresh) {
                val prev = TripStore.lastStatus(c, trip)
                alert = cls != prev && (cls == "delayed" || cls == "cancelled")
            }
            TripStore.setLastStatus(c, trip, cls)

            val lines = ArrayList<String>()
            if (first == null) {
                val next = board.departures.firstOrNull { !it.cancelled && it.dueMs > now }
                val text = if (next != null) "Next train ${Trains.clock(next.dueMs)}" else "No departures listed"
                b.setContentTitle("No more trains you can catch soon").setContentText(text)
                lines.add(text)
                TripStore.setChosenKey(c, trip, 0L)
            } else {
                chosenDue = first.dueMs
                TripStore.setChosenKey(c, trip, first.key)
                val title = "${Trains.clock(first.dueMs)} to ${trip.destination} · ${Trains.statusPhrase(first)}"
                val spare = Trains.minutesUntil(first.dueMs, now) - walkMin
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
                if (first.platform != null) lines.add("Platform ${first.platform}")
            }
            // Cancelled services from now until the chosen train (or the next 30 min).
            val until = if (chosenDue > 0L) chosenDue else now + 30 * 60_000L
            board.departures.filter { it.cancelled && it.dueMs >= now - 60_000L && it.dueMs <= until }
                .forEach { lines.add("${Trains.clock(it.key)} cancelled") }
            board.alert?.let { lines.add(it) }
            b.setStyle(Notification.BigTextStyle().bigText(lines.joinToString("\n")))
        }
        b.setOnlyAlertOnce(!alert)
        try {
            nm.notify(trip.notifId, b.build())
        } catch (e: Exception) {
            // ignore (e.g. permission revoked mid-way)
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
            .setContentIntent(openApp(c, null))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }
}
