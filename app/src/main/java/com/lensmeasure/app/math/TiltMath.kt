package com.lensmeasure.app.math

import kotlin.math.abs
import kotlin.math.tan

/**
 * Trigonometric distance & height estimation using camera pitch angles and known camera height.
 *
 * Angle convention:
 * - pitchRad == 0.0: camera pointing horizontally at the horizon.
 * - pitchRad < 0.0: camera tilted DOWN toward the ground (e.g., -30° = -0.5236 rad).
 * - pitchRad > 0.0: camera tilted UP toward the sky (e.g., +25° = +0.4363 rad).
 */
object TiltMath {

    private val MIN_DOWN_ANGLE_RAD = Math.toRadians(1.0)
    private val MAX_ANGLE_RAD = Math.toRadians(86.0)

    /**
     * Computes horizontal ground distance from camera to the base of an object sitting on the ground.
     * Requires the camera to be tilted downward (pitchRad < -1°).
     */
    fun computeGroundDistanceMeters(
        cameraHeightMeters: Double,
        basePitchRad: Double
    ): Double? {
        if (cameraHeightMeters <= 0.05) return null
        val depression = -basePitchRad
        if (depression < MIN_DOWN_ANGLE_RAD || depression > MAX_ANGLE_RAD) return null
        val dist = cameraHeightMeters / tan(depression)
        return if (dist.isFinite() && dist > 0.0 && dist < 500.0) dist else null
    }

    /**
     * Computes vertical height of an object given its horizontal distance [groundDistanceMeters]
     * and the pitch angle [topPitchRad] while aiming at the object's top.
     */
    fun computeObjectHeightMeters(
        cameraHeightMeters: Double,
        groundDistanceMeters: Double,
        topPitchRad: Double
    ): Double? {
        if (cameraHeightMeters <= 0.05 || groundDistanceMeters <= 0.05) return null
        if (abs(topPitchRad) > MAX_ANGLE_RAD) return null
        val height = cameraHeightMeters + groundDistanceMeters * tan(topPitchRad)
        return if (height.isFinite() && height >= 0.0 && height < 500.0) height else null
    }
}
