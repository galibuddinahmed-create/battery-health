package com.gahmed.batteryhealth

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One saved reading. A line in history.csv is:
 * D,time,level,raw cycles,raw counter,health,temperature (empty = not reported).
 * D is a daily reading, M a measured charge, and Q optional fit-quality details for an M line.
 * Lines with any other first letter are skipped.
 */
data class DayReading(
    val time: Long,
    val level: Int?,
    val cycleRaw: Int?,
    val counterRaw: Int?,
    val health: Int?,
    val temperatureTenths: Int?,
) {
    fun date(zone: ZoneId): LocalDate = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
}

data class CycleDrop(val time: Long, val from: Int, val to: Int)

/** The file format and the rules, without Android, so they can be unit tested. */
object HistoryFormat {

    private const val DAILY = "D"
    private const val FIELDS = 7
    private const val MEASURED = "M"
    private const val RUN_FIELDS = 13
    private const val QUALITY = "Q"
    private const val QUALITY_FIELDS = 5

    private data class RunQuality(val counterR2: Double?, val currentR2: Double?, val sampleCount: Int?)

    fun format(reading: DayReading): String = listOf(
        DAILY,
        reading.time,
        reading.level,
        reading.cycleRaw,
        reading.counterRaw,
        reading.health,
        reading.temperatureTenths,
    ).joinToString(",") { it?.toString() ?: "" }

    fun parse(text: String): List<DayReading> = text.lineSequence().mapNotNull(::parseLine).toList()

    /** M,start,end,reason,from,to,counter mAh,current mAh,gap,steady,at full,coldest,hottest */
    fun format(run: ChargeRun): String = listOf(
        MEASURED,
        run.start,
        run.end,
        run.reason.name,
        run.fromLevel,
        run.toLevel,
        run.counterMah,
        run.currentMah,
        run.longestGapSeconds,
        run.steadyFullMah,
        run.counterAtFullMah,
        run.coldestTenths,
        run.hottestTenths,
    ).joinToString(",") { it?.toString() ?: "" }

    /** Q,start,counterR2,currentR2,sampleCount — optional companion line to preserve M's 13 fields. */
    fun formatQuality(run: ChargeRun): String? {
        if (run.counterR2 == null && run.currentR2 == null && run.sampleCount == null) return null
        return listOf(
            QUALITY,
            run.start,
            run.counterR2,
            run.currentR2,
            run.sampleCount,
        ).joinToString(",") { it?.toString() ?: "" }
    }

    fun parseRuns(text: String): List<ChargeRun> {
        val qualities = mutableMapOf<Long, RunQuality>()
        for (line in text.lineSequence()) {
            val parts = line.trim().split(',')
            if (parts.size == QUALITY_FIELDS && parts[0] == QUALITY) {
                val start = parts[1].toLongOrNull() ?: continue
                qualities[start] = RunQuality(
                    counterR2 = parts[2].toDoubleOrNull(),
                    currentR2 = parts[3].toDoubleOrNull(),
                    sampleCount = parts[4].toIntOrNull(),
                )
            }
        }
        return text.lineSequence().mapNotNull { line ->
            val run = parseRun(line) ?: return@mapNotNull null
            val q = qualities[run.start] ?: return@mapNotNull run
            run.copy(
                counterR2 = q.counterR2,
                currentR2 = q.currentR2,
                sampleCount = q.sampleCount,
            )
        }.toList()
    }

    private fun parseRun(line: String): ChargeRun? {
        val parts = line.trim().split(',')
        if (parts.size != RUN_FIELDS || parts[0] != MEASURED) return null
        return ChargeRun(
            start = parts[1].toLongOrNull() ?: return null,
            end = parts[2].toLongOrNull() ?: return null,
            reason = EndReason.entries.firstOrNull { it.name == parts[3] } ?: return null,
            fromLevel = parts[4].toIntOrNull(),
            toLevel = parts[5].toIntOrNull(),
            counterMah = parts[6].toDoubleOrNull(),
            currentMah = parts[7].toDoubleOrNull(),
            longestGapSeconds = parts[8].toIntOrNull() ?: return null,
            steadyFullMah = parts[9].toDoubleOrNull(),
            counterAtFullMah = parts[10].toDoubleOrNull(),
            coldestTenths = parts[11].toIntOrNull(),
            hottestTenths = parts[12].toIntOrNull(),
        )
    }

    private fun parseLine(line: String): DayReading? {
        val parts = line.trim().split(',')
        if (parts.size != FIELDS || parts[0] != DAILY) return null
        val time = parts[1].toLongOrNull() ?: return null
        return DayReading(
            time,
            parts[2].toIntOrNull(),
            parts[3].toIntOrNull(),
            parts[4].toIntOrNull(),
            parts[5].toIntOrNull(),
            parts[6].toIntOrNull(),
        )
    }

    fun needsReading(saved: List<DayReading>, now: Long, zone: ZoneId): Boolean {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return saved.none { it.date(zone) == today }
    }

    /** Where the count went down: an update reset it, or the battery was replaced. */
    fun drops(saved: List<DayReading>): List<CycleDrop> = saved
        .mapNotNull { reading -> Readings.cycles(reading.cycleRaw)?.let { reading.time to it } }
        .zipWithNext()
        .filter { (before, after) -> after.second < before.second }
        .map { (before, after) -> CycleDrop(after.first, before.second, after.second) }
}

object History {

    private const val FILE = "history.csv"

    @Synchronized
    fun readings(context: Context): List<DayReading> {
        val file = file(context)
        return if (file.exists()) HistoryFormat.parse(file.readText()) else emptyList()
    }

    /** Saves the day's first reading. Later calls on the same day do nothing. */
    @Synchronized
    fun record(context: Context, snapshot: Snapshot) {
        if (snapshot.levelPercent == null) return
        if (!HistoryFormat.needsReading(readings(context), snapshot.time, ZoneId.systemDefault())) return
        val reading = DayReading(
            time = snapshot.time,
            level = snapshot.levelPercent,
            cycleRaw = snapshot.cycleRaw,
            counterRaw = snapshot.counterRaw,
            health = Readings.healthPercent(snapshot.stateOfHealth),
            temperatureTenths = snapshot.temperatureTenths,
        )
        // The leading newline keeps a half-written last line from swallowing this one.
        file(context).appendText("\n" + HistoryFormat.format(reading))
    }

    @Synchronized
    fun runs(context: Context): List<ChargeRun> {
        val file = file(context)
        return if (file.exists()) HistoryFormat.parseRuns(file.readText()) else emptyList()
    }

    @Synchronized
    fun addRun(context: Context, run: ChargeRun) {
        val out = buildString {
            append('\n').append(HistoryFormat.format(run))
            HistoryFormat.formatQuality(run)?.let { append('\n').append(it) }
        }
        file(context).appendText(out)
    }

    private fun file(context: Context) = File(context.filesDir, FILE)
}
