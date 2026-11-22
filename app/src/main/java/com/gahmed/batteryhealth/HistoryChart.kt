package com.gahmed.batteryhealth

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

data class ChartPoint(val time: Long, val value: Int)

/** A single-series line over time. Tap it to see the value on a day. */
class HistoryChart(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private var points: List<ChartPoint> = emptyList()
    private var markers: Set<Long> = emptySet()
    private var unit = ""
    private var emptyText = ""
    private var ticks: List<Int> = emptyList()
    private var selected: ChartPoint? = null

    private val dayFormat = DateTimeFormatter.ofPattern("d MMM")
    private val fullDayFormat = DateTimeFormatter.ofPattern("d MMM yyyy")
    private val density = resources.displayMetrics.density

    private fun px(dp: Float) = dp * density

    private val gridPaint = Paint().apply {
        color = context.getColor(R.color.chart_grid)
        strokeWidth = px(1f)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.chart_series)
        style = Paint.Style.STROKE
        strokeWidth = px(2f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.chart_series) }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.card) }
    private val resetPaint = Paint().apply {
        color = context.getColor(R.color.chart_reset)
        strokeWidth = px(1.5f)
    }

    // Sized from sp, so the labels follow the phone's font-size setting.
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.chart_label)
        textSize = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics,
        )
    }
    private val valuePaint = Paint(labelPaint).apply {
        color = context.getColor(R.color.chart_ink)
        isFakeBoldText = true
    }

    /**
     * @param markers times of points where the count was reset; the line breaks there.
     * @param fixedRange always included on the side axis.
     */
    fun show(
        name: String,
        points: List<ChartPoint>,
        unit: String,
        emptyText: String,
        markers: Set<Long> = emptySet(),
        fixedRange: IntRange? = null,
    ) {
        this.points = points
        this.markers = markers
        this.unit = unit
        this.emptyText = emptyText
        if (selected !in points) selected = null
        ticks = if (points.isEmpty()) {
            emptyList()
        } else {
            val low = points.minOf { it.value }
            val high = points.maxOf { it.value }
            Axis.ticks(minOf(low, fixedRange?.first ?: low), maxOf(high, fixedRange?.last ?: high))
        }
        contentDescription = points.lastOrNull()
            ?.let { "$name, latest ${format(it.value)}$unit on ${fullDay(it.time)}, ${points.size} points" }
            ?: "$name. $emptyText"
        invalidate()
    }

    private val plotTop get() = labelPaint.textSize + px(14f)
    private val plotBottom get() = height - labelPaint.textSize - px(10f)
    private val plotLeft get() = (ticks.maxOfOrNull { labelPaint.measureText(format(it) + unit) } ?: 0f) + px(10f)
    private val plotRight get() = width - px(10f)

    private fun xOf(time: Long): Float {
        val from = points.first().time
        val to = points.last().time
        if (to == from) return (plotLeft + plotRight) / 2
        val inset = px(6f)
        return plotLeft + inset + (plotRight - plotLeft - 2 * inset) * ((time - from).toFloat() / (to - from))
    }

    private fun yOf(value: Int): Float =
        plotBottom - (plotBottom - plotTop) * (value - ticks.first()).toFloat() / (ticks.last() - ticks.first())

    override fun onDraw(canvas: Canvas) {
        if (points.isEmpty()) {
            labelPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(emptyText, width / 2f, height / 2f, labelPaint)
            return
        }
        drawGrid(canvas)
        drawResets(canvas)
        drawSeries(canvas)
        drawValue(canvas)
    }

    private fun drawGrid(canvas: Canvas) {
        labelPaint.textAlign = Paint.Align.RIGHT
        for (tick in ticks) {
            val y = yOf(tick)
            canvas.drawLine(plotLeft, y, plotRight, y, gridPaint)
            canvas.drawText(format(tick) + unit, plotLeft - px(6f), y + labelPaint.textSize / 3, labelPaint)
        }
        val baseline = height - px(4f)
        val first = day(points.first().time)
        val last = day(points.last().time)
        if (first == last) {
            labelPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(first, (plotLeft + plotRight) / 2, baseline, labelPaint)
        } else {
            labelPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(first, plotLeft, baseline, labelPaint)
            labelPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(last, plotRight, baseline, labelPaint)
        }
    }

    private fun drawResets(canvas: Canvas) {
        for (time in markers) {
            val x = xOf(time)
            canvas.drawLine(x, plotTop, x, plotBottom, resetPaint)
            val nearRight = x + labelPaint.measureText("⚠ reset") + px(6f) > plotRight
            labelPaint.textAlign = if (nearRight) Paint.Align.RIGHT else Paint.Align.LEFT
            canvas.drawText("⚠ reset", if (nearRight) x - px(4f) else x + px(4f), plotTop + labelPaint.textSize, labelPaint)
        }
    }

    private fun drawSeries(canvas: Canvas) {
        val line = Path()
        points.forEachIndexed { i, point ->
            if (i == 0 || point.time in markers) {
                line.moveTo(xOf(point.time), yOf(point.value))
            } else {
                line.lineTo(xOf(point.time), yOf(point.value))
            }
        }
        canvas.drawPath(line, linePaint)

        val dots = if (points.size <= MOST_DOTS) points else listOf(points.last())
        for (point in dots) dot(canvas, point, 4f)
        selected?.let {
            canvas.drawLine(xOf(it.time), plotTop, xOf(it.time), plotBottom, gridPaint)
            dot(canvas, it, 6f)
        }
    }

    private fun dot(canvas: Canvas, point: ChartPoint, radius: Float) {
        canvas.drawCircle(xOf(point.time), yOf(point.value), px(radius + 2), ringPaint)
        canvas.drawCircle(xOf(point.time), yOf(point.value), px(radius), dotPaint)
    }

    /** Only the newest value, or the tapped one, is written out. */
    private fun drawValue(canvas: Canvas) {
        val point = selected ?: points.last()
        valuePaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("${fullDay(point.time)}: ${format(point.value)}$unit", plotRight, valuePaint.textSize, valuePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (points.isEmpty()) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                selected = points.minByOrNull { abs(xOf(it.time) - event.x) }
                performClick()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun format(value: Int) = String.format(Locale.getDefault(), "%,d", value)

    private fun day(time: Long) = dayFormat.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    private fun fullDay(time: Long) =
        fullDayFormat.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    private companion object {
        const val MOST_DOTS = 30
    }
}
