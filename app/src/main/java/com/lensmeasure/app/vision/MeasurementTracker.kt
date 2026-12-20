package com.lensmeasure.app.vision

import com.lensmeasure.app.math.Point2D
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class RawAutoDetection(
    val mlTrackingId: Int?,
    val label: String,
    val labelConfidence: Float,
    val shape: FittedShape,
    val metrics: AutoMetricDimensions?,
    val bboxLeft: Double,
    val bboxTop: Double,
    val bboxRight: Double,
    val bboxBottom: Double
)

data class TrackedAutoObject(
    val trackId: Int,
    val mlTrackingId: Int?,
    val label: String,
    val labelConfidence: Float,
    val shape: FittedShape,
    val metrics: AutoMetricDimensions?,
    val bboxLeft: Double,
    val bboxTop: Double,
    val bboxRight: Double,
    val bboxBottom: Double,
    val stableFrames: Int,
    val missedFrames: Int
) {
    val center: Point2D
        get() = Point2D((bboxLeft + bboxRight) * 0.5, (bboxTop + bboxBottom) * 0.5)
}

/**
 * Temporal IoU + ID tracker with Exponential Moving Average (EMA) dimension smoothing.
 * Keeps live automatic camera measurements calm and jitter-free across frames.
 */
class MeasurementTracker(
    private val emaAlpha: Double = 0.28,
    private val maxMissedFrames: Int = 2
) {
    private var nextTrackId = 1
    private val tracks = mutableListOf<TrackedAutoObject>()

    fun clear() {
        tracks.clear()
    }

    fun update(detections: List<RawAutoDetection>): List<TrackedAutoObject> {
        val matchedTrackIds = HashSet<Int>()
        val updatedTracks = mutableListOf<TrackedAutoObject>()

        for (det in detections) {
            val existing = findBestMatch(det, matchedTrackIds)
            if (existing != null) {
                matchedTrackIds.add(existing.trackId)
                val smoothedMetrics = smoothMetrics(existing.metrics, det.metrics)
                val bestLabel = if (det.labelConfidence >= existing.labelConfidence - 0.08f || existing.label.startsWith("Shape")) {
                    det.label
                } else {
                    existing.label
                }
                updatedTracks.add(
                    TrackedAutoObject(
                        trackId = existing.trackId,
                        mlTrackingId = det.mlTrackingId ?: existing.mlTrackingId,
                        label = bestLabel,
                        labelConfidence = max(det.labelConfidence, existing.labelConfidence * 0.92f),
                        shape = det.shape,
                        metrics = smoothedMetrics,
                        bboxLeft = lerp(existing.bboxLeft, det.bboxLeft, 0.45),
                        bboxTop = lerp(existing.bboxTop, det.bboxTop, 0.45),
                        bboxRight = lerp(existing.bboxRight, det.bboxRight, 0.45),
                        bboxBottom = lerp(existing.bboxBottom, det.bboxBottom, 0.45),
                        stableFrames = existing.stableFrames + 1,
                        missedFrames = 0
                    )
                )
            } else {
                updatedTracks.add(
                    TrackedAutoObject(
                        trackId = nextTrackId++,
                        mlTrackingId = det.mlTrackingId,
                        label = det.label,
                        labelConfidence = det.labelConfidence,
                        shape = det.shape,
                        metrics = det.metrics,
                        bboxLeft = det.bboxLeft,
                        bboxTop = det.bboxTop,
                        bboxRight = det.bboxRight,
                        bboxBottom = det.bboxBottom,
                        stableFrames = 1,
                        missedFrames = 0
                    )
                )
            }
        }

        // Retain briefly occluded tracks so labels don't blink out on a single dropped frame
        for (old in tracks) {
            if (old.trackId !in matchedTrackIds && old.missedFrames < maxMissedFrames) {
                updatedTracks.add(old.copy(missedFrames = old.missedFrames + 1))
            }
        }

        tracks.clear()
        tracks.addAll(updatedTracks)
        return tracks.toList()
    }

    private fun findBestMatch(det: RawAutoDetection, alreadyMatched: Set<Int>): TrackedAutoObject? {
        if (det.mlTrackingId != null) {
            tracks.firstOrNull { it.trackId !in alreadyMatched && it.mlTrackingId == det.mlTrackingId }
                ?.let { return it }
        }

        var bestScore = 0.25
        var best: TrackedAutoObject? = null
        val dCx = (det.bboxLeft + det.bboxRight) * 0.5
        val dCy = (det.bboxTop + det.bboxBottom) * 0.5
        val dDiag = hypot(det.bboxRight - det.bboxLeft, det.bboxBottom - det.bboxTop).coerceAtLeast(20.0)

        for (t in tracks) {
            if (t.trackId in alreadyMatched) continue
            val iou = computeIoU(
                t.bboxLeft, t.bboxTop, t.bboxRight, t.bboxBottom,
                det.bboxLeft, det.bboxTop, det.bboxRight, det.bboxBottom
            )
            val dist = hypot(t.center.x - dCx, t.center.y - dCy)
            val prox = (1.0 - dist / (dDiag * 0.75)).coerceIn(0.0, 1.0)
            val score = iou * 0.7 + prox * 0.3
            if (score > bestScore) {
                bestScore = score
                best = t
            }
        }
        return best
    }

    private fun smoothMetrics(prev: AutoMetricDimensions?, curr: AutoMetricDimensions?): AutoMetricDimensions? {
        if (curr == null) return prev
        if (prev == null) return curr
        val a = emaAlpha
        return AutoMetricDimensions(
            widthMeters = lerp(prev.widthMeters, curr.widthMeters, a),
            heightMeters = lerp(prev.heightMeters, curr.heightMeters, a),
            diameterMeters = if (curr.diameterMeters != null && prev.diameterMeters != null) {
                lerp(prev.diameterMeters, curr.diameterMeters, a)
            } else {
                curr.diameterMeters
            },
            perimeterMeters = lerp(prev.perimeterMeters, curr.perimeterMeters, a),
            areaSqMeters = lerp(prev.areaSqMeters, curr.areaSqMeters, a),
            scaleSource = curr.scaleSource
        )
    }

    private fun lerp(a: Double, b: Double, t: Double): Double = a + (b - a) * t

    private fun computeIoU(
        l1: Double, t1: Double, r1: Double, b1: Double,
        l2: Double, t2: Double, r2: Double, b2: Double
    ): Double {
        val il = max(l1, l2)
        val it = max(t1, t2)
        val ir = min(r1, r2)
        val ib = min(b1, b2)
        val iw = (ir - il).coerceAtLeast(0.0)
        val ih = (ib - it).coerceAtLeast(0.0)
        val inter = iw * ih
        val a1 = ((r1 - l1) * (b1 - t1)).coerceAtLeast(0.0)
        val a2 = ((r2 - l2) * (b2 - t2)).coerceAtLeast(0.0)
        val union = a1 + a2 - inter
        return if (union > 1e-6) inter / union else 0.0
    }
}
