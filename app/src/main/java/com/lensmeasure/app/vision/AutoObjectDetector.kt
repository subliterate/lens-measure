package com.lensmeasure.app.vision

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.DetectedObject
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.lensmeasure.app.math.Point2D
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class VisualDetectionResult(
    val mlTrackingId: Int?,
    val label: String,
    val confidence: Float,
    val shape: FittedShape,
    val bboxLeft: Double,
    val bboxTop: Double,
    val bboxRight: Double,
    val bboxBottom: Double
)

/**
 * Hybrid On-Device Object Recognition + Precision Straight/Curved Shape Detector.
 *
 * Combines:
 * 1) Google ML Kit Object Detection (multi-object boxes + tracking IDs)
 * 2) Google ML Kit Image Labeling (fine-grained everyday object names on cropped ROIs)
 * 3) Pure-Kotlin ContourExtractor + ShapeFitter (snaps to exact straight edges, rotated
 *    rectangles, circles, ellipses, and continuous smooth curved silhouettes!)
 */
class AutoObjectDetector(streamMode: Boolean = true) {

    private val objectDetector = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder()
            .setDetectorMode(
                if (streamMode) ObjectDetectorOptions.STREAM_MODE
                else ObjectDetectorOptions.SINGLE_IMAGE_MODE
            )
            .enableMultipleObjects()
            .enableClassification()
            .build()
    )

    private val imageLabeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder()
            .setConfidenceThreshold(0.55f)
            .build()
    )

    /**
     * Runs full recognition + geometric shape fitting on [bitmap], mapping all output
     * coordinates cleanly into [targetWidth] x [targetHeight] (screen/view coordinates).
     *
     * Call from a background thread!
     */
    fun analyzeBitmap(
        bitmap: Bitmap,
        targetWidth: Float,
        targetHeight: Float,
        runFineLabeling: Boolean = true
    ): List<VisualDetectionResult> {
        if (bitmap.isRecycled || bitmap.width < 24 || bitmap.height < 24) return emptyList()

        val (gray, grayToViewX, grayToViewY) = YuvConverter.bitmapToGrayImage(
            bitmap, targetWidth, targetHeight, maxDim = 260
        )
        val bmpToViewX = targetWidth.toDouble() / bitmap.width.toDouble()
        val bmpToViewY = targetHeight.toDouble() / bitmap.height.toDouble()
        val bmpToGrayX = gray.width.toDouble() / bitmap.width.toDouble()
        val bmpToGrayY = gray.height.toDouble() / bitmap.height.toDouble()

        val results = ArrayList<VisualDetectionResult>()

        // 1. Run ML Kit Object Detection (synchronous wait with tight timeout so camera never stalls)
        val mlObjects = runMlObjectDetection(bitmap)

        for (obj in mlObjects.take(5)) {
            val box = obj.boundingBox
            val boxW = box.width()
            val boxH = box.height()
            if (boxW < 18 || boxH < 18) continue

            // Extract fine-grained object name via ML Kit Image Labeling on the cropped ROI
            val coarseLabel = obj.labels.maxByOrNull { it.confidence }
            var labelName = coarseLabel?.text ?: "Object"
            var labelConf = coarseLabel?.confidence ?: 0.65f

            if (runFineLabeling) {
                val fine = classifyCroppedObject(bitmap, box)
                if (fine != null && fine.second >= 0.58f) {
                    labelName = fine.first
                    labelConf = fine.second
                }
            }

            // Refine the loose ML bounding box with our CV straight/curved contour fitter!
            val padX = (boxW * 0.10).toInt()
            val padY = (boxH * 0.10).toInt()
            val gx0 = ((box.left - padX) * bmpToGrayX).toInt().coerceIn(0, gray.width - 2)
            val gy0 = ((box.top - padY) * bmpToGrayY).toInt().coerceIn(0, gray.height - 2)
            val gx1 = ((box.right + padX) * bmpToGrayX).toInt().coerceIn(gx0 + 2, gray.width)
            val gy1 = ((box.bottom + padY) * bmpToGrayY).toInt().coerceIn(gy0 + 2, gray.height)

            val roiGray = gray.crop(gx0, gy0, gx1, gy1)
            val roiContour = ContourExtractor.extractPrimaryContourInRoi(roiGray)
            val shiftedContour = roiContour?.map { Point2D(it.x + gx0, it.y + gy0) }
            val fittedGray = shiftedContour?.let { ShapeFitter.fit(it) }

            val viewShape = if (fittedGray != null) {
                scaleShape(fittedGray, grayToViewX, grayToViewY)
            } else {
                // Fallback tight shape from ML bounding box
                fallbackRectShape(
                    box.left * bmpToViewX,
                    box.top * bmpToViewY,
                    box.right * bmpToViewX,
                    box.bottom * bmpToViewY
                )
            }

            val b = computeBounds(viewShape.contour)
            results.add(
                VisualDetectionResult(
                    mlTrackingId = obj.trackingId,
                    label = formatNiceLabel(labelName, viewShape.kind),
                    confidence = labelConf,
                    shape = viewShape,
                    bboxLeft = b[0],
                    bboxTop = b[1],
                    bboxRight = b[2],
                    bboxBottom = b[3]
                )
            )
        }

        // 2. Supplement with pure-CV straight & smooth-curved shape detection
        //    (catches plates, coins, cards, books, boxes, ovals, lids that generic ML may skip!)
        val cvShapes = ContourExtractor.extractCandidateShapes(gray, maxShapes = 5)
        for (cvGray in cvShapes) {
            val viewShape = scaleShape(cvGray, grayToViewX, grayToViewY)
            val b = computeBounds(viewShape.contour)
            val cx = (b[0] + b[2]) * 0.5
            val cy = (b[1] + b[3]) * 0.5

            val overlapsExisting = results.any { ex ->
                val exCx = (ex.bboxLeft + ex.bboxRight) * 0.5
                val exCy = (ex.bboxTop + ex.bboxBottom) * 0.5
                val diag = hypot(ex.bboxRight - ex.bboxLeft, ex.bboxBottom - ex.bboxTop).coerceAtLeast(30.0)
                hypot(cx - exCx, cy - exCy) < diag * 0.45
            }
            if (overlapsExisting) continue

            // Optionally run ML Image Labeling on prominent CV-detected shapes too!
            var name = defaultShapeName(viewShape.kind)
            var conf = viewShape.fitConfidence.toFloat()
            if (runFineLabeling && results.size < 4) {
                val cropRect = Rect(
                    (b[0] / bmpToViewX).toInt().coerceIn(0, bitmap.width - 1),
                    (b[1] / bmpToViewY).toInt().coerceIn(0, bitmap.height - 1),
                    (b[2] / bmpToViewX).toInt().coerceIn(1, bitmap.width),
                    (b[3] / bmpToViewY).toInt().coerceIn(1, bitmap.height)
                )
                val fine = classifyCroppedObject(bitmap, cropRect)
                if (fine != null && fine.second >= 0.62f) {
                    name = fine.first
                    conf = fine.second
                }
            }

            results.add(
                VisualDetectionResult(
                    mlTrackingId = null,
                    label = name,
                    confidence = conf,
                    shape = viewShape,
                    bboxLeft = b[0],
                    bboxTop = b[1],
                    bboxRight = b[2],
                    bboxBottom = b[3]
                )
            )
            if (results.size >= 5) break
        }

        return results
    }

    /**
     * Fast, focused Tap-to-Measure recognition on a screen-aligned [RgbImage].
     *
     * 1) Runs perceptual color + multi-channel edge-stopped seeded segmentation right at (tapViewX, tapViewY)
     *    in ~8-12 ms (works on cluttered desks, shadows, straight edges, circles, ovals, and smooth curves).
     * 2) Optionally runs ONE single fast ML Kit Image Labeling call (~30 ms) on the cropped object to name it.
     * 3) Maps the fitted contour back to exact screen coordinates with zero aspect-ratio distortion.
     */
    fun segmentAndRecognizeAtTap(
        screenAlignedRgb: RgbImage,
        tapViewX: Float,
        tapViewY: Float,
        viewWidth: Float,
        viewHeight: Float,
        sensitivity: Float = 1.0f,
        runLabeling: Boolean = true
    ): VisualDetectionResult? {
        if (viewWidth <= 1f || viewHeight <= 1f) return null
        val sx = (tapViewX * screenAlignedRgb.width / viewWidth).toInt()
        val sy = (tapViewY * screenAlignedRgb.height / viewHeight).toInt()

        val seg = SeededObjectSegmenter.segmentAtSeed(screenAlignedRgb, sx, sy, sensitivity)
            ?: return null

        val scaleX = viewWidth.toDouble() / screenAlignedRgb.width.toDouble()
        val scaleY = viewHeight.toDouble() / screenAlignedRgb.height.toDouble()
        val viewShape = scaleShape(seg.shape, scaleX, scaleY)
        val b = computeBounds(viewShape.contour)

        var name = defaultShapeName(viewShape.kind)
        var conf = viewShape.fitConfidence.toFloat()

        if (runLabeling) {
            val padX = ((seg.bboxRight - seg.bboxLeft) * 0.16).toInt().coerceAtLeast(8)
            val padY = ((seg.bboxBottom - seg.bboxTop) * 0.16).toInt().coerceAtLeast(8)
            val cropBmp = YuvConverter.rgbCropToBitmap(
                screenAlignedRgb,
                (seg.bboxLeft - padX).toInt(),
                (seg.bboxTop - padY).toInt(),
                (seg.bboxRight + padX).toInt(),
                (seg.bboxBottom + padY).toInt()
            )
            if (cropBmp != null) {
                try {
                    val fine = classifyWholeBitmap(cropBmp)
                    if (fine != null && fine.second >= 0.56f) {
                        name = fine.first
                        conf = fine.second
                    }
                } finally {
                    cropBmp.recycle()
                }
            }
        }

        return VisualDetectionResult(
            mlTrackingId = null,
            label = name,
            confidence = conf,
            shape = viewShape,
            bboxLeft = b[0],
            bboxTop = b[1],
            bboxRight = b[2],
            bboxBottom = b[3]
        )
    }

    /**
     * Auto-locates a rectangular reference object directly in a screen-aligned [RgbImage].
     */
    fun findReferenceQuadInScreenRgb(
        screenAlignedRgb: RgbImage,
        viewWidth: Float,
        viewHeight: Float,
        targetAspectRatio: Double
    ): List<Point2D>? {
        val gray = screenAlignedRgb.toGrayImage()
        val quad = ContourExtractor.findBestReferenceQuad(gray, targetAspectRatio) ?: return null
        val sx = viewWidth.toDouble() / screenAlignedRgb.width.toDouble()
        val sy = viewHeight.toDouble() / screenAlignedRgb.height.toDouble()
        return quad.map { Point2D(it.x * sx, it.y * sy) }
    }

    /**
     * Auto-locates a rectangular reference object (e.g. Credit Card 1.586:1 or A4 1.414:1)
     * in [bitmap] and returns its 4 corners in [targetWidth] x [targetHeight] coordinates.
     */
    fun findReferenceQuad(
        bitmap: Bitmap,
        targetWidth: Float,
        targetHeight: Float,
        targetAspectRatio: Double
    ): List<Point2D>? {
        val (gray, sx, sy) = YuvConverter.bitmapToGrayImage(bitmap, targetWidth, targetHeight, maxDim = 280)
        val quad = ContourExtractor.findBestReferenceQuad(gray, targetAspectRatio) ?: return null
        return quad.map { Point2D(it.x * sx, it.y * sy) }
    }

    fun close() {
        runCatching { objectDetector.close() }
        runCatching { imageLabeler.close() }
    }

    private fun runMlObjectDetection(bitmap: Bitmap): List<DetectedObject> {
        val latch = CountDownLatch(1)
        var detected: List<DetectedObject> = emptyList()
        try {
            val input = InputImage.fromBitmap(bitmap, 0)
            objectDetector.process(input)
                .addOnSuccessListener { list ->
                    detected = list
                    latch.countDown()
                }
                .addOnFailureListener {
                    latch.countDown()
                }
            latch.await(280, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
        }
        return detected
    }

    private fun classifyCroppedObject(bitmap: Bitmap, box: Rect): Pair<String, Float>? {
        val left = box.left.coerceIn(0, bitmap.width - 1)
        val top = box.top.coerceIn(0, bitmap.height - 1)
        val right = box.right.coerceIn(left + 1, bitmap.width)
        val bottom = box.bottom.coerceIn(top + 1, bitmap.height)
        val w = right - left
        val h = bottom - top
        if (w < 24 || h < 24) return null

        val crop = try {
            Bitmap.createBitmap(bitmap, left, top, w, h)
        } catch (_: Throwable) {
            return null
        }

        return try {
            classifyWholeBitmap(crop)
        } finally {
            crop.recycle()
        }
    }

    private fun classifyWholeBitmap(crop: Bitmap): Pair<String, Float>? {
        val latch = CountDownLatch(1)
        var best: Pair<String, Float>? = null
        try {
            val input = InputImage.fromBitmap(crop, 0)
            imageLabeler.process(input)
                .addOnSuccessListener { labels ->
                    val picked = labels.firstOrNull { it.text !in GENERIC_LABELS }
                        ?: labels.firstOrNull()
                    if (picked != null) {
                        best = picked.text to picked.confidence
                    }
                    latch.countDown()
                }
                .addOnFailureListener {
                    latch.countDown()
                }
            latch.await(160, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
        }
        return best
    }

    private fun scaleShape(s: FittedShape, sx: Double, sy: Double): FittedShape {
        val scaledContour = s.contour.map { Point2D(it.x * sx, it.y * sy) }
        val scaledQuad = s.quadCorners.map { Point2D(it.x * sx, it.y * sy) }
        val avgScale = (sx + sy) * 0.5
        val scaledObbCorners = s.obb.corners.map { Point2D(it.x * sx, it.y * sy) }
        val e01 = hypot(scaledObbCorners[1].x - scaledObbCorners[0].x, scaledObbCorners[1].y - scaledObbCorners[0].y)
        val e12 = hypot(scaledObbCorners[2].x - scaledObbCorners[1].x, scaledObbCorners[2].y - scaledObbCorners[1].y)
        val scaledObb = OrientedBox(
            corners = scaledObbCorners,
            center = Point2D(s.obb.center.x * sx, s.obb.center.y * sy),
            width = max(e01, e12),
            height = min(e01, e12),
            angleRad = s.obb.angleRad
        )
        val scaledCircle = s.circleFit?.let {
            CircleFit(
                center = Point2D(it.center.x * sx, it.center.y * sy),
                radius = it.radius * avgScale,
                normalizedRmsError = it.normalizedRmsError
            )
        }
        val scaledEllipse = s.ellipseFit?.let {
            EllipseFit(
                center = Point2D(it.center.x * sx, it.center.y * sy),
                semiMajor = it.semiMajor * avgScale,
                semiMinor = it.semiMinor * avgScale,
                angleRad = it.angleRad,
                normalizedError = it.normalizedError
            )
        }
        return FittedShape(
            kind = s.kind,
            contour = scaledContour,
            quadCorners = scaledQuad,
            obb = scaledObb,
            circleFit = scaledCircle,
            ellipseFit = scaledEllipse,
            areaPx2 = ShapeFitter.polygonArea(scaledContour),
            perimeterPx = ShapeFitter.polygonPerimeter(scaledContour, closed = true),
            circularity = s.circularity,
            rectangularity = s.rectangularity,
            fitConfidence = s.fitConfidence
        )
    }

    private fun fallbackRectShape(l: Double, t: Double, r: Double, b: Double): FittedShape {
        val corners = listOf(Point2D(l, t), Point2D(r, t), Point2D(r, b), Point2D(l, b))
        val w = (r - l).coerceAtLeast(1.0)
        val h = (b - t).coerceAtLeast(1.0)
        val obb = OrientedBox(
            corners = corners,
            center = Point2D((l + r) * 0.5, (t + b) * 0.5),
            width = max(w, h),
            height = min(w, h),
            angleRad = 0.0
        )
        return FittedShape(
            kind = DetectedShapeKind.RECTANGLE,
            contour = corners,
            quadCorners = corners,
            obb = obb,
            circleFit = null,
            ellipseFit = null,
            areaPx2 = w * h,
            perimeterPx = 2.0 * (w + h),
            circularity = 0.78,
            rectangularity = 1.0,
            fitConfidence = 0.65
        )
    }

    private fun computeBounds(pts: List<Point2D>): DoubleArray {
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (p in pts) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }
        return doubleArrayOf(minX, minY, maxX, maxY)
    }

    private fun defaultShapeName(kind: DetectedShapeKind): String = when (kind) {
        DetectedShapeKind.CIRCLE -> "Round Object"
        DetectedShapeKind.ELLIPSE -> "Oval Object"
        DetectedShapeKind.RECTANGLE -> "Rectangular Object"
        DetectedShapeKind.CURVED_FREEFORM -> "Curved Object"
    }

    private fun formatNiceLabel(raw: String, kind: DetectedShapeKind): String {
        return if (raw.equals("Home good", ignoreCase = true) || raw.equals("Object", ignoreCase = true)) {
            defaultShapeName(kind)
        } else {
            raw
        }
    }

    companion object {
        private val GENERIC_LABELS = setOf(
            "Product", "Material property", "Event", "Room", "Floor", "Wall",
            "Space", "Pattern", "Design", "Art", "Fun", "Leisure", "Photography"
        )
    }
}
