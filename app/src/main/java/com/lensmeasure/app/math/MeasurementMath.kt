package com.lensmeasure.app.math

import kotlin.math.abs

object MeasurementMath {

    fun distance3D(a: Vec3, b: Vec3): Float = (b - a).length()

    fun polylineLength3D(points: List<Vec3>, closed: Boolean = false): Float {
        if (points.size < 2) return 0f
        var total = 0f
        for (i in 0 until points.size - 1) {
            total += distance3D(points[i], points[i + 1])
        }
        if (closed && points.size >= 3) {
            total += distance3D(points.last(), points.first())
        }
        return total
    }

    /**
     * Projects the camera center ray onto the vertical axis passing through [basePoint].
     * Enables accurate AR height measurement even when the top of an object has no tracked surface.
     *
     * @param rayOrigin Camera world position.
     * @param rayDir Camera forward direction (will be normalized).
     * @param basePoint Anchored base point in world coordinates.
     * @return Closest point on vertical axis through [basePoint], or null if geometry is degenerate.
     */
    fun projectRayOntoVerticalAxis(
        rayOrigin: Vec3,
        rayDir: Vec3,
        basePoint: Vec3
    ): Vec3? {
        val v = rayDir.normalized()
        if (v.length() < 0.5f) return null

        val u = Vec3(0f, 1f, 0f)
        val w0 = basePoint - rayOrigin
        val b = u.dot(v) // v.y
        val d = u.dot(w0) // w0.y
        val e = v.dot(w0)

        val denom = 1f - b * b
        if (denom < 1e-4f) return null // Looking straight up/down parallel to axis

        val t = (b * e - d) / denom
        val s = (e - b * d) / denom

        // Intersection must be in front of camera
        if (s <= 0.05f) return null

        return Vec3(basePoint.x, basePoint.y + t, basePoint.z)
    }

    /**
     * Computes planar polygon area in 3D space (m^2) using centroid-shifted cross-product summation.
     * Works for horizontal, vertical, or arbitrary tilted planes.
     */
    fun polygonArea3D(points: List<Vec3>): Float {
        if (points.size < 3) return 0f
        var cx = 0f
        var cy = 0f
        var cz = 0f
        for (p in points) {
            cx += p.x
            cy += p.y
            cz += p.z
        }
        val inv = 1f / points.size
        val centroid = Vec3(cx * inv, cy * inv, cz * inv)

        var sumX = 0f
        var sumY = 0f
        var sumZ = 0f
        for (i in points.indices) {
            val a = points[i] - centroid
            val b = points[(i + 1) % points.size] - centroid
            val c = a.cross(b)
            sumX += c.x
            sumY += c.y
            sumZ += c.z
        }
        return 0.5f * Vec3(sumX, sumY, sumZ).length()
    }

    fun verticalHeight(base: Vec3, top: Vec3): Float = abs(top.y - base.y)
}
