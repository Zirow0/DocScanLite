package com.docscanlite.imageprocessing.filter

import com.docscanlite.core.graphics.BitmapPixelMath
import com.docscanlite.core.graphics.PlatformBitmap

/**
 * Multiplatform image filter operations
 */
object ImageFilter {

    /**
     * Apply grayscale filter
     */
    fun applyGrayscale(bitmap: PlatformBitmap): PlatformBitmap =
        bitmap.applyColorMatrix(BitmapPixelMath.saturationMatrix(0f))

    /**
     * Apply black and white filter with threshold
     */
    fun applyBlackAndWhite(bitmap: PlatformBitmap, threshold: Int = 128): PlatformBitmap {
        val output = PlatformBitmap.create(bitmap.width, bitmap.height)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)

        for (i in pixels.indices) {
            val pixel = pixels[i]
            val r = (pixel shr 16) and 0xff
            val g = (pixel shr 8) and 0xff
            val b = pixel and 0xff

            val gray = (0.299 * r + 0.587 * g + 0.114 * b).toInt()
            val bw = if (gray > threshold) 255 else 0

            pixels[i] = (0xFF shl 24) or (bw shl 16) or (bw shl 8) or bw
        }

        output.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return output
    }

    /**
     * Apply sepia tone filter
     */
    fun applySepia(bitmap: PlatformBitmap): PlatformBitmap =
        bitmap.applyColorMatrix(
            floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )

    /**
     * Adjust brightness
     */
    fun adjustBrightness(bitmap: PlatformBitmap, value: Float): PlatformBitmap =
        bitmap.applyColorMatrix(
            floatArrayOf(
                1f, 0f, 0f, 0f, value,
                0f, 1f, 0f, 0f, value,
                0f, 0f, 1f, 0f, value,
                0f, 0f, 0f, 1f, 0f
            )
        )

    /**
     * Adjust contrast
     */
    fun adjustContrast(bitmap: PlatformBitmap, value: Float): PlatformBitmap {
        val scale = value + 1f
        val translate = (-.5f * scale + .5f) * 255f
        return bitmap.applyColorMatrix(
            floatArrayOf(
                scale, 0f, 0f, 0f, translate,
                0f, scale, 0f, 0f, translate,
                0f, 0f, scale, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    /**
     * Adjust saturation
     */
    fun adjustSaturation(bitmap: PlatformBitmap, value: Float): PlatformBitmap =
        bitmap.applyColorMatrix(BitmapPixelMath.saturationMatrix(value))

    /**
     * Auto enhance (automatic brightness and contrast)
     */
    fun autoEnhance(bitmap: PlatformBitmap): PlatformBitmap {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)

        var minBrightness = 255
        var maxBrightness = 0

        for (pixel in pixels) {
            val r = (pixel shr 16) and 0xff
            val g = (pixel shr 8) and 0xff
            val b = pixel and 0xff
            val brightness = (r + g + b) / 3

            if (brightness < minBrightness) minBrightness = brightness
            if (brightness > maxBrightness) maxBrightness = brightness
        }

        val range = maxBrightness - minBrightness
        if (range == 0) return bitmap.copy(mutable = true)

        val scale = 255f / range
        val offset = -minBrightness * scale

        for (i in pixels.indices) {
            val pixel = pixels[i]
            val a = (pixel shr 24) and 0xff
            val r = (((pixel shr 16) and 0xff) * scale + offset).coerceIn(0f, 255f).toInt()
            val g = (((pixel shr 8) and 0xff) * scale + offset).coerceIn(0f, 255f).toInt()
            val b = ((pixel and 0xff) * scale + offset).coerceIn(0f, 255f).toInt()

            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        val output = PlatformBitmap.create(bitmap.width, bitmap.height)
        output.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return output
    }

    /**
     * Sharpen filter
     */
    fun applySharpen(bitmap: PlatformBitmap, amount: Float = 1f): PlatformBitmap {
        val sharpenValue = -amount
        val centerValue = 1 + 4 * amount
        return bitmap.applyColorMatrix(
            floatArrayOf(
                centerValue, sharpenValue, sharpenValue, 0f, 0f,
                sharpenValue, centerValue, sharpenValue, 0f, 0f,
                sharpenValue, sharpenValue, centerValue, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    /**
     * Rotate bitmap
     */
    fun rotateBitmap(bitmap: PlatformBitmap, degrees: Float): PlatformBitmap =
        bitmap.rotate(degrees)

    /**
     * Flip bitmap horizontally
     */
    fun flipHorizontal(bitmap: PlatformBitmap): PlatformBitmap =
        bitmap.flip(horizontal = true, vertical = false)

    /**
     * Flip bitmap vertically
     */
    fun flipVertical(bitmap: PlatformBitmap): PlatformBitmap =
        bitmap.flip(horizontal = false, vertical = true)
}
