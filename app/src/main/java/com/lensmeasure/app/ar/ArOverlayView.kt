package com.lensmeasure.app.ar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

data class ScreenLabel(
    val x: Float,
    val y: Float,
    val text: String,
    val isLivePreview: Boolean = false,
    val isAreaBadge: Boolean = false
)

data class ScreenSegment(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val isLive: Boolean = false,
    val isHeight: Boolean = false
)

enum class ReticleState {
    SEARCHING,
    INSTANT,
    LOCKED
}

/**
 * Crisp 2D Canvas overlay drawn over the ARCore GLSurfaceView for razor-sharp labels & reticle.
 */
class ArOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    @Volatile
    private var labels: List<ScreenLabel> = emptyList()

    @Volatile
    private var dashedLiveSegment: ScreenSegment? = null

    @Volatile
    private var reticleState: ReticleState = ReticleState.SEARCHING

    private val density = resources.displayMetrics.density

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 13, 17, 23)
        style = Paint.Style.FILL
    }

    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    private val areaStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 0, 230, 118)
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12.5f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val reticleRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
    }

    private val reticleDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val dashedLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 255, 179, 0)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }

    private val rectF = RectF()

    fun updateOverlay(
        newLabels: List<ScreenLabel>,
        liveSegment: ScreenSegment?,
        newReticleState: ReticleState
    ) {
        labels = newLabels
        dashedLiveSegment = liveSegment
        reticleState = newReticleState
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f

        // Draw dashed live preview segment (especially crisp for Height & preview lines)
        dashedLiveSegment?.let { seg ->
            dashedLinePaint.color = if (seg.isHeight) {
                Color.argb(240, 0, 230, 118)
            } else {
                Color.argb(230, 255, 179, 0)
            }
            canvas.drawLine(seg.x1, seg.y1, seg.x2, seg.y2, dashedLinePaint)
        }

        // Draw center precision reticle
        val ringColor = when (reticleState) {
            ReticleState.LOCKED -> Color.rgb(0, 229, 255)
            ReticleState.INSTANT -> Color.rgb(255, 179, 0)
            ReticleState.SEARCHING -> Color.argb(140, 200, 210, 220)
        }
        reticleRingPaint.color = ringColor
        reticleDotPaint.color = ringColor

        val outerR = 16f * density
        val tickLen = 6f * density
        canvas.drawCircle(cx, cy, outerR, reticleRingPaint)
        canvas.drawCircle(cx, cy, 3.2f * density, reticleDotPaint)
        canvas.drawLine(cx - outerR - tickLen, cy, cx - outerR + 2f, cy, reticleRingPaint)
        canvas.drawLine(cx + outerR - 2f, cy, cx + outerR + tickLen, cy, reticleRingPaint)
        canvas.drawLine(cx, cy - outerR - tickLen, cx, cy - outerR + 2f, reticleRingPaint)
        canvas.drawLine(cx, cy + outerR - 2f, cx, cy + outerR + tickLen, reticleRingPaint)

        // Draw projected measurement pills
        val padH = 9f * density
        val padV = 5f * density
        val cornerR = 12f * density

        for (label in labels) {
            if (label.x < -100f || label.x > width + 100f || label.y < -100f || label.y > height + 100f) {
                continue
            }
            val textW = textPaint.measureText(label.text)
            val fm = textPaint.fontMetrics
            val textH = fm.descent - fm.ascent

            val left = label.x - textW / 2f - padH
            val right = label.x + textW / 2f + padH
            val top = label.y - textH / 2f - padV
            val bottom = label.y + textH / 2f + padV

            rectF.set(left, top, right, bottom)
            pillPaint.color = when {
                label.isAreaBadge -> Color.argb(230, 8, 36, 26)
                label.isLivePreview -> Color.argb(225, 36, 26, 6)
                else -> Color.argb(215, 13, 17, 23)
            }
            canvas.drawRoundRect(rectF, cornerR, cornerR, pillPaint)

            val stroke = when {
                label.isAreaBadge -> areaStrokePaint
                label.isLivePreview -> pillStrokePaint.apply { color = Color.rgb(255, 179, 0) }
                else -> pillStrokePaint.apply { color = Color.rgb(0, 229, 255) }
            }
            canvas.drawRoundRect(rectF, cornerR, cornerR, stroke)

            val baseline = label.y - (fm.ascent + fm.descent) / 2f
            canvas.drawText(label.text, label.x, baseline, textPaint)
        }
    }
}
