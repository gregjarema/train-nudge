package com.greg.trainnudge

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** Long-press app icon shortcuts: one per route (up to 4), each opening the app on that route. */
object Shortcuts {
    private const val MAX = 4

    fun update(c: Context) {
        try {
            val app = c.applicationContext
            val limit = try {
                ShortcutManagerCompat.getMaxShortcutCountPerActivity(app).coerceIn(1, MAX)
            } catch (e: Exception) {
                MAX
            }
            val routes = RouteStore.loadAll(app).filter { it.hasStop }
                .sortedBy { if (it.enabled) 0 else 1 }
                .take(limit)
            val list = routes.mapIndexed { i, r ->
                val intent = Intent(app, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .putExtra(MainActivity.EXTRA_ROUTE, r.id)
                val short = r.name.ifBlank { r.lineLabel() }.take(25)
                val long = r.lineLabel().take(45)
                ShortcutInfoCompat.Builder(app, "route_" + r.id)
                    .setShortLabel(short.ifBlank { "Route" })
                    .setLongLabel(long.ifBlank { short.ifBlank { "Route" } })
                    .setIcon(IconCompat.createWithResource(app, R.mipmap.ic_launcher))
                    .setIntent(intent)
                    .setRank(i)
                    .build()
            }
            ShortcutManagerCompat.setDynamicShortcuts(app, list)
        } catch (e: Exception) {
            // rate-limited or unsupported launcher: ignore
        }
    }
}
