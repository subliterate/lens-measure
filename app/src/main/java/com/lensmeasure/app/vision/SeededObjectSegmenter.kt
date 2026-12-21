package com.lensmeasure.app.vision

import com.lensmeasure.app.math.Point2D
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Compact ARGB color image container for pure-Kotlin real-time computer vision.
 */
class RgbImage(
    val width: Int,
    val height: Int,
    val argb: IntArray
) {
    init {
        require(width > 0 && height > 0) { "Invalid RgbImage dimensions: ${width}x${height}" }
        require(argb.size == width * height) { "Buffer size ${argb.size} != ${width * height}" }
    }

    fun get(x: Int, y: Int): Int = argb[y * width + x]

    fun set(x: Int, y: Int, color: Int) {
        argb[y * width + x] = color
    }

    fun toGrayImage(): GrayImage {
        val out = IntArray(width * height)
        for (i in argb.indices) {
            val c = argb[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            out[i] = (77 * r + 150 * g + 29 * b) shr 8
        }
        return GrayImage(width, height, out)
    }
}

data class SeededSegmentationResult(
    val shape: FittedShape,
    val pixelCount: Int,
    val bboxLeft: Double,
    val bboxTop: Double,
    val bboxRight: Double,
    val bboxBottom: Double,
    val usedSensitivity: Float
)

/**
 * Tap-Seeded Perceptual Color + Multi-Channel Edge-Stopped Object Segmenter.
 *
 * Designed specifically for real-world cluttered desks, shadows, reflections, and curved
 * or straight-edged objects:
 * 1) Converts RGB -> shadow-tolerant YCbCr perceptual space (weighting chroma > luma).
 * 2) Computes multi-channel RGB Sobel edges (detects color boundaries even at equal brightness!).
 * 3) Samples an edge-filtered seed patch around the user's tap (seedX, seedY).
 * 4) Grows outward using dual criteria (seed color match + smooth gradient continuation for curved
 *    surfaces), stopped cleanly by strong color edges.
 * 5) Automatically tightens if region leaks into background (>65% of frame), fills interior
 *    holes (logos, text, specular highlights), traces outer boundary, and fits straight/curved shape.
 */
object SeededObjectSegmenter {

    fun segmentAtSeed(
        rgb: RgbImage,
        seedX: Int,
        seedY: Int,
        sensitivity: Float = 1.0f
    ): SeededSegmentationResult? {
        val w = rgb.width
        val h = rgb.height
        if (w < 20 || h < 20) return null

        val sx = seedX.coerceIn(2, w - 3)
        val sy = seedY.coerceIn(2, h - 3)
        val n = w * h

        // 1. Convert RGB -> Y, Cb, Cr + smooth 3x3 luminance/chroma slightly for noise immunity
        val yArr = FloatArray(n)
        val cbArr = FloatArray(n)
        val crArr = FloatArray(n)
        val rArr = IntArray(n)
        val gArr = IntArray(n)
        val bArr = IntArray(n)

        for (i in 0 until n) {
            val c = rgb.argb[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            rArr[i] = r
            gArr[i] = g
            bArr[i] = b
            yArr[i] = 0.299f * r + 0.587f * g + 0.114f * b
            cbArr[i] = 128f - 0.168736f * r - 0.331264f * g + 0.5f * b
            crArr[i] = 128f + 0.5f * r - 0.418688f * g - 0.081312f * b
        }

        // 2. Multi-channel RGB Sobel edge magnitude (catches isoluminant color boundaries!)
        val edgeMag = FloatArray(n)
        var edgeSum = 0.0
        var edgeCount = 0
        for (y in 1 until h - 1) {
            val rM = (y - 1) * w
            val r0 = y * w
            val rP = (y + 1) * w
            for (x in 1 until w - 1) {
                val eR = sobelAt(rArr, rM, r0, rP, x)
                val eG = sobelAt(gArr, rM, r0, rP, x)
                val eB = sobelAt(bArr, rM, r0, rP, x)
                val e = max(eR, max(eG, eB)).toFloat()
                edgeMag[r0 + x] = e
                if (e > 6f) {
                    edgeSum += e
                    edgeCount++
                }
            }
        }
        val meanEdge = if (edgeCount > 0) (edgeSum / edgeCount).toFloat() else 28f

        // 3. Try requested sensitivity; if it leaks into the background (>62% frame), auto-tighten!
        val attempts = floatArrayOf(sensitivity, sensitivity * 0.68f, sensitivity * 0.45f)
        for (sens in attempts) {
            val clampedSens = sens.coerceIn(0.30f, 2.2f)
            val mask = runRegionGrow(w, h, sx, sy, yArr, cbArr, crArr, edgeMag, meanEdge, clampedSens)
                ?: continue

            val count = mask.count { it }
            val frac = count.toDouble() / n.toDouble()
            if (frac > 0.62) {
                // Leaked into background; retry tighter
                continue
            }
            if (frac < 0.004 || count < 45) {
                // Too small to be a clean object
                continue
            }

            // 4. Fill interior holes (text on book, logo on mug, specular highlight on curved plate)
            val filled = fillInteriorHoles(mask, w, h)
            val smoothedMask = morphClose(filled, w, h)
            val finalCount = smoothedMask.count { it }
            if (finalCount < 45 || finalCount.toDouble() / n.toDouble() > 0.68) continue

            val boundary = ContourExtractor.traceOuterBoundary(smoothedMask, w, h)
            val fitted = ShapeFitter.fit(boundary) ?: continue

            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            for (p in fitted.contour) {
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
            }

            return SeededSegmentationResult(
                shape = fitted,
                pixelCount = finalCount,
                bboxLeft = minX,
                bboxTop = minY,
                bboxRight = maxX,
                bboxBottom = maxY,
                usedSensitivity = clampedSens
            )
        }

        // 5. Fallback for busy/textured multi-colored objects: edge-enclosed local window around seed
        return fallbackEdgeWindowSegment(rgb, sx, sy)
    }

    private fun runRegionGrow(
        w: Int,
        h: Int,
        sx: Int,
        sy: Int,
        yArr: FloatArray,
        cbArr: FloatArray,
        crArr: FloatArray,
        edgeMag: FloatArray,
        meanEdge: Float,
        sensitivity: Float
    ): BooleanArray? {
        val n = w * h

        // Sample 7x7 interior seed patch (preferring low-edge pixels so tapping near an edge still samples interior)
        val patchY = ArrayList<Float>(49)
        val patchCb = ArrayList<Float>(49)
        val patchCr = ArrayList<Float>(49)
        val patchEdgeLimit = meanEdge * 1.15f

        for (dy in -3..3) {
            val py = (sy + dy).coerceIn(1, h - 2)
            for (dx in -3..3) {
                val px = (sx + dx).coerceIn(1, w - 2)
                val idx = py * w + px
                if (edgeMag[idx] <= patchEdgeLimit) {
                    patchY.add(yArr[idx])
                    patchCb.add(cbArr[idx])
                    patchCr.add(crArr[idx])
                }
            }
        }
        if (patchY.size < 5) {
            for (dy in -2..2) {
                val py = (sy + dy).coerceIn(1, h - 2)
                for (dx in -2..2) {
                    val px = (sx + dx).coerceIn(1, w - 2)
                    val idx = py * w + px
                    patchY.add(yArr[idx])
                    patchCb.add(cbArr[idx])
                    patchCr.add(crArr[idx])
                }
            }
        }

        patchY.sort(); patchCb.sort(); patchCr.sort()
        val seedY = patchY[patchY.size / 2]
        val seedCb = patchCb[patchCb.size / 2]
        val seedCr = patchCr[patchCr.size / 2]

        // Measure natural color variance inside the seed patch (textured wood/fabric gets wider tolerance)
        var distSqSum = 0f
        for (i in patchY.indices) {
            val d = colorDist(patchY[i], patchCb[i], patchCr[i], seedY, seedCb, seedCr)
            distSqSum += d * d
        }
        val localSigma = sqrt(distSqSum / patchY.size.coerceAtLeast(1))

        val colorThresh = ((20f + 2.2f * localSigma) * sensitivity).coerceIn(16f, 88f)
        val gradThresh = (colorThresh * 1.42f).coerceAtMost(105f)
        val stepThresh = (colorThresh * 0.42f).coerceIn(8f, 32f)
        val edgeBarrier = (meanEdge * (1.05f + 0.45f * sensitivity)).coerceIn(22f, 115f)

        val visited = BooleanArray(n)
        val mask = BooleanArray(n)
        val queue = IntArray(n)
        var head = 0
        var tail = 0

        val startIdx = sy * w + sx
        visited[startIdx] = true
        mask[startIdx] = true
        queue[tail++] = startIdx

        val maxAllowedPixels = (n * 0.66).toInt()

        while (head < tail) {
            val cur = queue[head++]
            val cx = cur % w
            val cy = cur / w
            val curY = yArr[cur]
            val curCb = cbArr[cur]
            val curCr = crArr[cur]

            // 4-connected growth keeps edges crisp and prevents diagonal leaking through 1px borders
            for (dir in 0 until 4) {
                val nx = when (dir) { 0 -> cx - 1; 1 -> cx + 1; else -> cx }
                val ny = when (dir) { 2 -> cy - 1; 3 -> cy + 1; else -> cy }
                if (nx <= 0 || nx >= w - 1 || ny <= 0 || ny >= h - 1) continue
                val nIdx = ny * w + nx
                if (visited[nIdx]) continue

                val nEdge = edgeMag[nIdx]
                if (nEdge >= edgeBarrier) {
                    visited[nIdx] = true
                    continue
                }

                val nyv = yArr[nIdx]
                val ncb = cbArr[nIdx]
                val ncr = crArr[nIdx]

                val dSeed = colorDist(nyv, ncb, ncr, seedY, seedCb, seedCr)
                val accept = if (dSeed <= colorThresh) {
                    true
                } else if (dSeed <= gradThresh && nEdge < edgeBarrier * 0.72f) {
                    // Smooth lighting transition across curved surfaces (mugs, bowls, bottles)
                    colorDist(nyv, ncb, ncr, curY, curCb, curCr) <= stepThresh
                } else {
                    false
                }

                if (accept) {
                    visited[nIdx] = true
                    mask[nIdx] = true
                    queue[tail++] = nIdx
                    if (tail > maxAllowedPixels) {
                        return mask // Signals background leak so caller retries tighter
                    }
                }
            }
        }
        return mask
    }

    /**
     * Shadow-tolerant perceptual distance in YCbCr space.
     * Weights chromaticity (Cb, Cr) stronger than luminance (Y) so soft shadows on an object
     * don't break segmentation, while distinct colors separate cleanly.
     */
    private fun colorDist(y1: Float, cb1: Float, cr1: Float, y2: Float, cb2: Float, cr2: Float): Float {
        val dy = y1 - y2
        val dcb = cb1 - cb2
        val dcr = cr1 - cr2
        return sqrt(0.55f * dy * dy + 2.2f * dcb * dcb + 2.2f * dcr * dcr)
    }

    private fun sobelAt(ch: IntArray, rM: Int, r0: Int, rP: Int, x: Int): Int {
        val gx = -ch[rM + x - 1] + ch[rM + x + 1] -
            2 * ch[r0 + x - 1] + 2 * ch[r0 + x + 1] -
            ch[rP + x - 1] + ch[rP + x + 1]
        val gy = -ch[rM + x - 1] - 2 * ch[rM + x] - ch[rM + x + 1] +
            ch[rP + x - 1] + 2 * ch[rP + x] + ch[rP + x + 1]
        return (abs(gx) + abs(gy)) shr 2
    }

    /**
     * Fills any interior holes inside [mask] (such as printed text, labels, logos, or specular glare)
     * by flood-filling background pixels from the image border and inverting.
     */
    private fun fillInteriorHoles(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val n = w * h
        val outside = BooleanArray(n)
        val queue = IntArray(n)
        var head = 0
        var tail = 0

        fun enqueueIfBg(idx: Int) {
            if (!mask[idx] && !outside[idx]) {
                outside[idx] = true
                queue[tail++] = idx
            }
        }

        for (x in 0 until w) {
            enqueueIfBg(x)
            enqueueIfBg((h - 1) * w + x)
        }
        for (y in 1 until h - 1) {
            enqueueIfBg(y * w)
            enqueueIfBg(y * w + (w - 1))
        }

        while (head < tail) {
            val cur = queue[head++]
            val cx = cur % w
            val cy = cur / w
            if (cx > 0) enqueueIfBg(cur - 1)
            if (cx < w - 1) enqueueIfBg(cur + 1)
            if (cy > 0) enqueueIfBg(cur - w)
            if (cy < h - 1) enqueueIfBg(cur + w)
        }

        return BooleanArray(n) { i -> !outside[i] }
    }

    private fun fallbackEdgeWindowSegment(rgb: RgbImage, sx: Int, sy: Int): SeededSegmentationResult? {
        val gray = rgb.toGrayImage()
        val halfW = (rgb.width * 0.28).toInt().coerceAtLeast(24)
        val halfH = (rgb.height * 0.28).toInt().coerceAtLeast(24)
        val x0 = (sx - halfW).coerceIn(0, rgb.width - 16)
        val y0 = (sy - halfH).coerceIn(0, rgb.height - 16)
        val x1 = (sx + halfW).coerceIn(x0 + 16, rgb.width)
        val y1 = (sy + halfH).coerceIn(y0 + 16, rgb.height)

        val roi = gray.crop(x0, y0, x1, y1)
        val raw = ContourExtractor.extractPrimaryContourInRoi(roi) ?: return null
        val shifted = raw.map { Point2D(it.x + x0, it.y + y0) }
        val fitted = ShapeFitter.fit(shifted) ?: return null

        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for (p in fitted.contour) {
            minX = min(minX, p.x); minY = min(minY, p.y)
            maxX = max(maxX, p.x); maxY = max(maxY, p.y)
        }
        return SeededSegmentationResult(
            shape = fitted,
            pixelCount = fitted.areaPx2.toInt(),
            bboxLeft = minX,
            bboxTop = minY,
            bboxRight = maxX,
            bboxBottom = maxY,
            usedSensitivity = 1.0f
        )
    }

    private fun morphClose(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val dil = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            val rM = (y - 1) * w; val r0 = y * w; val rP = (y + 1) * w
            for (x in 1 until w - 1) {
                dil[r0 + x] = mask[rM + x] || mask[r0 + x - 1] || mask[r0 + x] || mask[r0 + x + 1] || mask[rP + x]
            }
        }
        val out = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            val rM = (y - 1) * w; val r0 = y * w; val rP = (y + 1) * w
            for (x in 1 until w - 1) {
                out[r0 + x] = dil[rM + x] && dil[r0 + x - 1] && dil[r0 + x] && dil[r0 + x + 1] && dil[rP + x]
            }
        }
        return out
    }
}
