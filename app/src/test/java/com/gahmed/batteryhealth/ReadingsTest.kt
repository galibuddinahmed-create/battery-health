package com.gahmed.batteryhealth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingsTest {

    private val base = Snapshot(
        time = 0,
        levelPercent = 50,
        charge = Charge.CHARGING,
        pluggedInto = "charger",
        condition = "Good",
        voltageRaw = 4000,
        temperatureTenths = 305,
        technology = "Li-poly",
        cycleRaw = 412,
        counterRaw = 2_250_000,
        currentRaw = -3_000_000,
        currentAverageRaw = null,
        energyRaw = null,
        stateOfHealth = Answer.Blocked,
        extras = mapOf("z_last" to "2", "a_first" to "1"),
    )

    private val device = Device("Xiaomi", "MODEL-X", "codename", "QTI SM0000", "15 (API 35)", "OS2.0.1.0", "1.0.1")

    private fun report(snapshot: Snapshot) =
        Readings.report(device, snapshot, listOf(-3_000_000, null), listOf(2_250_000), 4)

    @Test
    fun `a real count is shown as it is`() {
        assertEquals(412, Readings.cycles(412))
        assertEquals(1, Readings.cycles(1))
        assertEquals(20_000, Readings.cycles(20_000))
    }

    @Test
    fun `missing, zero, negative and absurd counts are never shown`() {
        assertNull(Readings.cycles(null))
        assertNull(Readings.cycles(0))
        assertNull(Readings.cycles(-1))
        assertNull(Readings.cycles(20_001))
    }

    @Test
    fun `health is only a real percentage`() {
        assertEquals(87, Readings.healthPercent(Answer.Value(87)))
        assertEquals(100, Readings.healthPercent(Answer.Value(100)))
        assertNull(Readings.healthPercent(Answer.Value(0)))
        assertNull(Readings.healthPercent(Answer.Value(101)))
        assertNull(Readings.healthPercent(Answer.Blocked))
        assertNull(Readings.healthPercent(Answer.Missing))
    }

    @Test
    fun `current in microamps`() {
        assertEquals(3000.0, Readings.milliAmps(-3_000_000, Charge.CHARGING)!!, 0.001)
        assertEquals(450.0, Readings.milliAmps(450_000, Charge.DISCHARGING)!!, 0.001)
    }

    @Test
    fun `current in milliamps`() {
        assertEquals(11_000.0, Readings.milliAmps(11_000, Charge.CHARGING)!!, 0.001)
        assertEquals(450.0, Readings.milliAmps(-450, Charge.DISCHARGING)!!, 0.001)
    }

    @Test
    fun `a trickle in microamps on a full battery isn't read as amps`() {
        assertEquals(5.0, Readings.milliAmps(5_000, Charge.FULL)!!, 0.001)
    }

    @Test
    fun `current copes with the most negative number`() {
        assertEquals(2_147_483.648, Readings.milliAmps(Int.MIN_VALUE, Charge.CHARGING)!!, 0.001)
    }

    @Test
    fun `voltage in millivolts, volts and microvolts`() {
        assertEquals(4123, Readings.milliVolts(4123))
        assertEquals(4000, Readings.milliVolts(4))
        assertEquals(4123, Readings.milliVolts(4_123_000))
        assertNull(Readings.milliVolts(0))
    }

    @Test
    fun `counter in microamp-hours and milliamp-hours`() {
        assertEquals(2250.0, Readings.milliAmpHours(2_250_000)!!, 0.001)
        assertEquals(2250.0, Readings.milliAmpHours(2250)!!, 0.001)
        assertNull(Readings.milliAmpHours(0))
        assertNull(Readings.milliAmpHours(null))
    }

    @Test
    fun `counter implies a full capacity, except at a low level`() {
        assertEquals(4500, Readings.impliedFullMah(base))
        assertNull(Readings.impliedFullMah(base.copy(levelPercent = 19)))
        assertNull(Readings.impliedFullMah(base.copy(counterRaw = null)))
    }

    @Test
    fun `power is only shown while charging`() {
        assertEquals(12.0, Readings.watts(base)!!, 0.001)
        assertNull(Readings.watts(base.copy(charge = Charge.DISCHARGING)))
    }

    @Test
    fun `report keeps the raw numbers`() {
        val text = report(base)
        assertTrue(text.contains("Phone: Xiaomi MODEL-X (codename)"))
        assertTrue(text.contains("Cycle count: 412"))
        assertTrue(text.contains("State of health: blocked by Android"))
        assertTrue(text.contains("Current now: -3000000"))
        assertTrue(text.contains("Last currents: -3000000, -"))
        assertTrue(text.contains("Current average: not reported"))
        assertTrue(text.indexOf("a_first") < text.indexOf("z_last"))
    }

    @Test
    fun `report tells zero apart from missing`() {
        assertTrue(report(base.copy(cycleRaw = 0)).contains("Cycle count: 0"))
        assertTrue(report(base.copy(cycleRaw = null)).contains("Cycle count: not reported"))
        assertTrue(report(base.copy(stateOfHealth = Answer.Value(0))).contains("State of health: 0"))
    }

    @Test
    fun `counter hint uses median of mid-range readings and ignores synthetic counters`() {
        val daily = listOf(
            DayReading(1, 50, 1000, 1800, null, 320), // 3600 mAh -> 72%
            DayReading(2, 60, 1001, 2190, null, 330), // 3650 mAh -> 73%
            DayReading(3, 80, 1002, 2840, null, 310), // 3550 mAh -> 71%
        )
        val now = base.copy(levelPercent = 58, counterRaw = 2087) // 3598 mAh -> 72%
        assertEquals(72, Readings.counterHintPercent(now, daily, 5000))

        // Synthetic counter pinned to exactly level * 50 (= 5000 mAh) should not mislead the user.
        val syntheticDaily = listOf(
            DayReading(1, 50, 1000, 2500, null, 320),
            DayReading(2, 60, 1001, 3000, null, 330),
            DayReading(3, 80, 1002, 4000, null, 310),
        )
        val syntheticNow = base.copy(levelPercent = 70, counterRaw = 3500)
        assertNull(Readings.counterHintPercent(syntheticNow, syntheticDaily, 5000))
    }
}
