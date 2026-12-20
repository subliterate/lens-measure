package com.lensmeasure.app.reference

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.lensmeasure.app.data.ReferencePreset
import com.lensmeasure.app.math.HomographySolver
import com.lensmeasure.app.math.PlaneCalibration
import com.lensmeasure.app.math.Point2D
import com.lensmeasure.app.math.UnitFormatter
import com.lensmeasure.app.math.UnitSystem
import kotlin.math.hypot

enum class ReferenceSubMode {
    LINE,
    RECT,
    AREA
}

data class ReferenceMeasurementSummary(
    val primaryLabel: String,
    val secondaryLabel: String,
    val isValid: Boolean
)

/**
 * Interactive multi-touch overlay for perspective-corrected Photo Ruler measurements.
 *
 * - Amber handles define the physical reference object (4-corner homography quad or 2-point scale).
 * - Cyan/Green handles define the measurement (Line/Chain, Rectangle, or Polygon Area).
 * - Renders a 2.5x magnifying loupe above the user's finger during drag on frozen photos.
 */
class ReferenceCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onMeasurementChanged: ((ReferenceMeasurementSummary) -> Unit)? = null

    private var preset: ReferencePreset = ReferencePreset.DEFAULTS.first()
    private var subMode: ReferenceSubMode = ReferenceSubMode.LINE
    private var unitSystem: UnitSystem = UnitSystem.METRIC
    private var referenceLocked: Boolean = false
    private var loupeSourceBitmap: Bitmap? = null

    private val refPoints = mutableListOf<PointF>()
    private val measurePoints = mutableListOf<PointF>()
    private var calibration: PlaneCalibration? = null
    private var initializedLayout = false

    private enum class DragTarget { NONE, REF_HANDLE, MEASURE_HANDLE }
    private var dragTarget = DragTarget.NONE
    private var dragIndex = -1
    private var activeTouchX = 0f
    private var activeTouchY = 0f

    private val density = resources.displayMetrics.density
    private val touchRadiusPx = 30f * density
    private val handleRadiusPx = 10.5f * density

    // Paints
    private val refFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(42, 255, 179, 0)
        style = Paint.Style.FILL
    }
    private val refStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 179, 0)
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
    }
    private val refDashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 255, 179, 0)
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val measureFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(46, 0, 229, 255)
        style = Paint.Style.FILL
    }
    private val measureStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val handleOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.WHITE
    }
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 13, 17, 23)
        style = Paint.Style.FILL
    }
    private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12f * density
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val loupeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val loupeCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 82, 82)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    private val workPath = Path()
    private val workRectF = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!initializedLayout && w > 0 && h > 0) {
            initializedLayout = true
            resetHandles()
        }
    }

    fun setPreset(newPreset: ReferencePreset) {
        preset = newPreset
        referenceLocked = false
        if (width > 0 && height > 0) {
            resetReferenceHandles()
            recomputeAndNotify()
            invalidate()
        }
    }

    fun setSubMode(newSubMode: ReferenceSubMode) {
        if (subMode == newSubMode) return
        subMode = newSubMode
        if (width > 0 && height > 0) {
            resetMeasureHandles()
            recomputeAndNotify()
            invalidate()
        }
    }

    fun setUnitSystem(newUnit: UnitSystem) {
        unitSystem = newUnit
        recomputeAndNotify()
        invalidate()
    }

    fun setReferenceLocked(locked: Boolean) {
        referenceLocked = locked
        invalidate()
    }

    fun isReferenceLocked(): Boolean = referenceLocked

    fun setLoupeSourceBitmap(bitmap: Bitmap?) {
        loupeSourceBitmap = bitmap
        invalidate()
    }

    fun resetHandles() {
        if (width <= 0 || height <= 0) return
        resetReferenceHandles()
        resetMeasureHandles()
        recomputeAndNotify()
        invalidate()
    }

    /** Snaps the 4 amber reference corners to an auto-detected perspective quad. */
    fun setReferenceCorners(corners: List<Point2D>) {
        if (corners.size != 4 || !preset.isRectangular) return
        refPoints.clear()
        for (c in corners) {
            refPoints.add(PointF(c.x.toFloat(), c.y.toFloat()))
        }
        recomputeAndNotify()
        invalidate()
    }

    /** Snaps measurement handles to an auto-detected straight or curved object's vertices. */
    fun setMeasurementPoints(points: List<Point2D>, targetSubMode: ReferenceSubMode) {
        if (points.size < 2) return
        subMode = targetSubMode
        measurePoints.clear()
        for (p in points) {
            measurePoints.add(PointF(p.x.toFloat(), p.y.toFloat()))
        }
        recomputeAndNotify()
        invalidate()
    }

    fun getCurrentCalibration(): PlaneCalibration? {
        recomputeCalibration()
        return calibration
    }

    fun addMeasureNode() {
        if (width <= 0 || height <= 0) return
        when (subMode) {
            ReferenceSubMode.LINE, ReferenceSubMode.AREA -> {
                val last = measurePoints.lastOrNull() ?: PointF(width * 0.5f, height * 0.55f)
                val nx = (last.x + 55f * density).coerceIn(48f * density, width - 48f * density)
                val ny = (last.y + 35f * density).coerceIn(140f * density, height - 220f * density)
                measurePoints.add(PointF(nx, ny))
                recomputeAndNotify()
                invalidate()
            }
            ReferenceSubMode.RECT -> {
                // Reset rectangle to center
                resetMeasureHandles()
                recomputeAndNotify()
                invalidate()
            }
        }
    }

    private fun resetReferenceHandles() {
        refPoints.clear()
        val cx = width * 0.5f
        val cy = height * 0.34f
        if (preset.isRectangular) {
            val aspect = (preset.heightMm!! / preset.widthMm).toFloat().coerceIn(0.35f, 2.2f)
            val halfW = (width * 0.24f).coerceAtMost(height * 0.16f / aspect.coerceAtLeast(0.5f))
            val halfH = halfW * aspect
            refPoints.add(PointF(cx - halfW, cy - halfH)) // TL
            refPoints.add(PointF(cx + halfW, cy - halfH)) // TR
            refPoints.add(PointF(cx + halfW, cy + halfH)) // BR
            refPoints.add(PointF(cx - halfW, cy + halfH)) // BL
        } else {
            val halfSpan = width * 0.14f
            refPoints.add(PointF(cx - halfSpan, cy))
            refPoints.add(PointF(cx + halfSpan, cy))
        }
    }

    private fun resetMeasureHandles() {
        measurePoints.clear()
        val cx = width * 0.5f
        val cy = height * 0.60f
        when (subMode) {
            ReferenceSubMode.LINE -> {
                val half = width * 0.28f
                measurePoints.add(PointF(cx - half, cy))
                measurePoints.add(PointF(cx + half, cy))
            }
            ReferenceSubMode.RECT -> {
                val hw = width * 0.24f
                val hh = width * 0.16f
                measurePoints.add(PointF(cx - hw, cy - hh))
                measurePoints.add(PointF(cx + hw, cy - hh))
                measurePoints.add(PointF(cx + hw, cy + hh))
                measurePoints.add(PointF(cx - hw, cy + hh))
            }
            ReferenceSubMode.AREA -> {
                val r = width * 0.22f
                measurePoints.add(PointF(cx - r, cy - r * 0.6f))
                measurePoints.add(PointF(cx + r, cy - r * 0.6f))
                measurePoints.add(PointF(cx + r * 0.8f, cy + r * 0.8f))
                measurePoints.add(PointF(cx - r * 0.8f, cy + r * 0.8f))
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x.coerceIn(16f, (width - 16f).coerceAtLeast(16f))
        val y = event.y.coerceIn(16f, (height - 16f).coerceAtLeast(16f))

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activeTouchX = x
                activeTouchY = y
                // Prefer measurement handles if reference is locked, otherwise pick closest handle
                var bestDist = touchRadiusPx * 1.4f
                dragTarget = DragTarget.NONE
                dragIndex = -1

                measurePoints.forEachIndexed { idx, p ->
                    val d = hypot(p.x - x, p.y - y)
                    if (d < bestDist) {
                        bestDist = d
                        dragTarget = DragTarget.MEASURE_HANDLE
                        dragIndex = idx
                    }
                }

                if (!referenceLocked) {
                    refPoints.forEachIndexed { idx, p ->
                        val d = hypot(p.x - x, p.y - y)
                        if (d < bestDist) {
                            bestDist = d
                            dragTarget = DragTarget.REF_HANDLE
                            dragIndex = idx
                        }
                    }
                }

                if (dragTarget != DragTarget.NONE) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    invalidate()
                    return true
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragTarget == DragTarget.NONE) return false
                activeTouchX = x
                activeTouchY = y
                if (dragTarget == DragTarget.REF_HANDLE && dragIndex in refPoints.indices) {
                    refPoints[dragIndex].set(x, y)
                } else if (dragTarget == DragTarget.MEASURE_HANDLE && dragIndex in measurePoints.indices) {
                    measurePoints[dragIndex].set(x, y)
                }
                recomputeAndNotify()
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragTarget != DragTarget.NONE) {
                    dragTarget = DragTarget.NONE
                    dragIndex = -1
                    recomputeAndNotify()
                    invalidate()
                    return true
                }
                return false
            }
        }
        return super.onTouchEvent(event)
    }

    private fun recomputeCalibration() {
        calibration = if (preset.isRectangular && refPoints.size == 4) {
            HomographySolver.solveFromRect(
                srcCorners = refPoints.map { Point2D(it.x.toDouble(), it.y.toDouble()) },
                widthMm = preset.widthMm,
                heightMm = preset.heightMm!!
            )
        } else if (refPoints.size >= 2) {
            HomographySolver.fromTwoPoints(
                Point2D(refPoints[0].x.toDouble(), refPoints[0].y.toDouble()),
                Point2D(refPoints[1].x.toDouble(), refPoints[1].y.toDouble()),
                preset.widthMm
            )
        } else {
            null
        }
    }

    fun getCurrentSummary(): ReferenceMeasurementSummary {
        recomputeCalibration()
        val cal = calibration ?: return ReferenceMeasurementSummary(
            "Adjust Ref",
            "Place amber reference handles accurately",
            false
        )

        val pts = measurePoints.map { Point2D(it.x.toDouble(), it.y.toDouble()) }
        return when (subMode) {
            ReferenceSubMode.LINE -> {
                val totalMm = cal.polylineLengthMm(pts, closed = false) ?: return invalidSummary()
                val primary = UnitFormatter.formatLengthMillimeters(totalMm, unitSystem)
                val segCount = (pts.size - 1).coerceAtLeast(1)
                val secondary = if (segCount > 1) {
                    "$segCount segments · ${if (preset.isRectangular) "Homography 4-pt" else "2-pt scale"}"
                } else {
                    if (preset.isRectangular) "Perspective-corrected · Ref: ${preset.name}" else "2-pt scale · Ref: ${preset.name}"
                }
                ReferenceMeasurementSummary(primary, secondary, true)
            }

            ReferenceSubMode.RECT -> {
                if (pts.size < 4) return invalidSummary()
                val w1 = cal.distanceMm(pts[0], pts[1]) ?: return invalidSummary()
                val w2 = cal.distanceMm(pts[3], pts[2]) ?: return invalidSummary()
                val h1 = cal.distanceMm(pts[0], pts[3]) ?: return invalidSummary()
                val h2 = cal.distanceMm(pts[1], pts[2]) ?: return invalidSummary()
                val avgW = (w1 + w2) / 2.0
                val avgH = (h1 + h2) / 2.0
                val area = cal.polygonAreaMm2(pts) ?: (avgW * avgH)
                val primary = "${UnitFormatter.formatLengthMillimeters(avgW, unitSystem)} × ${UnitFormatter.formatLengthMillimeters(avgH, unitSystem)}"
                val secondary = "Area: ${UnitFormatter.formatAreaSqMillimeters(area, unitSystem)}"
                ReferenceMeasurementSummary(primary, secondary, true)
            }

            ReferenceSubMode.AREA -> {
                if (pts.size < 3) return invalidSummary()
                val area = cal.polygonAreaMm2(pts) ?: return invalidSummary()
                val perim = cal.polylineLengthMm(pts, closed = true) ?: 0.0
                val primary = UnitFormatter.formatAreaSqMillimeters(area, unitSystem)
                val secondary = "Perimeter: ${UnitFormatter.formatLengthMillimeters(perim, unitSystem)} (${pts.size} vertices)"
                ReferenceMeasurementSummary(primary, secondary, true)
            }
        }
    }

    private fun invalidSummary() = ReferenceMeasurementSummary(
        "--",
        "Check that amber corners don't cross over",
        false
    )

    private fun recomputeAndNotify() {
        val summary = getCurrentSummary()
        onMeasurementChanged?.invoke(summary)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (refPoints.isEmpty()) return

        recomputeCalibration()

        // 1. Draw Amber Reference Object Overlay
        drawReferenceOverlay(canvas)

        // 2. Draw Cyan/Green Measurement Overlay
        drawMeasurementOverlay(canvas)

        // 3. Draw 2.5x Magnifying Loupe if dragging a handle
        if (dragTarget != DragTarget.NONE) {
            drawLoupe(canvas)
        }
    }

    private fun drawReferenceOverlay(canvas: Canvas) {
        refStrokePaint.alpha = if (referenceLocked) 150 else 255
        if (preset.isRectangular && refPoints.size == 4) {
            workPath.reset()
            workPath.moveTo(refPoints[0].x, refPoints[0].y)
            for (i in 1 until 4) workPath.lineTo(refPoints[i].x, refPoints[i].y)
            workPath.close()

            canvas.drawPath(workPath, refFillPaint)
            canvas.drawPath(workPath, refStrokePaint)

            // Reference badge at quad center
            val cx = refPoints.map { it.x }.average().toFloat()
            val cy = refPoints.map { it.y }.average().toFloat()
            val refLabel = if (referenceLocked) "🔒 ${preset.name}" else "${preset.name}"
            drawPill(canvas, cx, cy, refLabel, Color.rgb(255, 179, 0))
        } else if (refPoints.size >= 2) {
            val p1 = refPoints[0]
            val p2 = refPoints[1]
            canvas.drawLine(p1.x, p1.y, p2.x, p2.y, refStrokePaint)
            // Draw coin circle guide if it's a coin preset
            if (preset.description.contains("Diameter", ignoreCase = true)) {
                val r = hypot(p2.x - p1.x, p2.y - p1.y) / 2f
                canvas.drawCircle((p1.x + p2.x) / 2f, (p1.y + p2.y) / 2f, r, refDashedPaint)
            }
            val midX = (p1.x + p2.x) / 2f
            val midY = (p1.y + p2.y) / 2f - 18f * density
            drawPill(canvas, midX, midY, "Ref: ${UnitFormatter.formatLengthMillimeters(preset.widthMm, unitSystem)}", Color.rgb(255, 179, 0))
        }

        if (!referenceLocked) {
            handleFillPaint.color = Color.rgb(255, 179, 0)
            for (p in refPoints) {
                canvas.drawCircle(p.x, p.y, handleRadiusPx, handleFillPaint)
                canvas.drawCircle(p.x, p.y, handleRadiusPx, handleOuterPaint)
            }
        }
    }

    private fun drawMeasurementOverlay(canvas: Canvas) {
        val cal = calibration
        val strokeColor = if (subMode == ReferenceSubMode.AREA) Color.rgb(0, 230, 118) else Color.rgb(0, 229, 255)
        measureStrokePaint.color = strokeColor
        measureFillPaint.color = if (subMode == ReferenceSubMode.AREA) Color.argb(46, 0, 230, 118) else Color.argb(38, 0, 229, 255)

        val closed = subMode != ReferenceSubMode.LINE && measurePoints.size >= 3
        if (closed) {
            workPath.reset()
            workPath.moveTo(measurePoints[0].x, measurePoints[0].y)
            for (i in 1 until measurePoints.size) {
                workPath.lineTo(measurePoints[i].x, measurePoints[i].y)
            }
            workPath.close()
            canvas.drawPath(workPath, measureFillPaint)
        }

        val count = measurePoints.size
        val segLimit = if (closed) count else (count - 1).coerceAtLeast(0)
        for (i in 0 until segLimit) {
            val a = measurePoints[i]
            val b = measurePoints[(i + 1) % count]
            canvas.drawLine(a.x, a.y, b.x, b.y, measureStrokePaint)

            if (cal != null) {
                val distMm = cal.distanceMm(
                    Point2D(a.x.toDouble(), a.y.toDouble()),
                    Point2D(b.x.toDouble(), b.y.toDouble())
                )
                if (distMm != null) {
                    val mx = (a.x + b.x) / 2f
                    val my = (a.y + b.y) / 2f
                    drawPill(canvas, mx, my, UnitFormatter.formatLengthMillimeters(distMm, unitSystem), strokeColor)
                }
            }
        }

        if (closed && cal != null) {
            val areaMm2 = cal.polygonAreaMm2(measurePoints.map { Point2D(it.x.toDouble(), it.y.toDouble()) })
            if (areaMm2 != null) {
                val cx = measurePoints.map { it.x }.average().toFloat()
                val cy = measurePoints.map { it.y }.average().toFloat()
                drawPill(canvas, cx, cy, "Area ${UnitFormatter.formatAreaSqMillimeters(areaMm2, unitSystem)}", Color.rgb(0, 230, 118))
            }
        }

        handleFillPaint.color = strokeColor
        for (p in measurePoints) {
            canvas.drawCircle(p.x, p.y, handleRadiusPx, handleFillPaint)
            canvas.drawCircle(p.x, p.y, handleRadiusPx, handleOuterPaint)
        }
    }

    private fun drawLoupe(canvas: Canvas) {
        val loupeRadius = 56f * density
        val lx = activeTouchX.coerceIn(loupeRadius + 16f, width - loupeRadius - 16f)
        val ly = (activeTouchY - 105f * density).let {
            if (it < loupeRadius + 90f * density) activeTouchY + 105f * density else it
        }

        val bmp = loupeSourceBitmap
        canvas.save()
        val clipPath = Path().apply { addCircle(lx, ly, loupeRadius, Path.Direction.CW) }
        canvas.clipPath(clipPath)

        if (bmp != null && !bmp.isRecycled && width > 0 && height > 0) {
            // Map view pixel coordinates -> center-cropped bitmap coordinates
            val scale = maxOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            val dx = (width - bmp.width * scale) / 2f
            val dy = (height - bmp.height * scale) / 2f
            val bx = ((activeTouchX - dx) / scale).toInt()
            val by = ((activeTouchY - dy) / scale).toInt()

            val zoom = 2.6f
            val srcHalf = (loupeRadius / (scale * zoom)).toInt().coerceAtLeast(10)
            val srcRect = Rect(
                (bx - srcHalf).coerceIn(0, bmp.width - 1),
                (by - srcHalf).coerceIn(0, bmp.height - 1),
                (bx + srcHalf).coerceIn(1, bmp.width),
                (by + srcHalf).coerceIn(1, bmp.height)
            )
            val dstRect = RectF(lx - loupeRadius, ly - loupeRadius, lx + loupeRadius, ly + loupeRadius)
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(bmp, srcRect, dstRect, null)
        } else {
            canvas.drawColor(Color.argb(215, 16, 22, 30))
        }

        // Crosshair inside loupe
        canvas.drawLine(lx - 18f * density, ly, lx + 18f * density, ly, loupeCrossPaint)
        canvas.drawLine(lx, ly - 18f * density, lx, ly + 18f * density, loupeCrossPaint)
        canvas.restore()

        canvas.drawCircle(lx, ly, loupeRadius, loupeBorderPaint)
    }

    private fun drawPill(canvas: Canvas, cx: Float, cy: Float, text: String, borderColor: Int) {
        val padH = 8f * density
        val padV = 4f * density
        val tw = textPaint.measureText(text)
        val fm = textPaint.fontMetrics
        val th = fm.descent - fm.ascent

        workRectF.set(cx - tw / 2f - padH, cy - th / 2f - padV, cx + tw / 2f + padH, cy + th / 2f + padV)
        canvas.drawRoundRect(workRectF, 10f * density, 10f * density, pillBgPaint)
        pillStrokePaint.color = borderColor
        canvas.drawRoundRect(workRectF, 10f * density, 10f * density, pillStrokePaint)
        canvas.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint)
    }
}
