package com.lensmeasure.app.tilt

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.abs

/**
 * Precision optical sight overlay for Tilt Height & Distance mode.
 * Displays crosshair, digital spirit-level roll indicator, live pitch angle, and locked base marker.
 */
class TiltOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var pitchDeg: Float = 0f
    private var rollDeg: Float = 0f
    private var baseLocked: Boolean = false
    private var topLocked: Boolean = false

    private val density = resources.displayMetrics.density

    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
    }

    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 230, 118)
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }

    private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }

    private val angleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * density
        isFakeBoldText = true
        textAlign = Paint.Align.LEFT
    }

    fun updateAngles(pitchDegrees: Float, rollDegrees: Float, isBaseLocked: Boolean, isTopLocked: Boolean) {
        pitchDeg = pitchDegrees
        rollDeg = rollDegrees
        baseLocked = isBaseLocked
        topLocked = isTopLocked
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f

        // Static horizontal reference ticks
        val span = 84f * density
        canvas.drawLine(cx - span, cy, cx - 26f * density, cy, horizonPaint)
        canvas.drawLine(cx + 26f * density, cy, cx + span, cy, horizonPaint)

        // Rotating spirit-level bar showing roll tilt
        val isLevel = abs(rollDeg) < 2.5f
        levelPaint.color = if (isLevel) Color.rgb(0, 230, 118) else Color.rgb(255, 179, 0)
        canvas.save()
        canvas.rotate(-rollDeg, cx, cy)
        canvas.drawLine(cx - 54f * density, cy, cx - 22f * density, cy, levelPaint)
        canvas.drawLine(cx + 22f * density, cy, cx + 54f * density, cy, levelPaint)
        canvas.restore()

        // Center optical reticle
        crosshairPaint.color = when {
            topLocked -> Color.rgb(0, 230, 118)
            baseLocked -> Color.rgb(255, 179, 0)
            else -> Color.rgb(0, 229, 255)
        }
        val r = 18f * density
        canvas.drawCircle(cx, cy, r, crosshairPaint)
        canvas.drawLine(cx, cy - r - 10f * density, cx, cy - 5f * density, crosshairPaint)
        canvas.drawLine(cx, cy + 5f * density, cx, cy + r + 10f * density, crosshairPaint)
        canvas.drawCircle(cx, cy, 2.5f * density, crosshairPaint)

        // Live Pitch & Roll readout next to reticle
        val pitchStr = String.format(Locale.US, "Pitch %+.1f°", pitchDeg)
        val rollStr = String.format(Locale.US, "Roll %+.1f°", rollDeg)
        canvas.drawText(pitchStr, cx + 28f * density, cy - 10f * density, angleTextPaint)
        angleTextPaint.color = if (isLevel) Color.rgb(0, 230, 118) else Color.rgb(255, 179, 0)
        canvas.drawText(rollStr, cx + 28f * density, cy + 16f * density, angleTextPaint)
        angleTextPaint.color = Color.WHITE
    }
}
