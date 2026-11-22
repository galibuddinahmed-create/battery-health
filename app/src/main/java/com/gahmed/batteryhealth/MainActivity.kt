package com.gahmed.batteryhealth

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            update()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    private val dateFormat = DateTimeFormatter.ofPattern("d MMM yyyy")
    private val recent = ArrayDeque<Snapshot>()
    private var saved: List<DayReading> = emptyList()
    private var runs: List<ChargeRun> = emptyList()
    private var verdicts: List<Verdict> = emptyList()
    private var health: Health? = null
    private var wasMeasuring = false
    private lateinit var prefs: Prefs
    private lateinit var device: Device

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).padForSystemBars()
        prefs = Prefs(this)
        device = BatteryReader.device(this)
        findViewById<Button>(R.id.btnMeasure).setOnClickListener { measurePressed() }
        findViewById<Button>(R.id.btnCapacity).setOnClickListener { askCapacity() }
        findViewById<Button>(R.id.btnAppSettings).setOnClickListener { openAppSettings() }
        findViewById<Button>(R.id.btnCopy).setOnClickListener { copyReadings() }
        findViewById<Button>(R.id.btnShow).setOnClickListener {
            val report = findViewById<TextView>(R.id.tvReport)
            report.visibility = if (report.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            report.text = reportText()
        }
    }

    override fun onStart() {
        super.onStart()
        recent.clear()
        MeasureService.saveIfCutOff(this)
        History.record(this, BatteryReader.read(this))
        wasMeasuring = MeasureService.isRunning
        reload()
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        super.onStop()
    }

    private fun reload() {
        saved = History.readings(this)
        runs = History.runs(this)
        val rated = prefs.ratedMah
        verdicts = if (rated == null) emptyList() else runs.map { CapacityEstimator.judge(it, rated) }
        health = if (rated == null) null else CapacityEstimator.health(verdicts, rated)
        setText(R.id.btnCapacity, rated?.let { "Capacity when new: ${number(it)} mAh (change)" } ?: "Set capacity when new")
        showCharges()
        showHistory()
        showCharts()
    }

    private fun update() {
        val measuring = MeasureService.isRunning
        if (wasMeasuring && !measuring) reload()
        wasMeasuring = measuring

        val now = BatteryReader.read(this)
        recent.addLast(now)
        while (recent.size > SAMPLES_KEPT) recent.removeFirst()
        showCycles(now)
        showHealth(now)
        showMeasuring(now, measuring)
        showDetails(now)
    }

    private fun showCycles(now: Snapshot) {
        val cycles = Readings.cycles(now.cycleRaw)
        setText(R.id.tvCycles, cycles?.let(::number) ?: "Not reported")
        setText(
            R.id.tvCyclesNote,
            when {
                cycles != null ->
                    "Counted by the phone itself. One cycle is 100% of charge used, which can be spread over several charges."
                now.cycleRaw == 0 ->
                    "Your phone doesn’t report this. It answered 0, which on a used phone means the count isn’t kept or isn’t shared with apps."
                else -> "Your phone doesn’t report this."
            },
        )
    }

    private fun showHealth(now: Snapshot) {
        val rated = prefs.ratedMah
        val result = health
        val needed = CapacityEstimator.CHARGES_FOR_RESULT
        val value: String
        val note: String
        when {
            rated == null -> {
                value = "Not measured yet"
                note = "First set the capacity when new, from your phone’s spec sheet."
            }
            result != null -> {
                value = "About ${result.percent}%"
                val capacity = "Holds about ${number(result.mah)} of its ${number(rated)} mAh."
                note = if (result.provisional) {
                    "Provisional: ${result.charges} of $needed measured charges done. $capacity"
                } else {
                    val used = minOf(result.charges, CapacityEstimator.CHARGES_AVERAGED)
                    "$capacity An estimate from your last $used measured charges, so it can be a few points out."
                }
            }
            else -> {
                value = "Not measured yet"
                val hint = counterHint(now, rated)
                    ?.let { " The phone’s own counter hints at roughly $it%, but that is one unchecked reading." }
                    .orEmpty()
                note = "Measure $needed charges to get your figure.$hint"
            }
        }
        val reported = Readings.healthPercent(now.stateOfHealth)?.let { " Your phone itself reports $it%." }.orEmpty()
        setText(R.id.tvHealth, value)
        setText(R.id.tvHealthNote, note + reported)
    }

    /** Only in mid-range, where the level follows the counter best. */
    private fun counterHint(now: Snapshot, rated: Int): Int? {
        if (now.levelPercent !in 30..95) return null
        val percent = Readings.impliedFullMah(now)?.let { it * 100.0 / rated } ?: return null
        if (percent !in CapacityEstimator.LOWEST_PERCENT..CapacityEstimator.HIGHEST_PERCENT) return null
        return percent.roundToInt().coerceAtMost(100)
    }

    private fun showMeasuring(now: Snapshot, measuring: Boolean) {
        setText(R.id.btnMeasure, if (measuring) "Stop measuring" else "Measure this charge")
        val level = now.levelPercent ?: 0
        val highest = CapacityEstimator.HIGHEST_START
        setText(
            R.id.tvMeasure,
            when {
                measuring -> MeasureService.status() ?: "Measuring…"
                level > highest ->
                    "The battery is at $level%. Measuring needs to start at $highest% or lower, so come back when it has run down. Starting around 20–30% is best."
                else ->
                    "Tap the button, then plug in and let it climb at least ${CapacityEstimator.MIN_SPAN + 1} points (to ${level + CapacityEstimator.MIN_SPAN + 1}% or more). You can turn the screen off, but don’t swipe the app away."
            },
        )
    }

    private fun measurePressed() {
        if (MeasureService.isRunning) {
            MeasureService.stop()
            update()
            return
        }
        if (prefs.ratedMah == null) {
            askCapacity()
            return
        }
        val level = BatteryReader.read(this).levelPercent ?: return
        if (level > CapacityEstimator.HIGHEST_START) {
            toast("Start at ${CapacityEstimator.HIGHEST_START}% or lower. It’s at $level% now.")
            return
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        } else {
            startMeasuring()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        // Measuring works without the notification, so start whatever the answer was.
        if (requestCode == REQUEST_NOTIFICATIONS) startMeasuring()
    }

    private fun startMeasuring() {
        if (MeasureService.start(this)) {
            toast("Measuring. Plug in the charger if it isn’t already.")
            // The service starts a moment later.
            handler.postDelayed({ update() }, 300)
        } else {
            toast("Couldn’t start measuring. Tap the button again.")
        }
    }

    private fun askCapacity() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "mAh, for example 5000"
            setText(prefs.ratedMah?.toString().orEmpty())
        }
        val frame = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Capacity when new (mAh)")
            .setView(frame)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val value = input.text.toString().toIntOrNull()
                if (value != null && value in RATED_RANGE) {
                    prefs.ratedMah = value
                    reload()
                    update()
                } else {
                    toast("Enter a number from ${RATED_RANGE.first} to ${RATED_RANGE.last}.")
                }
            }
            .show()
    }

    private fun openAppSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            toast("Open Settings, then Apps, then Battery Health.")
        }
    }

    private fun showCharges() {
        val text = verdicts.takeLast(CHARGES_LISTED).asReversed()
            .joinToString("\n\n") { "${day(it.run.start)}\n${Wording.charge(it)}" }
        setText(R.id.tvCharges, text.ifEmpty { "No charges measured yet." })
    }

    private fun showCharts() {
        findViewById<HistoryChart>(R.id.chartHealth).show(
            name = "Health per measured charge",
            points = verdicts.mapNotNull { verdict ->
                verdict.percent?.let { ChartPoint(verdict.run.start, it.roundToInt().coerceAtMost(100)) }
            },
            unit = "%",
            emptyText = "Appears after your first measured charge",
            fixedRange = 60..100,
        )
        findViewById<HistoryChart>(R.id.chartCycles).show(
            name = "Charge cycles",
            points = saved.mapNotNull { reading ->
                Readings.cycles(reading.cycleRaw)?.let { ChartPoint(reading.time, it) }
            },
            unit = "",
            emptyText = "No cycle counts saved yet",
            markers = HistoryFormat.drops(saved).map { it.time }.toSet(),
        )
    }

    private fun showDetails(now: Snapshot) {
        val state = when (now.charge) {
            Charge.CHARGING -> "Charging"
            Charge.DISCHARGING -> "On battery"
            Charge.NOT_CHARGING -> "Not charging"
            Charge.FULL -> "Full"
            Charge.UNKNOWN -> "Unknown"
        }
        val lines = buildList {
            add("Level: ${now.levelPercent?.let { "$it%" } ?: "–"}")
            add("State: $state${now.pluggedInto?.let { " ($it)" } ?: ""}")
            now.temperatureTenths?.let { add("Temperature: ${oneDecimal(it / 10.0)} °C") }
            Readings.milliVolts(now.voltageRaw)?.let {
                add("Voltage: ${String.format(Locale.getDefault(), "%.2f", it / 1000.0)} V")
            }
            Readings.milliAmps(now.currentRaw, now.charge)?.let { add("Current: about ${number(it.roundToInt())} mA") }
            Readings.watts(now)?.let { add("Charging power: about ${oneDecimal(it)} W") }
            add("Condition: ${now.condition}")
        }
        setText(R.id.tvDetails, lines.joinToString("\n"))
    }

    private fun showHistory() {
        val lines = buildList {
            val first = saved.firstOrNull()
            if (first == null) {
                add("No readings saved yet.")
            } else {
                val days = if (saved.size == 1) "1 day" else "${saved.size} days"
                add("$days saved since ${day(first.time)}.")
                saved.takeLast(DAYS_LISTED).asReversed().forEach { reading ->
                    val cycles = Readings.cycles(reading.cycleRaw)?.let { "${number(it)} cycles" } ?: "cycles not reported"
                    add("${day(reading.time)}: $cycles")
                }
            }
            HistoryFormat.drops(saved).forEach {
                add("⚠ The count fell from ${number(it.from)} to ${number(it.to)} on ${day(it.time)} (an update reset it, or a new battery).")
            }
        }
        setText(R.id.tvHistory, lines.joinToString("\n"))
    }

    private fun copyReadings() {
        update()
        val text = reportText()
        systemService<ClipboardManager>().setPrimaryClip(ClipData.newPlainText("Battery readings", text))
        findViewById<TextView>(R.id.tvReport).text = text
        toast("Copied. Now paste it to Claude.")
    }

    private fun reportText(): String {
        val now = recent.lastOrNull() ?: BatteryReader.read(this)
        return Readings.report(
            device = device,
            snapshot = now,
            recentCurrents = recent.map { it.currentRaw },
            recentCounters = recent.map { it.counterRaw },
            daysSaved = saved.size,
            ratedMah = prefs.ratedMah,
            chargeLines = runs.takeLast(RUNS_IN_REPORT).map(HistoryFormat::format),
        )
    }

    private fun setText(id: Int, text: String) {
        findViewById<TextView>(id).text = text
    }

    private fun number(value: Int): String = String.format(Locale.getDefault(), "%,d", value)

    private fun oneDecimal(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)

    private fun day(time: Long): String =
        dateFormat.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    private companion object {
        const val REFRESH_MS = 2_000L
        const val SAMPLES_KEPT = 10
        const val DAYS_LISTED = 7
        const val CHARGES_LISTED = 5
        const val RUNS_IN_REPORT = 10
        const val REQUEST_NOTIFICATIONS = 1
        val RATED_RANGE = 1000..20_000
    }
}
