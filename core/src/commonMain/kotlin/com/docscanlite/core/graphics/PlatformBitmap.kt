package com.docscanlite.core.graphics

import kotlin.math.abs
import kotlin.math.floor

/**
 * Multiplatform bitmap abstraction wrapping android.graphics.Bitmap on Android
 * and java.awt.image.BufferedImage on Linux Desktop.
 */
expect class PlatformBitmap {
    val width: Int
    val height: Int
    val isRecycled: Boolean

    fun getPixels(
        pixels: IntArray,
        offset: Int = 0,
        stride: Int = this.width,
        x: Int = 0,
        y: Int = 0,
        width: Int = this.width,
        height: Int = this.height
    )

    fun setPixels(
        pixels: IntArray,
        offset: Int = 0,
        stride: Int = this.width,
        x: Int = 0,
        y: Int = 0,
        width: Int = this.width,
        height: Int = this.height
    )

    fun copy(mutable: Boolean = true): PlatformBitmap
    fun scale(dstWidth: Int, dstHeight: Int, filter: Boolean = true): PlatformBitmap
    fun crop(left: Int, top: Int, width: Int, height: Int): PlatformBitmap
    fun rotate(degrees: Float): PlatformBitmap
    fun flip(horizontal: Boolean, vertical: Boolean): PlatformBitmap
    fun applyColorMatrix(matrix4x5: FloatArray): PlatformBitmap
    fun applyPerspective(srcPoints: FloatArray, dstWidth: Int, dstHeight: Int): PlatformBitmap
    fun drawFilledPolygons(polygons: List<List<Point2f>>, argbColor: Int): PlatformBitmap
    fun pad(left: Int, top: Int, right: Int, bottom: Int, argbColor: Int): PlatformBitmap
    fun recycle()

    companion object {
        fun create(width: Int, height: Int): PlatformBitmap
    }
}

/**
 * Shared 3x3 homography & color-matrix math for deterministic cross-platform pixel operations.
 */
object BitmapPixelMath {

    fun applyColorMatrixToPixels(src: IntArray, matrix: FloatArray): IntArray {
        require(matrix.size == 20) { "ColorMatrix must have 20 elements (4x5)" }
        val dst = IntArray(src.size)
        for (i in src.indices) {
            val c = src[i]
            val a = ((c ushr 24) and 0xFF).toFloat()
            val r = ((c ushr 16) and 0xFF).toFloat()
            val g = ((c ushr 8) and 0xFF).toFloat()
            val b = (c and 0xFF).toFloat()

            val nr = (matrix[0] * r + matrix[1] * g + matrix[2] * b + matrix[3] * a + matrix[4]).toInt().coerceIn(0, 255)
            val ng = (matrix[5] * r + matrix[6] * g + matrix[7] * b + matrix[8] * a + matrix[9]).toInt().coerceIn(0, 255)
            val nb = (matrix[10] * r + matrix[11] * g + matrix[12] * b + matrix[13] * a + matrix[14]).toInt().coerceIn(0, 255)
            val na = (matrix[15] * r + matrix[16] * g + matrix[17] * b + matrix[18] * a + matrix[19]).toInt().coerceIn(0, 255)

            dst[i] = (na shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
        return dst
    }

    fun saturationMatrix(sat: Float): FloatArray {
        val invSat = 1f - sat
        val r = 0.213f * invSat
        val g = 0.715f * invSat
        val b = 0.072f * invSat
        return floatArrayOf(
            r + sat, g, b, 0f, 0f,
            r, g + sat, b, 0f, 0f,
            r, g, b + sat, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
    }

    /**
     * Warps source quadrilateral [x0,y0, x1,y1, x2,y2, x3,y3] into a dstWidth x dstHeight rectangle
     * using inverse 3x3 homography and bilinear interpolation.
     */
    fun warpPerspective(
        srcPixels: IntArray,
        srcWidth: Int,
        srcHeight: Int,
        srcQuad: FloatArray,
        dstWidth: Int,
        dstHeight: Int
    ): IntArray {
        val w = dstWidth.coerceAtLeast(1)
        val h = dstHeight.coerceAtLeast(1)
        val dstQuad = floatArrayOf(
            0f, 0f,
            (w - 1).toFloat().coerceAtLeast(1f), 0f,
            (w - 1).toFloat().coerceAtLeast(1f), (h - 1).toFloat().coerceAtLeast(1f),
            0f, (h - 1).toFloat().coerceAtLeast(1f)
        )
        // Compute homography mapping dst (u, v) -> src (x, y)
        val hMat = computeHomography(dstQuad, srcQuad) ?: return IntArray(w * h)
        val out = IntArray(w * h)

        for (v in 0 until h) {
            val vf = v.toDouble()
            val rowOffset = v * w
            for (u in 0 until w) {
                val uf = u.toDouble()
                val denom = hMat[6] * uf + hMat[7] * vf + hMat[8]
                if (abs(denom) < 1e-9) continue
                val sx = ((hMat[0] * uf + hMat[1] * vf + hMat[2]) / denom).toFloat()
                val sy = ((hMat[3] * uf + hMat[4] * vf + hMat[5]) / denom).toFloat()
                out[rowOffset + u] = sampleBilinear(srcPixels, srcWidth, srcHeight, sx, sy)
            }
        }
        return out
    }

    private fun sampleBilinear(pixels: IntArray, width: Int, height: Int, x: Float, y: Float): Int {
        val cx = x.coerceIn(0f, (width - 1).toFloat())
        val cy = y.coerceIn(0f, (height - 1).toFloat())
        val x0 = floor(cx).toInt().coerceIn(0, width - 1)
        val y0 = floor(cy).toInt().coerceIn(0, height - 1)
        val x1 = (x0 + 1).coerceAtMost(width - 1)
        val y1 = (y0 + 1).coerceAtMost(height - 1)
        val fx = cx - x0
        val fy = cy - y0

        val c00 = pixels[y0 * width + x0]
        val c10 = pixels[y0 * width + x1]
        val c01 = pixels[y1 * width + x0]
        val c11 = pixels[y1 * width + x1]

        fun channel(shift: Int): Int {
            val v00 = (c00 ushr shift) and 0xFF
            val v10 = (c10 ushr shift) and 0xFF
            val v01 = (c01 ushr shift) and 0xFF
            val v11 = (c11 ushr shift) and 0xFF
            val top = v00 + fx * (v10 - v00)
            val bot = v01 + fx * (v11 - v01)
            return (top + fy * (bot - top)).toInt().coerceIn(0, 255)
        }

        val a = channel(24)
        val r = channel(16)
        val g = channel(8)
        val b = channel(0)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun computeHomography(from: FloatArray, to: FloatArray): DoubleArray? {
        // Solve 8x8 linear system A * h = b with h8 = 1.0
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = from[i * 2].toDouble()
            val y = from[i * 2 + 1].toDouble()
            val u = to[i * 2].toDouble()
            val v = to[i * 2 + 1].toDouble()

            val r1 = i * 2
            a[r1][0] = x
            a[r1][1] = y
            a[r1][2] = 1.0
            a[r1][6] = -u * x
            a[r1][7] = -u * y
            a[r1][8] = u

            val r2 = r1 + 1
            a[r2][3] = x
            a[r2][4] = y
            a[r2][5] = 1.0
            a[r2][6] = -v * x
            a[r2][7] = -v * y
            a[r2][8] = v
        }

        // Gaussian elimination with partial pivoting
        for (col in 0 until 8) {
            var pivot = col
            for (row in col + 1 until 8) {
                if (abs(a[row][col]) > abs(a[pivot][col])) pivot = row
            }
            if (abs(a[pivot][col]) < 1e-12) return null
            val tmp = a[col]
            a[col] = a[pivot]
            a[pivot] = tmp

            val div = a[col][col]
            for (j in col..8) a[col][j] /= div

            for (row in 0 until 8) {
                if (row != col) {
                    val factor = a[row][col]
                    for (j in col..8) a[row][j] -= factor * a[col][j]
                }
            }
        }

        return doubleArrayOf(
            a[0][8], a[1][8], a[2][8],
            a[3][8], a[4][8], a[5][8],
            a[6][8], a[7][8], 1.0
        )
    }
}
