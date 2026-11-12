package com.greg.trainnudge

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Use the phone's Material You palette where available (Android 12+).
        DynamicColors.applyToActivitiesIfAvailable(this)
        TripStore.migrate(this)
        Notifier.ensureChannels(this)
    }
}
