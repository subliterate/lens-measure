package com.lensmeasure.app.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TiltMathTest {

    @Test
    fun computeGroundDistance_45DegDownEqualsCameraHeight() {
        val d = TiltMath.computeGroundDistanceMeters(1.50, Math.toRadians(-45.0))
        assertNotNull(d)
        assertEquals(1.50, d!!, 1e-5)
    }

    @Test
    fun computeGroundDistance_rejectsUpwardTilt() {
        assertNull(TiltMath.computeGroundDistanceMeters(1.50, Math.toRadians(10.0)))
    }

    @Test
    fun computeObjectHeight_handlesAboveAndBelowHorizon() {
        // Standing 5m away, camera at 1.5m:
        // Aiming +45 deg up -> top is 1.5 + 5*1 = 6.5m tall
        val tall = TiltMath.computeObjectHeightMeters(1.5, 5.0, Math.toRadians(45.0))
        assertNotNull(tall)
        assertEquals(6.5, tall!!, 1e-5)

        // Aiming at 0 deg (horizon) -> top is at camera height 1.5m
        val eyeLevel = TiltMath.computeObjectHeightMeters(1.5, 5.0, 0.0)
        assertEquals(1.5, eyeLevel!!, 1e-5)

        // Aiming below horizon (-tan^-1(0.5/5)) -> top is 1.0m tall
        val shortAngle = -kotlin.math.atan(0.5 / 5.0)
        val shortObj = TiltMath.computeObjectHeightMeters(1.5, 5.0, shortAngle)
        assertEquals(1.0, shortObj!!, 1e-5)
    }
}
