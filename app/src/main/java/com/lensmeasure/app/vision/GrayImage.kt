package com.lensmeasure.app.vision

/**
 * Lightweight grayscale image container for pure-Kotlin real-time computer vision.
 * Pixel values are luminance in [0..255].
 */
class GrayImage(
    val width: Int,
    val height: Int,
    val data: IntArray
) {
    init {
        require(width > 0 && height > 0) { "Invalid image dimensions: ${width}x${height}" }
        require(data.size == width * height) { "Data length ${data.size} != ${width * height}" }
    }

    fun get(x: Int, y: Int): Int = data[y * width + x]

    fun set(x: Int, y: Int, v: Int) {
        data[y * width + x] = v
    }

    fun crop(left: Int, top: Int, right: Int, bottom: Int): GrayImage {
        val x0 = left.coerceIn(0, width - 1)
        val y0 = top.coerceIn(0, height - 1)
        val x1 = right.coerceIn(x0 + 1, width)
        val y1 = bottom.coerceIn(y0 + 1, height)
        val cw = x1 - x0
        val ch = y1 - y0
        val out = IntArray(cw * ch)
        for (y in 0 until ch) {
            System.arraycopy(data, (y0 + y) * width + x0, out, y * cw, cw)
        }
        return GrayImage(cw, ch, out)
    }

    /** 3x3 Gaussian blur ([1,2,1; 2,4,2; 1,2,1] / 16) to suppress sensor noise. */
    fun gaussianBlur3x3(): GrayImage {
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val ym = (y - 1).coerceAtLeast(0)
            val yp = (y + 1).coerceAtMost(height - 1)
            val rowM = ym * width
            val row0 = y * width
            val rowP = yp * width
            for (x in 0 until width) {
                val xm = (x - 1).coerceAtLeast(0)
                val xp = (x + 1).coerceAtMost(width - 1)
                val sum =
                    data[rowM + xm] + 2 * data[rowM + x] + data[rowM + xp] +
                    2 * data[row0 + xm] + 4 * data[row0 + x] + 2 * data[row0 + xp] +
                    data[rowP + xm] + 2 * data[rowP + x] + data[rowP + xp]
                out[row0 + x] = sum shr 4
            }
        }
        return GrayImage(width, height, out)
    }

    /** Computes Sobel gradient magnitude normalized into [0..255]. */
    fun sobelMagnitude(): GrayImage {
        val out = IntArray(width * height)
        for (y in 1 until height - 1) {
            val rM = (y - 1) * width
            val r0 = y * width
            val rP = (y + 1) * width
            for (x in 1 until width - 1) {
                val gx = -data[rM + x - 1] + data[rM + x + 1] -
                    2 * data[r0 + x - 1] + 2 * data[r0 + x + 1] -
                    data[rP + x - 1] + data[rP + x + 1]
                val gy = -data[rM + x - 1] - 2 * data[rM + x] - data[rM + x + 1] +
                    data[rP + x - 1] + 2 * data[rP + x] + data[rP + x + 1]
                val mag = (kotlin.math.abs(gx) + kotlin.math.abs(gy)) shr 2
                out[r0 + x] = mag.coerceAtMost(255)
            }
        }
        return GrayImage(width, height, out)
    }

    /** Computes Otsu's automatic threshold for separating foreground/edges from background. */
    fun otsuThreshold(): Int {
        val hist = IntArray(256)
        for (v in data) hist[v.coerceIn(0, 255)]++

        val total = data.size
        var sumAll = 0.0
        for (i in 0..255) sumAll += i * hist[i]

        var sumB = 0.0
        var wB = 0
        var maxVar = -1.0
        var bestThresh = 128

        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break

            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sumAll - sumB) / wF
            val diff = mB - mF
            val betweenVar = wB.toDouble() * wF.toDouble() * diff * diff
            if (betweenVar > maxVar) {
                maxVar = betweenVar
                bestThresh = t
            }
        }
        return bestThresh
    }
}
