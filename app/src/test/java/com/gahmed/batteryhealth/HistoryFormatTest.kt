package com.gahmed.batteryhealth

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryFormatTest {

    private val zone = ZoneId.of("Asia/Dubai")

    private fun at(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun reading(iso: String, cycles: Int?) = DayReading(at(iso), 60, cycles, 2_700_000, null, 298)

    @Test
    fun `a reading survives saving and loading`() {
        val full = DayReading(at("2026-11-22T06:00:00Z"), 60, 412, 2_700_000, 88, 298)
        val empty = DayReading(at("2026-11-23T06:00:00Z"), null, null, null, null, null)
        val text = "\n" + HistoryFormat.format(full) + "\n" + HistoryFormat.format(empty)
        assertEquals(listOf(full, empty), HistoryFormat.parse(text))
    }

    @Test
    fun `damaged and unknown lines are skipped`() {
        val good = reading("2026-11-22T06:00:00Z", 10)
        val text = "rubbish\nD,123\nD,notatime,1,2,3,4,5\nM,1,2,3,4,5,6\n\n" + HistoryFormat.format(good)
        assertEquals(listOf(good), HistoryFormat.parse(text))
    }

    @Test
    fun `measured charges share the file with daily readings`() {
        val day = reading("2026-11-22T06:00:00Z", 1080)
        val full = ChargeRun(10, 20, EndReason.FULL, 21, 95, 3601.5, 3588.25, 11, null, 3610.0, 301, 389)
        val empty = ChargeRun(30, 40, EndReason.INTERRUPTED)
        val text = listOf(HistoryFormat.format(day), HistoryFormat.format(full), HistoryFormat.format(empty), "M,rubbish")
            .joinToString("\n")
        assertEquals(listOf(day), HistoryFormat.parse(text))
        assertEquals(listOf(full, empty), HistoryFormat.parseRuns(text))
    }

    @Test
    fun `quality companion line attaches to M run without changing M field count`() {
        val withQuality = ChargeRun(
            start = 100,
            end = 200,
            reason = EndReason.FULL,
            fromLevel = 21,
            toLevel = 95,
            counterMah = 3601.5,
            currentMah = 3588.25,
            longestGapSeconds = 4,
            counterAtFullMah = 3610.0,
            coldestTenths = 301,
            hottestTenths = 389,
            counterR2 = 0.9994,
            currentR2 = 0.9988,
            sampleCount = 75,
        )
        val mLine = HistoryFormat.format(withQuality)
        val qLine = HistoryFormat.formatQuality(withQuality)!!
        assertEquals(13, mLine.split(',').size)
        assertTrue(qLine.startsWith("Q,"))
        val parsed = HistoryFormat.parseRuns("$mLine\n$qLine")
        assertEquals(listOf(withQuality), parsed)
        assertTrue(HistoryFormat.parse("$mLine\n$qLine").isEmpty())
    }

    @Test
    fun `one reading per local day`() {
        // 19:30 UTC is 23:30 in this zone, so 20:30 UTC is already the next day there.
        val saved = listOf(reading("2026-11-22T19:30:00Z", 10))
        assertFalse(HistoryFormat.needsReading(saved, at("2026-11-22T19:50:00Z"), zone))
        assertTrue(HistoryFormat.needsReading(saved, at("2026-11-22T20:30:00Z"), zone))
        assertTrue(HistoryFormat.needsReading(emptyList(), at("2026-11-22T20:30:00Z"), zone))
    }

    @Test
    fun `a falling count is flagged`() {
        val saved = listOf(
            reading("2026-11-20T06:00:00Z", 28),
            reading("2026-11-21T06:00:00Z", 2),
            reading("2026-11-22T06:00:00Z", 3),
        )
        assertEquals(listOf(CycleDrop(at("2026-11-21T06:00:00Z"), 28, 2)), HistoryFormat.drops(saved))
    }

    @Test
    fun `a missed reading isn't a drop, but a drop after one is`() {
        val steady = listOf(
            reading("2026-11-20T06:00:00Z", 100),
            reading("2026-11-21T06:00:00Z", 0),
            reading("2026-11-22T06:00:00Z", 100),
        )
        assertTrue(HistoryFormat.drops(steady).isEmpty())

        val reset = listOf(
            reading("2026-11-20T06:00:00Z", 100),
            reading("2026-11-21T06:00:00Z", null),
            reading("2026-11-22T06:00:00Z", 1),
        )
        assertEquals(1, HistoryFormat.drops(reset).size)
    }
}
