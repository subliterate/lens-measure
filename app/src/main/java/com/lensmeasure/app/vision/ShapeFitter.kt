package com.lensmeasure.app.vision

import com.lensmeasure.app.math.Point2D
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class DetectedShapeKind {
    RECTANGLE,
    CIRCLE,
    ELLIPSE,
    CURVED_FREEFORM
}

data class OrientedBox(
    val corners: List<Point2D>, // 4 corners ordered clockwise
    val center: Point2D,
    val width: Double,          // longer side (major)
    val height: Double,         // shorter side (minor)
    val angleRad: Double
) {
    val area: Double get() = width * height
}

data class CircleFit(
    val center: Point2D,
    val radius: Double,
    val normalizedRmsError: Double
)

data class EllipseFit(
    val center: Point2D,
    val semiMajor: Double,
    val semiMinor: Double,
    val angleRad: Double,
    val normalizedError: Double
) {
    val area: Double get() = Math.PI * semiMajor * semiMinor

    /** Ramanujan's high-accuracy ellipse perimeter approximation. */
    val perimeter: Double
        get() {
            val a = semiMajor
            val b = semiMinor
            val term = (3.0 * a + b) * (a + 3.0 * b)
            return Math.PI * (3.0 * (a + b) - sqrt(term.coerceAtLeast(0.0)))
        }
}

data class FittedShape(
    val kind: DetectedShapeKind,
    val contour: List<Point2D>,     // Smoothed closed contour in pixel coordinates
    val quadCorners: List<Point2D>, // 4 corners (RDP quad if rectilinear, else OBB corners)
    val obb: OrientedBox,
    val circleFit: CircleFit?,
    val ellipseFit: EllipseFit?,
    val areaPx2: Double,
    val perimeterPx: Double,
    val circularity: Double,
    val rectangularity: Double,
    val fitConfidence: Double
)

/**
 * Geometric shape & smooth-curve fitter.
 *
 * Handles BOTH straight-edged objects (quads/rectangles via RDP + Rotating Calipers OBB)
 * AND continuous smooth curved objects (circles via Kasa least-squares, ellipses via
 * covariance-moment fitting, and arbitrary smooth silhouettes via Chaikin-smoothed arc-length).
 */
object ShapeFitter {

    /**
     * Fits geometric models to a closed pixel contour and classifies it as:
     * RECTANGLE, CIRCLE, ELLIPSE, or CURVED_FREEFORM.
     */
    fun fit(rawContour: List<Point2D>): FittedShape? {
        if (rawContour.size < 6) return null

        // Smooth pixel-staircase quantization via 2 passes of Chaikin corner-cutting
        val smoothed = chaikinSmoothClosed(rawContour, passes = 2)
        val area = polygonArea(smoothed)
        val perimeter = polygonPerimeter(smoothed, closed = true)
        if (area < 25.0 || perimeter < 16.0) return null

        val hull = convexHull(smoothed)
        if (hull.size < 3) return null

        val obb = minimumAreaBoundingBox(hull) ?: return null
        val obbArea = obb.area.coerceAtLeast(1e-6)
        val hullArea = polygonArea(hull).coerceAtLeast(1e-6)
        val solidity = (area / hullArea).coerceIn(0.0, 1.0)
        val rectangularity = (area / obbArea).coerceIn(0.0, 1.0)
        val circularity = (4.0 * Math.PI * area / (perimeter * perimeter)).coerceIn(0.0, 1.2)

        val circleFit = fitCircleKasa(smoothed)
        val ellipseFit = fitEllipseMoments(smoothed, area)

        // Check RDP polygon simplification for straight-edged 4-corner quad
        val rdp = ramerDouglasPeuckerClosed(hull, epsilon = perimeter * 0.032)
        val isCleanQuad = rdp.size == 4 && isConvexQuadWithReasonableAngles(rdp)
        val quadCorners = if (isCleanQuad) orderQuadClockwise(rdp) else obb.corners

        val aspect = (obb.height / obb.width.coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)

        // Classify geometry: straight edges vs circle vs ellipse vs smooth freeform curve
        val kind: DetectedShapeKind
        val confidence: Double

        val isStrongCircle = circleFit != null &&
            circleFit.normalizedRmsError < 0.075 &&
            solidity > 0.92 &&
            aspect > 0.85 &&
            circularity > 0.78 &&
            rectangularity < 0.86

        val isStrongRect = solidity > 0.90 &&
            ((rectangularity > 0.84 && (isCleanQuad || rectangularity > 0.88)) ||
                (isCleanQuad && rectangularity > 0.78 && circularity < 0.84))

        val isStrongEllipse = ellipseFit != null &&
            ellipseFit.normalizedError < 0.065 &&
            solidity > 0.93 &&
            circularity > 0.72 &&
            rectangularity < 0.84 &&
            aspect <= 0.88

        when {
            isStrongCircle -> {
                kind = DetectedShapeKind.CIRCLE
                confidence = (1.0 - circleFit!!.normalizedRmsError * 4.5).coerceIn(0.55, 0.99)
            }
            isStrongRect -> {
                kind = DetectedShapeKind.RECTANGLE
                confidence = rectangularity.coerceIn(0.60, 0.99)
            }
            isStrongEllipse -> {
                kind = DetectedShapeKind.ELLIPSE
                confidence = (1.0 - ellipseFit!!.normalizedError * 3.5).coerceIn(0.55, 0.96)
            }
            else -> {
                kind = DetectedShapeKind.CURVED_FREEFORM
                confidence = (0.55 + 0.35 * (area / polygonArea(hull).coerceAtLeast(1.0))).coerceIn(0.50, 0.92)
            }
        }

        return FittedShape(
            kind = kind,
            contour = smoothed,
            quadCorners = quadCorners,
            obb = obb,
            circleFit = circleFit,
            ellipseFit = ellipseFit,
            areaPx2 = area,
            perimeterPx = perimeter,
            circularity = circularity,
            rectangularity = rectangularity,
            fitConfidence = confidence
        )
    }

    /** Chaikin's corner-cutting curve smoothing to eliminate discrete grid staircase bias. */
    fun chaikinSmoothClosed(pts: List<Point2D>, passes: Int = 2): List<Point2D> {
        if (pts.size < 4 || passes <= 0) return pts
        // Subsample dense contours first to keep point count ~60-160 for speed
        var current = if (pts.size > 120) {
            val step = pts.size.toDouble() / 96.0
            List(96) { i -> pts[(i * step).toInt().coerceIn(0, pts.lastIndex)] }
        } else {
            pts
        }

        repeat(passes) {
            val n = current.size
            val next = ArrayList<Point2D>(n * 2)
            for (i in 0 until n) {
                val p0 = current[i]
                val p1 = current[(i + 1) % n]
                next.add(Point2D(0.75 * p0.x + 0.25 * p1.x, 0.75 * p0.y + 0.25 * p1.y))
                next.add(Point2D(0.25 * p0.x + 0.75 * p1.x, 0.25 * p0.y + 0.75 * p1.y))
            }
            current = if (next.size > 160) {
                val step = next.size.toDouble() / 120.0
                List(120) { i -> next[(i * step).toInt().coerceIn(0, next.lastIndex)] }
            } else {
                next
            }
        }
        return current
    }

    /** Andrew's monotone chain 2D convex hull in O(N log N). */
    fun convexHull(points: List<Point2D>): List<Point2D> {
        if (points.size <= 3) return points
        val sorted = points.sortedWith(compareBy<Point2D> { it.x }.thenBy { it.y })
        val lower = ArrayList<Point2D>()
        for (p in sorted) {
            while (lower.size >= 2 && cross2D(lower[lower.size - 2], lower[lower.size - 1], p) <= 0.0) {
                lower.removeAt(lower.size - 1)
            }
            lower.add(p)
        }
        val upper = ArrayList<Point2D>()
        for (i in sorted.indices.reversed()) {
            val p = sorted[i]
            while (upper.size >= 2 && cross2D(upper[upper.size - 2], upper[upper.size - 1], p) <= 0.0) {
                upper.removeAt(upper.size - 1)
            }
            upper.add(p)
        }
        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        return lower + upper
    }

    /**
     * Computes the exact Minimum-Area Oriented Bounding Box (OBB) of a convex hull.
     * Tests every hull edge orientation (rotating calipers principle) to guarantee global minimum area.
     */
    fun minimumAreaBoundingBox(hull: List<Point2D>): OrientedBox? {
        if (hull.size < 3) return null
        var bestArea = Double.POSITIVE_INFINITY
        var bestBox: OrientedBox? = null

        val n = hull.size
        for (i in 0 until n) {
            val p1 = hull[i]
            val p2 = hull[(i + 1) % n]
            val dx = p2.x - p1.x
            val dy = p2.y - p1.y
            val len = hypot(dx, dy)
            if (len < 1e-6) continue

            val ux = dx / len
            val uy = dy / len
            val vx = -uy
            val vy = ux

            var minU = Double.POSITIVE_INFINITY
            var maxU = Double.NEGATIVE_INFINITY
            var minV = Double.POSITIVE_INFINITY
            var maxV = Double.NEGATIVE_INFINITY

            for (p in hull) {
                val pu = p.x * ux + p.y * uy
                val pv = p.x * vx + p.y * vy
                if (pu < minU) minU = pu
                if (pu > maxU) maxU = pu
                if (pv < minV) minV = pv
                if (pv > maxV) maxV = pv
            }

            val spanU = maxU - minU
            val spanV = maxV - minV
            val area = spanU * spanV
            if (area < bestArea) {
                bestArea = area
                val c0 = Point2D(minU * ux + minV * vx, minU * uy + minV * vy)
                val c1 = Point2D(maxU * ux + minV * vx, maxU * uy + minV * vy)
                val c2 = Point2D(maxU * ux + maxV * vx, maxU * uy + maxV * vy)
                val c3 = Point2D(minU * ux + maxV * vx, minU * uy + maxV * vy)
                val cx = (c0.x + c2.x) * 0.5
                val cy = (c0.y + c2.y) * 0.5

                val major: Double
                val minor: Double
                val angle: Double
                if (spanU >= spanV) {
                    major = spanU
                    minor = spanV
                    angle = atan2(uy, ux)
                } else {
                    major = spanV
                    minor = spanU
                    angle = atan2(vy, vx)
                }

                bestBox = OrientedBox(
                    corners = orderQuadClockwise(listOf(c0, c1, c2, c3)),
                    center = Point2D(cx, cy),
                    width = major,
                    height = minor,
                    angleRad = angle
                )
            }
        }
        return bestBox
    }

    /**
     * Kasa algebraic least-squares circle fit on boundary points.
     * Minimizes sum((x-cx)^2 + (y-cy)^2 - R^2)^2 via a centered 3x3 normal system for numerical stability.
     */
    fun fitCircleKasa(pts: List<Point2D>): CircleFit? {
        val n = pts.size
        if (n < 5) return null

        var meanX = 0.0
        var meanY = 0.0
        for (p in pts) {
            meanX += p.x
            meanY += p.y
        }
        meanX /= n
        meanY /= n

        var suu = 0.0
        var suv = 0.0
        var svv = 0.0
        var suuu = 0.0
        var svvv = 0.0
        var suvv = 0.0
        var svuu = 0.0

        for (p in pts) {
            val u = p.x - meanX
            val v = p.y - meanY
            val uu = u * u
            val vv = v * v
            suu += uu
            svv += vv
            suv += u * v
            suuu += uu * u
            svvv += vv * v
            suvv += u * vv
            svuu += v * uu
        }

        val det = suu * svv - suv * suv
        if (abs(det) < 1e-6) return null

        val rhs1 = 0.5 * (suuu + suvv)
        val rhs2 = 0.5 * (svvv + svuu)
        val uc = (rhs1 * svv - rhs2 * suv) / det
        val vc = (suu * rhs2 - suv * rhs1) / det

        val cx = meanX + uc
        val cy = meanY + vc
        val rSq = uc * uc + vc * vc + (suu + svv) / n
        if (rSq <= 1.0) return null
        val radius = sqrt(rSq)

        // Compute normalized radial RMS residual
        var errSq = 0.0
        for (p in pts) {
            val d = hypot(p.x - cx, p.y - cy) - radius
            errSq += d * d
        }
        val rms = sqrt(errSq / n)
        return CircleFit(
            center = Point2D(cx, cy),
            radius = radius,
            normalizedRmsError = rms / radius.coerceAtLeast(1.0)
        )
    }

    /**
     * Exact Green's-theorem interior-moment ellipse fit on a closed polygon contour.
     * Computes exact area-weighted centroid and second central moments (mu20, mu02, mu11),
     * recovering semiMajor = 2*sqrt(lambda1) and semiMinor = 2*sqrt(lambda2) with zero
     * arc-length sampling bias across any ellipse eccentricity.
     */
    fun fitEllipseMoments(pts: List<Point2D>, areaPx2: Double): EllipseFit? {
        val n = pts.size
        if (n < 6 || areaPx2 < 10.0) return null

        // 1. Exact area-weighted centroid via Green's theorem
        var signedArea2 = 0.0
        var cxSum = 0.0
        var cySum = 0.0
        for (i in 0 until n) {
            val p0 = pts[i]
            val p1 = pts[(i + 1) % n]
            val cr = p0.x * p1.y - p1.x * p0.y
            signedArea2 += cr
            cxSum += (p0.x + p1.x) * cr
            cySum += (p0.y + p1.y) * cr
        }
        if (abs(signedArea2) < 1e-3) return null
        val signedArea = 0.5 * signedArea2
        val cx = cxSum / (3.0 * signedArea2)
        val cy = cySum / (3.0 * signedArea2)

        // 2. Exact interior second central moments via Green's theorem
        var m20 = 0.0
        var m02 = 0.0
        var m11 = 0.0
        for (i in 0 until n) {
            val x0 = pts[i].x - cx
            val y0 = pts[i].y - cy
            val x1 = pts[(i + 1) % n].x - cx
            val y1 = pts[(i + 1) % n].y - cy
            val cr = x0 * y1 - x1 * y0
            m20 += (x0 * x0 + x0 * x1 + x1 * x1) * cr
            m02 += (y0 * y0 + y0 * y1 + y1 * y1) * cr
            m11 += (2.0 * x0 * y0 + x0 * y1 + x1 * y0 + 2.0 * x1 * y1) * cr
        }
        val mu20 = m20 / (12.0 * signedArea)
        val mu02 = m02 / (12.0 * signedArea)
        val mu11 = m11 / (24.0 * signedArea)

        val trace = mu20 + mu02
        val diff = mu20 - mu02
        val disc = sqrt((diff * diff * 0.25 + mu11 * mu11).coerceAtLeast(0.0))
        val lambda1 = (trace * 0.5 + disc).coerceAtLeast(1e-6)
        val lambda2 = (trace * 0.5 - disc).coerceAtLeast(1e-6)

        // For an ellipse of semi-axes (a, b): E_area[u^2] = a^2 / 4, E_area[v^2] = b^2 / 4
        val a = 2.0 * sqrt(lambda1)
        val b = 2.0 * sqrt(lambda2)
        if (a < 2.0 || b < 2.0) return null

        val angle = 0.5 * atan2(2.0 * mu11, diff)
        val cosA = cos(angle)
        val sinA = sin(angle)

        // Normalized radial error: for an exact ellipse, (u/a)^2 + (v/b)^2 == 1
        var errSq = 0.0
        for (p in pts) {
            val dx = p.x - cx
            val dy = p.y - cy
            val u = dx * cosA + dy * sinA
            val v = -dx * sinA + dy * cosA
            val radial = sqrt((u / a) * (u / a) + (v / b) * (v / b))
            val err = radial - 1.0
            errSq += err * err
        }
        val normErr = sqrt(errSq / n)

        return EllipseFit(
            center = Point2D(cx, cy),
            semiMajor = max(a, b),
            semiMinor = min(a, b),
            angleRad = angle,
            normalizedError = normErr
        )
    }

    /** Ramer-Douglas-Peucker simplification on a closed polygon. */
    fun ramerDouglasPeuckerClosed(pts: List<Point2D>, epsilon: Double): List<Point2D> {
        if (pts.size <= 4) return pts
        // Find pair of vertices farthest apart to split closed loop cleanly
        var idxA = 0
        var idxB = pts.size / 2
        var maxDist = -1.0
        for (i in pts.indices) {
            for (j in i + 1 until pts.size) {
                val d = hypot(pts[j].x - pts[i].x, pts[j].y - pts[i].y)
                if (d > maxDist) {
                    maxDist = d
                    idxA = i
                    idxB = j
                }
            }
        }
        val chain1 = pts.subList(idxA, idxB + 1)
        val chain2 = pts.subList(idxB, pts.size) + pts.subList(0, idxA + 1)

        val sim1 = rdpOpen(chain1, epsilon)
        val sim2 = rdpOpen(chain2, epsilon)
        val combined = sim1.dropLast(1) + sim2.dropLast(1)

        // Merge collinear wrap-around corners if needed
        return pruneCollinear(combined, epsilon * 0.6)
    }

    private fun rdpOpen(pts: List<Point2D>, epsilon: Double): List<Point2D> {
        if (pts.size <= 2) return pts
        val start = pts.first()
        val end = pts.last()
        var maxDist = -1.0
        var index = 0
        for (i in 1 until pts.size - 1) {
            val d = pointToSegmentDistance(pts[i], start, end)
            if (d > maxDist) {
                maxDist = d
                index = i
            }
        }
        return if (maxDist > epsilon) {
            val left = rdpOpen(pts.subList(0, index + 1), epsilon)
            val right = rdpOpen(pts.subList(index, pts.size), epsilon)
            left.dropLast(1) + right
        } else {
            listOf(start, end)
        }
    }

    private fun pruneCollinear(pts: List<Point2D>, tol: Double): List<Point2D> {
        if (pts.size <= 3) return pts
        val out = ArrayList<Point2D>(pts.size)
        val n = pts.size
        for (i in 0 until n) {
            val prev = pts[(i - 1 + n) % n]
            val curr = pts[i]
            val next = pts[(i + 1) % n]
            if (pointToSegmentDistance(curr, prev, next) > tol) {
                out.add(curr)
            }
        }
        return if (out.size >= 3) out else pts
    }

    private fun isConvexQuadWithReasonableAngles(quad: List<Point2D>): Boolean {
        if (quad.size != 4) return false
        var pos = 0
        var neg = 0
        for (i in 0 until 4) {
            val a = quad[i]
            val b = quad[(i + 1) % 4]
            val c = quad[(i + 2) % 4]
            val cr = cross2D(a, b, c)
            if (cr > 0) pos++ else if (cr < 0) neg++
            val v1x = a.x - b.x; val v1y = a.y - b.y
            val v2x = c.x - b.x; val v2y = c.y - b.y
            val l1 = hypot(v1x, v1y); val l2 = hypot(v2x, v2y)
            if (l1 < 5.0 || l2 < 5.0) return false
            val cosTheta = ((v1x * v2x + v1y * v2y) / (l1 * l2)).coerceIn(-1.0, 1.0)
            // Corner angle must be between 40° and 140° (allows perspective foreshortening of rectangles)
            if (abs(cosTheta) > 0.77) return false
        }
        return pos == 4 || neg == 4
    }

    fun orderQuadClockwise(corners: List<Point2D>): List<Point2D> {
        if (corners.size != 4) return corners
        val cx = corners.map { it.x }.average()
        val cy = corners.map { it.y }.average()
        val sorted = corners.sortedBy { atan2(it.y - cy, it.x - cx) }
        // Rotate list so top-left (min x+y) is index 0
        val tlIdx = sorted.indices.minByOrNull { sorted[it].x + sorted[it].y } ?: 0
        return List(4) { i -> sorted[(tlIdx + i) % 4] }
    }

    fun polygonArea(pts: List<Point2D>): Double {
        if (pts.size < 3) return 0.0
        var sum = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            sum += a.x * b.y - b.x * a.y
        }
        return 0.5 * abs(sum)
    }

    fun polygonPerimeter(pts: List<Point2D>, closed: Boolean = true): Double {
        if (pts.size < 2) return 0.0
        var total = 0.0
        for (i in 0 until pts.size - 1) {
            total += hypot(pts[i + 1].x - pts[i].x, pts[i + 1].y - pts[i].y)
        }
        if (closed && pts.size >= 3) {
            total += hypot(pts.first().x - pts.last().x, pts.first().y - pts.last().y)
        }
        return total
    }

    private fun cross2D(o: Point2D, a: Point2D, b: Point2D): Double {
        return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)
    }

    private fun pointToSegmentDistance(p: Point2D, a: Point2D, b: Point2D): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-9) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0.0, 1.0)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }
}
