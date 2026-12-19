package com.docscanlite.imageprocessing.transform

import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Point2f
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Applies perspective transformation to crop and straighten document
 */
class PerspectiveTransform {

    enum class DimensionMode {
        /**
         * Use average of opposing sides - maintains correct aspect ratio
         */
        AVERAGE,

        /**
         * Use maximum of opposing sides - preserves maximum quality
         */
        MAXIMUM
    }

    /**
     * Apply perspective transform to crop and straighten document
     * @param bitmap Original image
     * @param corners Four corners in order: top-left, top-right, bottom-right, bottom-left
     * @param dimensionMode How to calculate output dimensions (default: AVERAGE for correct proportions)
     * @return Cropped and straightened document bitmap with perspective correction
     */
    fun transform(
        bitmap: PlatformBitmap,
        corners: List<Point2f>,
        dimensionMode: DimensionMode = DimensionMode.AVERAGE
    ): PlatformBitmap? {
        if (corners.size != 4) return null

        return try {
            val topLeft = corners[0]
            val topRight = corners[1]
            val bottomRight = corners[2]
            val bottomLeft = corners[3]

            val widthTop = distance(topLeft, topRight)
            val widthBottom = distance(bottomLeft, bottomRight)
            val heightLeft = distance(topLeft, bottomLeft)
            val heightRight = distance(topRight, bottomRight)

            val targetWidth = when (dimensionMode) {
                DimensionMode.AVERAGE -> ((widthTop + widthBottom) / 2f).toInt()
                DimensionMode.MAXIMUM -> max(widthTop, widthBottom).toInt()
            }.coerceAtLeast(1)

            val targetHeight = when (dimensionMode) {
                DimensionMode.AVERAGE -> ((heightLeft + heightRight) / 2f).toInt()
                DimensionMode.MAXIMUM -> max(heightLeft, heightRight).toInt()
            }.coerceAtLeast(1)

            val srcPoints = floatArrayOf(
                topLeft.x, topLeft.y,
                topRight.x, topRight.y,
                bottomRight.x, bottomRight.y,
                bottomLeft.x, bottomLeft.y
            )

            bitmap.applyPerspective(srcPoints, targetWidth, targetHeight)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun distance(p1: Point2f, p2: Point2f): Float {
        val dx = p1.x - p2.x
        val dy = p1.y - p2.y
        return sqrt((dx * dx + dy * dy).toDouble()).toFloat()
    }
}
