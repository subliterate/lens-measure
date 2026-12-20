package com.lensmeasure.app.vision

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.Image
import kotlin.math.max

/**
 * Fast, allocation-lean YUV_420_888 & Bitmap conversion utilities for ARCore and CameraX frames.
 */
object YuvConverter {

    /**
     * Converts a YUV_420_888 [Image] (from ARCore acquireCameraImage or CameraX ImageProxy)
     * into an upright RGB [Bitmap] downsampled to [maxDimension] px on its longest side.
     * Runs in ~4-8 ms on mobile CPUs without RenderScript or heavy native libs.
     */
    fun yuvImageToBitmap(
        image: Image,
        rotationDegrees: Int,
        maxDimension: Int = 480
    ): Bitmap? {
        return try {
            val srcW = image.width
            val srcH = image.height
            if (srcW <= 0 || srcH <= 0) return null

            val step = max(1, max(srcW, srcH) / maxDimension)
            val dstW = (srcW / step).coerceAtLeast(1)
            val dstH = (srcH / step).coerceAtLeast(1)

            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]

            val yBuf = yPlane.buffer
            val uBuf = uPlane.buffer
            val vBuf = vPlane.buffer

            val yRowStride = yPlane.rowStride
            val yPixelStride = yPlane.pixelStride
            val uvRowStride = uPlane.rowStride
            val uvPixelStride = uPlane.pixelStride

            val argb = IntArray(dstW * dstH)

            for (dy in 0 until dstH) {
                val sy = dy * step
                val yRowOff = sy * yRowStride
                val uvRowOff = (sy shr 1) * uvRowStride
                val outRow = dy * dstW

                for (dx in 0 until dstW) {
                    val sx = dx * step
                    val yIdx = yRowOff + sx * yPixelStride
                    val uvIdx = uvRowOff + (sx shr 1) * uvPixelStride

                    val yVal = (yBuf.get(yIdx).toInt() and 0xFF)
                    val uVal = (uBuf.get(uvIdx).toInt() and 0xFF) - 128
                    val vVal = (vBuf.get(uvIdx).toInt() and 0xFF) - 128

                    // Integer BT.601 YUV -> RGB
                    val r = (yVal + ((1436 * vVal) shr 10)).coerceIn(0, 255)
                    val g = (yVal - ((352 * uVal + 731 * vVal) shr 10)).coerceIn(0, 255)
                    val b = (yVal + ((1815 * uVal) shr 10)).coerceIn(0, 255)

                    argb[outRow + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }

            val rawBmp = Bitmap.createBitmap(argb, dstW, dstH, Bitmap.Config.ARGB_8888)
            if (rotationDegrees == 0) {
                rawBmp
            } else {
                val m = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                val rotated = Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, m, true)
                if (rotated != rawBmp) rawBmp.recycle()
                rotated
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Converts an Android [Bitmap] into a downsampled [GrayImage] (<= [maxDim] px)
     * plus scale factors (sx, sy) mapping GrayImage coords back into target coordinate space.
     */
    fun bitmapToGrayImage(
        bitmap: Bitmap,
        targetWidth: Float,
        targetHeight: Float,
        maxDim: Int = 260
    ): Triple<GrayImage, Double, Double> {
        val bw = bitmap.width
        val bh = bitmap.height
        val scale = (maxDim.toDouble() / max(bw, bh).coerceAtLeast(1)).coerceAtMost(1.0)
        val gw = (bw * scale).toInt().coerceAtLeast(24)
        val gh = (bh * scale).toInt().coerceAtLeast(24)

        val scaledBmp = if (gw != bw || gh != bh) {
            Bitmap.createScaledBitmap(bitmap, gw, gh, true)
        } else {
            bitmap
        }

        val pixels = IntArray(gw * gh)
        scaledBmp.getPixels(pixels, 0, gw, 0, 0, gw, gh)
        if (scaledBmp != bitmap) scaledBmp.recycle()

        val luma = IntArray(gw * gh)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            luma[i] = (77 * r + 150 * g + 29 * b) shr 8
        }

        val scaleX = targetWidth.toDouble() / gw.toDouble()
        val scaleY = targetHeight.toDouble() / gh.toDouble()
        return Triple(GrayImage(gw, gh, luma), scaleX, scaleY)
    }
}
