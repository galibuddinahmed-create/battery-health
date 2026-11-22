package com.gahmed.batteryhealth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AxisTest {

    @Test
    fun `health runs to 100`() {
        assertEquals(listOf(60, 80, 100), Axis.ticks(60, 100))
    }

    @Test
    fun `one value gets room above and below`() {
        assertEquals(listOf(1075, 1080, 1085), Axis.ticks(1080, 1080))
    }

    @Test
    fun `any range is covered by a few ticks`() {
        for ((low, high) in listOf(0 to 0, 1 to 2, 1080 to 1093, 2 to 1080, 999 to 1999, 1080 to 20_000)) {
            val ticks = Axis.ticks(low, high)
            assertTrue("$low..$high gave $ticks", ticks.first() <= low && ticks.last() >= high)
            assertTrue("$low..$high gave $ticks", ticks.size in 2..6)
            assertTrue("$low..$high gave $ticks", ticks.first() >= 0)
        }
    }
}
