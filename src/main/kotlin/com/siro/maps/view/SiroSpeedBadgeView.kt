package com.siro.maps.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View

/**
 * BYD-inspired figure-8 dual-circle speedometer HUD for the Siro Android SDK:
 * - Bottom-left smaller circle (black border): current calibrated speed.
 * - Top-right larger circle (red traffic-sign border): posted road speed limit,
 *   automatically hidden when the road has no recorded speed limit.
 */
class SiroSpeedBadgeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var currentSpeedKmh: Int = 0
    private var speedLimitKmh: Int? = null
    private var isOverspeeding: Boolean = false
    private val density = context.resources.displayMetrics.density

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(56, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val limitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111827")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val speedTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val unitTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    fun update(speedKmh: Double, speedLimitKmh: Int?, isOverspeeding: Boolean) {
        val rounded = speedKmh.coerceIn(0.0, 320.0).toInt()
        val cleanLimit = speedLimitKmh?.takeIf { it > 0 }
        val alert = cleanLimit != null && isOverspeeding
        if (rounded == this.currentSpeedKmh && cleanLimit == this.speedLimitKmh && alert == this.isOverspeeding) {
            return
        }
        this.currentSpeedKmh = rounded
        this.speedLimitKmh = cleanLimit
        this.isOverspeeding = alert
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension((104 * density).toInt(), (102 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val limit = speedLimitKmh
        if (limit != null && limit > 0) {
            val rLimit = 29f * density
            val cxLimit = width - rLimit - 4f * density
            val cyLimit = rLimit + 4f * density
            canvas.drawCircle(cxLimit, cyLimit + 2.5f * density, rLimit + 1f * density, shadowPaint)
            fillPaint.color = Color.WHITE
            canvas.drawCircle(cxLimit, cyLimit, rLimit, fillPaint)
            val ringW = 5.5f * density
            strokePaint.color = Color.parseColor("#DC2626")
            strokePaint.strokeWidth = ringW
            canvas.drawCircle(cxLimit, cyLimit, rLimit - ringW / 2f, strokePaint)
            limitTextPaint.textSize = if (limit >= 100) 19f * density else 22f * density
            val fm = limitTextPaint.fontMetrics
            canvas.drawText(limit.toString(), cxLimit, cyLimit - (fm.ascent + fm.descent) / 2f, limitTextPaint)
        }

        val rSpeed = 27f * density
        val cxSpeed = rSpeed + 4f * density
        val cySpeed = height - rSpeed - 4f * density
        canvas.drawCircle(cxSpeed, cySpeed + 2.5f * density, rSpeed + 1f * density, shadowPaint)
        fillPaint.color = if (isOverspeeding) Color.parseColor("#DC2626") else Color.WHITE
        canvas.drawCircle(cxSpeed, cySpeed, rSpeed, fillPaint)
        val borderW = 3.2f * density
        strokePaint.color = if (isOverspeeding) Color.WHITE else Color.parseColor("#111827")
        strokePaint.strokeWidth = borderW
        canvas.drawCircle(cxSpeed, cySpeed, rSpeed - borderW / 2f, strokePaint)

        speedTextPaint.color = if (isOverspeeding) Color.WHITE else Color.parseColor("#111827")
        speedTextPaint.textSize = 19f * density
        val sfm = speedTextPaint.fontMetrics
        canvas.drawText(currentSpeedKmh.toString(), cxSpeed, cySpeed - 3f * density - (sfm.ascent + sfm.descent) / 2f, speedTextPaint)

        unitTextPaint.color = if (isOverspeeding) Color.argb(230, 255, 255, 255) else Color.parseColor("#4B5563")
        unitTextPaint.textSize = 8.5f * density
        val ufm = unitTextPaint.fontMetrics
        canvas.drawText("كم/س", cxSpeed, cySpeed + 12.5f * density - (ufm.ascent + ufm.descent) / 2f, unitTextPaint)
    }
}
