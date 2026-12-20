package com.lensmeasure.app.math

import kotlin.math.abs
import kotlin.math.hypot

data class Point2D(val x: Double, val y: Double)

/**
 * Perspective-corrected 2D calibration engine for the Photo / Reference Ruler mode.
 *
 * Supports:
 * 1) 4-point Projective Homography (DLT) for rectangular references (Credit Card, A4, Custom WxH).
 *    Accurately corrects camera tilt & perspective foreshortening across the entire reference plane.
 * 2) 2-point isotropic scale for circular coins or 1D bar references (best when camera is parallel).
 */
sealed class PlaneCalibration {

    abstract fun mapToMillimeters(px: Double, py: Double): Point2D?

    fun distanceMm(a: Point2D, b: Point2D): Double? {
        val ma = mapToMillimeters(a.x, a.y) ?: return null
        val mb = mapToMillimeters(b.x, b.y) ?: return null
        return hypot(mb.x - ma.x, mb.y - ma.y)
    }

    fun polylineLengthMm(points: List<Point2D>, closed: Boolean = false): Double? {
        if (points.size < 2) return 0.0
        var total = 0.0
        for (i in 0 until points.size - 1) {
            total += distanceMm(points[i], points[i + 1]) ?: return null
        }
        if (closed && points.size >= 3) {
            total += distanceMm(points.last(), points.first()) ?: return null
        }
        return total
    }

    fun polygonAreaMm2(points: List<Point2D>): Double? {
        if (points.size < 3) return 0.0
        val mapped = points.map { mapToMillimeters(it.x, it.y) ?: return null }
        var sum = 0.0
        for (i in mapped.indices) {
            val curr = mapped[i]
            val next = mapped[(i + 1) % mapped.size]
            sum += curr.x * next.y - next.x * curr.y
        }
        return 0.5 * abs(sum)
    }

    /** 3x3 Projective Homography matrix mapping pixel coordinates -> metric millimeters. */
    class Homography(private val h: DoubleArray) : PlaneCalibration() {
        override fun mapToMillimeters(px: Double, py: Double): Point2D? {
            val w = h[6] * px + h[7] * py + h[8]
            if (abs(w) < 1e-9) return null
            val mx = (h[0] * px + h[1] * py + h[2]) / w
            val my = (h[3] * px + h[4] * py + h[5]) / w
            if (!mx.isFinite() || !my.isFinite()) return null
            return Point2D(mx, my)
        }
    }

    /** 2-point isotropic scale mapping pixel coordinates -> metric millimeters. */
    class LinearScale(private val mmPerPixel: Double) : PlaneCalibration() {
        override fun mapToMillimeters(px: Double, py: Double): Point2D {
            return Point2D(px * mmPerPixel, py * mmPerPixel)
        }
    }
}

object HomographySolver {

    /**
     * Solves for a 3x3 projective homography mapping 4 source pixel corners (TL, TR, BR, BL)
     * to a rectangle of size [widthMm] x [heightMm].
     */
    fun solveFromRect(
        srcCorners: List<Point2D>,
        widthMm: Double,
        heightMm: Double
    ): PlaneCalibration.Homography? {
        if (srcCorners.size != 4 || widthMm <= 0.0 || heightMm <= 0.0) return null
        val dst = listOf(
            Point2D(0.0, 0.0),
            Point2D(widthMm, 0.0),
            Point2D(widthMm, heightMm),
            Point2D(0.0, heightMm)
        )
        return solve(srcCorners, dst)
    }

    /**
     * Solves for a 3x3 projective homography H such that H * src[i] ~ dst[i] for i = 0..3.
     * Uses normalized 8x8 linear system with partial-pivoting Gaussian elimination.
     */
    fun solve(src: List<Point2D>, dst: List<Point2D>): PlaneCalibration.Homography? {
        if (src.size != 4 || dst.size != 4) return null

        val a = Array(8) { DoubleArray(8) }
        val b = DoubleArray(8)

        for (i in 0 until 4) {
            val x = src[i].x
            val y = src[i].y
            val u = dst[i].x
            val v = dst[i].y

            val r1 = 2 * i
            a[r1][0] = x
            a[r1][1] = y
            a[r1][2] = 1.0
            a[r1][3] = 0.0
            a[r1][4] = 0.0
            a[r1][5] = 0.0
            a[r1][6] = -u * x
            a[r1][7] = -u * y
            b[r1] = u

            val r2 = 2 * i + 1
            a[r2][0] = 0.0
            a[r2][1] = 0.0
            a[r2][2] = 0.0
            a[r2][3] = x
            a[r2][4] = y
            a[r2][5] = 1.0
            a[r2][6] = -v * x
            a[r2][7] = -v * y
            b[r2] = v
        }

        val sol = solveLinearSystem(a, b) ?: return null
        val h = DoubleArray(9)
        for (i in 0 until 8) h[i] = sol[i]
        h[8] = 1.0
        return PlaneCalibration.Homography(h)
    }

    /** Builds a 2-point isotropic scale calibration (used for coins or 1D rulers). */
    fun fromTwoPoints(p1: Point2D, p2: Point2D, knownLengthMm: Double): PlaneCalibration.LinearScale? {
        val pxDist = hypot(p2.x - p1.x, p2.y - p1.y)
        if (pxDist < 4.0 || knownLengthMm <= 0.0) return null
        return PlaneCalibration.LinearScale(knownLengthMm / pxDist)
    }

    private fun solveLinearSystem(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
        val n = b.size
        val m = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) a[r][c] else b[r] } }

        for (col in 0 until n) {
            var pivot = col
            var maxVal = abs(m[col][col])
            for (row in col + 1 until n) {
                val v = abs(m[row][col])
                if (v > maxVal) {
                    maxVal = v
                    pivot = row
                }
            }
            if (maxVal < 1e-10) return null

            if (pivot != col) {
                val tmp = m[col]
                m[col] = m[pivot]
                m[pivot] = tmp
            }

            val diag = m[col][col]
            for (row in col + 1 until n) {
                val factor = m[row][col] / diag
                if (factor == 0.0) continue
                for (c in col until n + 1) {
                    m[row][c] -= factor * m[col][c]
                }
            }
        }

        val x = DoubleArray(n)
        for (row in n - 1 downTo 0) {
            var sum = m[row][n]
            for (c in row + 1 until n) {
                sum -= m[row][c] * x[c]
            }
            val diag = m[row][row]
            if (abs(diag) < 1e-12) return null
            x[row] = sum / diag
        }
        return x
    }
}
