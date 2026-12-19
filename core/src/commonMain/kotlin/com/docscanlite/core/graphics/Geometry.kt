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

/**
 * 2D Cubic Bezier edge defined by endpoints [p0], [p3] and interior control points [p1], [p2].
 */
data class CubicBezier2f(
    val p0: Point2f,
    val p1: Point2f,
    val p2: Point2f,
    val p3: Point2f
) {
    fun eval(t: Float): Point2f {
        val u = 1f - t
        val uu = u * u
        val tt = t * t
        val b0 = uu * u
        val b1 = 3f * uu * t
        val b2 = 3f * u * tt
        val b3 = tt * t
        return Point2f(
            x = b0 * p0.x + b1 * p1.x + b2 * p2.x + b3 * p3.x,
            y = b0 * p0.y + b1 * p1.y + b2 * p2.y + b3 * p3.y
        )
    }

    fun sample(steps: Int = 24): List<Point2f> =
        (0 until steps).map { i -> eval(i.toFloat() / steps.toFloat()) }

    fun reversed(): CubicBezier2f = CubicBezier2f(p3, p2, p1, p0)

    /**
     * Maximum perpendicular distance of interior control points from the straight chord p0 -> p3.
     */
    fun maxCurvatureOffset(): Float {
        val dx = p3.x - p0.x
        val dy = p3.y - p0.y
        val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 1e-4f) return 0f
        fun dist(p: Point2f): Float =
            kotlin.math.abs((p.x - p0.x) * dy - (p.y - p0.y) * dx) / len
        return kotlin.math.max(dist(p1), dist(p2))
    }

    fun isStraight(tolerancePx: Float = 2f): Boolean = maxCurvatureOffset() <= tolerancePx

    companion object {
        fun straight(p0: Point2f, p3: Point2f): CubicBezier2f = CubicBezier2f(
            p0 = p0,
            p1 = Point2f(p0.x + (p3.x - p0.x) / 3f, p0.y + (p3.y - p0.y) / 3f),
            p2 = Point2f(p0.x + (p3.x - p0.x) * 2f / 3f, p0.y + (p3.y - p0.y) * 2f / 3f),
            p3 = p3
        )
    }
}

/**
 * Curved document boundary represented by 4 clockwise Cubic Bezier edges sharing 4 corners:
 * - edge 0 ([top]):    TL -> TR
 * - edge 1 ([right]):  TR -> BR
 * - edge 2 ([bottom]): BR -> BL
 * - edge 3 ([left]):   BL -> TL
 *
 * Compactly serialized as 24 floats: 4 corners (8) + 8 interior Bezier control points (16).
 * Backward-compatible with legacy 8-float straight quadrilateral bounds.
 */
data class CurvedDocumentBounds(
    val top: CubicBezier2f,
    val right: CubicBezier2f,
    val bottom: CubicBezier2f,
    val left: CubicBezier2f
) {
    /** Four shared corner points in clockwise order: TL, TR, BR, BL. */
    val corners: List<Point2f>
        get() = listOf(top.p0, right.p0, bottom.p0, left.p0)

    /** Returns the edge by clockwise index (0=top, 1=right, 2=bottom, 3=left). */
    fun edge(index: Int): CubicBezier2f = when (index) {
        0 -> top
        1 -> right
        2 -> bottom
        3 -> left
        else -> top
    }

    /** Returns one of the 8 interior control points (edgeIndex 0..3, handleIndex 0..1). */
    fun controlPoint(edgeIndex: Int, handleIndex: Int): Point2f {
        val e = edge(edgeIndex)
        return if (handleIndex == 0) e.p1 else e.p2
    }

    /**
     * Moves corner [index] (0=TL, 1=TR, 2=BR, 3=BL) to [newPos] and translates the adjacent
     * curve handles proportionally so existing edge curvature is preserved.
     */
    fun withCorner(index: Int, newPos: Point2f): CurvedDocumentBounds {
        val old = corners[index]
        val dx = newPos.x - old.x
        val dy = newPos.y - old.y
        fun shift(p: Point2f, w: Float) = Point2f(p.x + dx * w, p.y + dy * w)
        return when (index) {
            0 -> copy(
                top = top.copy(
                    p0 = newPos,
                    p1 = shift(top.p1, 2f / 3f),
                    p2 = shift(top.p2, 1f / 3f)
                ),
                left = left.copy(
                    p3 = newPos,
                    p2 = shift(left.p2, 2f / 3f),
                    p1 = shift(left.p1, 1f / 3f)
                )
            )
            1 -> copy(
                top = top.copy(
                    p3 = newPos,
                    p2 = shift(top.p2, 2f / 3f),
                    p1 = shift(top.p1, 1f / 3f)
                ),
                right = right.copy(
                    p0 = newPos,
                    p1 = shift(right.p1, 2f / 3f),
                    p2 = shift(right.p2, 1f / 3f)
                )
            )
            2 -> copy(
                right = right.copy(
                    p3 = newPos,
                    p2 = shift(right.p2, 2f / 3f),
                    p1 = shift(right.p1, 1f / 3f)
                ),
                bottom = bottom.copy(
                    p0 = newPos,
                    p1 = shift(bottom.p1, 2f / 3f),
                    p2 = shift(bottom.p2, 1f / 3f)
                )
            )
            3 -> copy(
                bottom = bottom.copy(
                    p3 = newPos,
                    p2 = shift(bottom.p2, 2f / 3f),
                    p1 = shift(bottom.p1, 1f / 3f)
                ),
                left = left.copy(
                    p0 = newPos,
                    p1 = shift(left.p1, 2f / 3f),
                    p2 = shift(left.p2, 1f / 3f)
                )
            )
            else -> this
        }
    }

    /** Moves interior control point [handleIndex] (0=p1, 1=p2) on edge [edgeIndex] (0..3). */
    fun withControlPoint(edgeIndex: Int, handleIndex: Int, newPos: Point2f): CurvedDocumentBounds =
        when (edgeIndex) {
            0 -> copy(top = if (handleIndex == 0) top.copy(p1 = newPos) else top.copy(p2 = newPos))
            1 -> copy(right = if (handleIndex == 0) right.copy(p1 = newPos) else right.copy(p2 = newPos))
            2 -> copy(bottom = if (handleIndex == 0) bottom.copy(p1 = newPos) else bottom.copy(p2 = newPos))
            3 -> copy(left = if (handleIndex == 0) left.copy(p1 = newPos) else left.copy(p2 = newPos))
            else -> this
        }

    /**
     * Pulls an edge so its Bezier midpoint (t=0.5) moves toward [newMidpoint] while keeping corners fixed.
     * Useful for intuitive single-finger "bend the edge" dragging.
     */
    fun withEdgeMidpoint(edgeIndex: Int, newMidpoint: Point2f): CurvedDocumentBounds {
        val e = edge(edgeIndex)
        val curMid = e.eval(0.5f)
        // B(0.5) = 0.125*p0 + 0.375*p1 + 0.375*p2 + 0.125*p3 -> shifting p1 & p2 by d shifts B(0.5) by 0.75*d
        val factor = 4f / 3f
        val dx = (newMidpoint.x - curMid.x) * factor
        val dy = (newMidpoint.y - curMid.y) * factor
        val shifted = e.copy(
            p1 = Point2f(e.p1.x + dx, e.p1.y + dy),
            p2 = Point2f(e.p2.x + dx, e.p2.y + dy)
        )
        return when (edgeIndex) {
            0 -> copy(top = shifted)
            1 -> copy(right = shifted)
            2 -> copy(bottom = shifted)
            3 -> copy(left = shifted)
            else -> this
        }
    }

    /** Returns a straight-edged boundary preserving the current 4 corners. */
    fun flattenToStraight(): CurvedDocumentBounds = fromCorners(corners)

    fun isEffectivelyStraight(tolerancePx: Float = 2f): Boolean =
        top.isStraight(tolerancePx) &&
            right.isStraight(tolerancePx) &&
            bottom.isStraight(tolerancePx) &&
            left.isStraight(tolerancePx)

    fun toPolygon(stepsPerSide: Int = 24): List<Point2f> = buildList(stepsPerSide * 4) {
        addAll(top.sample(stepsPerSide))
        addAll(right.sample(stepsPerSide))
        addAll(bottom.sample(stepsPerSide))
        addAll(left.sample(stepsPerSide))
    }

    /** Serializes to 24 floats: [TL, TR, BR, BL, top.p1, top.p2, right.p1, right.p2, bottom.p1, bottom.p2, left.p1, left.p2]. */
    fun toFloatList(): List<Float> = listOf(
        top.p0.x, top.p0.y,
        right.p0.x, right.p0.y,
        bottom.p0.x, bottom.p0.y,
        left.p0.x, left.p0.y,
        top.p1.x, top.p1.y, top.p2.x, top.p2.y,
        right.p1.x, right.p1.y, right.p2.x, right.p2.y,
        bottom.p1.x, bottom.p1.y, bottom.p2.x, bottom.p2.y,
        left.p1.x, left.p1.y, left.p2.x, left.p2.y
    )

    companion object {
        fun fromCorners(corners: List<Point2f>): CurvedDocumentBounds {
            require(corners.size == 4) { "Expected 4 corners, got ${corners.size}" }
            return CurvedDocumentBounds(
                top = CubicBezier2f.straight(corners[0], corners[1]),
                right = CubicBezier2f.straight(corners[1], corners[2]),
                bottom = CubicBezier2f.straight(corners[2], corners[3]),
                left = CubicBezier2f.straight(corners[3], corners[0])
            )
        }

        /** Parses either legacy 8-float straight bounds or 24-float curved Bezier bounds. */
        fun fromFloatList(values: List<Float>): CurvedDocumentBounds? = when (values.size) {
            8 -> fromCorners(
                listOf(
                    Point2f(values[0], values[1]),
                    Point2f(values[2], values[3]),
                    Point2f(values[4], values[5]),
                    Point2f(values[6], values[7])
                )
            )
            24 -> {
                val tl = Point2f(values[0], values[1])
                val tr = Point2f(values[2], values[3])
                val br = Point2f(values[4], values[5])
                val bl = Point2f(values[6], values[7])
                CurvedDocumentBounds(
                    top = CubicBezier2f(tl, Point2f(values[8], values[9]), Point2f(values[10], values[11]), tr),
                    right = CubicBezier2f(tr, Point2f(values[12], values[13]), Point2f(values[14], values[15]), br),
                    bottom = CubicBezier2f(br, Point2f(values[16], values[17]), Point2f(values[18], values[19]), bl),
                    left = CubicBezier2f(bl, Point2f(values[20], values[21]), Point2f(values[22], values[23]), tl)
                )
            }
            else -> null
        }
    }
}
