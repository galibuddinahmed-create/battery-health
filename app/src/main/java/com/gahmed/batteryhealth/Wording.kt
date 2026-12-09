package com.gahmed.batteryhealth

import java.util.Locale
import kotlin.math.roundToInt

/** The sentences about measured charges, without Android, so they can be unit tested. */
object Wording {

    private fun number(value: Double) = String.format(Locale.getDefault(), "%,d", value.roundToInt())

    fun charge(verdict: Verdict): String {
        val run = verdict.run
        val lines = mutableListOf<String>()
        val mah = verdict.mah
        val percent = verdict.percent
        if (mah != null && percent != null) {
            val health = percent.roundToInt().coerceAtMost(100)
            lines += "${run.fromLevel}% → ${run.toLevel}%: ${number(mah)} mAh, $health% health"
            if (verdict.confidence == Confidence.LOW) {
                lines += if (verdict.nonLinear) {
                    "Low confidence: battery percentage jumped unevenly during this charge."
                } else {
                    "Low confidence: the two ways of measuring couldn’t confirm each other."
                }
            }
        } else {
            lines += "Not used: ${reason(verdict)}"
        }
        if (run.span >= CapacityEstimator.MIN_SPAN) {
            val details = listOfNotNull(
                run.counterMah?.let { "counter ${number(it)}" },
                run.currentMah?.let { "current ${number(it)}" },
                run.counterAtFullMah?.let { "at 100% ${number(it)}" },
                fitSummary(run),
            )
            if (details.isNotEmpty()) lines += "Raw mAh: ${details.joinToString(", ")}"
            if (verdict.cellMismatch) {
                lines += "⚠ The phone may be reporting one of two cells. Send Copy readings to Claude."
            }
            if (verdict.temperatureOutsideRange) {
                lines += "⚠ The battery was outside 10–45 °C, so this may be less accurate."
            }
        }
        return lines.joinToString("\n")
    }

    fun fitSummary(run: ChargeRun): String? {
        val r2 = run.counterR2 ?: run.currentR2 ?: return null
        return String.format(Locale.getDefault(), "fit %.1f%%", r2 * 100.0)
    }

    fun problemReason(verdict: Verdict): String = reason(verdict)

    private fun reason(verdict: Verdict): String = when (verdict.problem) {
        Problem.NOT_PLUGGED_IN -> "the charger wasn’t plugged in within an hour."
        Problem.INTERRUPTED ->
            "HyperOS or a restart cut it off. Don’t swipe the app away while it measures, and set its Battery saver to No restrictions."
        Problem.TOO_SHORT ->
            "only ${verdict.run.span} of the ${CapacityEstimator.MIN_SPAN} points needed. Start lower or charge for longer."
        Problem.GAPS ->
            "HyperOS paused the app for ${verdict.run.longestGapSeconds} seconds. Set its Battery saver to No restrictions."
        Problem.NO_DATA -> "the phone gave no charge figures."
        Problem.IMPLAUSIBLE -> "the result wasn’t believable."
        null -> "no result."
    }
}
