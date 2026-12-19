package com.docscanlite.core.graphics

import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

actual class PlatformBitmap(val bufferedImage: BufferedImage) {

    @Volatile
    private var recycled: Boolean = false

    actual val width: Int get() = bufferedImage.width
    actual val height: Int get() = bufferedImage.height
    actual val isRecycled: Boolean get() = recycled

    actual fun getPixels(
        pixels: IntArray,
        offset: Int,
        stride: Int,
        x: Int,
        y: Int,
        width: Int,
        height: Int
    ) {
        bufferedImage.getRGB(x, y, width, height, pixels, offset, stride)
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
        bufferedImage.setRGB(x, y, width, height, pixels, offset, stride)
    }

    actual fun copy(mutable: Boolean): PlatformBitmap {
        val out = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.drawImage(bufferedImage, 0, 0, null)
        } finally {
            g.dispose()
        }
        return PlatformBitmap(out)
    }

    actual fun scale(dstWidth: Int, dstHeight: Int, filter: Boolean): PlatformBitmap {
        val w = dstWidth.coerceAtLeast(1)
        val h = dstHeight.coerceAtLeast(1)
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                if (filter) RenderingHints.VALUE_INTERPOLATION_BILINEAR
                else RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
            )
            g.drawImage(bufferedImage, 0, 0, w, h, null)
        } finally {
            g.dispose()
        }
        return PlatformBitmap(out)
    }

    actual fun crop(left: Int, top: Int, width: Int, height: Int): PlatformBitmap {
        val safeLeft = left.coerceIn(0, this.width - 1)
        val safeTop = top.coerceIn(0, this.height - 1)
        val safeWidth = width.coerceIn(1, this.width - safeLeft)
        val safeHeight = height.coerceIn(1, this.height - safeTop)
        val out = BufferedImage(safeWidth, safeHeight, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.drawImage(
                bufferedImage,
                0, 0, safeWidth, safeHeight,
                safeLeft, safeTop, safeLeft + safeWidth, safeTop + safeHeight,
                null
            )
        } finally {
            g.dispose()
        }
        return PlatformBitmap(out)
    }

    actual fun rotate(degrees: Float): PlatformBitmap {
        val rad = Math.toRadians(degrees.toDouble())
        val sinVal = abs(sin(rad))
        val cosVal = abs(cos(rad))
        val newW = (width * cosVal + height * sinVal).roundToInt().coerceAtLeast(1)
        val newH = (height * cosVal + width * sinVal).roundToInt().coerceAtLeast(1)

        val out = BufferedImage(newW, newH, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            val tx = AffineTransform()
            tx.translate((newW - width) / 2.0, (newH - height) / 2.0)
            tx.rotate(rad, width / 2.0, height / 2.0)
            g.drawRenderedImage(bufferedImage, tx)
        } finally {
            g.dispose()
        }
        return PlatformBitmap(out)
    }

    actual fun flip(horizontal: Boolean, vertical: Boolean): PlatformBitmap {
        val out = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            val sx = if (horizontal) -1.0 else 1.0
            val sy = if (vertical) -1.0 else 1.0
            val tx = AffineTransform.getScaleInstance(sx, sy)
            tx.translate(
                if (horizontal) -width.toDouble() else 0.0,
                if (vertical) -height.toDouble() else 0.0
            )
            g.drawRenderedImage(bufferedImage, tx)
        } finally {
            g.dispose()
        }
        return PlatformBitmap(out)
    }

    actual fun applyColorMatrix(matrix4x5: FloatArray): PlatformBitmap {
        val src = IntArray(width * height)
        getPixels(src)
        val transformed = BitmapPixelMath.applyColorMatrixToPixels(src, matrix4x5)
        val out = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        out.setRGB(0, 0, width, height, transformed, 0, width)
        return PlatformBitmap(out)
    }

    actual fun applyPerspective(srcPoints: FloatArray, dstWidth: Int, dstHeight: Int): PlatformBitmap {
        val w = dstWidth.coerceAtLeast(1)
        val h = dstHeight.coerceAtLeast(1)
        val src = IntArray(width * height)
        getPixels(src)
        val warped = BitmapPixelMath.warpPerspective(src, width, height, srcPoints, w, h)
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        out.setRGB(0, 0, w, h, warped, 0, w)
        return PlatformBitmap(out)
    }

    actual fun drawFilledPolygons(polygons: List<List<Point2f>>, argbColor: Int): PlatformBitmap {
        val copy = copy(mutable = true)
        val g = copy.bufferedImage.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color(argbColor, true)
            for (poly in polygons) {
                if (poly.isEmpty()) continue
                val path = Path2D.Float()
                path.moveTo(poly[0].x.toDouble(), poly[0].y.toDouble())
                for (i in 1 until poly.size) {
                    path.lineTo(poly[i].x.toDouble(), poly[i].y.toDouble())
                }
                path.closePath()
                g.fill(path)
            }
        } finally {
            g.dispose()
        }
        return copy
    }

    actual fun pad(left: Int, top: Int, right: Int, bottom: Int, argbColor: Int): PlatformBitmap {
        val newW = (width + left + right).coerceAtLeast(1)
        val newH = (height + top + bottom).coerceAtLeast(1)
        val out = BufferedImage(newW, newH, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.color = Color(argbColor, true)
            g.fillRect(0, 0, newW, newH)
            g.drawImage(bufferedImage, left, top, null)
        } finally {
            g.dispose()
        }
        return PlatformBitmap(out)
    }

    actual fun recycle() {
        recycled = true
        bufferedImage.flush()
    }

    actual companion object {
        actual fun create(width: Int, height: Int): PlatformBitmap =
            PlatformBitmap(
                BufferedImage(
                    width.coerceAtLeast(1),
                    height.coerceAtLeast(1),
                    BufferedImage.TYPE_INT_ARGB
                )
            )
    }
}
