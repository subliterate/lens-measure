package com.lensmeasure.app.vision

import com.lensmeasure.app.math.Point2D
import kotlin.math.abs

/**
 * Pure-Kotlin contour extraction & object segmentation engine.
 *
 * Extracts clean closed silhouettes for both:
 * 1) Focused ROI segmentation (e.g. inside an ML Kit detected object bounding box), using
 *    border-ring background modeling + Otsu contrast thresholding + morphological closing.
 * 2) Full-frame automatic object/reference scanning, combining foreground blob segmentation
 *    and Sobel edge-cluster boundary extraction.
 */
object ContourExtractor {

    /**
     * Extracts the primary foreground object contour inside a cropped ROI [gray].
     * Estimates background luminance from the ROI's outer border ring, segments the contrasting
     * object interior, applies morphological closing, and traces its outer boundary.
     */
    fun extractPrimaryContourInRoi(gray: GrayImage): List<Point2D>? {
        val w = gray.width
        val h = gray.height
        if (w < 12 || h < 12) return null

        val blurred = gray.gaussianBlur3x3()

        // 1. Estimate border background median luminance
        val borderSamples = ArrayList<Int>(2 * (w + h))
        for (x in 0 until w) {
            borderSamples.add(blurred.get(x, 0))
            borderSamples.add(blurred.get(x, h - 1))
        }
        for (y in 1 until h - 1) {
            borderSamples.add(blurred.get(0, y))
            borderSamples.add(blurred.get(w - 1, y))
        }
        borderSamples.sort()
        val bgMedian = borderSamples[borderSamples.size / 2]

        // 2. Build absolute contrast image from background median
        val diff = IntArray(w * h)
        for (i in diff.indices) {
            diff[i] = abs(blurred.data[i] - bgMedian)
        }
        val diffImg = GrayImage(w, h, diff)
        val thresh = diffImg.otsuThreshold().coerceIn(14, 95)

        val mask = BooleanArray(w * h) { diff[it] >= thresh }
        val cleaned = morphClose(mask, w, h)

        // Pick largest connected component touching the central 60% of the ROI
        val bestBlob = findBestCentralComponent(cleaned, w, h, minAreaFraction = 0.04, maxAreaFraction = 0.94)
        if (bestBlob != null) {
            val traced = traceOuterBoundary(bestBlob, w, h)
            if (traced.size >= 8) return traced
        }

        // Fallback: Sobel edge contour inside ROI (handles objects whose average brightness matches background!)
        val edges = blurred.sobelMagnitude()
        val edgeThresh = edges.otsuThreshold().coerceIn(16, 90)
        val edgeMask = BooleanArray(w * h) { edges.data[it] >= edgeThresh }
        val dilatedEdges = dilate3x3(edgeMask, w, h)
        val edgePoints = ArrayList<Point2D>()
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                if (dilatedEdges[row + x]) {
                    edgePoints.add(Point2D(x.toDouble(), y.toDouble()))
                }
            }
        }
        if (edgePoints.size < 16) return null
        val hull = ShapeFitter.convexHull(edgePoints)
        return if (hull.size >= 4) hull else null
    }

    /**
     * Scans a full image for prominent geometric & curved objects without needing ML Kit boxes.
     * Useful both as standalone auto-detector and for auto-locating reference cards / coins!
     */
    fun extractCandidateShapes(gray: GrayImage, maxShapes: Int = 6): List<FittedShape> {
        val w = gray.width
        val h = gray.height
        if (w < 24 || h < 24) return emptyList()

        val blurred = gray.gaussianBlur3x3()
        val results = ArrayList<FittedShape>()

        // Strategy 1: Global contrast against image border background (excellent for objects on table/desk/floor)
        val border = ArrayList<Int>(2 * (w + h))
        for (x in 0 until w step 2) {
            border.add(blurred.get(x, 1))
            border.add(blurred.get(x, h - 2))
        }
        for (y in 1 until h - 1 step 2) {
            border.add(blurred.get(1, y))
            border.add(blurred.get(w - 2, y))
        }
        border.sort()
        val bg = border[border.size / 2]

        val diff = IntArray(w * h) { abs(blurred.data[it] - bg) }
        val diffThresh = GrayImage(w, h, diff).otsuThreshold().coerceIn(18, 95)
        val fgMask = morphOpen(morphClose(BooleanArray(w * h) { diff[it] >= diffThresh }, w, h), w, h)

        val components = extractConnectedComponents(
            fgMask, w, h,
            minPixels = (w * h * 0.012).toInt().coerceAtLeast(80),
            maxPixels = (w * h * 0.78).toInt()
        )
        for (comp in components.take(maxShapes * 2)) {
            val boundary = traceOuterBoundary(comp, w, h)
            val fitted = ShapeFitter.fit(boundary)
            if (fitted != null && fitted.areaPx2 >= w * h * 0.01) {
                results.add(fitted)
            }
        }

        // Strategy 2: If fewer than 2 shapes found, also scan Sobel edge-enclosed clusters
        if (results.size < 2) {
            val edges = blurred.sobelMagnitude()
            val edgeThresh = edges.otsuThreshold().coerceIn(22, 100)
            val edgeMask = dilate3x3(BooleanArray(w * h) { edges.data[it] >= edgeThresh }, w, h)
            val edgeComps = extractConnectedComponents(
                edgeMask, w, h,
                minPixels = (w * h * 0.008).toInt().coerceAtLeast(60),
                maxPixels = (w * h * 0.65).toInt()
            )
            for (comp in edgeComps.take(maxShapes)) {
                val boundary = traceOuterBoundary(comp, w, h)
                val fitted = ShapeFitter.fit(boundary)
                if (fitted != null && fitted.areaPx2 >= w * h * 0.015) {
                    val isDuplicate = results.any { existing ->
                        val dx = existing.obb.center.x - fitted.obb.center.x
                        val dy = existing.obb.center.y - fitted.obb.center.y
                        dx * dx + dy * dy < (w * 0.08) * (w * 0.08)
                    }
                    if (!isDuplicate) results.add(fitted)
                }
            }
        }

        return results
            .sortedByDescending { it.areaPx2 * it.fitConfidence }
            .take(maxShapes)
    }

    /**
     * Auto-locates a rectangular reference object (e.g. Credit Card 1.586:1, A4 1.414:1)
     * in the given grayscale image by matching aspect ratio and rectangularity.
     */
    fun findBestReferenceQuad(
        gray: GrayImage,
        targetAspectRatio: Double // major / minor >= 1.0
    ): List<Point2D>? {
        val shapes = extractCandidateShapes(gray, maxShapes = 8)
        val normTarget = if (targetAspectRatio >= 1.0) targetAspectRatio else 1.0 / targetAspectRatio

        var bestScore = Double.NEGATIVE_INFINITY
        var bestQuad: List<Point2D>? = null

        for (s in shapes) {
            if (s.kind != DetectedShapeKind.RECTANGLE && s.rectangularity < 0.72) continue
            val aspect = s.obb.width / s.obb.height.coerceAtLeast(1e-6)
            val ratioErr = abs(aspect - normTarget) / normTarget
            // Allow up to 35% aspect distortion due to camera perspective tilt
            if (ratioErr > 0.35) continue
            val score = s.rectangularity * 2.0 - ratioErr * 2.5
            if (score > bestScore) {
                bestScore = score
                bestQuad = s.quadCorners
            }
        }
        return bestQuad
    }

    /**
     * Traces the ordered outer boundary of a binary component using Moore-Neighbor tracing.
     */
    fun traceOuterBoundary(componentMask: BooleanArray, w: Int, h: Int): List<Point2D> {
        // Find top-most, left-most foreground pixel
        var startX = -1
        var startY = -1
        outer@ for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (componentMask[row + x]) {
                    startX = x
                    startY = y
                    break@outer
                }
            }
        }
        if (startX < 0) return emptyList()

        // 8-neighbor clockwise offsets starting from West (-1, 0)
        val dx = intArrayOf(-1, -1, 0, 1, 1, 1, 0, -1)
        val dy = intArrayOf(0, -1, -1, -1, 0, 1, 1, 1)

        val boundary = ArrayList<Point2D>()
        var cx = startX
        var cy = startY
        var backDir = 0 // Entered from West (guaranteed background)

        val maxSteps = (w + h) * 6
        var steps = 0

        do {
            boundary.add(Point2D(cx.toDouble(), cy.toDouble()))
            var foundNext = false
            val startSearch = (backDir + 1) and 7
            for (k in 0 until 8) {
                val dir = (startSearch + k) and 7
                val nx = cx + dx[dir]
                val ny = cy + dy[dir]
                if (nx in 0 until w && ny in 0 until h && componentMask[ny * w + nx]) {
                    cx = nx
                    cy = ny
                    // New backtrack direction is opposite of entry direction
                    backDir = (dir + 4) and 7
                    foundNext = true
                    break
                }
            }
            if (!foundNext) break
            steps++
        } while ((cx != startX || cy != startY) && steps < maxSteps)

        return boundary
    }

    private fun extractConnectedComponents(
        mask: BooleanArray,
        w: Int,
        h: Int,
        minPixels: Int,
        maxPixels: Int
    ): List<BooleanArray> {
        val visited = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val candidates = ArrayList<Pair<Int, IntArray>>()

        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val idx = y * w + x
                if (!mask[idx] || visited[idx]) continue

                var head = 0
                var tail = 0
                queue[tail++] = idx
                visited[idx] = true

                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % w
                    val cy = cur / w

                    if (cx > 0) {
                        val n = cur - 1
                        if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                    }
                    if (cx < w - 1) {
                        val n = cur + 1
                        if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                    }
                    if (cy > 0) {
                        val n = cur - w
                        if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                    }
                    if (cy < h - 1) {
                        val n = cur + w
                        if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                    }
                }

                if (tail in minPixels..maxPixels) {
                    candidates.add(tail to queue.copyOf(tail))
                }
            }
        }

        return candidates
            .sortedByDescending { it.first }
            .take(10)
            .map { (_, pixels) ->
                val compMask = BooleanArray(w * h)
                for (p in pixels) compMask[p] = true
                compMask
            }
    }

    private fun findBestCentralComponent(
        mask: BooleanArray,
        w: Int,
        h: Int,
        minAreaFraction: Double,
        maxAreaFraction: Double
    ): BooleanArray? {
        val total = w * h
        val comps = extractConnectedComponents(
            mask, w, h,
            minPixels = (total * minAreaFraction).toInt().coerceAtLeast(25),
            maxPixels = (total * maxAreaFraction).toInt()
        )
        if (comps.isEmpty()) return null

        val cxTarget = w / 2.0
        val cyTarget = h / 2.0
        // Score by size weighted by proximity to ROI center
        return comps.maxByOrNull { comp ->
            var count = 0
            var sx = 0.0
            var sy = 0.0
            for (i in comp.indices) {
                if (comp[i]) {
                    count++
                    sx += (i % w)
                    sy += (i / w)
                }
            }
            val cx = sx / count.coerceAtLeast(1)
            val cy = sy / count.coerceAtLeast(1)
            val distNorm = kotlin.math.hypot((cx - cxTarget) / w, (cy - cyTarget) / h)
            count * (1.2 - distNorm).coerceAtLeast(0.1)
        }
    }

    private fun dilate3x3(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            val rM = (y - 1) * w
            val r0 = y * w
            val rP = (y + 1) * w
            for (x in 1 until w - 1) {
                out[r0 + x] = mask[rM + x - 1] || mask[rM + x] || mask[rM + x + 1] ||
                    mask[r0 + x - 1] || mask[r0 + x] || mask[r0 + x + 1] ||
                    mask[rP + x - 1] || mask[rP + x] || mask[rP + x + 1]
            }
        }
        return out
    }

    private fun erode3x3(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            val rM = (y - 1) * w
            val r0 = y * w
            val rP = (y + 1) * w
            for (x in 1 until w - 1) {
                out[r0 + x] = mask[rM + x - 1] && mask[rM + x] && mask[rM + x + 1] &&
                    mask[r0 + x - 1] && mask[r0 + x] && mask[r0 + x + 1] &&
                    mask[rP + x - 1] && mask[rP + x] && mask[rP + x + 1]
            }
        }
        return out
    }

    private fun morphClose(mask: BooleanArray, w: Int, h: Int): BooleanArray =
        erode3x3(dilate3x3(mask, w, h), w, h)

    private fun morphOpen(mask: BooleanArray, w: Int, h: Int): BooleanArray =
        dilate3x3(erode3x3(mask, w, h), w, h)
}
