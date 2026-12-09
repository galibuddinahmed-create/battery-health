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
    /** Goodness-of-fit (R^2, 0..1) of counter vs level across level transitions. */
    val counterR2: Double? = null,
    /** Goodness-of-fit (R^2, 0..1) of integrated current vs level across level transitions. */
    val currentR2: Double? = null,
    /** Number of level transitions used in the regression. */
    val sampleCount: Int? = null,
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
    val nonLinear: Boolean = false,
)

data class Health(
    val percent: Int,
    val mah: Int,
    val charges: Int,
    val provisional: Boolean,
    val goodCharges: Int = charges,
    val spreadPercent: Int? = null,
)

/** Turns a charge's samples into a capacity. Nothing here uses Android, so it is unit tested. */
object CapacityEstimator {

    const val MIN_SPAN = 40

    /** Below this, voltage sag can distort reported battery percentage. */
    const val BOTTOM_LEVEL = 10

    /** Above this the phone tapers and tops up, so the level stops following the charge. */
    const val TOP_LEVEL = 95

    /** Measuring starts at the next whole percent, so starting higher than this can't reach MIN_SPAN. */
    const val HIGHEST_START = TOP_LEVEL - MIN_SPAN - 1

    const val MAX_GAP_SECONDS = 60
    const val LOWEST_PERCENT = 40.0
    const val HIGHEST_PERCENT = 115.0
    const val CHARGES_FOR_RESULT = 3
    const val CHARGES_AVERAGED = 5
    const val MIN_LINEARITY_R2 = 0.985

    private const val AGREEMENT = 0.10
    private const val TIGHT_AGREEMENT = 0.05
    private const val MS_PER_HOUR = 3_600_000.0

    /** No battery current reaches 30 A in milliamps, and no counter 30 Ah, so more means micro-units. */
    private const val MOST_AS_MILLI = 30_000L

    private val COMFORTABLE_TENTHS = 100..450

    private data class Fit(val mah: Double, val r2: Double?)

    fun measure(samples: List<Sample>, start: Long, end: Long, reason: EndReason): ChargeRun {
        val empty = ChargeRun(start, end, reason)
        if (samples.isEmpty()) return empty

        val counterScale = scale(samples.map { it.counterRaw })
        val counterAtFull = samples.lastOrNull { it.level == 100 }?.counterRaw
            ?.takeIf { it > 0 }?.let { it / counterScale }

        // Every moment a new strictly higher whole percent (up to TOP_LEVEL) was reached.
        var highest = samples.first().level
        val transitions = mutableListOf<Int>()
        for (i in 1 until samples.size) {
            val level = samples[i].level
            if (level <= highest) continue
            highest = level
            if (level > TOP_LEVEL) continue
            transitions += i
        }
        if (transitions.isEmpty()) return empty.copy(counterAtFullMah = counterAtFull)

        // Trim the nonlinear low-battery knee (< BOTTOM_LEVEL) when plenty of span remains above it.
        val aboveBottom = transitions.indexOfFirst { samples[it].level >= BOTTOM_LEVEL }
        val activeTransitions = if (
            aboveBottom > 0 &&
            samples[transitions.last()].level - samples[transitions[aboveBottom]].level >= MIN_SPAN
        ) {
            transitions.subList(aboveBottom, transitions.size)
        } else {
            transitions
        }

        val first = activeTransitions.first()
        val last = activeTransitions.last()
        val window = samples.subList(first, last + 1)
        val span = window.last().level - window.first().level
        val longestGap = (first..last).maxOf { samples[it].elapsedMs - samples[it - 1].elapsedMs }
        val temperatures = window.mapNotNull { it.temperatureTenths }

        val counterFit = fullFromCounter(samples, activeTransitions, span, counterScale)
        val currentFit = fullFromCurrent(samples, activeTransitions, span, scale(samples.map { it.currentRaw }))

        return empty.copy(
            fromLevel = window.first().level,
            toLevel = window.last().level,
            counterMah = counterFit?.mah,
            currentMah = currentFit?.mah,
            // Rounded up, so a gap just over the limit still counts as over it.
            longestGapSeconds = ((longestGap + 999) / 1000).toInt(),
            steadyFullMah = steadyFull(window, counterScale),
            counterAtFullMah = counterAtFull,
            coldestTenths = temperatures.minOrNull(),
            hottestTenths = temperatures.maxOrNull(),
            counterR2 = counterFit?.r2,
            currentR2 = currentFit?.r2,
            sampleCount = activeTransitions.size,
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
        val primaryR2 = when {
            mah != null && mah == a -> run.counterR2
            mah != null && mah == b -> run.currentR2
            else -> null
        }
        val nonLinear = primaryR2 != null && primaryR2 < MIN_LINEARITY_R2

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
                agree && mah == a && !nonLinear -> Confidence.GOOD
                else -> Confidence.LOW
            },
            problem = problem,
            cellMismatch = run.span >= MIN_SPAN && mismatch,
            temperatureOutsideRange = (coldest != null && coldest !in COMFORTABLE_TENTHS) ||
                (hottest != null && hottest !in COMFORTABLE_TENTHS),
            nonLinear = run.span >= MIN_SPAN && nonLinear,
        )
    }

    /**
     * Quality-weighted median of the last few valid charges. Keeps the median's resistance to a single
     * outlier while favoring verified, wider-span, linear, normal-temperature charges.
     */
    fun health(verdicts: List<Verdict>, ratedMah: Int): Health? {
        val valid = verdicts.filter { it.mah != null }
        if (valid.isEmpty()) return null
        val recent = valid.takeLast(CHARGES_AVERAGED)
        val weighted = recent.map { verdict -> verdict.mah!! to qualityWeight(verdict) }
        val middle = weightedMedian(weighted)
        val middlePercent = middle * 100.0 / ratedMah
        val spread = if (recent.size >= 2) {
            val percents = recent.map { it.mah!! * 100.0 / ratedMah }
            val estimate = if (recent.size >= 3) {
                median(percents.map { abs(it - middlePercent) })
            } else {
                (percents.max() - percents.min()) / 2.0
            }
            estimate.roundToInt().coerceAtLeast(1)
        } else {
            null
        }
        return Health(
            percent = middlePercent.roundToInt().coerceAtMost(100),
            mah = middle.roundToInt(),
            charges = valid.size,
            provisional = valid.size < CHARGES_FOR_RESULT,
            goodCharges = recent.count { it.confidence == Confidence.GOOD },
            spreadPercent = spread,
        )
    }

    /**
     * Ordinary least squares slope of counter vs level across every level transition.
     * Averages out endpoint timing and rounding jitter while remaining unbiased for gently curved SoC.
     */
    private fun fullFromCounter(
        samples: List<Sample>,
        transitions: List<Int>,
        span: Int,
        scale: Double,
    ): Fit? {
        if (span <= 0 || transitions.size < 2) return null
        val xs = ArrayList<Double>(transitions.size)
        val ys = ArrayList<Double>(transitions.size)
        for (idx in transitions) {
            val raw = samples[idx].counterRaw ?: continue
            if (raw <= 0) continue
            xs += samples[idx].level.toDouble()
            ys += raw / scale
        }
        if (xs.size < 2 || xs.size < transitions.size / 2) return null
        if (xs.last() - xs.first() < span * 0.8) return null
        val fit = linearFit(xs, ys) ?: return null
        if (fit.mah <= 0.0) return null
        return Fit(fit.mah * 100.0, fit.r2)
    }

    /**
     * Integrates signed charging current with the trapezoidal rule across all samples, then fits
     * cumulative charge vs level across every level transition.
     */
    private fun fullFromCurrent(
        samples: List<Sample>,
        transitions: List<Int>,
        span: Int,
        scale: Double,
    ): Fit? {
        if (span <= 0 || transitions.size < 2) return null
        val first = transitions.first()
        val last = transitions.last()
        val transitionSet = transitions.toHashSet()

        var prevIdx = -1
        var cumulative = 0.0
        var validSamples = 0
        val totalSamples = last - first + 1
        val xs = ArrayList<Double>(transitions.size)
        val ys = ArrayList<Double>(transitions.size)

        for (i in first..last) {
            val raw = samples[i].currentRaw
            if (raw != null) {
                validSamples++
                if (prevIdx >= 0) {
                    val dtMs = samples[i].elapsedMs - samples[prevIdx].elapsedMs
                    if (dtMs > MAX_GAP_SECONDS * 1000L) return null
                    val prevRaw = samples[prevIdx].currentRaw!!
                    cumulative += (prevRaw.toDouble() + raw) / 2.0 / scale * dtMs / MS_PER_HOUR
                }
                prevIdx = i
            }
            if (i in transitionSet && prevIdx >= 0) {
                xs += samples[i].level.toDouble()
                ys += cumulative
            }
        }
        if (validSamples < 2 || validSamples < totalSamples * 0.8) return null
        if (xs.size < 2 || xs.last() - xs.first() < span * 0.8) return null
        val fit = linearFit(xs, ys) ?: return null
        val mah = abs(fit.mah) * 100.0
        if (mah <= 0.0) return null
        return Fit(mah, fit.r2)
    }

    /** Returns slope (stored in Fit.mah) and R^2 for y = a + slope * x. */
    private fun linearFit(xs: List<Double>, ys: List<Double>): Fit? {
        val n = xs.size
        if (n < 2 || n != ys.size) return null
        val meanX = xs.average()
        val meanY = ys.average()
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        for (i in 0 until n) {
            val dx = xs[i] - meanX
            val dy = ys[i] - meanY
            sxx += dx * dx
            sxy += dx * dy
            syy += dy * dy
        }
        if (sxx <= 0.0) return null
        val slope = sxy / sxx
        val r2 = if (syy > 0.0 && n >= 3) {
            ((sxy * sxy) / (sxx * syy)).coerceIn(0.0, 1.0)
        } else {
            null
        }
        return Fit(slope, r2)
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

    private fun qualityWeight(verdict: Verdict): Double {
        val spanFactor = verdict.run.span.coerceAtLeast(MIN_SPAN) / 100.0
        val confidenceFactor = when (verdict.confidence) {
            Confidence.GOOD -> {
                val a = verdict.run.counterMah
                val b = verdict.run.currentMah
                val tight = a != null && b != null && abs(a - b) <= max(a, b) * TIGHT_AGREEMENT
                if (tight) 1.2 else 1.0
            }
            Confidence.LOW, null -> 0.35
        }
        val tempFactor = if (verdict.temperatureOutsideRange) 0.5 else 1.0
        val linearityFactor = if (verdict.nonLinear) 0.5 else 1.0
        return spanFactor * confidenceFactor * tempFactor * linearityFactor
    }

    private fun scale(values: List<Int?>): Double {
        val nonZero = values.mapNotNull { value ->
            value?.let { abs(it.toLong()) }?.takeIf { it > 0L }
        }.sorted()
        if (nonZero.isEmpty()) return 1.0
        // 75th percentile ignores isolated corrupt spikes while still catching micro-units during trickle.
        val p75 = nonZero[(nonZero.size - 1) * 3 / 4]
        return if (p75 > MOST_AS_MILLI) 1000.0 else 1.0
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val half = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[half] else (sorted[half - 1] + sorted[half]) / 2
    }

    private fun weightedMedian(items: List<Pair<Double, Double>>): Double {
        val sorted = items.sortedBy { it.first }
        val total = sorted.sumOf { it.second }
        if (total <= 0.0) return median(sorted.map { it.first })
        val half = total / 2.0
        var cumulative = 0.0
        for (i in sorted.indices) {
            cumulative += sorted[i].second
            if (abs(cumulative - half) <= 1e-9 * total && i + 1 < sorted.size) {
                return (sorted[i].first + sorted[i + 1].first) / 2.0
            }
            if (cumulative > half) return sorted[i].first
        }
        return sorted.last().first
    }
}
