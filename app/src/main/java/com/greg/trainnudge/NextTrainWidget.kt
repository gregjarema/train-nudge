package com.greg.trainnudge

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

/**
 * 1×1 round home-screen widget: just the minutes to the next two catchable trains,
 * e.g. "6m" over "13m". "–" when there's nothing to show.
 */
class NextTrainWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        render(context, appWidgetManager, appWidgetIds)
        WidgetWork.ensurePeriodic(context)
        maybeFetch(context)
    }

    override fun onEnabled(context: Context) {
        WidgetWork.ensurePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        WidgetWork.cancel(context)
        cancelTick(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TICK) {
            updateAll(context)
            maybeFetch(context)
        }
    }

    companion object {
        const val ACTION_TICK = "com.greg.trainnudge.WIDGET_TICK"

        private fun ids(c: Context): IntArray =
            AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, NextTrainWidget::class.java))

        fun hasWidgets(c: Context): Boolean = try { ids(c).isNotEmpty() } catch (e: Exception) { false }

        /** Redraw every widget from the cache. Safe from any thread. */
        fun updateAll(c: Context) {
            try {
                val ids = ids(c)
                if (ids.isEmpty()) { cancelTick(c); return }
                render(c, AppWidgetManager.getInstance(c), ids)
            } catch (e: Exception) { }
        }

        /** Line 1 and (optional) line 2 for the widget. */
        fun lines(c: Context, nowMs: Long = System.currentTimeMillis()): Pair<String, String?> {
            val trip = Trips.relevant(c, nowMs)
            val cfg = TripStore.load(c, trip)
            val board = Trains.cached(c, trip) ?: return Pair("–", null)
            if (board.textMode) return Pair("–", null)
            val next = Trains.catchable(board, cfg.walkMin, nowMs).take(2)
            if (next.isEmpty()) return Pair("–", null)
            val first = "${Trains.minutesUntil(next[0].dueMs, nowMs)}m"
            val second = next.getOrNull(1)?.let { "${Trains.minutesUntil(it.dueMs, nowMs)}m" }
            return Pair(first, second)
        }

        private fun render(c: Context, mgr: AppWidgetManager, ids: IntArray) {
            try {
                val (l1, l2) = lines(c)
                val views = RemoteViews(c.packageName, R.layout.widget_next_train)
                views.setTextViewText(R.id.widget_line1, l1)
                if (l2 != null) {
                    views.setTextViewText(R.id.widget_line2, l2)
                    views.setViewVisibility(R.id.widget_line2, View.VISIBLE)
                } else {
                    views.setViewVisibility(R.id.widget_line2, View.GONE)
                }
                // Tap: open the app, which fetches fresh times straight away.
                val open = Intent(c, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_REFRESH, true)
                val pi = PendingIntent.getActivity(
                    c, 300, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.widget_root, pi)
                mgr.updateAppWidget(ids, views)
            } catch (e: Exception) { }
            scheduleTick(c)
        }

        private fun tickIntent(c: Context): PendingIntent = PendingIntent.getBroadcast(
            c, 200,
            Intent(c, NextTrainWidget::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        /**
         * Non-wakeup alarm at the next minute boundary: updates while the screen is on,
         * costs nothing while the phone sleeps.
         */
        private fun scheduleTick(c: Context) {
            try {
                val am = c.getSystemService(AlarmManager::class.java) ?: return
                val now = System.currentTimeMillis()
                val next = (now / 60_000L + 1) * 60_000L + 500L
                am.set(AlarmManager.RTC, next, tickIntent(c))
            } catch (e: Exception) { }
        }

        private fun cancelTick(c: Context) {
            try {
                c.getSystemService(AlarmManager::class.java)?.cancel(tickIntent(c))
            } catch (e: Exception) { }
        }

        /** Network refresh when the cache is old and we're within ±30 min of a window. */
        private fun maybeFetch(c: Context) {
            try {
                val now = System.currentTimeMillis()
                val cfg = TripStore.load(c, Trips.relevant(c, now))
                if (cfg.enabled && cfg.nearWindow(now) && now - TripStore.cacheAt(c, cfg.trip) > WidgetWork.STALE_MS) {
                    WidgetWork.fetchSoon(c)
                }
            } catch (e: Exception) { }
        }
    }
}
