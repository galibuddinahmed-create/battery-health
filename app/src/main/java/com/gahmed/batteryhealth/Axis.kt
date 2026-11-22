package com.gahmed.batteryhealth

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** Picks round numbers for a chart's side axis. */
object Axis {

    private const val NARROWEST = 10

    fun ticks(low: Int, high: Int): List<Int> {
        val step = niceStep(max(high - low, NARROWEST) / 3.0)
        var first = floor(low.toDouble() / step).roundToInt() * step
        var last = ceil(high.toDouble() / step).roundToInt() * step
        if (first == last) {
            first = max(0, first - step)
            last += step
        }
        return (first..last step step).toList()
    }

    private fun niceStep(rough: Double): Int {
        val power = 10.0.pow(floor(log10(rough)))
        val nice = when {
            rough <= power -> 1
            rough <= 2 * power -> 2
            rough <= 5 * power -> 5
            else -> 10
        }
        return max(1, (nice * power).roundToInt())
    }
}
