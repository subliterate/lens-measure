package com.lensmeasure.app.vision

import com.lensmeasure.app.math.Point2D
import com.lensmeasure.app.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

class SeededObjectSegmenterTest {

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    private fun makeClutteredDesk(): RgbImage {
        val w = 220
        val h = 220
        val pixels = IntArray(w * h)
        // Warm textured wood-grain background with subtle horizontal streaks & lighting gradient
        for (y in 0 until h) {
            val streak = ((sin(y * 0.45) * 6.0) + (y * 0.06)).toInt()
            for (x in 0 until w) {
                val shade = (x * 0.05).toInt()
                pixels[y * w + x] = rgb(165 + streak - shade, 138 + streak - shade, 108 + streak - shade)
            }
        }
        val img = RgbImage(w, h, pixels)

        // Object 1: Rotated red book (72 x 44 px, rotated 18 deg) at (66, 72) with white label text inside!
        val rad1 = Math.toRadians(18.0)
        val c1 = cos(rad1); val s1 = sin(rad1)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = x - 66.0; val dy = y - 72.0
                val lx = dx * c1 + dy * s1
                val ly = -dx * s1 + dy * c1
                if (kotlin.math.abs(lx) <= 36.0 && kotlin.math.abs(ly) <= 22.0) {
                    // Add a white printed label rectangle right inside the book cover (hole-filling test!)
                    if (kotlin.math.abs(lx) <= 10.0 && kotlin.math.abs(ly) <= 5.0) {
                        img.set(x, y, rgb(245, 245, 245))
                    } else {
                        val grad = (lx * 0.25).toInt()
                        img.set(x, y, rgb(185 + grad, 45, 48))
                    }
                }
            }
        }

        // Object 2: Smooth shaded blue circular coaster/mug (r = 28 px) at (162, 68) with bright specular glare dot
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = x - 162.0; val dy = y - 68.0
                val d = hypot(dx, dy)
                if (d <= 28.0) {
                    if (hypot(dx + 7.0, dy + 7.0) <= 4.0) {
                        img.set(x, y, rgb(240, 248, 255)) // Specular highlight
                    } else {
                        val shade = (-dx * 0.65).toInt() // Curved-surface lighting gradient
                        img.set(x, y, rgb(32 + shade / 2, 102 + shade, 196 + shade))
                    }
                }
            }
        }

        // Object 3: Rotated green oval dish (a = 44, b = 22, angle = -25 deg) at (115, 162)
        val rad3 = Math.toRadians(-25.0)
        val c3 = cos(rad3); val s3 = sin(rad3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = x - 115.0; val dy = y - 162.0
                val u = dx * c3 + dy * s3
                val v = -dx * s3 + dy * c3
                if ((u * u) / (44.0 * 44.0) + (v * v) / (22.0 * 22.0) <= 1.0) {
                    img.set(x, y, rgb(42, 152, 86))
                }
            }
        }

        return img
    }

    @Test
    fun tapOnClutteredDesk_isolatesEachObjectIndependentlyAndAccurately() {
        val desk = makeClutteredDesk()

        // 1. Tap on the red rotated book (avoiding the center label, e.g. at (50, 72))
        val bookSeg = SeededObjectSegmenter.segmentAtSeed(desk, seedX = 50, seedY = 72)
        assertNotNull("Book should segment cleanly", bookSeg)
        assertEquals(DetectedShapeKind.RECTANGLE, bookSeg!!.shape.kind)
        assertEquals(72.0, bookSeg.shape.obb.width, 5.0)
        assertEquals(44.0, bookSeg.shape.obb.height, 5.0)
        assertTrue("Should stay focused on book, not leak into desk", bookSeg.bboxRight < 120.0)

        // 2. Tap on the shaded blue circular coaster/mug at (166, 70)
        val mugSeg = SeededObjectSegmenter.segmentAtSeed(desk, seedX = 166, seedY = 70)
        assertNotNull("Blue circle should segment cleanly", mugSeg)
        assertEquals(DetectedShapeKind.CIRCLE, mugSeg!!.shape.kind)
        assertNotNull(mugSeg.shape.circleFit)
        assertEquals(28.0, mugSeg.shape.circleFit!!.radius, 3.0)
        assertTrue("Should isolate only the blue circle", mugSeg.bboxLeft > 120.0)

        // 3. Tap on the rotated green oval dish at (115, 162)
        val ovalSeg = SeededObjectSegmenter.segmentAtSeed(desk, seedX = 115, seedY = 162)
        assertNotNull("Green oval should segment cleanly", ovalSeg)
        assertEquals(DetectedShapeKind.ELLIPSE, ovalSeg!!.shape.kind)
        assertNotNull(ovalSeg.shape.ellipseFit)
        assertEquals(44.0, ovalSeg.shape.ellipseFit!!.semiMajor, 4.5)
        assertEquals(22.0, ovalSeg.shape.ellipseFit!!.semiMinor, 4.0)
    }

    @Test
    fun tapOnIsoluminantRedSquareOnGreenDesk_separatesByColorChroma() {
        // Red (220, 65, 65) has Y = 111.3; Green (55, 148, 65) has Y = 110.8 (virtually IDENTICAL grayscale!)
        val w = 180
        val h = 180
        val pixels = IntArray(w * h) { rgb(55, 148, 65) }
        val img = RgbImage(w, h, pixels)
        for (y in 60..120) {
            for (x in 50..130) {
                img.set(x, y, rgb(220, 65, 65))
            }
        }

        val seg = SeededObjectSegmenter.segmentAtSeed(img, seedX = 90, seedY = 90)
        assertNotNull("Isoluminant colored object must segment cleanly via YCbCr chroma", seg)
        assertEquals(DetectedShapeKind.RECTANGLE, seg!!.shape.kind)
        assertEquals(80.0, seg.shape.obb.width, 4.0)
        assertEquals(60.0, seg.shape.obb.height, 4.0)
    }

    @Test
    fun rayPlane3DOutline_roundTripsExactScreenCoordinates() {
        val w = 1080
        val h = 1920
        val f = (1.0 / tan(Math.toRadians(60.0) / 2.0)).toFloat()
        val nf = (1.0 / (0.05 - 50.0)).toFloat()
        val proj = floatArrayOf(
            (f / (w.toDouble() / h)).toFloat(), 0f, 0f, 0f,
            0f, f, 0f, 0f,
            0f, 0f, ((50.0 + 0.05) * nf).toFloat(), -1f,
            0f, 0f, (2.0 * 50.0 * 0.05 * nf).toFloat(), 0f
        )
        val eye = Vec3(0f, 0.8f, 0.8f)
        val fwd = (Vec3(0f, 0f, 0f) - eye).normalized()
        val right = fwd.cross(Vec3(0f, 1f, 0f)).normalized()
        val up = right.cross(fwd)
        val view = floatArrayOf(
            right.x, up.x, -fwd.x, 0f,
            right.y, up.y, -fwd.y, 0f,
            right.z, up.z, -fwd.z, 0f,
            -right.dot(eye), -up.dot(eye), fwd.dot(eye), 1f
        )
        val vp = FloatArray(16)
        for (c in 0 until 4) for (r in 0 until 4) {
            var sum = 0f
            for (k in 0 until 4) sum += proj[k * 4 + r] * view[c * 4 + k]
            vp[c * 4 + r] = sum
        }
        val invVp = RayPlaneMath.invertMatrix4x4(vp)!!

        val orig2d = listOf(
            Point2D(360.0, 820.0),
            Point2D(720.0, 820.0),
            Point2D(740.0, 1140.0),
            Point2D(340.0, 1140.0)
        )
        val world3d = RayPlaneMath.unprojectOutlineToPlane3D(
            orig2d, w, h, invVp, Vec3(0f, 0f, 0f), Vec3(0f, 1f, 0f)
        )
        assertNotNull(world3d)
        assertEquals(4, world3d!!.size)

        for (i in orig2d.indices) {
            val reProj = RayPlaneMath.projectWorldToScreen(world3d[i], vp, w, h)
            assertNotNull(reProj)
            assertEquals(orig2d[i].x, reProj!!.x, 0.25)
            assertEquals(orig2d[i].y, reProj.y, 0.25)
        }
    }
}
