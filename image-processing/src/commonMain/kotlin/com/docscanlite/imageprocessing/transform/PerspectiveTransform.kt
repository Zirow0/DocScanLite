package com.docscanlite.imageprocessing.transform

import com.docscanlite.core.graphics.CurvedDocumentBounds
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Point2f
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Applies perspective or curved Coons Patch transformation to crop, dewarp, and straighten a document.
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

    /**
     * Dewarp and flatten a document bounded by 4 Cubic Bezier edges using a bilinear Coons Patch.
     * Falls back to the faster 3x3 homography [transform] when all edges are effectively straight.
     */
    fun transformCurved(
        bitmap: PlatformBitmap,
        bounds: CurvedDocumentBounds,
        dimensionMode: DimensionMode = DimensionMode.AVERAGE
    ): PlatformBitmap? {
        if (bounds.isEffectivelyStraight(tolerancePx = 2f)) {
            return transform(bitmap, bounds.corners, dimensionMode)
        }

        return try {
            val topArc = arcLength(bounds.top)
            val botArc = arcLength(bounds.bottom)
            val leftArc = arcLength(bounds.left)
            val rightArc = arcLength(bounds.right)

            val targetWidth = when (dimensionMode) {
                DimensionMode.AVERAGE -> ((topArc + botArc) / 2f).toInt()
                DimensionMode.MAXIMUM -> max(topArc, botArc).toInt()
            }.coerceAtLeast(1)

            val targetHeight = when (dimensionMode) {
                DimensionMode.AVERAGE -> ((leftArc + rightArc) / 2f).toInt()
                DimensionMode.MAXIMUM -> max(leftArc, rightArc).toInt()
            }.coerceAtLeast(1)

            val srcW = bitmap.width
            val srcH = bitmap.height
            val srcPixels = IntArray(srcW * srcH)
            bitmap.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)

            val outPixels = IntArray(targetWidth * targetHeight)
            val tl = bounds.top.p0
            val tr = bounds.right.p0
            val br = bounds.bottom.p0
            val bl = bounds.left.p0

            // Coons patch expects top/bottom left->right and left/right top->bottom
            val topLR = bounds.top
            val botLR = bounds.bottom.reversed()
            val leftTB = bounds.left.reversed()
            val rightTB = bounds.right

            // Precompute edge samples along u and v so inner loop avoids cubic polynomials
            val topX = FloatArray(targetWidth)
            val topY = FloatArray(targetWidth)
            val botX = FloatArray(targetWidth)
            val botY = FloatArray(targetWidth)
            val invWm1 = if (targetWidth > 1) 1f / (targetWidth - 1) else 0f
            for (x in 0 until targetWidth) {
                val u = x * invWm1
                val tp = topLR.eval(u)
                val bp = botLR.eval(u)
                topX[x] = tp.x; topY[x] = tp.y
                botX[x] = bp.x; botY[x] = bp.y
            }

            val leftX = FloatArray(targetHeight)
            val leftY = FloatArray(targetHeight)
            val rightX = FloatArray(targetHeight)
            val rightY = FloatArray(targetHeight)
            val invHm1 = if (targetHeight > 1) 1f / (targetHeight - 1) else 0f
            for (y in 0 until targetHeight) {
                val v = y * invHm1
                val lp = leftTB.eval(v)
                val rp = rightTB.eval(v)
                leftX[y] = lp.x; leftY[y] = lp.y
                rightX[y] = rp.x; rightY[y] = rp.y
            }

            val maxSrcX = (srcW - 1).toFloat()
            val maxSrcY = (srcH - 1).toFloat()

            for (y in 0 until targetHeight) {
                val v = y * invHm1
                val omv = 1f - v
                val lx = leftX[y]
                val ly = leftY[y]
                val rx = rightX[y]
                val ry = rightY[y]
                val rowOffset = y * targetWidth

                for (x in 0 until targetWidth) {
                    val u = x * invWm1
                    val omu = 1f - u

                    // Bilinear corner blend
                    val bx = omu * omv * tl.x + u * omv * tr.x + u * v * br.x + omu * v * bl.x
                    val by = omu * omv * tl.y + u * omv * tr.y + u * v * br.y + omu * v * bl.y

                    // Coons patch point
                    val sx = (omv * topX[x] + v * botX[x] + omu * lx + u * rx - bx).coerceIn(0f, maxSrcX)
                    val sy = (omv * topY[x] + v * botY[x] + omu * ly + u * ry - by).coerceIn(0f, maxSrcY)

                    outPixels[rowOffset + x] = sampleBilinear(srcPixels, srcW, srcH, sx, sy)
                }
            }

            val outBitmap = PlatformBitmap.create(targetWidth, targetHeight)
            outBitmap.setPixels(outPixels, 0, targetWidth, 0, 0, targetWidth, targetHeight)
            outBitmap
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun arcLength(edge: com.docscanlite.core.graphics.CubicBezier2f, steps: Int = 16): Float {
        var sum = 0f
        var prev = edge.p0
        for (i in 1..steps) {
            val cur = edge.eval(i.toFloat() / steps.toFloat())
            sum += distance(prev, cur)
            prev = cur
        }
        return sum
    }

    private fun sampleBilinear(pixels: IntArray, width: Int, height: Int, x: Float, y: Float): Int {
        val x0 = floor(x).toInt().coerceIn(0, width - 1)
        val y0 = floor(y).toInt().coerceIn(0, height - 1)
        val x1 = (x0 + 1).coerceAtMost(width - 1)
        val y1 = (y0 + 1).coerceAtMost(height - 1)
        val fx = x - x0
        val fy = y - y0

        val c00 = pixels[y0 * width + x0]
        val c10 = pixels[y0 * width + x1]
        val c01 = pixels[y1 * width + x0]
        val c11 = pixels[y1 * width + x1]

        fun ch(shift: Int): Int {
            val v00 = (c00 ushr shift) and 0xFF
            val v10 = (c10 ushr shift) and 0xFF
            val v01 = (c01 ushr shift) and 0xFF
            val v11 = (c11 ushr shift) and 0xFF
            val top = v00 + fx * (v10 - v00)
            val bot = v01 + fx * (v11 - v01)
            return (top + fy * (bot - top)).toInt().coerceIn(0, 255)
        }

        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun distance(p1: Point2f, p2: Point2f): Float {
        val dx = p1.x - p2.x
        val dy = p1.y - p2.y
        return sqrt((dx * dx + dy * dy).toDouble()).toFloat()
    }
}
