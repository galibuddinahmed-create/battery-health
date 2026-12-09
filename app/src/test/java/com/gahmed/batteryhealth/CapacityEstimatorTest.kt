package com.gahmed.batteryhealth

import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapacityEstimatorTest {

    private val rated = 5000

    /**
     * A charge shaped like the owner's phone: counter in mAh, current in microamps and negative while
     * charging, about 5.7 A tapering above 80%, a sample every 10 seconds and at each new level.
     */
    private fun charge(
        full: Double = 3600.0,
        from: Double = 20.4,
        to: Int = 90,
        amps: Double = 5.736,
        counter: (level: Int, mah: Double) -> Int? = { _, mah -> mah.roundToInt() },
        current: (milliAmps: Double) -> Int? = { (-it * 1000).roundToInt() },
        temperature: Int = 369,
    ): List<Sample> {
        val samples = mutableListOf<Sample>()
        var mah = full * from / 100
        var second = 0L
        var lastLevel = -1
        while (true) {
            val exact = mah * 100 / full
            val level = exact.toInt().coerceAtMost(100)
            val milliAmps = amps * 1000 * if (exact > 80) 0.4 else 1.0
            if (second % 10 == 0L || level != lastLevel) {
                samples += Sample(second * 1000, level, counter(level, mah), current(milliAmps), temperature)
            }
            if (level >= to) return samples
            lastLevel = level
            mah += milliAmps / 3600
            second++
        }
    }

    private fun measured(samples: List<Sample>, reason: EndReason = EndReason.UNPLUGGED) =
        CapacityEstimator.measure(samples, 1, 2, reason)

    private fun judged(samples: List<Sample>) = CapacityEstimator.judge(measured(samples), rated)

    private fun assertNear(expected: Double, actual: Double?, percent: Double = 1.5) {
        assertTrue("expected about $expected, got $actual", actual != null && abs(actual - expected) <= expected * percent / 100)
    }

    @Test
    fun `a clean charge on the owner's phone`() {
        val verdict = judged(charge())
        assertNull(verdict.problem)
        assertNear(3600.0, verdict.mah)
        assertNear(72.0, verdict.percent)
        assertEquals(Confidence.GOOD, verdict.confidence)
        assertFalse(verdict.cellMismatch)
        assertFalse(verdict.nonLinear)
        assertNear(3600.0, verdict.run.currentMah)
        assertNull(verdict.run.steadyFullMah)
        assertTrue((verdict.run.counterR2 ?: 0.0) > 0.999)
        assertTrue((verdict.run.currentR2 ?: 0.0) > 0.999)
    }

    @Test
    fun `other true capacities come out right`() {
        for (full in listOf(2500.0, 3100.0, 4400.0, 5100.0)) assertNear(full, judged(charge(full = full)).mah)
    }

    @Test
    fun `slow and fast chargers give the same answer`() {
        for (amps in listOf(1.2, 3.0, 11.0)) assertNear(3600.0, judged(charge(amps = amps)).mah)
    }

    @Test
    fun `starts at the next whole percent and ignores everything above 95`() {
        val run = measured(charge(from = 30.6, to = 100), EndReason.FULL)
        assertEquals(31, run.fromLevel)
        assertEquals(95, run.toLevel)
        assertNear(3600.0, run.counterMah)
        assertNear(3600.0, run.counterAtFullMah)
    }

    @Test
    fun `works with an 80 percent charge limit`() {
        val verdict = judged(charge(from = 25.2, to = 80))
        assertNull(verdict.problem)
        assertNear(3600.0, verdict.mah)
    }

    @Test
    fun `exactly 40 points is enough and 39 is not`() {
        assertNull(judged(charge(from = 20.5, to = 61)).problem)
        assertEquals(Problem.TOO_SHORT, judged(charge(from = 20.5, to = 60)).problem)
    }

    @Test
    fun `the highest allowed start can still reach a result`() {
        val start = CapacityEstimator.HIGHEST_START + 0.9
        assertNull(judged(charge(from = start, to = 97)).problem)
        assertEquals(Problem.TOO_SHORT, judged(charge(from = start + 1, to = 97)).problem)
    }

    @Test
    fun `a long gap is rejected`() {
        val samples = charge().mapIndexed { i, s -> if (i >= 60) s.copy(elapsedMs = s.elapsedMs + 61_000) else s }
        val verdict = judged(samples)
        assertEquals(Problem.GAPS, verdict.problem)
        assertNull(verdict.mah)
    }

    @Test
    fun `a gap before measuring starts doesn't matter once clear of the first level`() {
        val samples = charge().toMutableList()
        samples.add(0, samples.first().copy(elapsedMs = -600_000))
        assertNull(judged(samples).problem)
    }

    @Test
    fun `endpoint jitter is averaged out by regression across all level transitions`() {
        // Distort ONLY the first and last transition counters heavily: 2-point difference would be off by ~12%.
        val base = charge(from = 20.4, to = 80)
        val first21 = base.indexOfFirst { it.level == 21 }
        val first80 = base.indexOfFirst { it.level == 80 }
        val noisy = base.mapIndexed { idx, s ->
            when (idx) {
                first21 -> s.copy(counterRaw = (s.counterRaw ?: 0) - 120)
                first80 -> s.copy(counterRaw = (s.counterRaw ?: 0) + 120)
                else -> s
            }
        }
        val verdict = judged(noisy)
        assertNull(verdict.problem)
        assertNear(3600.0, verdict.mah, percent = 2.0)
        assertEquals(Confidence.GOOD, verdict.confidence)
    }

    @Test
    fun `nonlinear low-battery knee below 10 percent is trimmed when enough span remains`() {
        val samples = charge(
            from = 3.2,
            to = 75,
            counter = { level, mah -> if (level < 10) (mah * 0.5).roundToInt() else mah.roundToInt() },
        )
        val run = measured(samples)
        assertEquals(10, run.fromLevel)
        assertEquals(75, run.toLevel)
        assertNear(3600.0, run.counterMah)
        assertNear(3600.0, run.currentMah)
    }

    @Test
    fun `low-battery start is kept when trimming would leave fewer than 40 points`() {
        val run = measured(charge(from = 5.2, to = 48))
        assertEquals(6, run.fromLevel)
        assertEquals(48, run.toLevel)
        assertNull(CapacityEstimator.judge(run, rated).problem)
    }

    @Test
    fun `isolated null current samples do not throw away the current estimate`() {
        val samples = charge().mapIndexed { i, s ->
            if (i == 15 || i == 45 || i == 90) s.copy(currentRaw = null) else s
        }
        val verdict = judged(samples)
        assertNull(verdict.problem)
        assertNear(3600.0, verdict.run.currentMah)
        assertEquals(Confidence.GOOD, verdict.confidence)
    }

    @Test
    fun `a single corrupt current spike does not flip the unit scale`() {
        val base = charge(
            counter = { _, mah -> (mah * 1000).roundToInt() },
            current = { it.roundToInt() },
        )
        val spiked = base.mapIndexed { i, s -> if (i == 30) s.copy(currentRaw = 999_999) else s }
        val run = measured(spiked)
        assertNotNull(run.currentMah)
        assertNear(3600.0, run.counterMah)
        // Even with the spike, unit detection stays in mA (not shifted by 1000x into 3.6 mAh).
        assertTrue("expected plausible mA scale, got ${run.currentMah}", (run.currentMah ?: 0.0) > 2500.0)
    }

    @Test
    fun `a fuel gauge jump mid-charge lowers linearity and confidence`() {
        val samples = charge(
            from = 20.4,
            to = 80,
            counter = { level, mah ->
                val jump = if (level >= 50) 600.0 else 0.0
                (mah + jump).roundToInt()
            },
        )
        val verdict = judged(samples)
        assertNull(verdict.problem)
        assertTrue(
            "expected R^2 < ${CapacityEstimator.MIN_LINEARITY_R2}, got ${verdict.run.counterR2}",
            (verdict.run.counterR2 ?: 1.0) < CapacityEstimator.MIN_LINEARITY_R2,
        )
        assertTrue(verdict.nonLinear)
        assertEquals(Confidence.LOW, verdict.confidence)
    }

    @Test
    fun `a made-up counter is not used`() {
        val verdict = judged(charge(counter = { level, _ -> level * 50 }))
        assertNear(5000.0, verdict.run.steadyFullMah)
        assertNear(3600.0, verdict.mah)
        assertEquals(Confidence.LOW, verdict.confidence)
    }

    @Test
    fun `a counter tied to the learned capacity is still used`() {
        val verdict = judged(charge(counter = { level, _ -> level * 36 }))
        assertNear(3600.0, verdict.mah)
        assertEquals(Confidence.GOOD, verdict.confidence)
    }

    @Test
    fun `current in milliamps and counter in microamp-hours`() {
        val verdict = judged(
            charge(counter = { _, mah -> (mah * 1000).roundToInt() }, current = { it.roundToInt() }),
        )
        assertNear(3600.0, verdict.run.counterMah)
        assertNear(3600.0, verdict.run.currentMah)
        assertEquals(Confidence.GOOD, verdict.confidence)
    }

    @Test
    fun `the current's sign doesn't matter`() {
        assertNear(3600.0, measured(charge(current = { (it * 1000).roundToInt() })).currentMah)
    }

    @Test
    fun `without current the counter is used with low confidence`() {
        val verdict = judged(charge(current = { null }))
        assertNear(3600.0, verdict.mah)
        assertEquals(Confidence.LOW, verdict.confidence)
    }

    @Test
    fun `without a counter the current is used with low confidence`() {
        val verdict = judged(charge(counter = { _, _ -> null }))
        assertNear(3600.0, verdict.mah)
        assertEquals(Confidence.LOW, verdict.confidence)
    }

    @Test
    fun `a frozen counter is not used`() {
        val verdict = judged(charge(counter = { _, _ -> 2000 }))
        assertNull(verdict.run.counterMah)
        assertNear(3600.0, verdict.mah)
    }

    @Test
    fun `no data at all gives no number`() {
        val verdict = judged(charge(counter = { _, _ -> null }, current = { null }))
        assertEquals(Problem.NO_DATA, verdict.problem)
        assertNull(verdict.percent)
    }

    @Test
    fun `one cell's current is flagged and never rescaled`() {
        val verdict = judged(charge(current = { (-it * 500).roundToInt() }))
        assertTrue(verdict.cellMismatch)
        assertNear(1800.0, verdict.run.currentMah)
        assertNear(3600.0, verdict.mah)
        assertEquals(Confidence.LOW, verdict.confidence)
    }

    @Test
    fun `impossible results are rejected`() {
        val high = ChargeRun(1, 2, EndReason.UNPLUGGED, 20, 70, counterMah = 9000.0, currentMah = 8800.0)
        val low = high.copy(counterMah = 1500.0, currentMah = 1550.0)
        assertEquals(Problem.IMPLAUSIBLE, CapacityEstimator.judge(high, rated).problem)
        assertEquals(Problem.IMPLAUSIBLE, CapacityEstimator.judge(low, rated).problem)
    }

    @Test
    fun `the believable method wins when the other is impossible`() {
        val run = ChargeRun(1, 2, EndReason.UNPLUGGED, 20, 70, counterMah = 9000.0, currentMah = 3700.0)
        val verdict = CapacityEstimator.judge(run, rated)
        assertEquals(3700.0, verdict.mah!!, 0.001)
        assertEquals(Confidence.LOW, verdict.confidence)
    }

    @Test
    fun `a new capacity when new re-judges old charges`() {
        val run = measured(charge())
        assertNear(72.0, CapacityEstimator.judge(run, 5000).percent)
        assertNear(80.0, CapacityEstimator.judge(run, 4500).percent)
    }

    @Test
    fun `nothing measured`() {
        assertEquals(0, measured(emptyList()).span)
        val notPlugged = CapacityEstimator.measure(emptyList(), 1, 2, EndReason.NOT_PLUGGED_IN)
        assertEquals(Problem.NOT_PLUGGED_IN, CapacityEstimator.judge(notPlugged, rated).problem)
        val cutOff = ChargeRun(1, 2, EndReason.INTERRUPTED)
        assertEquals(Problem.INTERRUPTED, CapacityEstimator.judge(cutOff, rated).problem)
    }

    @Test
    fun `a charge cut off after 40 points still counts`() {
        val run = measured(charge(), EndReason.INTERRUPTED)
        assertNull(CapacityEstimator.judge(run, rated).problem)
    }

    @Test
    fun `temperature is noted outside 10 to 45 degrees`() {
        assertFalse(judged(charge(temperature = 369)).temperatureOutsideRange)
        assertTrue(judged(charge(temperature = 461)).temperatureOutsideRange)
        assertTrue(judged(charge(temperature = 95)).temperatureOutsideRange)
    }

    private fun health(vararg mah: Int) = CapacityEstimator.health(
        mah.map {
            val run = ChargeRun(1, 2, EndReason.FULL, 20, 70, it.toDouble(), it.toDouble())
            CapacityEstimator.judge(run, rated)
        },
        rated,
    )

    @Test
    fun `health is provisional until 3 charges`() {
        assertNull(health())
        assertTrue(health(3600)!!.provisional)
        assertTrue(health(3600, 3650)!!.provisional)
        assertFalse(health(3600, 3650, 3550)!!.provisional)
    }

    @Test
    fun `health is the median of the last 5 good charges`() {
        assertEquals(Health(72, 3600, 7, false, goodCharges = 5, spreadPercent = 2), health(4900, 4900, 3600, 3700, 2500, 3650, 3500))
        assertEquals(Health(73, 3650, 2, true, goodCharges = 2, spreadPercent = 1), health(3600, 3700, 9000))
    }

    @Test
    fun `weighted median favors verified wide-span charges over shaky low-confidence ones`() {
        val verdicts = listOf(
            // Two clean, wide-span verified charges around 3600 mAh (72%)
            CapacityEstimator.judge(ChargeRun(1, 2, EndReason.FULL, 20, 95, 3600.0, 3590.0), rated),
            CapacityEstimator.judge(ChargeRun(3, 4, EndReason.FULL, 20, 95, 3620.0, 3610.0), rated),
            // Three shaky, narrow-span, hot, single-method LOW-confidence charges around 4350 mAh (87%)
            CapacityEstimator.judge(ChargeRun(5, 6, EndReason.UNPLUGGED, 30, 70, 4300.0, null, hottestTenths = 470), rated),
            CapacityEstimator.judge(ChargeRun(7, 8, EndReason.UNPLUGGED, 30, 70, 4350.0, null, hottestTenths = 470), rated),
            CapacityEstimator.judge(ChargeRun(9, 10, EndReason.UNPLUGGED, 30, 70, 4400.0, null, hottestTenths = 470), rated),
        )
        val result = CapacityEstimator.health(verdicts, rated)!!
        assertEquals(72, result.percent)
        assertEquals(3620, result.mah)
        assertEquals(2, result.goodCharges)
    }

    @Test
    fun `health never shows more than 100`() {
        assertEquals(100, health(5300)!!.percent)
        assertEquals(5300, health(5300)!!.mah)
    }
}
