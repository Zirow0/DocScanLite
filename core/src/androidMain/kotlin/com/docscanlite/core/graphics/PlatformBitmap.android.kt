package com.docscanlite.core.graphics

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path

actual class PlatformBitmap(val androidBitmap: Bitmap) {

    actual val width: Int get() = androidBitmap.width
    actual val height: Int get() = androidBitmap.height
    actual val isRecycled: Boolean get() = androidBitmap.isRecycled

    actual fun getPixels(
        pixels: IntArray,
        offset: Int,
        stride: Int,
        x: Int,
        y: Int,
        width: Int,
        height: Int
    ) {
        androidBitmap.getPixels(pixels, offset, stride, x, y, width, height)
    }

    actual fun setPixels(
        pixels: IntArray,
        offset: Int,
        stride: Int,
        x: Int,
        y: Int,
        width: Int,
        height: Int
    ) {
        androidBitmap.setPixels(pixels, offset, stride, x, y, width, height)
    }

    actual fun copy(mutable: Boolean): PlatformBitmap =
        PlatformBitmap(androidBitmap.copy(androidBitmap.config ?: Bitmap.Config.ARGB_8888, mutable))

    actual fun scale(dstWidth: Int, dstHeight: Int, filter: Boolean): PlatformBitmap =
        PlatformBitmap(
            Bitmap.createScaledBitmap(
                androidBitmap,
                dstWidth.coerceAtLeast(1),
                dstHeight.coerceAtLeast(1),
                filter
            )
        )

    actual fun crop(left: Int, top: Int, width: Int, height: Int): PlatformBitmap {
        val safeLeft = left.coerceIn(0, this.width - 1)
        val safeTop = top.coerceIn(0, this.height - 1)
        val safeWidth = width.coerceIn(1, this.width - safeLeft)
        val safeHeight = height.coerceIn(1, this.height - safeTop)
        return PlatformBitmap(Bitmap.createBitmap(androidBitmap, safeLeft, safeTop, safeWidth, safeHeight))
    }

    actual fun rotate(degrees: Float): PlatformBitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        return PlatformBitmap(Bitmap.createBitmap(androidBitmap, 0, 0, width, height, matrix, true))
    }

    actual fun flip(horizontal: Boolean, vertical: Boolean): PlatformBitmap {
        val sx = if (horizontal) -1f else 1f
        val sy = if (vertical) -1f else 1f
        val matrix = Matrix().apply { preScale(sx, sy) }
        return PlatformBitmap(Bitmap.createBitmap(androidBitmap, 0, 0, width, height, matrix, true))
    }

    actual fun applyColorMatrix(matrix4x5: FloatArray): PlatformBitmap {
        val output = Bitmap.createBitmap(width, height, androidBitmap.config ?: Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix(matrix4x5))
        }
        canvas.drawBitmap(androidBitmap, 0f, 0f, paint)
        return PlatformBitmap(output)
    }

    actual fun applyPerspective(srcPoints: FloatArray, dstWidth: Int, dstHeight: Int): PlatformBitmap {
        val w = dstWidth.coerceAtLeast(1)
        val h = dstHeight.coerceAtLeast(1)
        val dstPoints = floatArrayOf(
            0f, 0f,
            w.toFloat(), 0f,
            w.toFloat(), h.toFloat(),
            0f, h.toFloat()
        )
        val matrix = Matrix()
        matrix.setPolyToPoly(srcPoints, 0, dstPoints, 0, 4)
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(androidBitmap, matrix, paint)
        return PlatformBitmap(result)
    }

    actual fun drawFilledPolygons(polygons: List<List<Point2f>>, argbColor: Int): PlatformBitmap {
        val out = androidBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val paint = Paint().apply {
            color = argbColor
            style = Paint.Style.FILL
            isAntiAlias = true
        }
        for (poly in polygons) {
            if (poly.isEmpty()) continue
            val path = Path()
            path.moveTo(poly[0].x, poly[0].y)
            for (i in 1 until poly.size) {
                path.lineTo(poly[i].x, poly[i].y)
            }
            path.close()
            canvas.drawPath(path, paint)
        }
        return PlatformBitmap(out)
    }

    actual fun pad(left: Int, top: Int, right: Int, bottom: Int, argbColor: Int): PlatformBitmap {
        val newW = (width + left + right).coerceAtLeast(1)
        val newH = (height + top + bottom).coerceAtLeast(1)
        val out = Bitmap.createBitmap(newW, newH, androidBitmap.config ?: Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(argbColor)
        canvas.drawBitmap(androidBitmap, left.toFloat(), top.toFloat(), null)
        return PlatformBitmap(out)
    }

    actual fun recycle() {
        if (!androidBitmap.isRecycled) {
            androidBitmap.recycle()
        }
    }

    actual companion object {
        actual fun create(width: Int, height: Int): PlatformBitmap =
            PlatformBitmap(
                Bitmap.createBitmap(
                    width.coerceAtLeast(1),
                    height.coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888
                )
            )
    }
}
