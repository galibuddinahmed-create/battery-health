package com.gahmed.batteryhealth

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Compact circular horseshoe gauge showing battery health % with semantic color coding. */
class HealthGaugeView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private fun px(dp: Float) = dp * density

    private var percent: Int? = null
    private var hintOnly = false
    private var accentColor = context.themeColor(R.attr.brandColor)

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.themeColor(R.attr.gaugeTrack)
        style = Paint.Style.STROKE
        strokeWidth = px(8.5f)
        strokeCap = Paint.Cap.ROUND
    }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeWidth = px(8.5f)
        strokeCap = Paint.Cap.ROUND
    }

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        alpha = 38
        style = Paint.Style.STROKE
        strokeWidth = px(15f)
        strokeCap = Paint.Cap.ROUND
    }

    private val batteryOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.themeColor(R.attr.inkMuted)
        style = Paint.Style.STROKE
        strokeWidth = px(2f)
    }

    private val batteryFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.FILL
    }

    private val arcRect = RectF()
    private val bodyRect = RectF()
    private val fillRect = RectF()
    private val capRect = RectF()

    fun setHealth(percent: Int?, color: Int, isHint: Boolean = false) {
        this.percent = percent?.coerceIn(0, 100)
        this.accentColor = color
        this.hintOnly = isHint
        arcPaint.color = color
        arcPaint.alpha = if (isHint) 110 else 255
        glowPaint.color = color
        glowPaint.alpha = if (isHint) 0 else 36
        batteryFillPaint.color = color
        batteryFillPaint.alpha = if (isHint) 110 else 255
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val pad = px(9f)
        val size = minOf(width, height).toFloat()
        val left = (width - size) / 2f + pad
        val top = (height - size) / 2f + pad
        arcRect.set(left, top, left + size - 2 * pad, top + size - 2 * pad)

        // Open horseshoe arc (260 degrees, centered at top).
        canvas.drawArc(arcRect, START_ANGLE, SWEEP_MAX, false, trackPaint)

        val value = percent
        if (value != null && value > 0) {
            val sweep = SWEEP_MAX * (value / 100f)
            if (!hintOnly) {
                canvas.drawArc(arcRect, START_ANGLE, sweep, false, glowPaint)
            }
            canvas.drawArc(arcRect, START_ANGLE, sweep, false, arcPaint)
        }

        // Minimal battery icon centered inside the gauge.
        val cx = width / 2f
        val cy = height / 2f + px(1f)
        val bw = px(18f)
        val bh = px(28f)
        bodyRect.set(cx - bw / 2f, cy - bh / 2f, cx + bw / 2f, cy + bh / 2f)
        val capW = px(8f)
        val capH = px(3.5f)
        capRect.set(cx - capW / 2f, bodyRect.top - capH - px(0.5f), cx + capW / 2f, bodyRect.top)
        canvas.drawRoundRect(capRect, px(1.5f), px(1.5f), batteryOutlinePaint)
        canvas.drawRoundRect(bodyRect, px(3.5f), px(3.5f), batteryOutlinePaint)

        if (value != null && value > 0) {
            val inset = px(3f)
            val usableH = (bodyRect.height() - 2 * inset).coerceAtLeast(0f)
            val fillH = usableH * (value / 100f)
            fillRect.set(
                bodyRect.left + inset,
                bodyRect.bottom - inset - fillH,
                bodyRect.right - inset,
                bodyRect.bottom - inset,
            )
            canvas.drawRoundRect(fillRect, px(1.8f), px(1.8f), batteryFillPaint)
        }
    }

    private companion object {
        const val START_ANGLE = 140f
        const val SWEEP_MAX = 260f
    }
}
