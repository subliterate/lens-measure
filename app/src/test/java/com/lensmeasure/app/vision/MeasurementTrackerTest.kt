package com.lensmeasure.app.vision

import com.lensmeasure.app.math.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasurementTrackerTest {

    private fun dummyShape(cx: Double, cy: Double, w: Double, h: Double): FittedShape {
        val corners = listOf(
            Point2D(cx - w / 2, cy - h / 2),
            Point2D(cx + w / 2, cy - h / 2),
            Point2D(cx + w / 2, cy + h / 2),
            Point2D(cx - w / 2, cy + h / 2)
        )
        return FittedShape(
            kind = DetectedShapeKind.RECTANGLE,
            contour = corners,
            quadCorners = corners,
            obb = OrientedBox(corners, Point2D(cx, cy), w, h, 0.0),
            circleFit = null,
            ellipseFit = null,
            areaPx2 = w * h,
            perimeterPx = 2 * (w + h),
            circularity = 0.78,
            rectangularity = 1.0,
            fitConfidence = 0.9
        )
    }

    @Test
    fun tracker_smoothsDimensionsWithEmaAndRetainsBrieflyOccludedTracks() {
        val tracker = MeasurementTracker(emaAlpha = 0.30, maxMissedFrames = 2)

        val d1 = RawAutoDetection(
            mlTrackingId = 7,
            label = "Book",
            labelConfidence = 0.85f,
            shape = dummyShape(200.0, 200.0, 120.0, 80.0),
            metrics = AutoMetricDimensions(0.20, 0.14, null, 0.68, 0.028, "AR Plane"),
            bboxLeft = 140.0, bboxTop = 160.0, bboxRight = 260.0, bboxBottom = 240.0
        )
        val t1 = tracker.update(listOf(d1))
        assertEquals(1, t1.size)
        val id = t1[0].trackId
        assertEquals(0.20, t1[0].metrics!!.widthMeters, 1e-6)

        // Frame 2: noisy spike to 0.25m should be smoothed (0.20 + 0.3*(0.25-0.20) = 0.215m)
        val d2 = d1.copy(
            metrics = AutoMetricDimensions(0.25, 0.14, null, 0.78, 0.035, "AR Plane")
        )
        val t2 = tracker.update(listOf(d2))
        assertEquals(1, t2.size)
        assertEquals(id, t2[0].trackId)
        assertEquals(0.215, t2[0].metrics!!.widthMeters, 1e-5)
        assertEquals(2, t2[0].stableFrames)

        // Frame 3: single missed frame should retain track so overlay doesn't flicker
        val t3 = tracker.update(emptyList())
        assertEquals(1, t3.size)
        assertEquals(1, t3[0].missedFrames)

        // After exceeding maxMissedFrames, track expires cleanly
        tracker.update(emptyList())
        val t5 = tracker.update(emptyList())
        assertTrue(t5.isEmpty())
    }
}
