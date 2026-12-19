package com.docscanlite.imageprocessing.transform

import com.docscanlite.core.graphics.ArgbColor
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Rect2f
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Multiplatform image transformation operations
 */
object ImageTransform {

    fun cropBitmap(
        bitmap: PlatformBitmap,
        left: Int,
        top: Int,
        width: Int,
        height: Int
    ): PlatformBitmap = bitmap.crop(left, top, width, height)

    fun cropBitmapNormalized(
        bitmap: PlatformBitmap,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ): PlatformBitmap {
        val x = (left * bitmap.width).toInt()
        val y = (top * bitmap.height).toInt()
        val width = ((right - left) * bitmap.width).toInt()
        val height = ((bottom - top) * bitmap.height).toInt()
        return cropBitmap(bitmap, x, y, width, height)
    }

    fun resizeBitmap(bitmap: PlatformBitmap, newWidth: Int, newHeight: Int): PlatformBitmap =
        bitmap.scale(newWidth, newHeight, filter = true)

    fun resizeBitmapKeepAspect(bitmap: PlatformBitmap, maxWidth: Int, maxHeight: Int): PlatformBitmap {
        val ratio = min(
            maxWidth.toFloat() / bitmap.width,
            maxHeight.toFloat() / bitmap.height
        )
        if (ratio >= 1f) return bitmap
        val newWidth = (bitmap.width * ratio).toInt()
        val newHeight = (bitmap.height * ratio).toInt()
        return resizeBitmap(bitmap, newWidth, newHeight)
    }

    fun applyPerspectiveTransform(
        bitmap: PlatformBitmap,
        srcPoints: FloatArray,
        dstWidth: Int,
        dstHeight: Int
    ): PlatformBitmap = bitmap.applyPerspective(srcPoints, dstWidth, dstHeight)

    fun autoCrop(bitmap: PlatformBitmap): PlatformBitmap {
        val margin = 0.05f
        return cropBitmapNormalized(bitmap, margin, margin, 1f - margin, 1f - margin)
    }

    fun calculateCropRect(
        imageWidth: Int,
        imageHeight: Int,
        cropRect: Rect2f
    ): Rect2f {
        val left = max(0f, cropRect.left).coerceAtMost(imageWidth.toFloat())
        val top = max(0f, cropRect.top).coerceAtMost(imageHeight.toFloat())
        val right = max(left, cropRect.right).coerceAtMost(imageWidth.toFloat())
        val bottom = max(top, cropRect.bottom).coerceAtMost(imageHeight.toFloat())
        return Rect2f(left, top, right, bottom)
    }

    fun applyDocumentPerspective(
        bitmap: PlatformBitmap,
        topLeft: Pair<Float, Float>,
        topRight: Pair<Float, Float>,
        bottomRight: Pair<Float, Float>,
        bottomLeft: Pair<Float, Float>
    ): PlatformBitmap {
        val width1 = distance(topLeft, topRight)
        val width2 = distance(bottomLeft, bottomRight)
        val height1 = distance(topLeft, bottomLeft)
        val height2 = distance(topRight, bottomRight)

        val maxWidth = max(width1, width2).toInt()
        val maxHeight = max(height1, height2).toInt()

        val srcPoints = floatArrayOf(
            topLeft.first, topLeft.second,
            topRight.first, topRight.second,
            bottomRight.first, bottomRight.second,
            bottomLeft.first, bottomLeft.second
        )
        return applyPerspectiveTransform(bitmap, srcPoints, maxWidth, maxHeight)
    }

    private fun distance(p1: Pair<Float, Float>, p2: Pair<Float, Float>): Float {
        val dx = p2.first - p1.first
        val dy = p2.second - p1.second
        return sqrt(dx * dx + dy * dy)
    }

    fun detectDocumentCorners(bitmap: PlatformBitmap): FloatArray? {
        val margin = 0.05f
        val width = bitmap.width.toFloat()
        val height = bitmap.height.toFloat()
        return floatArrayOf(
            width * margin, height * margin,
            width * (1 - margin), height * margin,
            width * (1 - margin), height * (1 - margin),
            width * margin, height * (1 - margin)
        )
    }

    fun padBitmap(
        bitmap: PlatformBitmap,
        paddingLeft: Int,
        paddingTop: Int,
        paddingRight: Int,
        paddingBottom: Int,
        color: Int = ArgbColor.WHITE
    ): PlatformBitmap = bitmap.pad(paddingLeft, paddingTop, paddingRight, paddingBottom, color)
}
