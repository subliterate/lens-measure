package com.lensmeasure.app.vision

import com.lensmeasure.app.math.Point2D
import com.lensmeasure.app.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

class RayPlaneMathTest {

    private fun buildPerspective(fovYDeg: Double, aspect: Double, near: Double, far: Double): FloatArray {
        val f = (1.0 / tan(Math.toRadians(fovYDeg) / 2.0)).toFloat()
        val nf = (1.0 / (near - far)).toFloat()
        return floatArrayOf(
            (f / aspect).toFloat(), 0f, 0f, 0f,
            0f, f, 0f, 0f,
            0f, 0f, ((far + near) * nf).toFloat(), -1f,
            0f, 0f, (2.0 * far * near * nf).toFloat(), 0f
        )
    }

    private fun buildLookAt(eye: Vec3, center: Vec3, up: Vec3): FloatArray {
        val f = (center - eye).normalized()
        val s = f.cross(up.normalized()).normalized()
        val u = s.cross(f)
        return floatArrayOf(
            s.x, u.x, -f.x, 0f,
            s.y, u.y, -f.y, 0f,
            s.z, u.z, -f.z, 0f,
            -s.dot(eye), -u.dot(eye), f.dot(eye), 1f
        )
    }

    private fun mulMat4(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (c in 0 until 4) {
            for (r in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) sum += a[k * 4 + r] * b[c * 4 + k]
                out[c * 4 + r] = sum
            }
        }
        return out
    }

    private fun projectWorldToScreen(vp: FloatArray, p: Vec3, w: Int, h: Int): Point2D {
        val clip = RayPlaneMath.mulMat4Vec4(vp, p.x, p.y, p.z, 1f)
        val ndcX = clip[0] / clip[3]
        val ndcY = clip[1] / clip[3]
        return Point2D(
            ((ndcX + 1.0) * 0.5) * w,
            ((1.0 - ndcY) * 0.5) * h
        )
    }

    @Test
    fun invertMatrix4x4_recoversIdentityAndUnprojects3DObjectsOnObliqueTable() {
        val viewportW = 1080
        val viewportH = 1920
        val proj = buildPerspective(60.0, viewportW.toDouble() / viewportH, 0.05, 50.0)
        // Camera looking down at a 45-degree oblique angle onto tabletop plane y = 0
        val view = buildLookAt(Vec3(0f, 0.7f, 0.7f), Vec3(0f, 0f, 0f), Vec3(0f, 1f, 0f))
        val vp = mulMat4(proj, view)
        val invVp = RayPlaneMath.invertMatrix4x4(vp)
        assertNotNull(invVp)

        // Verify M * M^-1 == Identity
        val ident = mulMat4(vp, invVp!!)
        for (r in 0 until 4) {
            for (c in 0 until 4) {
                val expected = if (r == c) 1f else 0f
                assertEquals(expected, ident[c * 4 + r], 1e-4f)
            }
        }

        // 1) Project a 0.20m x 0.12m book lying flat on y=0 into 2D screen space
        val book3d = listOf(
            Vec3(-0.10f, 0f, -0.06f),
            Vec3(0.10f, 0f, -0.06f),
            Vec3(0.10f, 0f, 0.06f),
            Vec3(-0.10f, 0f, 0.06f)
        )
        val book2d = book3d.map { projectWorldToScreen(vp, it, viewportW, viewportH) }
        val bookObb = ShapeFitter.minimumAreaBoundingBox(book2d)!!
        val bookShape = FittedShape(
            kind = DetectedShapeKind.RECTANGLE,
            contour = book2d,
            quadCorners = book2d,
            obb = bookObb,
            circleFit = null,
            ellipseFit = null,
            areaPx2 = ShapeFitter.polygonArea(book2d),
            perimeterPx = ShapeFitter.polygonPerimeter(book2d),
            circularity = 0.75,
            rectangularity = 0.99,
            fitConfidence = 0.95
        )

        val measuredBook = RayPlaneMath.measureShapeOnPlane3D(
            bookShape, viewportW, viewportH, invVp,
            planePoint = Vec3(0f, 0f, 0f),
            planeNormal = Vec3(0f, 1f, 0f)
        )
        assertNotNull(measuredBook)
        assertEquals(0.20, measuredBook!!.widthMeters, 1e-3)
        assertEquals(0.12, measuredBook.heightMeters, 1e-3)
        assertEquals(0.024, measuredBook.areaSqMeters, 1e-4)

        // 2) Project a 0.16m diameter circular plate lying flat on y=0 (looks like an ellipse in 2D!)
        val plate2d = List(36) { i ->
            val t = 2.0 * Math.PI * i / 36.0
            val p3 = Vec3((0.08 * cos(t)).toFloat(), 0f, (0.08 * sin(t)).toFloat())
            projectWorldToScreen(vp, p3, viewportW, viewportH)
        }
        val plateShape = ShapeFitter.fit(plate2d)!!
        val measuredPlate = RayPlaneMath.measureShapeOnPlane3D(
            plateShape, viewportW, viewportH, invVp,
            planePoint = Vec3(0f, 0f, 0f),
            planeNormal = Vec3(0f, 1f, 0f)
        )
        assertNotNull(measuredPlate)
        assertNotNull("Oblique plate un-warped on 3D plane should resolve as a circle!", measuredPlate!!.diameterMeters)
        assertEquals(0.16, measuredPlate.diameterMeters!!, 0.005)
    }

    @Test
    fun pinholeMetersPerPixel_matchesExactOpticalFormula() {
        // 1.0m distance, 5.0mm focal length, 5.0mm sensor width, 1000px image width -> 1.0m / 1000px = 1mm/px
        val mpp = RayPlaneMath.pinholeMetersPerPixel(
            distanceMeters = 1.0,
            focalLengthMm = 5.0,
            sensorSpanMm = 5.0,
            imageSpanPx = 1000
        )
        assertEquals(0.001, mpp, 1e-9)
    }
}
