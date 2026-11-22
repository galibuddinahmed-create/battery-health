package com.gahmed.batteryhealth

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        DailyJob.schedule(this)
    }
}
