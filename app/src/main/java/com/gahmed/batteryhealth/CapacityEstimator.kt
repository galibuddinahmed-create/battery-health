package com.gahmed.batteryhealth

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** One sample during a measured charge. The time is from a clock that never jumps (elapsedRealtime). */
data class Sample(
    val elapsedMs: Long,
    val level: Int,
    val counterRaw: Int?,
    val currentRaw: Int?,
    val temperatureTenths: Int?,
)

enum class EndReason { UNPLUGGED, FULL, LEVEL_STOPPED, TIMEOUT, STOPPED, NOT_PLUGGED_IN, INTERRUPTED }

/**
 * What was measured in one charge. Only measurements are saved, never verdicts, so a change to the
 * rules or to the capacity when new re-judges every saved charge.
 */
data class ChargeRun(
    val start: Long,
    val end: Long,
    val reason: EndReason,
    /** The first and last levels that were seen being reached. */
    val fromLevel: Int? = null,
    val toLevel: Int? = null,
    /** A full battery according to the charge counter's rise (method A). */
    val counterMah: Double? = null,
    /** A full battery according to the current added up over time (method B). */
    val currentMah: Double? = null,
    val longestGapSeconds: Int = 0,
    /** Set if the counter was just the level times this constant all the way through. */
    val steadyFullMah: Double? = null,
    /** The counter's reading at 100%, if the charge got that far. */
    val counterAtFullMah: Double? = null,
    val coldestTenths: Int? = null,
    val hottestTenths: Int? = null,
) {
    val span: Int get() = if (fromLevel != null && toLevel != null) toLevel - fromLevel else 0
}

enum class Problem { NOT_PLUGGED_IN, INTERRUPTED, TOO_SHORT, GAPS, NO_DATA, IMPLAUSIBLE }

enum class Confidence { GOOD, LOW }

data class Verdict(
    val run: ChargeRun,
    val mah: Double?,
    val percent: Double?,
    val confidence: Confidence?,
    val problem: Problem?,
    val cellMismatch: Boolean,
    val temperatureOutsideRange: Boolean,
)

data class Health(val percent: Int, val mah: Int, val charges: Int, val provisional: Boolean)

/** Turns a charge's samples into a capacity. Nothing here uses Android, so it is unit tested. */
object CapacityEstimator {

    const val MIN_SPAN = 40

    /** Above this the phone tapers and tops up, so the level stops following the charge. */
    const val TOP_LEVEL = 95

    /** Measuring starts at the next whole percent, so starting higher than this can't reach MIN_SPAN. */
    const val HIGHEST_START = TOP_LEVEL - MIN_SPAN - 1

    const val MAX_GAP_SECONDS = 60
    const val LOWEST_PERCENT = 40.0
    const val HIGHEST_PERCENT = 115.0
    const val CHARGES_FOR_RESULT = 3
    const val CHARGES_AVERAGED = 5

    private const val AGREEMENT = 0.10
    private const val MS_PER_HOUR = 3_600_000.0

    /** No battery current reaches 30 A in milliamps, and no counter 30 Ah, so more means micro-units. */
    private const val MOST_AS_MILLI = 30_000L

    private val COMFORTABLE_TENTHS = 100..450

    fun measure(samples: List<Sample>, start: Long, end: Long, reason: EndReason): ChargeRun {
        val empty = ChargeRun(start, end, reason)
        if (samples.isEmpty()) return empty

        val counterScale = scale(samples.map { it.counterRaw })
        val counterAtFull = samples.lastOrNull { it.level == 100 }?.counterRaw
            ?.takeIf { it > 0 }?.let { it / counterScale }

        // Both ends are moments a new level was reached, so both are rounded the same way.
        var highest = samples.first().level
        var first = -1
        var last = -1
        for (i in 1 until samples.size) {
            val level = samples[i].level
            if (level <= highest) continue
            highest = level
            if (level > TOP_LEVEL) continue
            if (first < 0) first = i
            last = i
        }
        if (first < 0) return empty.copy(counterAtFullMah = counterAtFull)

        val window = samples.subList(first, last + 1)
        val span = window.last().level - window.first().level
        val longestGap = (first..last).maxOf { samples[it].elapsedMs - samples[it - 1].elapsedMs }
        val temperatures = window.mapNotNull { it.temperatureTenths }

        return empty.copy(
            fromLevel = window.first().level,
            toLevel = window.last().level,
            counterMah = fullFromCounter(window, span, counterScale),
            currentMah = fullFromCurrent(window, span, scale(samples.map { it.currentRaw })),
            // Rounded up, so a gap just over the limit still counts as over it.
            longestGapSeconds = ((longestGap + 999) / 1000).toInt(),
            steadyFullMah = steadyFull(window, counterScale),
            counterAtFullMah = counterAtFull,
            coldestTenths = temperatures.minOrNull(),
            hottestTenths = temperatures.maxOrNull(),
        )
    }

    fun judge(run: ChargeRun, ratedMah: Int): Verdict {
        fun percent(mah: Double) = mah * 100 / ratedMah
        fun believable(mah: Double?) = mah != null && percent(mah) in LOWEST_PERCENT..HIGHEST_PERCENT
        fun near(value: Double, target: Double) = abs(value - target) <= target * 0.08

        // A counter that is only "level x capacity when new" says nothing about wear.
        val synthetic = run.steadyFullMah?.let { abs(it - ratedMah) <= ratedMah * 0.02 } ?: false
        val a = run.counterMah?.takeUnless { synthetic }
        val b = run.currentMah

        val agree = a != null && b != null && abs(a - b) <= max(a, b) * AGREEMENT
        val mah = when {
            believable(a) -> a
            believable(b) -> b
            else -> null
        }
        val mismatch = if (a != null && b != null) {
            near(max(a, b) / minOf(a, b), 2.0)
        } else {
            (a ?: b)?.let { near(percent(it), 50.0) || near(percent(it), 200.0) } ?: false
        }

        val problem = when {
            run.reason == EndReason.NOT_PLUGGED_IN -> Problem.NOT_PLUGGED_IN
            run.span < MIN_SPAN && run.reason == EndReason.INTERRUPTED -> Problem.INTERRUPTED
            run.span < MIN_SPAN -> Problem.TOO_SHORT
            run.longestGapSeconds > MAX_GAP_SECONDS -> Problem.GAPS
            a == null && b == null -> Problem.NO_DATA
            mah == null -> Problem.IMPLAUSIBLE
            else -> null
        }

        val coldest = run.coldestTenths
        val hottest = run.hottestTenths

        return Verdict(
            run = run,
            mah = mah.takeIf { problem == null },
            percent = mah?.takeIf { problem == null }?.let(::percent),
            confidence = when {
                problem != null -> null
                agree && mah == a -> Confidence.GOOD
                else -> Confidence.LOW
            },
            problem = problem,
            cellMismatch = run.span >= MIN_SPAN && mismatch,
            temperatureOutsideRange = (coldest != null && coldest !in COMFORTABLE_TENTHS) ||
                (hottest != null && hottest !in COMFORTABLE_TENTHS),
        )
    }

    /** The median of the last few good charges, so one odd charge can't swing the figure. */
    fun health(verdicts: List<Verdict>, ratedMah: Int): Health? {
        val good = verdicts.mapNotNull { it.mah }
        if (good.isEmpty()) return null
        val middle = median(good.takeLast(CHARGES_AVERAGED))
        return Health(
            percent = (middle * 100 / ratedMah).roundToInt().coerceAtMost(100),
            mah = middle.roundToInt(),
            charges = good.size,
            provisional = good.size < CHARGES_FOR_RESULT,
        )
    }

    private fun fullFromCounter(window: List<Sample>, span: Int, scale: Double): Double? {
        val from = window.first().counterRaw ?: return null
        val to = window.last().counterRaw ?: return null
        if (span <= 0 || from <= 0 || to <= from) return null
        return (to - from) / scale * 100 / span
    }

    private fun fullFromCurrent(window: List<Sample>, span: Int, scale: Double): Double? {
        if (span <= 0) return null
        var total = 0.0
        for (i in 1 until window.size) {
            val before = window[i - 1].currentRaw ?: return null
            val after = window[i].currentRaw ?: return null
            total += (before.toDouble() + after) / 2 / scale * (window[i].elapsedMs - window[i - 1].elapsedMs) / MS_PER_HOUR
        }
        // Over the window the battery gained charge, whichever sign this maker uses for that.
        return abs(total).takeIf { it > 0 }?.let { it * 100 / span }
    }

    /**
     * A real counter climbs within each percent, so its ratio to the level wobbles by about 1%.
     * A made-up one keeps the same ratio throughout.
     */
    private fun steadyFull(window: List<Sample>, scale: Double): Double? {
        val ratios = window.mapNotNull { sample ->
            sample.counterRaw?.takeIf { it > 0 && sample.level >= 20 }?.let { it / scale * 100 / sample.level }
        }
        if (ratios.size < 10) return null
        val middle = median(ratios)
        val steady = ratios.count { abs(it - middle) <= middle * 0.003 }
        return middle.takeIf { steady >= ratios.size * 0.9 }
    }

    private fun scale(values: List<Int?>): Double {
        val largest = values.filterNotNull().maxOfOrNull { abs(it.toLong()) } ?: 0L
        return if (largest > MOST_AS_MILLI) 1000.0 else 1.0
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val half = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[half] else (sorted[half - 1] + sorted[half]) / 2
    }
}
