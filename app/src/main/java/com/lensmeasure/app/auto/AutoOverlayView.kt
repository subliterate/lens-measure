package com.lensmeasure.app.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.lensmeasure.app.math.Point2D
import com.lensmeasure.app.math.UnitFormatter
import com.lensmeasure.app.math.UnitSystem
import com.lensmeasure.app.vision.AutoMetricDimensions
import com.lensmeasure.app.vision.DetectedShapeKind
import kotlin.math.hypot

data class OverlayLockedObject(
    val label: String,
    val confidence: Float,
    val kind: DetectedShapeKind,
    val outlinePoints: List<Point2D>, // Either 2D screen outline OR 60fps 3D-projected screen outline!
    val centerPoint: Point2D,
    val metrics: AutoMetricDimensions?,
    val is3DAnchored: Boolean
)

/**
 * Silky 60 FPS interactive overlay for Tap-to-Focus & Instant Object Measurement.
 *
 * - Tap anywhere on screen -> plays crisp expanding focus ripple + triggers seeded object lock!
 * - Displays minimal center aim ring when idle (zero noisy jumping boxes!).
 * - When locked onto an object, smoothly draws its fitted straight/curved contour + live
 *   dimension pills (re-projected at 60 FPS in AR 3D mode so it stays glued to the object!).
 */
class AutoOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onScreenTapped: ((x: Float, y: Float) -> Unit)? = null

    @Volatile
    private var lockedObject: OverlayLockedObject? = null

    @Volatile
    private var referenceQuad: List<Point2D>? = null

    @Volatile
    private var unitSystem: UnitSystem = UnitSystem.METRIC

    @Volatile
    private var isSurfaceReady: Boolean = false

    // Smooth tap-to-focus ripple animation state
    private var tapRippleX = 0f
    private var tapRippleY = 0f
    private var tapRippleStartMs = 0L
    private var lockAnimStartMs = 0L

    private var downX = 0f
    private var downY = 0f

    private val density = resources.displayMetrics.density

    private val reticlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
    }

    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
    }

    private val shapeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val shapeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val guideDashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }

    private val refQuadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 179, 0)
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        pathEffect = DashPathEffect(floatArrayOf(14f, 8f), 0f)
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(228, 12, 17, 24)
        style = Paint.Style.FILL
    }

    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    private val titleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val metricTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255)
        textSize = 13.5f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val workPath = Path()
    private val workRectF = RectF()

    fun triggerFocusRipple(x: Float, y: Float) {
        tapRippleX = x
        tapRippleY = y
        tapRippleStartMs = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    fun updateState(
        obj: OverlayLockedObject?,
        refQuad: List<Point2D>?,
        units: UnitSystem,
        surfaceReady: Boolean,
        isNewLock: Boolean = false
    ) {
        if (isNewLock && obj != null) {
            lockAnimStartMs = SystemClock.uptimeMillis()
        }
        lockedObject = obj
        referenceQuad = refQuad
        unitSystem = units
        isSurfaceReady = surfaceReady
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                val moved = hypot(event.x - downX, event.y - downY)
                if (moved < 28f * density) {
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    triggerFocusRipple(event.x, event.y)
                    onScreenTapped?.invoke(event.x, event.y)
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        var needsNextFrame = false

        // 1. Subtle center aim ring when no object is locked yet
        val obj = lockedObject
        if (obj == null) {
            val cx = width * 0.5f
            val cy = height * 0.48f
            val r = 24f * density
            val tick = 7f * density
            reticlePaint.color = if (isSurfaceReady) Color.argb(215, 0, 229, 255) else Color.argb(145, 220, 230, 240)
            canvas.drawCircle(cx, cy, r, reticlePaint)
            canvas.drawCircle(cx, cy, 3f * density, reticlePaint)
            canvas.drawLine(cx - r - tick, cy, cx - r + 3f, cy, reticlePaint)
            canvas.drawLine(cx + r - 3f, cy, cx + r + tick, cy, reticlePaint)
            canvas.drawLine(cx, cy - r - tick, cx, cy - r + 3f, reticlePaint)
            canvas.drawLine(cx, cy + r - 3f, cx, cy + r + tick, reticlePaint)
        }

        // 2. Auto-detected Reference Card quad (if in Auto Ref Card mode)
        referenceQuad?.let { quad ->
            if (quad.size == 4) {
                workPath.reset()
                workPath.moveTo(quad[0].x.toFloat(), quad[0].y.toFloat())
                for (i in 1 until 4) workPath.lineTo(quad[i].x.toFloat(), quad[i].y.toFloat())
                workPath.close()
                canvas.drawPath(workPath, refQuadPaint)
                val qx = quad.map { it.x }.average().toFloat()
                val qy = quad.map { it.y }.average().toFloat()
                drawPill(canvas, qx, qy, "Ref Card ✓", null, Color.rgb(255, 179, 0), 255)
            }
        }

        // 3. Locked object outline + smooth entry fade-in + dimension pills
        if (obj != null && obj.outlinePoints.size >= 3) {
            val lockElapsed = (now - lockAnimStartMs).coerceAtLeast(0L)
            val animT = (lockElapsed / 220f).coerceIn(0f, 1f)
            if (animT < 1f) needsNextFrame = true

            val accent = when (obj.kind) {
                DetectedShapeKind.CIRCLE -> Color.rgb(0, 230, 118)
                DetectedShapeKind.ELLIPSE -> Color.rgb(124, 255, 203)
                DetectedShapeKind.RECTANGLE -> Color.rgb(0, 229, 255)
                DetectedShapeKind.CURVED_FREEFORM -> Color.rgb(255, 179, 0)
            }

            val alphaStroke = (255 * animT).toInt().coerceIn(80, 255)
            val alphaFill = (52 * animT).toInt().coerceIn(10, 52)
            shapeStrokePaint.color = Color.argb(alphaStroke, Color.red(accent), Color.green(accent), Color.blue(accent))
            shapeFillPaint.color = Color.argb(alphaFill, Color.red(accent), Color.green(accent), Color.blue(accent))
            guideDashedPaint.color = Color.argb((190 * animT).toInt(), Color.red(accent), Color.green(accent), Color.blue(accent))

            val pts = obj.outlinePoints
            workPath.reset()
            workPath.moveTo(pts[0].x.toFloat(), pts[0].y.toFloat())
            for (i in 1 until pts.size) {
                workPath.lineTo(pts[i].x.toFloat(), pts[i].y.toFloat())
            }
            workPath.close()
            canvas.drawPath(workPath, shapeFillPaint)
            canvas.drawPath(workPath, shapeStrokePaint)

            if (obj.kind == DetectedShapeKind.RECTANGLE && pts.size == 4) {
                for (c in pts) {
                    canvas.drawCircle(c.x.toFloat(), c.y.toFloat(), 5f * density, shapeStrokePaint)
                }
            } else if (obj.kind == DetectedShapeKind.CIRCLE || obj.kind == DetectedShapeKind.ELLIPSE) {
                // Draw clean diameter / major-axis line across opposite contour points
                val oppositeIdx = pts.size / 2
                canvas.drawLine(
                    pts[0].x.toFloat(), pts[0].y.toFloat(),
                    pts[oppositeIdx].x.toFloat(), pts[oppositeIdx].y.toFloat(),
                    guideDashedPaint
                )
                canvas.drawCircle(obj.centerPoint.x.toFloat(), obj.centerPoint.y.toFloat(), 4f * density, shapeStrokePaint)
            }

            // Compute top anchor for clean label pill
            var minY = Double.POSITIVE_INFINITY
            var minX = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            for (p in pts) {
                if (p.y < minY) minY = p.y
                if (p.x < minX) minX = p.x
                if (p.x > maxX) maxX = p.x
            }

            val shapeTag = when (obj.kind) {
                DetectedShapeKind.CIRCLE -> "Circle"
                DetectedShapeKind.ELLIPSE -> "Oval"
                DetectedShapeKind.RECTANGLE -> "Rect"
                DetectedShapeKind.CURVED_FREEFORM -> "Curve"
            }
            val lockIcon = if (obj.is3DAnchored) "3D ✓" else shapeTag
            val line1 = "${obj.label} · $lockIcon"
            val line2 = obj.metrics?.let { m ->
                if (m.diameterMeters != null) {
                    "Ø ${UnitFormatter.formatLengthMeters(m.diameterMeters, unitSystem)}"
                } else {
                    "${UnitFormatter.formatLengthMeters(m.widthMeters, unitSystem)} × ${UnitFormatter.formatLengthMeters(m.heightMeters, unitSystem)}"
                }
            } ?: "Calibrating scale..."

            val pillX = ((minX + maxX) * 0.5).toFloat()
                .coerceIn(95f * density, (width - 95f * density).coerceAtLeast(95f * density))
            val pillY = (minY.toFloat() - 28f * density)
                .coerceIn(142f * density, (height - 235f * density).coerceAtLeast(142f * density))

            drawPill(canvas, pillX, pillY, line1, line2, accent, alphaStroke)
        }

        // 4. Expanding camera tap-to-focus ripple animation (450 ms)
        val rippleElapsed = now - tapRippleStartMs
        if (tapRippleStartMs > 0L && rippleElapsed in 0..450L) {
            val t = rippleElapsed / 450f
            val radius = (14f + 34f * t) * density
            val alpha = ((1f - t) * 235f).toInt().coerceIn(0, 255)
            ripplePaint.color = Color.argb(alpha, 0, 229, 255)
            canvas.drawCircle(tapRippleX, tapRippleY, radius, ripplePaint)
            canvas.drawCircle(tapRippleX, tapRippleY, (6f * (1f - t * 0.5f)) * density, ripplePaint)
            needsNextFrame = true
        }

        if (needsNextFrame) {
            postInvalidateOnAnimation()
        }
    }

    private fun drawPill(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        line1: String,
        line2: String?,
        borderColor: Int,
        alpha: Int
    ) {
        val padH = 11f * density
        val padV = 6f * density
        val w1 = titleTextPaint.measureText(line1)
        val w2 = if (line2 != null) metricTextPaint.measureText(line2) else 0f
        val maxW = maxOf(w1, w2)

        val fm1 = titleTextPaint.fontMetrics
        val h1 = fm1.descent - fm1.ascent
        val fm2 = metricTextPaint.fontMetrics
        val h2 = if (line2 != null) (fm2.descent - fm2.ascent + 2f * density) else 0f
        val totalH = h1 + h2

        workRectF.set(
            cx - maxW / 2f - padH,
            cy - totalH / 2f - padV,
            cx + maxW / 2f + padH,
            cy + totalH / 2f + padV
        )
        pillBgPaint.alpha = (alpha * 0.90f).toInt()
        canvas.drawRoundRect(workRectF, 13f * density, 13f * density, pillBgPaint)
        pillStrokePaint.color = Color.argb(alpha, Color.red(borderColor), Color.green(borderColor), Color.blue(borderColor))
        canvas.drawRoundRect(workRectF, 13f * density, 13f * density, pillStrokePaint)

        titleTextPaint.alpha = alpha
        if (line2 != null) {
            val y1 = workRectF.top + padV - fm1.ascent
            val y2 = y1 + h1 + 1f * density
            canvas.drawText(line1, cx, y1, titleTextPaint)
            metricTextPaint.color = Color.argb(alpha, Color.red(borderColor), Color.green(borderColor), Color.blue(borderColor))
            canvas.drawText(line2, cx, y2, metricTextPaint)
        } else {
            val y1 = cy - (fm1.ascent + fm1.descent) / 2f
            canvas.drawText(line1, cx, y1, titleTextPaint)
        }
    }
}
