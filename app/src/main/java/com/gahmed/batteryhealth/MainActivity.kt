package com.gahmed.batteryhealth

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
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
    private lateinit var device: Device

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).padForSystemBars()
        device = BatteryReader.device(this)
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
        History.record(this, BatteryReader.read(this))
        saved = History.readings(this)
        showHistory()
        handler.post(tick)
    }

    override fun onStop() {
        handler.removeCallbacks(tick)
        super.onStop()
    }

    private fun update() {
        val now = BatteryReader.read(this)
        recent.addLast(now)
        while (recent.size > SAMPLES_KEPT) recent.removeFirst()
        showCycles(now)
        showHealth(now)
        showDetails(now)
    }

    private fun showCycles(now: Snapshot) {
        val cycles = Readings.cycles(now.cycleRaw)
        setText(R.id.tvCycles, cycles?.toString() ?: "Not reported")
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
        val percent = Readings.healthPercent(now.stateOfHealth)
        setText(R.id.tvHealth, percent?.let { "$it%" } ?: "Not measured yet")
        setText(
            R.id.tvHealthNote,
            when {
                percent != null -> "Reported by your phone."
                now.stateOfHealth == Answer.Blocked ->
                    "Android keeps the exact figure from apps on this phone. This first version checks what your phone does share, so an estimate can be built from it."
                else ->
                    "Your phone doesn’t give a health figure. This first version checks what it does share, so an estimate can be built from it."
            },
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
            Readings.milliAmps(now.currentRaw, now.charge)?.let { add("Current: about ${it.roundToInt()} mA") }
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
                    val cycles = Readings.cycles(reading.cycleRaw)?.let { "$it cycles" } ?: "cycles not reported"
                    add("${day(reading.time)}: $cycles")
                }
            }
            HistoryFormat.drops(saved).forEach {
                add("⚠ The count fell from ${it.from} to ${it.to} on ${day(it.time)} (an update reset it, or a new battery).")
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
        )
    }

    private fun setText(id: Int, text: String) {
        findViewById<TextView>(id).text = text
    }

    private fun oneDecimal(value: Double): String = String.format(Locale.getDefault(), "%.1f", value)

    private fun day(time: Long): String =
        dateFormat.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    private companion object {
        const val REFRESH_MS = 2_000L
        const val SAMPLES_KEPT = 10
        const val DAYS_LISTED = 7
    }
}
