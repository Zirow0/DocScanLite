package com.docscanlite.core.graphics

/**
 * Multiplatform 2D float point (replaces android.graphics.PointF in shared code)
 */
data class Point2f(
    val x: Float = 0f,
    val y: Float = 0f
)

/**
 * Multiplatform 2D float rectangle (replaces android.graphics.RectF in shared code)
 */
data class Rect2f(
    var left: Float = 0f,
    var top: Float = 0f,
    var right: Float = 0f,
    var bottom: Float = 0f
) {
    constructor(src: Rect2f) : this(src.left, src.top, src.right, src.bottom)

    fun width(): Float = right - left
    fun height(): Float = bottom - top
}

/**
 * Multiplatform ARGB color helpers (0xAARRGGBB)
 */
object ArgbColor {
    const val WHITE: Int = 0xFFFFFFFF.toInt()
    const val BLACK: Int = 0xFF000000.toInt()

    fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int =
        ((alpha and 0xFF) shl 24) or
            ((red and 0xFF) shl 16) or
            ((green and 0xFF) shl 8) or
            (blue and 0xFF)

    fun alpha(color: Int): Int = (color ushr 24) and 0xFF
    fun red(color: Int): Int = (color ushr 16) and 0xFF
    fun green(color: Int): Int = (color ushr 8) and 0xFF
    fun blue(color: Int): Int = color and 0xFF
}
