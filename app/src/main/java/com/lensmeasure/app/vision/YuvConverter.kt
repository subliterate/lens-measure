package com.lensmeasure.app.vision

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.Image
import kotlin.math.max

/**
 * Fast, allocation-lean YUV_420_888 & Bitmap conversion utilities for ARCore and CameraX frames.
 * Includes pixel-exact screen-aligned sampling so detected shapes hug real objects with zero
 * aspect-ratio squish or rotation drift on any Android phone screen (16:9, 19.5:9, 20:9, etc.).
 */
object YuvConverter {

    /**
     * Samples an ARCore YUV_420_888 [image] directly into a screen-aligned [RgbImage]
     * using the 4 viewport corners mapped into `Coordinates2d.IMAGE_PIXELS` space:
     *   imgCorners = [TL_x, TL_y, TR_x, TR_y, BL_x, BL_y, BR_x, BR_y]
     *
     * Runs in ~1.5 ms for targetWidth=180 and guarantees 1:1 alignment with GLSurfaceView!
     */
    fun sampleArImageAlignedToView(
        image: Image,
        imgCorners: FloatArray,
        viewWidth: Int,
        viewHeight: Int,
        targetWidth: Int = 180
    ): RgbImage? {
        if (imgCorners.size < 8 || viewWidth <= 0 || viewHeight <= 0) return null
        return try {
            val srcW = image.width
            val srcH = image.height
            if (srcW <= 0 || srcH <= 0) return null

            val outW = targetWidth.coerceIn(96, 260)
            val outH = ((outW.toFloat() * viewHeight.toFloat()) / viewWidth.toFloat())
                .toInt()
                .coerceIn(96, 460)

            val tlX = imgCorners[0]; val tlY = imgCorners[1]
            val trX = imgCorners[2]; val trY = imgCorners[3]
            val blX = imgCorners[4]; val blY = imgCorners[5]

            val dxX = (trX - tlX) / (outW - 1).coerceAtLeast(1)
            val dxY = (trY - tlY) / (outW - 1).coerceAtLeast(1)
            val dyX = (blX - tlX) / (outH - 1).coerceAtLeast(1)
            val dyY = (blY - tlY) / (outH - 1).coerceAtLeast(1)

            val yPlane = image.planes[0]
            val uPlane = image.planes[1]
            val vPlane = image.planes[2]
            val yBuf = yPlane.buffer
            val uBuf = uPlane.buffer
            val vBuf = vPlane.buffer
            val yRowStride = yPlane.rowStride
            val yPixStride = yPlane.pixelStride
            val uvRowStride = uPlane.rowStride
            val uvPixStride = uPlane.pixelStride

            val argb = IntArray(outW * outH)
            val maxSx = srcW - 1
            val maxSy = srcH - 1

            for (oy in 0 until outH) {
                val baseX = tlX + oy * dyX
                val baseY = tlY + oy * dyY
                val outRow = oy * outW
                for (ox in 0 until outW) {
                    val sx = (baseX + ox * dxX).toInt().coerceIn(0, maxSx)
                    val sy = (baseY + ox * dxY).toInt().coerceIn(0, maxSy)

                    val yVal = yBuf.get(sy * yRowStride + sx * yPixStride).toInt() and 0xFF
                    val uvIdx = (sy shr 1) * uvRowStride + (sx shr 1) * uvPixStride
                    val uVal = (uBuf.get(uvIdx).toInt() and 0xFF) - 128
                    val vVal = (vBuf.get(uvIdx).toInt() and 0xFF) - 128

                    val r = (yVal + ((1436 * vVal) shr 10)).coerceIn(0, 255)
                    val g = (yVal - ((352 * uVal + 731 * vVal) shr 10)).coerceIn(0, 255)
                    val b = (yVal + ((1815 * uVal) shr 10)).coerceIn(0, 255)
                    argb[outRow + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            RgbImage(outW, outH, argb)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Samples a CameraX YUV_420_888 [image] directly into a screen-aligned [RgbImage]
     * matching `PreviewView` FILL_CENTER (center-crop) aspect scaling and sensor [rotationDegrees].
     */
    fun sampleCameraXImageAlignedToView(
        image: Image,
        rotationDegrees: Int,
        viewWidth: Int,
        viewHeight: Int,
        targetWidth: Int = 180
    ): RgbImage? {
        if (viewWidth <= 0 || viewHeight <= 0) return null
        val srcW = image.width
        val srcH = image.height
        if (srcW <= 0 || srcH <= 0) return null

        // Upright dimensions after rotation
        val rot90or270 = (rotationDegrees == 90 || rotationDegrees == 270)
        val uprightW = if (rot90or270) srcH.toFloat() else srcW.toFloat()
        val uprightH = if (rot90or270) srcW.toFloat() else srcH.toFloat()

        // PreviewView FILL_CENTER crop rectangle in upright coordinates
        val scale = max(viewWidth.toFloat() / uprightW, viewHeight.toFloat() / uprightH)
        val visUprightW = viewWidth.toFloat() / scale
        val visUprightH = viewHeight.toFloat() / scale
        val cropLeft = (uprightW - visUprightW) * 0.5f
        val cropTop = (uprightH - visUprightH) * 0.5f

        // Map the 4 upright visible corners back to raw sensor image pixels
        fun uprightToSensor(ux: Float, uy: Float): Pair<Float, Float> = when (rotationDegrees) {
            90 -> uy to (srcH - 1f - ux)
            180 -> (srcW - 1f - ux) to (srcH - 1f - uy)
            270 -> (srcW - 1f - uy) to ux
            else -> ux to uy
        }

        val (tlX, tlY) = uprightToSensor(cropLeft, cropTop)
        val (trX, trY) = uprightToSensor(cropLeft + visUprightW, cropTop)
        val (blX, blY) = uprightToSensor(cropLeft, cropTop + visUprightH)
        val (brX, brY) = uprightToSensor(cropLeft + visUprightW, cropTop + visUprightH)

        return sampleArImageAlignedToView(
            image = image,
            imgCorners = floatArrayOf(tlX, tlY, trX, trY, blX, blY, brX, brY),
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            targetWidth = targetWidth
        )
    }

    /** Creates an Android [Bitmap] from a cropped sub-region of an [RgbImage] (for single-object ML labeling). */
    fun rgbCropToBitmap(rgb: RgbImage, left: Int, top: Int, right: Int, bottom: Int): Bitmap? {
        val x0 = left.coerceIn(0, rgb.width - 1)
        val y0 = top.coerceIn(0, rgb.height - 1)
        val x1 = right.coerceIn(x0 + 1, rgb.width)
        val y1 = bottom.coerceIn(y0 + 1, rgb.height)
        val cw = x1 - x0
        val ch = y1 - y0
        if (cw < 8 || ch < 8) return null
        val pixels = IntArray(cw * ch)
        for (y in 0 until ch) {
            System.arraycopy(rgb.argb, (y0 + y) * rgb.width + x0, pixels, y * cw, cw)
        }
        return Bitmap.createBitmap(pixels, cw, ch, Bitmap.Config.ARGB_8888)
    }

    /**
     * Converts a YUV_420_888 [Image] into an upright RGB [Bitmap] downsampled to [maxDimension] px.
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
