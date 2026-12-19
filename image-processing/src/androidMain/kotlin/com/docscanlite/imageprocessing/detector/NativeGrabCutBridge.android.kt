package com.docscanlite.imageprocessing.detector

import com.docscanlite.core.graphics.CurvedDocumentBounds
import com.docscanlite.core.graphics.PlatformBitmap
import kotlin.math.max

actual object NativeGrabCutBridge {

    actual val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("docscan_core")
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    private external fun nativeDetectCurvedBounds(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        maxDim: Int,
        iterations: Int
    ): FloatArray?

    actual fun detectCurvedBounds(
        bitmap: PlatformBitmap,
        maxDim: Int,
        iterations: Int
    ): Pair<CurvedDocumentBounds, Float>? {
        if (!isAvailable) return null

        val workMax = 512
        val maxSide = max(bitmap.width, bitmap.height)
        val scale = if (maxSide > workMax) workMax.toFloat() / maxSide.toFloat() else 1f
        val work = if (scale < 1f) {
            bitmap.scale(
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                filter = true
            )
        } else {
            bitmap
        }

        return try {
            val w = work.width
            val h = work.height
            val pixels = IntArray(w * h)
            work.getPixels(pixels, 0, w, 0, 0, w, h)

            val packed = nativeDetectCurvedBounds(pixels, w, h, maxDim, iterations) ?: return null
            if (packed.size < 25) return null

            val invScale = if (scale < 1f) 1f / scale else 1f
            val scaled24 = FloatArray(24) { packed[it] * invScale }.toList()
            val bounds = CurvedDocumentBounds.fromFloatList(scaled24) ?: return null
            val conf = packed[24].coerceIn(0f, 1f)
            bounds to conf
        } finally {
            if (work !== bitmap) work.recycle()
        }
    }
}
