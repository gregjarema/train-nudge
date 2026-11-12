package com.greg.trainnudge

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Use the phone's Material You palette where available (Android 12+).
        DynamicColors.applyToActivitiesIfAvailable(this)
        try { RouteStore.migrate(this) } catch (e: Exception) { }
        Notifier.ensureChannels(this)
        // Background: fill in station coordinates and work out travel times (first v3 run).
        try { Routes.maintainAsync(this) { Routes.applyAll(this) } } catch (e: Exception) { }
    }
}
