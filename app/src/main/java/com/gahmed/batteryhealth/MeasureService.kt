package com.gahmed.batteryhealth

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/**
 * Measures one charge, started by the user. It can wait up to an hour for the charger, then samples
 * every 10 seconds and at each new level, and stops on unplug, full, a charge limit or 8 hours.
 * Everything here runs on the main thread.
 */
class MeasureService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            check(timed = true)
            if (running === this@MeasureService) handler.postDelayed(this, SAMPLE_MS)
        }
    }
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = check(timed = false)
    }

    private val samples = mutableListOf<Sample>()
    private var receiving = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var startedWall = 0L
    private var startedAt = 0L
    private var pluggedAt: Long? = null
    private var unpluggedAt: Long? = null
    private var highestLevel = -1
    private var highestAt = 0L
    private var span = 0
    private var shownText = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires this straight after every start, even one that only stops it.
        try {
            startForeground(Notifier.ID_MEASURING, Notifier.measuring(this, statusText()))
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't go to the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            if (running === this) stopByUser() else close()
        } else if (running !== this) {
            begin()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (running === this) finish(EndReason.INTERRUPTED)
        release()
        super.onDestroy()
    }

    private fun begin() {
        running = this
        samples.clear()
        pluggedAt = null
        unpluggedAt = null
        highestLevel = -1
        span = 0
        startedWall = System.currentTimeMillis()
        startedAt = SystemClock.elapsedRealtime()
        Prefs(this).measuringSince = startedWall
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), RECEIVER_NOT_EXPORTED)
        receiving = true
        handler.post(tick)
    }

    private fun check(timed: Boolean) {
        if (running !== this) return
        val now = SystemClock.elapsedRealtime()
        val battery = BatteryReader.read(applicationContext)
        val level = battery.levelPercent ?: return
        val plugged = battery.pluggedInto != null

        if (pluggedAt == null) {
            if (!plugged) {
                if (now - startedAt > WAIT_FOR_CHARGER_MS) finish(EndReason.NOT_PLUGGED_IN) else showStatus()
                return
            }
            pluggedAt = now
            keepAwake()
        }

        val newLevel = level != samples.lastOrNull()?.level
        if (timed || newLevel) {
            samples += Sample(now, level, battery.counterRaw, battery.currentRaw, battery.temperatureTenths)
        }
        if (level > highestLevel) {
            highestLevel = level
            highestAt = now
            span = CapacityEstimator.measure(samples, 0, 0, EndReason.STOPPED).span
        }

        // Fast chargers drop out for a moment while they negotiate, so allow a short break.
        if (plugged) {
            unpluggedAt = null
        } else if (unpluggedAt == null) {
            unpluggedAt = now
            handler.postDelayed({ check(timed = true) }, UNPLUG_GRACE_MS + 100)
        }

        val off = unpluggedAt
        when {
            off != null && now - off >= UNPLUG_GRACE_MS -> finish(EndReason.UNPLUGGED)
            plugged && (level >= 100 || battery.charge == Charge.FULL) -> finish(EndReason.FULL)
            span >= CapacityEstimator.MIN_SPAN && now - highestAt >= LEVEL_STOPPED_MS -> finish(EndReason.LEVEL_STOPPED)
            now - (pluggedAt ?: now) >= LONGEST_MS -> finish(EndReason.TIMEOUT)
            else -> showStatus()
        }
    }

    private fun stopByUser() {
        // Nothing has been measured before the charger goes in, so there's nothing to save.
        if (pluggedAt == null) close() else finish(EndReason.STOPPED)
    }

    private fun finish(reason: EndReason) {
        try {
            History.addRun(this, CapacityEstimator.measure(samples, startedWall, System.currentTimeMillis(), reason))
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save the measured charge", e)
        }
        close()
    }

    private fun close() {
        release()
        if (running === this) {
            running = null
            Prefs(this).measuringSince = 0
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun release() {
        handler.removeCallbacksAndMessages(null)
        if (receiving) {
            unregisterReceiver(batteryReceiver)
            receiving = false
        }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun keepAwake() {
        wakeLock = systemService<PowerManager>()
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BatteryHealth:measure")
            .apply { acquire(LONGEST_MS) }
    }

    private fun showStatus() {
        val text = statusText()
        if (text == shownText) return
        shownText = text
        Notifier.update(this, text)
    }

    private fun statusText(): String {
        val first = samples.firstOrNull()
        val last = samples.lastOrNull()
        return when {
            first == null || last == null -> "Plug in the charger to begin."
            span >= CapacityEstimator.MIN_SPAN ->
                "${first.level}% → ${last.level}%. Enough for a result. Unplug when you like."
            else -> "${first.level}% → ${last.level}%. $span of ${CapacityEstimator.MIN_SPAN} points measured."
        }
    }

    companion object {
        private const val TAG = "MeasureService"
        const val ACTION_STOP = "com.gahmed.batteryhealth.STOP"

        private const val SAMPLE_MS = 10_000L
        private const val UNPLUG_GRACE_MS = 20_000L
        private const val WAIT_FOR_CHARGER_MS = 60 * 60_000L
        private const val LEVEL_STOPPED_MS = 45 * 60_000L
        private const val LONGEST_MS = 8 * 60 * 60_000L

        private var running: MeasureService? = null

        val isRunning: Boolean get() = running != null

        fun status(): String? = running?.statusText()

        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, MeasureService::class.java))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start measuring", e)
            false
        }

        fun stop() {
            running?.stopByUser()
        }

        /** Called when the app opens: saves a charge whose measuring was killed, so it isn't silently lost. */
        fun saveIfCutOff(context: Context) {
            val prefs = Prefs(context)
            val since = prefs.measuringSince
            if (since == 0L || isRunning) return
            History.addRun(context, ChargeRun(since, System.currentTimeMillis(), EndReason.INTERRUPTED))
            prefs.measuringSince = 0
        }
    }
}
