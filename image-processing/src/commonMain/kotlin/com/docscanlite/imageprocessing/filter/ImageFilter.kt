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

    /**
     * Multiplatform shadow removal / illumination flattening using morphological closing
     * (separable max-filter + min-filter) on a downscaled working grid followed by division.
     * Suppresses cast shadows (e.g. phone/hand shadows) while preserving sharp text and dark borders.
     */
    fun removeShadows(bitmap: PlatformBitmap, strength: Float = 0.85f): PlatformBitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return bitmap.copy(mutable = true)

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val maxDim = kotlin.math.max(w, h)
        val step = kotlin.math.max(1, maxDim / 128)
        val sw = kotlin.math.max(1, (w + step - 1) / step)
        val sh = kotlin.math.max(1, (h + step - 1) / step)

        // Downsample luminance with local max so dark text strokes don't pull the illumination field down
        val bg = IntArray(sw * sh)
        for (sy in 0 until sh) {
            val y0 = sy * step
            val y1 = kotlin.math.min(h, y0 + step)
            for (sx in 0 until sw) {
                val x0 = sx * step
                val x1 = kotlin.math.min(w, x0 + step)
                var maxL = 0
                for (y in y0 until y1) {
                    val row = y * w
                    for (x in x0 until x1) {
                        val p = pixels[row + x]
                        val l = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                        if (l > maxL) maxL = l
                    }
                }
                bg[sy * sw + sx] = maxL
            }
        }

        // Separable morphological dilation (radius=4) + light smoothing to capture cast shadows cleanly
        val dilR = kotlin.math.max(2, kotlin.math.min(sw, sh) / 18)
        dilateGraySeparable(bg, sw, sh, dilR)
        boxBlurGraySeparable(bg, sw, sh, 2)

        val alpha = strength.coerceIn(0f, 1f)
        val invAlpha = 1f - alpha
        val target = 228f

        for (y in 0 until h) {
            val sy = kotlin.math.min(sh - 1, y / step) * sw
            val row = y * w
            for (x in 0 until w) {
                val sx = kotlin.math.min(sw - 1, x / step)
                val illum = kotlin.math.max(28, bg[sy + sx]).toFloat()
                val rawGain = (target / illum).coerceIn(0.6f, 2.8f)
                val gain = invAlpha + alpha * rawGain

                val p = pixels[row + x]
                val a = (p ushr 24) and 0xFF
                val r = (((p shr 16) and 0xFF) * gain).toInt().coerceIn(0, 255)
                val g = (((p shr 8) and 0xFF) * gain).toInt().coerceIn(0, 255)
                val b = ((p and 0xFF) * gain).toInt().coerceIn(0, 255)
                pixels[row + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val out = PlatformBitmap.create(w, h)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun dilateGraySeparable(buf: IntArray, w: Int, h: Int, radius: Int) {
        val tmp = IntArray(buf.size)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var m = 0
                val x0 = kotlin.math.max(0, x - radius)
                val x1 = kotlin.math.min(w - 1, x + radius)
                for (xx in x0..x1) {
                    val v = buf[row + xx]
                    if (v > m) m = v
                }
                tmp[row + x] = m
            }
        }
        for (x in 0 until w) {
            for (y in 0 until h) {
                var m = 0
                val y0 = kotlin.math.max(0, y - radius)
                val y1 = kotlin.math.min(h - 1, y + radius)
                for (yy in y0..y1) {
                    val v = tmp[yy * w + x]
                    if (v > m) m = v
                }
                buf[y * w + x] = m
            }
        }
    }

    private fun boxBlurGraySeparable(buf: IntArray, w: Int, h: Int, radius: Int) {
        val tmp = IntArray(buf.size)
        val win = 2 * radius + 1
        for (y in 0 until h) {
            val row = y * w
            var acc = 0
            for (dx in -radius..radius) acc += buf[row + dx.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = acc / win
                val addIdx = (x + radius + 1).coerceAtMost(w - 1)
                val subIdx = (x - radius).coerceAtLeast(0)
                acc += buf[row + addIdx] - buf[row + subIdx]
            }
        }
        for (x in 0 until w) {
            var acc = 0
            for (dy in -radius..radius) acc += tmp[dy.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                buf[y * w + x] = acc / win
                val addIdx = (y + radius + 1).coerceAtMost(h - 1)
                val subIdx = (y - radius).coerceAtLeast(0)
                acc += tmp[addIdx * w + x] - tmp[subIdx * w + x]
            }
        }
    }
}
