package com.lensmeasure.app.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class HomographySolverTest {

    @Test
    fun solveFromRect_recoversExactMetricUnderPerspectiveDistortion() {
        // Synthetic camera projection of a flat Z=0 plane viewed from an oblique 3D angle!
        // Credit card corners in metric mm: (0,0), (85.6,0), (85.6,53.98), (0,53.98)
        // Project via synthetic projective matrix P: (X, Y) -> (u, v)
        fun project(xMm: Double, yMm: Double): Point2D {
            val w = 0.0012 * xMm + 0.0025 * yMm + 1.0
            val u = (4.2 * xMm - 0.6 * yMm + 210.0) / w
            val v = (0.3 * xMm + 3.9 * yMm + 180.0) / w
            return Point2D(u, v)
        }

        val cardW = 85.60
        val cardH = 53.98
        val cardImgCorners = listOf(
            project(0.0, 0.0),
            project(cardW, 0.0),
            project(cardW, cardH),
            project(0.0, cardH)
        )

        val cal = HomographySolver.solveFromRect(cardImgCorners, cardW, cardH)
        assertNotNull(cal)

        // Now measure a completely separate 120mm x 75mm object placed elsewhere on the SAME plane!
        val objA = project(110.0, 20.0)
        val objB = project(230.0, 20.0)
        val objC = project(230.0, 95.0)
        val objD = project(110.0, 95.0)

        val measuredW = cal!!.distanceMm(objA, objB)!!
        val measuredH = cal.distanceMm(objB, objC)!!
        val measuredArea = cal.polygonAreaMm2(listOf(objA, objB, objC, objD))!!

        assertEquals(120.0, measuredW, 1e-4)
        assertEquals(75.0, measuredH, 1e-4)
        assertEquals(120.0 * 75.0, measuredArea, 1e-2)
    }

    @Test
    fun fromTwoPoints_computesIsotropicScale() {
        val cal = HomographySolver.fromTwoPoints(Point2D(100.0, 100.0), Point2D(200.0, 100.0), 25.0)
        assertNotNull(cal)
        val dist = cal!!.distanceMm(Point2D(0.0, 0.0), Point2D(0.0, 400.0))!!
        assertEquals(100.0, dist, 1e-6)
    }
}
