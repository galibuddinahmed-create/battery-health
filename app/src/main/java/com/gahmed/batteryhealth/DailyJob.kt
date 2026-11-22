package com.gahmed.batteryhealth

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log

/**
 * Saves the day's reading without the app being open. It runs twice a day because HyperOS skips
 * jobs; History keeps only the first reading of each day. Opening the app saves one as well.
 */
class DailyJob : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        try {
            History.record(this, BatteryReader.read(applicationContext))
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save the daily reading", e)
        }
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    companion object {
        private const val TAG = "DailyJob"
        private const val JOB_ID = 1
        private const val PERIOD_MS = 12 * 60 * 60_000L

        fun schedule(context: Context) {
            val scheduler = context.systemService<JobScheduler>()
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, DailyJob::class.java))
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .build()
            try {
                scheduler.schedule(job)
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't schedule the daily reading", e)
            }
        }
    }
}
