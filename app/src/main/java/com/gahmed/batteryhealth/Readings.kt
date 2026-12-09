package com.gahmed.batteryhealth

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class Charge { CHARGING, DISCHARGING, NOT_CHARGING, FULL, UNKNOWN }

/** The answer to a property Android may refuse to share. */
sealed interface Answer {
    data class Value(val value: Int) : Answer
    data object Blocked : Answer
    data object Missing : Answer
}

/** One look at the battery, with the numbers exactly as the phone gave them. */
data class Snapshot(
    val time: Long,
    val levelPercent: Int?,
    val charge: Charge,
    val pluggedInto: String?,
    val condition: String,
    val voltageRaw: Int?,
    val temperatureTenths: Int?,
    val technology: String?,
    val cycleRaw: Int?,
    val counterRaw: Int?,
    val currentRaw: Int?,
    val currentAverageRaw: Int?,
    val energyRaw: Long?,
    val stateOfHealth: Answer,
    /** Every numeric value in Android's battery broadcast, as some makers add their own. */
    val extras: Map<String, String>,
)

data class Device(
    val maker: String,
    val model: String,
    val codename: String,
    val chip: String,
    val android: String,
    val systemVersion: String,
    val appVersion: String,
)

/** Turns raw numbers into ones that can be shown. Nothing here uses Android, so it is unit tested. */
object Readings {

    private const val MOST_BELIEVABLE_CYCLES = 20_000

    /** Phones that don't keep a count answer 0 or -1, so neither is ever shown as a count. */
    fun cycles(raw: Int?): Int? = raw?.takeIf { it in 1..MOST_BELIEVABLE_CYCLES }

    fun healthPercent(answer: Answer): Int? = (answer as? Answer.Value)?.value?.takeIf { it in 1..100 }

    /** Meant to be millivolts, but some phones send volts or microvolts. */
    fun milliVolts(raw: Int?): Int? = when {
        raw == null || raw <= 0 -> null
        raw < 20 -> raw * 1000
        raw >= 1_000_000 -> raw / 1000
        else -> raw
    }

    /**
     * Meant to be microamps, but some phones send milliamps. The size that is believable as
     * milliamps depends on what the battery is doing. The sign differs by maker, so it is dropped.
     */
    fun milliAmps(raw: Int?, charge: Charge): Double? {
        if (raw == null) return null
        val size = abs(raw.toDouble())
        val mostAsMilliAmps = when (charge) {
            Charge.CHARGING -> 12_000
            Charge.DISCHARGING -> 8_000
            else -> 1_000
        }
        return if (size <= mostAsMilliAmps) size else size / 1000
    }

    /** Meant to be microamp-hours, but some phones send milliamp-hours. */
    fun milliAmpHours(raw: Int?): Double? = when {
        raw == null || raw <= 0 -> null
        raw <= 30_000 -> raw.toDouble()
        else -> raw / 1000.0
    }

    fun watts(snapshot: Snapshot): Double? {
        if (snapshot.charge != Charge.CHARGING) return null
        val mv = milliVolts(snapshot.voltageRaw) ?: return null
        val ma = milliAmps(snapshot.currentRaw, snapshot.charge) ?: return null
        return mv * ma / 1_000_000
    }

    /** What the charge counter implies a full battery holds. Too coarse to use at a low level. */
    fun impliedFullMah(snapshot: Snapshot): Int? = impliedFullMah(snapshot.levelPercent, snapshot.counterRaw)

    fun impliedFullMah(levelPercent: Int?, counterRaw: Int?): Int? {
        val level = levelPercent?.takeIf { it >= 20 } ?: return null
        val mah = milliAmpHours(counterRaw) ?: return null
        return (mah * 100 / level).roundToInt()
    }

    /**
     * Unchecked pre-measurement hint from mid-range charge-counter readings (current snapshot +
     * recent daily history). Filters out obviously synthetic counters pinned to the rated capacity.
     */
    fun counterHintPercent(now: Snapshot, daily: List<DayReading>, ratedMah: Int): Int? {
        val samples = buildList {
            for (reading in daily.takeLast(10)) {
                val lvl = reading.level ?: continue
                if (lvl !in 30..95) continue
                impliedFullMah(lvl, reading.counterRaw)?.let { add(it.toDouble()) }
            }
            if (now.levelPercent in 30..95) {
                impliedFullMah(now)?.let { add(it.toDouble()) }
            }
        }
        if (samples.isEmpty()) return null
        // If multiple samples sit flat at the rated capacity, the counter is likely synthetic.
        if (samples.size >= 3) {
            val pinned = samples.count { abs(it - ratedMah) <= ratedMah * 0.005 }
            if (pinned >= samples.size * 0.9) return null
        }
        val sorted = samples.sorted()
        val mid = sorted.size / 2
        val medianMah = if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
        val percent = medianMah * 100.0 / ratedMah
        if (percent !in CapacityEstimator.LOWEST_PERCENT..CapacityEstimator.HIGHEST_PERCENT) return null
        return percent.roundToInt().coerceAtMost(100)
    }

    /** The text behind "Copy readings". It must hold only the model, versions and battery figures. */
    fun report(
        device: Device,
        snapshot: Snapshot,
        recentCurrents: List<Int?>,
        recentCounters: List<Int?>,
        daysSaved: Int,
        ratedMah: Int? = null,
        chargeLines: List<String> = emptyList(),
    ): String = buildString {
        fun line(name: String, value: Any?) {
            append(name).append(": ").append(value ?: "not reported").append('\n')
        }
        line("Battery Health", device.appVersion)
        line("Phone", "${device.maker} ${device.model} (${device.codename})")
        line("Chip", device.chip)
        line("Android", device.android)
        line("System", device.systemVersion)
        append('\n')
        line("Level", snapshot.levelPercent?.let { "$it%" })
        line("Status", snapshot.charge.name.lowercase(Locale.ROOT))
        line("Plugged into", snapshot.pluggedInto ?: "nothing")
        line("Condition", snapshot.condition)
        line("Technology", snapshot.technology)
        line("Cycle count", snapshot.cycleRaw)
        line(
            "State of health",
            when (val answer = snapshot.stateOfHealth) {
                is Answer.Value -> answer.value
                Answer.Blocked -> "blocked by Android"
                Answer.Missing -> null
            },
        )
        line("Charge counter", snapshot.counterRaw)
        line("Counter implies full", impliedFullMah(snapshot)?.let { "$it mAh" })
        line("Current now", snapshot.currentRaw)
        line("Current average", snapshot.currentAverageRaw)
        line("Energy counter", snapshot.energyRaw)
        line("Voltage", snapshot.voltageRaw)
        line("Temperature", snapshot.temperatureTenths)
        line("Last currents", recentCurrents.joinToString { it?.toString() ?: "-" })
        line("Last counters", recentCounters.joinToString { it?.toString() ?: "-" })
        line("Days saved", daysSaved)
        line("Capacity when new", ratedMah)
        if (chargeLines.isNotEmpty()) {
            append("\nMeasured charges:\n")
            chargeLines.forEach { append("  ").append(it).append('\n') }
        }
        append("\nBroadcast:\n")
        snapshot.extras.toSortedMap().forEach { (key, value) -> line("  $key", value) }
    }.trimEnd()
}
