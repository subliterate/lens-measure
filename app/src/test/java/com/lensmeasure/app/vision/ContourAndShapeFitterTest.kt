package com.lensmeasure.app.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class ContourAndShapeFitterTest {

    private fun blankImage(w: Int, h: Int, bg: Int = 220): GrayImage =
        GrayImage(w, h, IntArray(w * h) { bg })

    private fun drawRotatedRect(
        img: GrayImage,
        cx: Double,
        cy: Double,
        rectW: Double,
        rectH: Double,
        angleDeg: Double,
        fg: Int = 35
    ) {
        val rad = Math.toRadians(angleDeg)
        val ca = cos(rad)
        val sa = sin(rad)
        val hw = rectW / 2.0
        val hh = rectH / 2.0
        for (y in 0 until img.height) {
            for (x in 0 until img.width) {
                val dx = x - cx
                val dy = y - cy
                val lx = dx * ca + dy * sa
                val ly = -dx * sa + dy * ca
                if (kotlin.math.abs(lx) <= hw && kotlin.math.abs(ly) <= hh) {
                    img.set(x, y, fg)
                }
            }
        }
    }

    private fun drawCircle(img: GrayImage, cx: Double, cy: Double, r: Double, fg: Int = 40) {
        for (y in 0 until img.height) {
            for (x in 0 until img.width) {
                if (hypot(x - cx, y - cy) <= r) {
                    img.set(x, y, fg)
                }
            }
        }
    }

    private fun drawRotatedEllipse(
        img: GrayImage,
        cx: Double,
        cy: Double,
        a: Double,
        b: Double,
        angleDeg: Double,
        fg: Int = 40
    ) {
        val rad = Math.toRadians(angleDeg)
        val ca = cos(rad)
        val sa = sin(rad)
        for (y in 0 until img.height) {
            for (x in 0 until img.width) {
                val dx = x - cx
                val dy = y - cy
                val u = dx * ca + dy * sa
                val v = -dx * sa + dy * ca
                if ((u * u) / (a * a) + (v * v) / (b * b) <= 1.0) {
                    img.set(x, y, fg)
                }
            }
        }
    }

    @Test
    fun detectsRotatedRectangleAndRecoversExactDimensions() {
        val img = blankImage(220, 220)
        drawRotatedRect(img, cx = 110.0, cy = 110.0, rectW = 92.0, rectH = 54.0, angleDeg = 28.0)

        val shapes = ContourExtractor.extractCandidateShapes(img, maxShapes = 3)
        assertTrue("Expected at least one shape", shapes.isNotEmpty())

        val s = shapes.first()
        assertEquals(DetectedShapeKind.RECTANGLE, s.kind)
        assertEquals(92.0, s.obb.width, 4.5)
        assertEquals(54.0, s.obb.height, 4.5)
    }

    @Test
    fun detectsSmoothCircleAndRecoversRadius() {
        val img = blankImage(220, 220)
        drawCircle(img, cx = 110.0, cy = 110.0, r = 44.0)

        val shapes = ContourExtractor.extractCandidateShapes(img, maxShapes = 3)
        assertTrue("Expected circle shape", shapes.isNotEmpty())

        val s = shapes.first()
        assertEquals(DetectedShapeKind.CIRCLE, s.kind)
        assertNotNull(s.circleFit)
        assertEquals(44.0, s.circleFit!!.radius, 2.5)
        assertEquals(Math.PI * 44.0 * 44.0, s.areaPx2, 450.0)
    }

    @Test
    fun detectsRotatedSmoothEllipseAndRecoversMajorMinorAxes() {
        val img = blankImage(220, 220)
        drawRotatedEllipse(img, cx = 110.0, cy = 110.0, a = 60.0, b = 30.0, angleDeg = 35.0)

        val shapes = ContourExtractor.extractCandidateShapes(img, maxShapes = 3)
        assertTrue("Expected ellipse shape", shapes.isNotEmpty())

        val s = shapes.first()
        assertEquals(DetectedShapeKind.ELLIPSE, s.kind)
        assertNotNull(s.ellipseFit)
        assertEquals(60.0, s.ellipseFit!!.semiMajor, 4.0)
        assertEquals(30.0, s.ellipseFit!!.semiMinor, 4.0)
    }

    @Test
    fun detectsSmoothFreeformCurvedSilhouette() {
        // Draw a smooth bean/peanut-like non-convex organic curve (two overlapping circles)
        val img = blankImage(220, 220)
        drawCircle(img, cx = 82.0, cy = 110.0, r = 34.0, fg = 35)
        drawCircle(img, cx = 132.0, cy = 110.0, r = 34.0, fg = 35)
        drawCircle(img, cx = 107.0, cy = 104.0, r = 20.0, fg = 35)

        val shapes = ContourExtractor.extractCandidateShapes(img, maxShapes = 3)
        assertTrue("Expected curved freeform shape", shapes.isNotEmpty())
        val s = shapes.first()
        assertEquals(DetectedShapeKind.CURVED_FREEFORM, s.kind)
        assertTrue("Area should be substantial", s.areaPx2 > 4500.0)
        assertTrue("Perimeter should be positive", s.perimeterPx > 250.0)
    }

    @Test
    fun findBestReferenceQuad_picksCreditCardOverCircle() {
        val img = blankImage(240, 220)
        // Credit card aspect ~1.586 (85.6 x 54.0)
        drawRotatedRect(img, cx = 75.0, cy = 110.0, rectW = 86.0, rectH = 54.0, angleDeg = -8.0, fg = 30)
        // Circular coin next to it
        drawCircle(img, cx = 180.0, cy = 110.0, r = 28.0, fg = 30)

        val quad = ContourExtractor.findBestReferenceQuad(img, targetAspectRatio = 85.6 / 53.98)
        assertNotNull("Should locate credit card quad", quad)
        val avgX = quad!!.map { it.x }.average()
        assertTrue("Quad center X ($avgX) should be on the credit card (~75), not the coin (~180)", avgX < 120.0)
    }
}
