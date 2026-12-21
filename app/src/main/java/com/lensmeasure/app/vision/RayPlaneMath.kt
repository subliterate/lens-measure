package com.lensmeasure.app.vision

import com.lensmeasure.app.math.MeasurementMath
import com.lensmeasure.app.math.PlaneCalibration
import com.lensmeasure.app.math.Point2D
import com.lensmeasure.app.math.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class AutoMetricDimensions(
    val widthMeters: Double,       // Major dimension (or Diameter for circles)
    val heightMeters: Double,      // Minor dimension (or Diameter for circles)
    val diameterMeters: Double?,   // Non-null for CIRCLE
    val perimeterMeters: Double,
    val areaSqMeters: Double,
    val scaleSource: String        // "AR Depth", "AR Plane", "Ref Card", "Pinhole Est."
)

/**
 * Pure-Kotlin 3D ray unprojection, ray-plane intersection, and optical pinhole scaling math.
 * Converts 2D detected straight/curved contours into true real-world meters.
 */
object RayPlaneMath {

    /**
     * Inverts a 4x4 column-major OpenGL matrix using Gauss-Jordan elimination with partial pivoting.
     */
    fun invertMatrix4x4(m: FloatArray): FloatArray? {
        if (m.size < 16) return null
        val aug = Array(4) { DoubleArray(8) }
        // Column-major input: element (row r, col c) is m[c * 4 + r]
        for (r in 0 until 4) {
            for (c in 0 until 4) {
                aug[r][c] = m[c * 4 + r].toDouble()
            }
            aug[r][4 + r] = 1.0
        }

        for (col in 0 until 4) {
            var pivot = col
            var maxVal = abs(aug[col][col])
            for (r in col + 1 until 4) {
                val v = abs(aug[r][col])
                if (v > maxVal) {
                    maxVal = v
                    pivot = r
                }
            }
            if (maxVal < 1e-10) return null
            if (pivot != col) {
                val tmp = aug[col]
                aug[col] = aug[pivot]
                aug[pivot] = tmp
            }

            val diag = aug[col][col]
            for (j in 0 until 8) aug[col][j] /= diag

            for (r in 0 until 4) {
                if (r == col) continue
                val factor = aug[r][col]
                if (factor == 0.0) continue
                for (j in 0 until 8) {
                    aug[r][j] -= factor * aug[col][j]
                }
            }
        }

        val out = FloatArray(16)
        for (r in 0 until 4) {
            for (c in 0 until 4) {
                out[c * 4 + r] = aug[r][4 + c].toFloat()
            }
        }
        return out
    }

    /**
     * Multiplies column-major 4x4 matrix [m] by vector (x, y, z, w) and returns (rx, ry, rz, rw).
     */
    fun mulMat4Vec4(m: FloatArray, x: Float, y: Float, z: Float, w: Float): FloatArray {
        return floatArrayOf(
            m[0] * x + m[4] * y + m[8] * z + m[12] * w,
            m[1] * x + m[5] * y + m[9] * z + m[13] * w,
            m[2] * x + m[6] * y + m[10] * z + m[14] * w,
            m[3] * x + m[7] * y + m[11] * z + m[15] * w
        )
    }

    /**
     * Unprojects screen pixel (screenX, screenY) [origin top-left] into a world-space ray
     * (origin, unitDirection) using the inverse of the camera's View*Projection matrix.
     */
    fun unprojectScreenRay(
        screenX: Float,
        screenY: Float,
        viewportWidth: Int,
        viewportHeight: Int,
        invVpMatrix: FloatArray
    ): Pair<Vec3, Vec3>? {
        if (viewportWidth <= 0 || viewportHeight <= 0) return null
        val ndcX = (2f * screenX / viewportWidth) - 1f
        val ndcY = 1f - (2f * screenY / viewportHeight)

        val near = mulMat4Vec4(invVpMatrix, ndcX, ndcY, -1f, 1f)
        val far = mulMat4Vec4(invVpMatrix, ndcX, ndcY, 1f, 1f)
        if (abs(near[3]) < 1e-6f || abs(far[3]) < 1e-6f) return null

        val pNear = Vec3(near[0] / near[3], near[1] / near[3], near[2] / near[3])
        val pFar = Vec3(far[0] / far[3], far[1] / far[3], far[2] / far[3])
        val dir = (pFar - pNear).normalized()
        if (dir.length() < 0.5f) return null
        return pNear to dir
    }

    /**
     * Computes intersection of a 3D ray with a plane defined by [planePoint] and [planeNormal].
     * Returns null if ray is nearly parallel to the plane or hits behind the camera.
     */
    fun intersectRayWithPlane(
        rayOrigin: Vec3,
        rayDir: Vec3,
        planePoint: Vec3,
        planeNormal: Vec3
    ): Vec3? {
        val n = planeNormal.normalized()
        val denom = rayDir.dot(n)
        if (abs(denom) < 1e-4f) return null
        val t = (planePoint - rayOrigin).dot(n) / denom
        if (t <= 0.05f || t > 30f) return null
        return rayOrigin + rayDir * t
    }

    /**
     * Projects an entire 2D [FittedShape] (straight rectangle, circle, ellipse, or smooth curve)
     * onto a 3D supporting plane (e.g. ARCore tabletop/floor/wall) to obtain perspective-corrected
     * real-world metric dimensions!
     */
    fun measureShapeOnPlane3D(
        shape: FittedShape,
        viewportWidth: Int,
        viewportHeight: Int,
        invVpMatrix: FloatArray,
        planePoint: Vec3,
        planeNormal: Vec3,
        scaleSource: String = "AR Plane"
    ): AutoMetricDimensions? {
        fun projectPt(p: Point2D): Vec3? {
            val (ro, rd) = unprojectScreenRay(
                p.x.toFloat(), p.y.toFloat(), viewportWidth, viewportHeight, invVpMatrix
            ) ?: return null
            return intersectRayWithPlane(ro, rd, planePoint, planeNormal)
        }

        val quad3d = shape.quadCorners.map { projectPt(it) ?: return null }
        val edge01 = MeasurementMath.distance3D(quad3d[0], quad3d[1]).toDouble()
        val edge12 = MeasurementMath.distance3D(quad3d[1], quad3d[2]).toDouble()
        val edge23 = MeasurementMath.distance3D(quad3d[2], quad3d[3]).toDouble()
        val edge30 = MeasurementMath.distance3D(quad3d[3], quad3d[0]).toDouble()
        val dimA = (edge01 + edge23) * 0.5
        val dimB = (edge12 + edge30) * 0.5
        val majorM = max(dimA, dimB)
        val minorM = min(dimA, dimB)

        // Sanity bounds: reject wildly oblique horizon hits (> 15m or < 3mm)
        if (majorM < 0.003 || majorM > 15.0 || minorM < 0.002) return null

        val contour3d = shape.contour.mapNotNull { projectPt(it) }
        val contourPerim = if (contour3d.size >= 4) {
            MeasurementMath.polylineLength3D(contour3d, closed = true).toDouble()
        } else {
            2.0 * (majorM + minorM)
        }
        val contourArea = if (contour3d.size >= 3) {
            MeasurementMath.polygonArea3D(contour3d).toDouble()
        } else {
            majorM * minorM
        }

        // If 3D un-warping reveals the object is nearly circular on the 3D plane (e.g., an oblique view of a round plate!)
        val ratio3D = minorM / majorM.coerceAtLeast(1e-6)
        val is3DCircle = shape.kind == DetectedShapeKind.CIRCLE ||
            (shape.kind == DetectedShapeKind.ELLIPSE && ratio3D > 0.90)

        return if (is3DCircle) {
            val diam = (majorM + minorM) * 0.5
            AutoMetricDimensions(
                widthMeters = diam,
                heightMeters = diam,
                diameterMeters = diam,
                perimeterMeters = Math.PI * diam,
                areaSqMeters = Math.PI * (diam * 0.5) * (diam * 0.5),
                scaleSource = scaleSource
            )
        } else if (shape.kind == DetectedShapeKind.ELLIPSE) {
            val a = majorM * 0.5
            val b = minorM * 0.5
            val perim = Math.PI * (3.0 * (a + b) - sqrt(((3.0 * a + b) * (a + 3.0 * b)).coerceAtLeast(0.0)))
            AutoMetricDimensions(
                widthMeters = majorM,
                heightMeters = minorM,
                diameterMeters = null,
                perimeterMeters = perim,
                areaSqMeters = Math.PI * a * b,
                scaleSource = scaleSource
            )
        } else if (shape.kind == DetectedShapeKind.RECTANGLE) {
            AutoMetricDimensions(
                widthMeters = majorM,
                heightMeters = minorM,
                diameterMeters = null,
                perimeterMeters = 2.0 * (majorM + minorM),
                areaSqMeters = majorM * minorM,
                scaleSource = scaleSource
            )
        } else {
            AutoMetricDimensions(
                widthMeters = majorM,
                heightMeters = minorM,
                diameterMeters = null,
                perimeterMeters = contourPerim,
                areaSqMeters = contourArea,
                scaleSource = scaleSource
            )
        }
    }

    /**
     * Converts a 2D [FittedShape] into real-world metric dimensions using an isotropic
     * [metersPerPixel] scale (from ARCore Depth API distance or Camera2 pinhole intrinsics).
     */
    fun measureShapeWithScale(
        shape: FittedShape,
        metersPerPixel: Double,
        scaleSource: String
    ): AutoMetricDimensions? {
        if (!metersPerPixel.isFinite() || metersPerPixel <= 0.0) return null
        val s = metersPerPixel
        val s2 = s * s

        return when (shape.kind) {
            DetectedShapeKind.CIRCLE -> {
                val diam = (shape.circleFit?.radius?.times(2.0) ?: ((shape.obb.width + shape.obb.height) * 0.5)) * s
                if (diam < 0.002 || diam > 20.0) return null
                AutoMetricDimensions(
                    widthMeters = diam,
                    heightMeters = diam,
                    diameterMeters = diam,
                    perimeterMeters = Math.PI * diam,
                    areaSqMeters = Math.PI * (diam * 0.5) * (diam * 0.5),
                    scaleSource = scaleSource
                )
            }
            DetectedShapeKind.ELLIPSE -> {
                val major = (shape.ellipseFit?.semiMajor?.times(2.0) ?: shape.obb.width) * s
                val minor = (shape.ellipseFit?.semiMinor?.times(2.0) ?: shape.obb.height) * s
                if (major < 0.002 || major > 20.0) return null
                val perim = (shape.ellipseFit?.perimeter ?: shape.perimeterPx) * s
                val area = (shape.ellipseFit?.area ?: shape.areaPx2) * s2
                AutoMetricDimensions(
                    widthMeters = major,
                    heightMeters = minor,
                    diameterMeters = null,
                    perimeterMeters = perim,
                    areaSqMeters = area,
                    scaleSource = scaleSource
                )
            }
            DetectedShapeKind.RECTANGLE -> {
                val w = shape.obb.width * s
                val h = shape.obb.height * s
                if (w < 0.002 || w > 20.0) return null
                AutoMetricDimensions(
                    widthMeters = w,
                    heightMeters = h,
                    diameterMeters = null,
                    perimeterMeters = 2.0 * (w + h),
                    areaSqMeters = w * h,
                    scaleSource = scaleSource
                )
            }
            DetectedShapeKind.CURVED_FREEFORM -> {
                val w = shape.obb.width * s
                val h = shape.obb.height * s
                if (w < 0.002 || w > 20.0) return null
                AutoMetricDimensions(
                    widthMeters = w,
                    heightMeters = h,
                    diameterMeters = null,
                    perimeterMeters = shape.perimeterPx * s,
                    areaSqMeters = shape.areaPx2 * s2,
                    scaleSource = scaleSource
                )
            }
        }
    }

    /**
     * Converts a 2D [FittedShape] into real-world metric dimensions using a 2D [PlaneCalibration]
     * (e.g., 4-corner perspective homography from an auto-detected Credit Card or A4 sheet).
     */
    fun measureShapeWithCalibration(
        shape: FittedShape,
        calibration: PlaneCalibration,
        scaleSource: String = "Ref Card"
    ): AutoMetricDimensions? {
        val corners = shape.quadCorners
        if (corners.size != 4) return null

        val e01 = calibration.distanceMm(corners[0], corners[1]) ?: return null
        val e12 = calibration.distanceMm(corners[1], corners[2]) ?: return null
        val e23 = calibration.distanceMm(corners[2], corners[3]) ?: return null
        val e30 = calibration.distanceMm(corners[3], corners[0]) ?: return null

        val dimA = ((e01 + e23) * 0.5) / 1000.0
        val dimB = ((e12 + e30) * 0.5) / 1000.0
        val majorM = max(dimA, dimB)
        val minorM = min(dimA, dimB)
        if (majorM < 0.002 || majorM > 10.0) return null

        val areaM2 = (calibration.polygonAreaMm2(shape.contour) ?: (majorM * minorM * 1e6)) / 1_000_000.0
        val perimM = (calibration.polylineLengthMm(shape.contour, closed = true) ?: (2000.0 * (majorM + minorM))) / 1000.0

        val ratio = minorM / majorM.coerceAtLeast(1e-6)
        val isCircle = shape.kind == DetectedShapeKind.CIRCLE ||
            (shape.kind == DetectedShapeKind.ELLIPSE && ratio > 0.90)

        return if (isCircle) {
            val diam = (majorM + minorM) * 0.5
            AutoMetricDimensions(
                widthMeters = diam,
                heightMeters = diam,
                diameterMeters = diam,
                perimeterMeters = Math.PI * diam,
                areaSqMeters = Math.PI * (diam * 0.5) * (diam * 0.5),
                scaleSource = scaleSource
            )
        } else {
            AutoMetricDimensions(
                widthMeters = majorM,
                heightMeters = minorM,
                diameterMeters = null,
                perimeterMeters = if (shape.kind == DetectedShapeKind.RECTANGLE) 2.0 * (majorM + minorM) else perimM,
                areaSqMeters = if (shape.kind == DetectedShapeKind.RECTANGLE) majorM * minorM else areaM2,
                scaleSource = scaleSource
            )
        }
    }

    /**
     * Optical pinhole camera model: computes meters-per-pixel at [distanceMeters]
     * given lens focal length (mm), physical sensor width (mm), and image width (px).
     */
    fun pinholeMetersPerPixel(
        distanceMeters: Double,
        focalLengthMm: Double,
        sensorSpanMm: Double,
        imageSpanPx: Int
    ): Double {
        if (distanceMeters <= 0.05 || focalLengthMm <= 0.5 || sensorSpanMm <= 0.5 || imageSpanPx <= 10) {
            return 0.0
        }
        return (distanceMeters * sensorSpanMm) / (focalLengthMm * imageSpanPx.toDouble())
    }

    /**
     * Unprojects a list of 2D screen outline points onto a 3D plane (tabletop, wall, or depth plane)
     * so the fitted outline stays locked in 3D world space at 60 FPS as the user moves the phone.
     */
    fun unprojectOutlineToPlane3D(
        points2d: List<Point2D>,
        viewportWidth: Int,
        viewportHeight: Int,
        invVpMatrix: FloatArray,
        planePoint: Vec3,
        planeNormal: Vec3
    ): List<Vec3>? {
        if (points2d.size < 3) return null
        val out = ArrayList<Vec3>(points2d.size)
        for (p in points2d) {
            val (ro, rd) = unprojectScreenRay(
                p.x.toFloat(), p.y.toFloat(), viewportWidth, viewportHeight, invVpMatrix
            ) ?: return null
            val hit = intersectRayWithPlane(ro, rd, planePoint, planeNormal) ?: return null
            out.add(hit)
        }
        return out
    }

    /** Projects a 3D world point through [vpMatrix] into 2D screen pixels (origin top-left). */
    fun projectWorldToScreen(
        world: Vec3,
        vpMatrix: FloatArray,
        viewportWidth: Int,
        viewportHeight: Int
    ): Point2D? {
        val clip = mulMat4Vec4(vpMatrix, world.x, world.y, world.z, 1f)
        if (clip[3] <= 0.02f) return null
        val ndcX = clip[0] / clip[3]
        val ndcY = clip[1] / clip[3]
        val sx = (ndcX * 0.5 + 0.5) * viewportWidth
        val sy = (0.5 - ndcY * 0.5) * viewportHeight
        return Point2D(sx, sy)
    }

    /** Helper to generate [count] boundary points along a fitted circle or ellipse for overlay rendering. */
    fun sampleEllipsePoints(
        center: Point2D,
        semiMajor: Double,
        semiMinor: Double,
        angleRad: Double,
        count: Int = 48
    ): List<Point2D> {
        val cosA = cos(angleRad)
        val sinA = sin(angleRad)
        return List(count) { i ->
            val t = (2.0 * Math.PI * i) / count
            val lx = semiMajor * cos(t)
            val ly = semiMinor * sin(t)
            Point2D(
                center.x + lx * cosA - ly * sinA,
                center.y + lx * sinA + ly * cosA
            )
        }
    }
}
