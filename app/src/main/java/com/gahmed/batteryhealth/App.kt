package com.gahmed.batteryhealth

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifier.ensureChannel(this)
        DailyJob.schedule(this)
    }
}
