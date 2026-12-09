package com.gahmed.batteryhealth

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

data class ChartPoint(val time: Long, val value: Int)

/** A single-series line over time. Tap or drag to inspect any point. */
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
    private fun sp(value: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    private val seriesColor = context.themeColor(R.attr.chartSeries)
    private val resetColor = context.themeColor(R.attr.chartReset)

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.themeColor(R.attr.chartGrid)
        style = Paint.Style.STROKE
        strokeWidth = px(1f)
        pathEffect = DashPathEffect(floatArrayOf(px(4f), px(4f)), 0f)
    }
    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.themeColor(R.attr.chartGrid)
        style = Paint.Style.STROKE
        strokeWidth = px(1.2f)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = seriesColor
        style = Paint.Style.STROKE
        strokeWidth = px(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = seriesColor }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.themeColor(R.attr.bgCard) }
    private val resetLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resetColor
        style = Paint.Style.STROKE
        strokeWidth = px(1.8f)
        pathEffect = DashPathEffect(floatArrayOf(px(5f), px(3f)), 0f)
    }
    private val resetPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = resetColor
        style = Paint.Style.FILL
    }
    private val resetTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = sp(10.5f)
        isFakeBoldText = true
    }

    // Sized from sp, so the labels follow the phone's font-size setting.
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.themeColor(R.attr.chartLabel)
        textSize = sp(11.5f)
    }
    private val valuePillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.themeColor(R.attr.chartPill)
        style = Paint.Style.FILL
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.themeColor(R.attr.chartInk)
        textSize = sp(12f)
        isFakeBoldText = true
    }
    private val emptyFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.themeColor(R.attr.chartGrid)
        style = Paint.Style.STROKE
        strokeWidth = px(1.2f)
        pathEffect = DashPathEffect(floatArrayOf(px(6f), px(5f)), 0f)
    }

    private val rect = RectF()
    private val linePath = Path()
    private val areaPath = Path()
    private var gradientTop = -1f
    private var gradientBottom = -1f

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

    private val plotTop get() = valuePaint.textSize + px(20f)
    private val plotBottom get() = height - labelPaint.textSize - px(10f)
    private val plotLeft get() = (ticks.maxOfOrNull { labelPaint.measureText(format(it) + unit) } ?: 0f) + px(10f)
    private val plotRight get() = width - px(8f)

    private fun xOf(time: Long): Float {
        val from = points.first().time
        val to = points.last().time
        if (to == from) return (plotLeft + plotRight) / 2
        val inset = px(7f)
        return plotLeft + inset + (plotRight - plotLeft - 2 * inset) * ((time - from).toFloat() / (to - from))
    }

    private fun yOf(value: Int): Float =
        plotBottom - (plotBottom - plotTop) * (value - ticks.first()).toFloat() / (ticks.last() - ticks.first())

    override fun onDraw(canvas: Canvas) {
        if (points.isEmpty()) {
            val inset = px(4f)
            rect.set(inset, inset, width - inset, height - inset)
            canvas.drawRoundRect(rect, px(12f), px(12f), emptyFramePaint)
            labelPaint.textAlign = Paint.Align.CENTER
            val y = height / 2f + labelPaint.textSize / 3f
            canvas.drawText(emptyText, width / 2f, y, labelPaint)
            return
        }
        ensureAreaGradient()
        drawGrid(canvas)
        drawSeries(canvas)
        drawResets(canvas)
        drawValuePill(canvas)
    }

    private fun ensureAreaGradient() {
        val top = plotTop
        val bottom = plotBottom
        if (top == gradientTop && bottom == gradientBottom) return
        gradientTop = top
        gradientBottom = bottom
        // Subtle 14% top alpha keeps the fill airy and avoids overpowering the crisp series line.
        val topColor = Color.argb(36, Color.red(seriesColor), Color.green(seriesColor), Color.blue(seriesColor))
        val bottomColor = Color.argb(0, Color.red(seriesColor), Color.green(seriesColor), Color.blue(seriesColor))
        areaPaint.shader = LinearGradient(0f, top, 0f, bottom, topColor, bottomColor, Shader.TileMode.CLAMP)
    }

    private fun drawGrid(canvas: Canvas) {
        labelPaint.textAlign = Paint.Align.RIGHT
        for (tick in ticks) {
            val y = yOf(tick)
            canvas.drawLine(plotLeft, y, plotRight, y, gridPaint)
            canvas.drawText(format(tick) + unit, plotLeft - px(6f), y + labelPaint.textSize / 3f, labelPaint)
        }
        val baseline = height - px(3f)
        val first = day(points.first().time)
        val last = day(points.last().time)
        if (first == last) {
            labelPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(first, (plotLeft + plotRight) / 2f, baseline, labelPaint)
        } else {
            labelPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(first, plotLeft, baseline, labelPaint)
            labelPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(last, plotRight, baseline, labelPaint)
        }
    }

    private fun drawResets(canvas: Canvas) {
        val tag = "Reset"
        val padH = px(6f)
        val padV = px(3f)
        val tagW = resetTextPaint.measureText(tag) + 2 * padH
        val tagH = resetTextPaint.textSize + 2 * padV
        for (time in markers) {
            val x = xOf(time)
            canvas.drawLine(x, plotTop, x, plotBottom, resetLinePaint)
            val left = if (x + tagW + px(6f) > plotRight) x - tagW - px(4f) else x + px(4f)
            val top = plotTop + px(3f)
            rect.set(left, top, left + tagW, top + tagH)
            canvas.drawRoundRect(rect, tagH / 2f, tagH / 2f, resetPillPaint)
            resetTextPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(tag, left + padH, top + padV + resetTextPaint.textSize * 0.85f, resetTextPaint)
        }
    }

    private fun drawSeries(canvas: Canvas) {
        linePath.reset()
        // Split into contiguous segments separated by reset markers so area fills break cleanly.
        val segments = mutableListOf<MutableList<ChartPoint>>()
        for (point in points) {
            if (segments.isEmpty() || point.time in markers) {
                segments += mutableListOf(point)
            } else {
                segments.last() += point
            }
        }
        for (segment in segments) {
            if (segment.size >= 2) {
                areaPath.reset()
                areaPath.moveTo(xOf(segment.first().time), plotBottom)
                for (p in segment) areaPath.lineTo(xOf(p.time), yOf(p.value))
                areaPath.lineTo(xOf(segment.last().time), plotBottom)
                areaPath.close()
                canvas.drawPath(areaPath, areaPaint)
            }
            segment.forEachIndexed { i, point ->
                val x = xOf(point.time)
                val y = yOf(point.value)
                if (i == 0) linePath.moveTo(x, y) else linePath.lineTo(x, y)
            }
        }
        canvas.drawPath(linePath, linePaint)

        val dots = if (points.size <= MOST_DOTS) points else listOf(points.last())
        for (point in dots) dot(canvas, point, 4f)
        selected?.let {
            val sx = xOf(it.time)
            canvas.drawLine(sx, plotTop, sx, plotBottom, crosshairPaint)
            dot(canvas, it, 6f)
        }
    }

    private fun dot(canvas: Canvas, point: ChartPoint, radius: Float) {
        val x = xOf(point.time)
        val y = yOf(point.value)
        canvas.drawCircle(x, y, px(radius + 2.2f), ringPaint)
        canvas.drawCircle(x, y, px(radius), dotPaint)
    }

    /** Clean rounded callout pill showing the latest or tapped point. */
    private fun drawValuePill(canvas: Canvas) {
        val point = selected ?: points.last()
        val text = "${fullDay(point.time)}  ·  ${format(point.value)}$unit"
        val padH = px(10f)
        val padV = px(4f)
        val textW = valuePaint.measureText(text)
        val pillH = valuePaint.textSize + 2 * padV
        val right = plotRight
        val left = (right - textW - 2 * padH).coerceAtLeast(plotLeft)
        val top = px(1f)
        rect.set(left, top, right, top + pillH)
        canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, valuePillPaint)
        valuePaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(text, right - padH, top + padV + valuePaint.textSize * 0.85f, valuePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (points.isEmpty()) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                val nearest = points.minByOrNull { abs(xOf(it.time) - event.x) }
                if (nearest != selected) {
                    selected = nearest
                    invalidate()
                }
                return true
            }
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
