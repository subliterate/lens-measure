package com.lensmeasure.app.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.sqrt

class MeasurementMathTest {

    @Test
    fun distance3D_returnsExactEuclideanDistance() {
        val a = Vec3(1f, 2f, 3f)
        val b = Vec3(4f, 6f, 3f)
        assertEquals(5.0f, MeasurementMath.distance3D(a, b), 1e-5f)
    }

    @Test
    fun polylineLength3D_openAndClosed() {
        val pts = listOf(
            Vec3(0f, 0f, 0f),
            Vec3(3f, 0f, 0f),
            Vec3(3f, 0f, 4f)
        )
        assertEquals(7f, MeasurementMath.polylineLength3D(pts, closed = false), 1e-5f)
        assertEquals(12f, MeasurementMath.polylineLength3D(pts, closed = true), 1e-5f)
    }

    @Test
    fun projectRayOntoVerticalAxis_hitsExpectedHeight() {
        // Camera at (0, 1.5, 2) looking toward (0, 2.5, 0) -> ray should cross x=0, z=0 at y=2.5
        val cam = Vec3(0f, 1.5f, 2f)
        val target = Vec3(0f, 2.5f, 0f)
        val dir = (target - cam).normalized()
        val base = Vec3(0f, 0f, 0f)

        val projected = MeasurementMath.projectRayOntoVerticalAxis(cam, dir, base)
        assertNotNull(projected)
        assertEquals(0f, projected!!.x, 1e-4f)
        assertEquals(2.5f, projected.y, 1e-4f)
        assertEquals(0f, projected.z, 1e-4f)
    }

    @Test
    fun projectRayOntoVerticalAxis_rejectsPointBehindCamera() {
        val cam = Vec3(0f, 1.5f, 2f)
        val dir = Vec3(0f, 0f, 1f) // pointing away from origin
        val base = Vec3(0f, 0f, 0f)
        assertNull(MeasurementMath.projectRayOntoVerticalAxis(cam, dir, base))
    }

    @Test
    fun polygonArea3D_worksOnHorizontalAndTiltedPlanes() {
        // 2m x 3m horizontal rectangle at y = -1.2m
        val horiz = listOf(
            Vec3(10f, -1.2f, 5f),
            Vec3(12f, -1.2f, 5f),
            Vec3(12f, -1.2f, 8f),
            Vec3(10f, -1.2f, 8f)
        )
        assertEquals(6.0f, MeasurementMath.polygonArea3D(horiz), 1e-4f)

        // 45-degree tilted square with side sqrt(2) -> area = 2.0 m^2
        val tilted = listOf(
            Vec3(0f, 0f, 0f),
            Vec3(sqrt(2f), 0f, 0f),
            Vec3(sqrt(2f), 1f, 1f),
            Vec3(0f, 1f, 1f)
        )
        assertEquals(2.0f, MeasurementMath.polygonArea3D(tilted), 1e-4f)
    }
}
