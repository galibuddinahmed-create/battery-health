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
import kotlin.math.roundToInt

/** Live progress of an active charge measurement, read by MainActivity. */
data class LiveMeasure(
    val waitingForCharger: Boolean,
    val startLevel: Int?,
    val currentLevel: Int?,
    val span: Int,
    val targetSpan: Int,
    val elapsedMs: Long,
    val previewMah: Int?,
    val statusText: String,
    val automatic: Boolean = false,
)

/**
 * Measures charges in two modes:
 * - Manual: user taps "Measure this charge"; waits up to 1 h for the charger, samples every 3 s and
 *   at each level change, then saves and stops.
 * - Auto-measure (opt-in): stays in silent standby (no wake lock, no timer) listening for the
 *   charger. Plugging in at <= 54% automatically records the charge and returns to standby when done.
 * Everything here runs on the main thread.
 */
class MeasureService : Service() {

    private enum class Mode { MANUAL, STANDBY, AUTO_ACTIVE }

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (running === this@MeasureService && mode != Mode.STANDBY) {
                checkActive(timed = true)
                if (running === this@MeasureService && mode != Mode.STANDBY) {
                    handler.postDelayed(this, SAMPLE_MS)
                }
            }
        }
    }
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (running !== this@MeasureService) return
            if (mode == Mode.STANDBY) checkStandby() else checkActive(timed = false)
        }
    }

    private var mode = Mode.MANUAL
    private val samples = mutableListOf<Sample>()
    private var receiving = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var startedWall = 0L
    private var startedAt = 0L
    private var pluggedAt: Long? = null
    private var unpluggedAt: Long? = null
    private var sampleCountAtUnplug: Int? = null
    private var highestLevel = -1
    private var highestAt = 0L
    private var span = 0
    private var previewMah: Int? = null
    private var shownText = ""
    private var awaitingUnplug = false
    private var skippedHighLevel = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val autoEnabled = Prefs(this).autoMeasure
        val initialStandby = when {
            running === this && mode == Mode.STANDBY && action != ACTION_MANUAL -> true
            running !== this && (action == ACTION_AUTO || (action == null && autoEnabled)) -> true
            else -> false
        }

        // Android requires startForeground immediately after every startForegroundService call.
        try {
            val notif = if (initialStandby) Notifier.standby(this) else Notifier.measuring(this, statusText())
            startForeground(Notifier.ID_MEASURING, notif)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't go to the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_DISABLE_AUTO -> {
                Prefs(this).autoMeasure = false
                if (running === this) {
                    when (mode) {
                        Mode.AUTO_ACTIVE -> finishActive(EndReason.STOPPED, stayInStandby = false)
                        Mode.MANUAL -> stopByUser()
                        Mode.STANDBY -> close()
                    }
                } else {
                    close()
                }
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                if (running === this) {
                    when (mode) {
                        Mode.AUTO_ACTIVE -> {
                            awaitingUnplug = true
                            finishActive(EndReason.STOPPED, stayInStandby = Prefs(this).autoMeasure)
                        }
                        Mode.MANUAL -> stopByUser()
                        Mode.STANDBY -> if (!Prefs(this).autoMeasure) close()
                    }
                } else {
                    close()
                }
            }
            ACTION_AUTO -> {
                if (!autoEnabled) {
                    if (running !== this) close()
                    return START_NOT_STICKY
                }
                if (running !== this) beginStandby()
            }
            ACTION_MANUAL -> {
                if (running !== this || mode == Mode.STANDBY) beginManual()
            }
            else -> {
                // Sticky restart (intent == null) or legacy start intent.
                if (running !== this) {
                    if (autoEnabled && intent == null) {
                        beginStandby()
                    } else if (intent != null) {
                        beginManual()
                    } else {
                        close()
                        return START_NOT_STICKY
                    }
                }
            }
        }
        return if (Prefs(this).autoMeasure) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        if (running === this && mode != Mode.STANDBY) {
            finishActive(EndReason.INTERRUPTED, stayInStandby = false)
        }
        releaseAll()
        if (running === this) running = null
        super.onDestroy()
    }

    private fun beginManual() {
        running = this
        mode = Mode.MANUAL
        awaitingUnplug = false
        skippedHighLevel = false
        clearActiveSession()
        releaseWakeLock()
        handler.removeCallbacksAndMessages(null)
        startedWall = System.currentTimeMillis()
        startedAt = SystemClock.elapsedRealtime()
        Prefs(this).measuringSince = startedWall
        ensureReceiver()
        showMeasuringForeground()
        handler.post(tick)
    }

    private fun beginStandby(awaitUnplug: Boolean = false) {
        running = this
        mode = Mode.STANDBY
        awaitingUnplug = awaitUnplug
        skippedHighLevel = false
        clearActiveSession()
        releaseWakeLock()
        handler.removeCallbacksAndMessages(null)
        Prefs(this).measuringSince = 0
        ensureReceiver()
        shownText = ""
        showStandbyForeground()
        checkStandby()
    }

    private fun beginAutoActive(battery: Snapshot, level: Int) {
        val now = SystemClock.elapsedRealtime()
        mode = Mode.AUTO_ACTIVE
        clearActiveSession()
        startedWall = System.currentTimeMillis()
        startedAt = now
        pluggedAt = now
        Prefs(this).measuringSince = startedWall
        keepAwake()
        samples += Sample(now, level, battery.counterRaw, battery.currentRaw, battery.temperatureTenths)
        highestLevel = level
        highestAt = now
        shownText = ""
        showMeasuringForeground()
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed(tick, SAMPLE_MS)
    }

    private fun checkStandby() {
        if (running !== this || mode != Mode.STANDBY) return
        val battery = BatteryReader.read(applicationContext)
        val level = battery.levelPercent ?: return
        val plugged = battery.pluggedInto != null

        if (!plugged) {
            awaitingUnplug = false
            skippedHighLevel = false
            return
        }
        if (awaitingUnplug) return
        if (Prefs(this).ratedMah == null) return

        if (level > CapacityEstimator.HIGHEST_START) {
            skippedHighLevel = true
            return
        }
        skippedHighLevel = false
        beginAutoActive(battery, level)
    }

    private fun checkActive(timed: Boolean) {
        if (running !== this || mode == Mode.STANDBY) return
        val now = SystemClock.elapsedRealtime()
        val battery = BatteryReader.read(applicationContext)
        val level = battery.levelPercent ?: return
        val plugged = battery.pluggedInto != null

        if (pluggedAt == null) {
            if (!plugged) {
                if (now - startedAt > WAIT_FOR_CHARGER_MS) {
                    finishActive(EndReason.NOT_PLUGGED_IN, stayInStandby = Prefs(this).autoMeasure)
                } else {
                    showStatus()
                }
                return
            }
            pluggedAt = now
            keepAwake()
        }

        // Fast chargers drop out for a moment while they negotiate, so allow a short break.
        // Remember where unplugging started so grace-period samples don't taint a finished run.
        if (plugged) {
            unpluggedAt = null
            sampleCountAtUnplug = null
        } else if (unpluggedAt == null) {
            unpluggedAt = now
            sampleCountAtUnplug = samples.size
            handler.postDelayed({ checkActive(timed = true) }, UNPLUG_GRACE_MS + 100)
        }

        val newLevel = level != samples.lastOrNull()?.level
        if (timed || newLevel) {
            samples += Sample(now, level, battery.counterRaw, battery.currentRaw, battery.temperatureTenths)
        }
        if (plugged && level > highestLevel) {
            highestLevel = level
            highestAt = now
            val partial = CapacityEstimator.measure(samples, 0, 0, EndReason.STOPPED)
            span = partial.span
            previewMah = if (span >= PREVIEW_MIN_SPAN) {
                (partial.counterMah ?: partial.currentMah)?.roundToInt()
            } else {
                null
            }
        }

        val stayAuto = Prefs(this).autoMeasure
        val off = unpluggedAt
        when {
            off != null && now - off >= UNPLUG_GRACE_MS -> finishActive(EndReason.UNPLUGGED, stayInStandby = stayAuto)
            plugged && (level >= 100 || battery.charge == Charge.FULL) -> {
                awaitingUnplug = true
                finishActive(EndReason.FULL, stayInStandby = stayAuto)
            }
            span >= CapacityEstimator.MIN_SPAN && now - highestAt >= LEVEL_STOPPED_MS -> {
                awaitingUnplug = true
                finishActive(EndReason.LEVEL_STOPPED, stayInStandby = stayAuto)
            }
            now - (pluggedAt ?: now) >= LONGEST_MS -> {
                awaitingUnplug = true
                finishActive(EndReason.TIMEOUT, stayInStandby = stayAuto)
            }
            else -> showStatus()
        }
    }

    private fun stopByUser() {
        val stayAuto = Prefs(this).autoMeasure
        // Nothing has been measured before the charger goes in, so there's nothing to save.
        if (pluggedAt == null) {
            if (stayAuto) beginStandby(awaitUnplug = false) else close()
        } else {
            awaitingUnplug = true
            finishActive(EndReason.STOPPED, stayInStandby = stayAuto)
        }
    }

    private fun finishActive(reason: EndReason, stayInStandby: Boolean) {
        val wasAuto = mode == Mode.AUTO_ACTIVE
        try {
            val recorded = if (reason == EndReason.UNPLUGGED) {
                sampleCountAtUnplug?.let { samples.take(it) } ?: samples
            } else {
                samples
            }
            val run = CapacityEstimator.measure(recorded, startedWall, System.currentTimeMillis(), reason)
            // In auto-measure mode, silently ignore brief top-ups (< MIN_SPAN) so history stays clean.
            val shouldSave = !wasAuto || run.span >= CapacityEstimator.MIN_SPAN
            if (shouldSave) {
                History.addRun(this, run)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't save the measured charge", e)
        }
        Prefs(this).measuringSince = 0
        if (stayInStandby && Prefs(this).autoMeasure) {
            beginStandby(awaitUnplug = awaitingUnplug)
        } else {
            close()
        }
    }

    private fun close() {
        releaseAll()
        if (running === this) {
            running = null
            Prefs(this).measuringSince = 0
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun clearActiveSession() {
        samples.clear()
        pluggedAt = null
        unpluggedAt = null
        sampleCountAtUnplug = null
        highestLevel = -1
        highestAt = 0L
        span = 0
        previewMah = null
    }

    private fun ensureReceiver() {
        if (receiving) return
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), RECEIVER_NOT_EXPORTED)
        receiving = true
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun releaseAll() {
        handler.removeCallbacksAndMessages(null)
        if (receiving) {
            unregisterReceiver(batteryReceiver)
            receiving = false
        }
        releaseWakeLock()
    }

    private fun keepAwake() {
        if (wakeLock?.isHeld == true) return
        wakeLock = systemService<PowerManager>()
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BatteryHealth:measure")
            .apply { acquire(LONGEST_MS) }
    }

    private fun showStandbyForeground() {
        try {
            startForeground(Notifier.ID_MEASURING, Notifier.standby(this))
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't update standby notification", e)
        }
    }

    private fun showMeasuringForeground() {
        val text = statusText()
        shownText = text
        try {
            startForeground(Notifier.ID_MEASURING, Notifier.measuring(this, text))
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't update measuring notification", e)
        }
    }

    private fun showStatus() {
        if (mode == Mode.STANDBY) return
        val text = statusText()
        if (text == shownText) return
        shownText = text
        Notifier.update(this, text)
    }

    private fun live(): LiveMeasure? {
        if (mode == Mode.STANDBY) return null
        val first = samples.firstOrNull()
        val last = samples.lastOrNull()
        val pluggedStart = pluggedAt
        val elapsed = if (pluggedStart != null) {
            (SystemClock.elapsedRealtime() - pluggedStart).coerceAtLeast(0L)
        } else {
            0L
        }
        return LiveMeasure(
            waitingForCharger = pluggedAt == null,
            startLevel = first?.level,
            currentLevel = last?.level,
            span = span,
            targetSpan = CapacityEstimator.MIN_SPAN,
            elapsedMs = elapsed,
            previewMah = previewMah,
            statusText = statusText(),
            automatic = mode == Mode.AUTO_ACTIVE,
        )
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
        const val ACTION_MANUAL = "com.gahmed.batteryhealth.MANUAL"
        const val ACTION_AUTO = "com.gahmed.batteryhealth.AUTO"
        const val ACTION_STOP = "com.gahmed.batteryhealth.STOP"
        const val ACTION_DISABLE_AUTO = "com.gahmed.batteryhealth.DISABLE_AUTO"

        private const val SAMPLE_MS = 3_000L
        private const val UNPLUG_GRACE_MS = 20_000L
        private const val WAIT_FOR_CHARGER_MS = 60 * 60_000L
        private const val LEVEL_STOPPED_MS = 45 * 60_000L
        private const val LONGEST_MS = 8 * 60 * 60_000L
        private const val PREVIEW_MIN_SPAN = 15

        private var running: MeasureService? = null

        val isRunning: Boolean get() = running != null

        val isActivelyMeasuring: Boolean get() = running?.let { it.mode != Mode.STANDBY } ?: false

        val isInStandby: Boolean get() = running?.mode == Mode.STANDBY

        val isSkippingHighLevel: Boolean get() = running?.let { it.mode == Mode.STANDBY && it.skippedHighLevel } ?: false

        fun status(): String? = running?.takeIf { it.mode != Mode.STANDBY }?.statusText()

        fun liveStatus(): LiveMeasure? = running?.live()

        fun start(context: Context): Boolean = startWithAction(context, ACTION_MANUAL)

        fun startAuto(context: Context): Boolean = startWithAction(context, ACTION_AUTO)

        fun ensureAutoRunning(context: Context) {
            if (Prefs(context).autoMeasure && !isRunning) {
                startAuto(context)
            }
        }

        fun disableAuto(context: Context) {
            Prefs(context).autoMeasure = false
            val current = running ?: return
            when (current.mode) {
                Mode.STANDBY -> current.close()
                Mode.AUTO_ACTIVE -> current.finishActive(EndReason.STOPPED, stayInStandby = false)
                Mode.MANUAL -> Unit
            }
        }

        fun stop() {
            val current = running ?: return
            when (current.mode) {
                Mode.MANUAL -> current.stopByUser()
                Mode.AUTO_ACTIVE -> {
                    current.awaitingUnplug = true
                    current.finishActive(EndReason.STOPPED, stayInStandby = Prefs(current).autoMeasure)
                }
                Mode.STANDBY -> Unit
            }
        }

        private fun startWithAction(context: Context, action: String): Boolean = try {
            context.startForegroundService(Intent(context, MeasureService::class.java).setAction(action))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start measuring ($action)", e)
            false
        }

        /** Called when the app opens: saves a charge whose measuring was killed, so it isn't silently lost. */
        fun saveIfCutOff(context: Context) {
            val prefs = Prefs(context)
            val since = prefs.measuringSince
            if (since == 0L || isActivelyMeasuring) return
            History.addRun(context, ChargeRun(since, System.currentTimeMillis(), EndReason.INTERRUPTED))
            prefs.measuringSince = 0
        }
    }
}
