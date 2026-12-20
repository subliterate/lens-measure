package com.lensmeasure.app.auto

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.lensmeasure.app.math.Point2D
import com.lensmeasure.app.math.UnitFormatter
import com.lensmeasure.app.math.UnitSystem
import com.lensmeasure.app.vision.DetectedShapeKind
import com.lensmeasure.app.vision.RayPlaneMath
import com.lensmeasure.app.vision.TrackedAutoObject
import kotlin.math.cos
import kotlin.math.sin

/**
 * Real-time vector overlay for Auto AI Object Recognition & Automatic Measurement.
 * Draws geometry tailored to each detected object:
 * - Straight-edged objects: crisp rotated 4-corner quad + corner ticks + W/H edge pills
 * - Circular objects: smooth glowing ring + center crosshair + diameter line
 * - Elliptical objects: smooth rotated ellipse + major/minor axes
 * - Smooth curved silhouettes: traced Chaikin smooth contour + faint OBB + perimeter/area pill
 */
class AutoOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onObjectTapped: ((TrackedAutoObject?) -> Unit)? = null

    @Volatile
    private var objects: List<TrackedAutoObject> = emptyList()

    @Volatile
    private var selectedTrackId: Int? = null

    @Volatile
    private var referenceQuad: List<Point2D>? = null

    @Volatile
    private var unitSystem: UnitSystem = UnitSystem.METRIC

    private val density = resources.displayMetrics.density

    private val shapeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.8f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val shapeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val axisDashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }

    private val refQuadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 179, 0)
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        pathEffect = DashPathEffect(floatArrayOf(14f, 8f), 0f)
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 12, 17, 24)
        style = Paint.Style.FILL
    }

    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }

    private val titleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11.5f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val metricTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255)
        textSize = 12.5f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val workPath = Path()
    private val workRectF = RectF()

    fun updateDetections(
        newObjects: List<TrackedAutoObject>,
        selectedId: Int?,
        refQuad: List<Point2D>?,
        units: UnitSystem
    ) {
        objects = newObjects
        selectedTrackId = selectedId
        referenceQuad = refQuad
        unitSystem = units
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val tx = event.x.toDouble()
            val ty = event.y.toDouble()
            val hit = objects.firstOrNull { obj ->
                val pad = 18.0 * density
                tx >= obj.bboxLeft - pad && tx <= obj.bboxRight + pad &&
                    ty >= obj.bboxTop - pad && ty <= obj.bboxBottom + pad
            }
            onObjectTapped?.invoke(hit)
            return hit != null
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // 1. Draw auto-detected Reference Card quad (if in Ref Card auto-scale mode)
        referenceQuad?.let { quad ->
            if (quad.size == 4) {
                workPath.reset()
                workPath.moveTo(quad[0].x.toFloat(), quad[0].y.toFloat())
                for (i in 1 until 4) workPath.lineTo(quad[i].x.toFloat(), quad[i].y.toFloat())
                workPath.close()
                canvas.drawPath(workPath, refQuadPaint)
                val cx = quad.map { it.x }.average().toFloat()
                val cy = quad.map { it.y }.average().toFloat()
                drawPill(canvas, cx, cy, "Auto Ref Card ✓", null, Color.rgb(255, 179, 0))
            }
        }

        // 2. Draw each recognized object + tailored straight/curved geometry + live measurement
        val currentList = objects
        val selId = selectedTrackId
        for (obj in currentList) {
            val isSelected = (selId != null && obj.trackId == selId) || (selId == null && obj == currentList.firstOrNull())
            drawTrackedObject(canvas, obj, isSelected)
        }
    }

    private fun drawTrackedObject(canvas: Canvas, obj: TrackedAutoObject, isSelected: Boolean) {
        val accent = when (obj.shape.kind) {
            DetectedShapeKind.CIRCLE -> Color.rgb(0, 230, 118)
            DetectedShapeKind.ELLIPSE -> Color.rgb(124, 255, 203)
            DetectedShapeKind.RECTANGLE -> Color.rgb(0, 229, 255)
            DetectedShapeKind.CURVED_FREEFORM -> Color.rgb(255, 179, 0)
        }

        shapeStrokePaint.color = accent
        shapeStrokePaint.strokeWidth = if (isSelected) 3.4f * density else 2.2f * density
        shapeFillPaint.color = Color.argb(
            if (isSelected) 48 else 24,
            Color.red(accent), Color.green(accent), Color.blue(accent)
        )
        axisDashedPaint.color = Color.argb(200, Color.red(accent), Color.green(accent), Color.blue(accent))

        val shape = obj.shape
        when (shape.kind) {
            DetectedShapeKind.CIRCLE -> {
                val cf = shape.circleFit
                if (cf != null) {
                    val cx = cf.center.x.toFloat()
                    val cy = cf.center.y.toFloat()
                    val r = cf.radius.toFloat()
                    canvas.drawCircle(cx, cy, r, shapeFillPaint)
                    canvas.drawCircle(cx, cy, r, shapeStrokePaint)
                    // Diameter line & center dot
                    canvas.drawLine(cx - r, cy, cx + r, cy, axisDashedPaint)
                    canvas.drawCircle(cx, cy, 4f * density, shapeStrokePaint)
                } else {
                    drawClosedPath(canvas, shape.contour)
                }
            }

            DetectedShapeKind.ELLIPSE -> {
                val ef = shape.ellipseFit
                if (ef != null) {
                    val pts = RayPlaneMath.sampleEllipsePoints(
                        ef.center, ef.semiMajor, ef.semiMinor, ef.angleRad, count = 48
                    )
                    drawClosedPath(canvas, pts)
                    // Major & minor axis guides
                    val ca = cos(ef.angleRad)
                    val sa = sin(ef.angleRad)
                    canvas.drawLine(
                        (ef.center.x - ef.semiMajor * ca).toFloat(),
                        (ef.center.y - ef.semiMajor * sa).toFloat(),
                        (ef.center.x + ef.semiMajor * ca).toFloat(),
                        (ef.center.y + ef.semiMajor * sa).toFloat(),
                        axisDashedPaint
                    )
                    canvas.drawLine(
                        (ef.center.x + ef.semiMinor * sa).toFloat(),
                        (ef.center.y - ef.semiMinor * ca).toFloat(),
                        (ef.center.x - ef.semiMinor * sa).toFloat(),
                        (ef.center.y + ef.semiMinor * ca).toFloat(),
                        axisDashedPaint
                    )
                } else {
                    drawClosedPath(canvas, shape.contour)
                }
            }

            DetectedShapeKind.RECTANGLE -> {
                drawClosedPath(canvas, shape.quadCorners)
                // Crisp corner dots
                for (c in shape.quadCorners) {
                    canvas.drawCircle(c.x.toFloat(), c.y.toFloat(), 4.5f * density, shapeStrokePaint)
                }
            }

            DetectedShapeKind.CURVED_FREEFORM -> {
                // Draw the true smooth traced curve AND subtle oriented bounding box
                drawClosedPath(canvas, shape.contour)
                val obb = shape.obb.corners
                if (obb.size == 4) {
                    workPath.reset()
                    workPath.moveTo(obb[0].x.toFloat(), obb[0].y.toFloat())
                    for (i in 1 until 4) workPath.lineTo(obb[i].x.toFloat(), obb[i].y.toFloat())
                    workPath.close()
                    canvas.drawPath(workPath, axisDashedPaint)
                }
            }
        }

        // Draw floating object recognition + auto-measurement badge
        val confPct = (obj.labelConfidence * 100f).toInt().coerceIn(50, 99)
        val shapeTag = when (shape.kind) {
            DetectedShapeKind.CIRCLE -> "Circle"
            DetectedShapeKind.ELLIPSE -> "Oval"
            DetectedShapeKind.RECTANGLE -> "Rect"
            DetectedShapeKind.CURVED_FREEFORM -> "Curve"
        }
        val titleLine = "${obj.label} · $shapeTag ($confPct%)"

        val metricLine = obj.metrics?.let { m ->
            if (m.diameterMeters != null) {
                "Ø ${UnitFormatter.formatLengthMeters(m.diameterMeters, unitSystem)}"
            } else {
                "${UnitFormatter.formatLengthMeters(m.widthMeters, unitSystem)} × ${UnitFormatter.formatLengthMeters(m.heightMeters, unitSystem)}"
            }
        } ?: "Calibrating scale..."

        val labelX = ((obj.bboxLeft + obj.bboxRight) * 0.5).toFloat()
            .coerceIn(90f * density, (width - 90f * density).coerceAtLeast(90f * density))
        val labelY = (obj.bboxTop.toFloat() - 28f * density)
            .coerceIn(145f * density, (height - 230f * density).coerceAtLeast(145f * density))

        drawPill(canvas, labelX, labelY, titleLine, metricLine, accent)
    }

    private fun drawClosedPath(canvas: Canvas, pts: List<Point2D>) {
        if (pts.size < 3) return
        workPath.reset()
        workPath.moveTo(pts[0].x.toFloat(), pts[0].y.toFloat())
        for (i in 1 until pts.size) {
            workPath.lineTo(pts[i].x.toFloat(), pts[i].y.toFloat())
        }
        workPath.close()
        canvas.drawPath(workPath, shapeFillPaint)
        canvas.drawPath(workPath, shapeStrokePaint)
    }

    private fun drawPill(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        line1: String,
        line2: String?,
        borderColor: Int
    ) {
        val padH = 10f * density
        val padV = 5f * density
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
        canvas.drawRoundRect(workRectF, 12f * density, 12f * density, pillBgPaint)
        pillStrokePaint.color = borderColor
        canvas.drawRoundRect(workRectF, 12f * density, 12f * density, pillStrokePaint)

        if (line2 != null) {
            val y1 = workRectF.top + padV - fm1.ascent
            val y2 = y1 + h1 + 1f * density
            canvas.drawText(line1, cx, y1, titleTextPaint)
            metricTextPaint.color = borderColor
            canvas.drawText(line2, cx, y2, metricTextPaint)
        } else {
            val y1 = cy - (fm1.ascent + fm1.descent) / 2f
            canvas.drawText(line1, cx, y1, titleTextPaint)
        }
    }
}
