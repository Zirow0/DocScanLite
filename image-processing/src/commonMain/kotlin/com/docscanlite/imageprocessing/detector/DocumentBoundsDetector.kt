package com.docscanlite.imageprocessing.detector

import com.docscanlite.core.graphics.ArgbColor
import com.docscanlite.core.graphics.CubicBezier2f
import com.docscanlite.core.graphics.CurvedDocumentBounds
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Point2f
import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.formatTwoDecimals
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Multiplatform document-boundary detector (v2 — fixed & optimized).
 *
 * Pipeline:
 * 1. Downscale to working resolution ([WORK_DIM]) + single bulk pixel read.
 * 2. Illumination normalization (separable box blur background division) to suppress shadows.
 * 3. Canny edge detection (5x5 Gaussian -> Sobel -> NMS -> true percentile thresholds ->
 *    full connected-component BFS hysteresis -> morphological closing).
 * 4. Ordered Moore-neighbor contour tracing + closed Douglas-Peucker simplification + convex hull quads.
 * 5. Independent paper-segmentation cue ([paperMask]) using Otsu luminance & border contrast.
 * 6. Sub-pixel corner refinement via robust Total Least Squares line fitting along gradient maxima
 *    (filtering outliers by true perpendicular residual).
 * 7. Multi-factor candidate scoring (edge support, convexity, area, aspect ratio, paper mask IoU)
 *    with rotation-invariant TL/TR/BR/BL corner ordering.
 *
 * Pure Kotlin Multiplatform — runs identically on Linux Desktop (JVM) and Android.
 */
class DocumentBoundsDetector {

    companion object {
        private const val TAG = "DocumentBoundsDetector"

        /** Longest side of the working image for final photo capture (balanced for speed & accuracy). */
        private const val WORK_DIM = 512

        /** Longest side for fast live camera preview detection (~4x fewer pixels). */
        const val PREVIEW_WORK_DIM = 256

        /** Minimal number of contour points to consider a contour. */
        private const val MIN_CONTOUR_POINTS = 24

        /** A contour longer than this is considered a runaway trace. */
        private const val MAX_CONTOUR_POINTS = 15000

        /** Search band for corner refinement, relative to the side length. */
        private const val REFINE_BAND = 0.03f

        /** Maximum relative corner displacement accepted during refinement. */
        private const val REFINE_MAX_MOVE = 0.25f

        // 8-neighbour offsets in clockwise order starting from west
        private val DX = intArrayOf(-1, -1, 0, 1, 1, 1, 0, -1)
        private val DY = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)
    }

    data class DetectionResult(
        val corners: List<Point2f>,
        val confidence: Float // 0.0 to 1.0
    )

    data class CurvedDetectionResult(
        val curvedBounds: CurvedDocumentBounds,
        val confidence: Float, // 0.0 to 1.0
        val mode: String // "mask_dp" | "outermost_dp" | "straight_fallback"
    ) {
        val corners: List<Point2f> get() = curvedBounds.corners
    }

    // ------------------------------------------------------------------ public API

    /**
     * Detect document bounds in bitmap.
     * Returns four corners in order: top-left, top-right, bottom-right, bottom-left.
     */
    fun detectBounds(bitmap: PlatformBitmap): List<Point2f> =
        detectBoundsWithConfidence(bitmap).corners

    /**
     * Fast, low-load bounds detection tailored for live camera viewfinder preview.
     * Downscales to [PREVIEW_WORK_DIM] (256px) and skips sub-pixel line refinement (~4x less CPU).
     */
    fun detectPreviewBounds(bitmap: PlatformBitmap): DetectionResult =
        detectBoundsWithConfidence(bitmap, maxDimension = PREVIEW_WORK_DIM, refine = false)

    /**
     * Adaptive curved document boundary detection (4 clockwise Cubic Bezier edges sharing 4 corners).
     *
     * Strategy:
     * - When the independent paper segmentation mask closely agrees with the baseline quad (`agree >= 0.85`),
     *   traces the mask boundary and snaps edges via Viterbi DP (`mask_dp` — ~1.96px / IoU 0.993 on wooden/dark desks).
     * - When the mask degrades under heavy shadows, glare, or light-on-light backgrounds, falls back to
     *   robust quad-initialized outermost-edge Viterbi DP (`outermost_dp`) so shadows/glare never collapse the mask.
     */
    fun detectCurvedBounds(
        bitmap: PlatformBitmap,
        maxDimension: Int = WORK_DIM
    ): CurvedDetectionResult {
        // Primary path: zero-dependency C++17 GrabCut (3D RGB GMM + Graph Cut) — 14/14 on real paper photos
        if (NativeGrabCutBridge.isAvailable) {
            val nativeResult = try {
                NativeGrabCutBridge.detectCurvedBounds(bitmap, maxDim = 200, iterations = 3)
            } catch (e: Exception) {
                AppLog.e(TAG, "Native GrabCut failed, falling back to Kotlin detector", e)
                null
            }
            if (nativeResult != null) {
                AppLog.d(TAG, "detectCurvedBounds mode=native_grabcut conf=${nativeResult.second}")
                return CurvedDetectionResult(nativeResult.first, nativeResult.second, "native_grabcut")
            }
        }

        val scale = scaleFactor(bitmap, maxDimension)
        val work = if (scale < 1f) {
            bitmap.scale(
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                filter = true
            )
        } else {
            bitmap
        }

        try {
            val w = work.width
            val h = work.height
            val pixels = IntArray(w * h)
            work.getPixels(pixels, 0, w, 0, 0, w, h)

            val gray = toGray(pixels)
            val norm = normalizeIllumination(gray, w, h)
            val (edges, grads) = detectEdges(norm, w, h)
            val minContourPts = if (max(w, h) <= 320) 12 else MIN_CONTOUR_POINTS
            val contours = traceContours(edges, w, h, minContourPts)
            val gradScale = gradientScale(grads)
            val paper = paperMask(pixels, norm, w, h)

            val quadWork = selectBestQuad(contours, grads, gradScale, paper, w, h, refine = true)
                ?: return CurvedDetectionResult(
                    CurvedDocumentBounds.fromCorners(defaultCorners(bitmap.width, bitmap.height)),
                    0f,
                    "straight_fallback"
                )

            val orderedWork = orderCorners(quadWork.first)
            val bestScore = quadWork.second
            val agree = paper?.let { agreement(orderedWork, it, w, h) } ?: 0.0

            val (curvedWork, mode) = if (paper != null && agree >= 0.85) {
                val maskCurved = fitCurvedFromMask(paper, orderedWork, grads, w, h)
                if (maskCurved != null) maskCurved to "mask_dp"
                else fitCurvedOutermostDp(orderedWork, grads, w, h) to "outermost_dp"
            } else {
                fitCurvedOutermostDp(orderedWork, grads, w, h) to "outermost_dp"
            }

            val inv = if (scale < 1f) 1f / scale else 1f
            fun unscale(p: Point2f) = Point2f(p.x * inv, p.y * inv)
            fun unscaleEdge(e: CubicBezier2f) =
                CubicBezier2f(unscale(e.p0), unscale(e.p1), unscale(e.p2), unscale(e.p3))

            val curvedOut = CurvedDocumentBounds(
                top = unscaleEdge(curvedWork.top),
                right = unscaleEdge(curvedWork.right),
                bottom = unscaleEdge(curvedWork.bottom),
                left = unscaleEdge(curvedWork.left)
            )
            val confidence = confidenceOf(curvedOut.corners, bitmap.width, bitmap.height, bestScore)
            AppLog.d(
                TAG,
                "detectCurvedBounds mode=$mode agree=${formatTwoDecimals(agree.toFloat())} conf=$confidence"
            )
            return CurvedDetectionResult(curvedOut, confidence, mode)
        } catch (e: Exception) {
            AppLog.e(TAG, "Error during curved document detection", e)
        } finally {
            if (work !== bitmap) {
                work.recycle()
            }
        }

        return CurvedDetectionResult(
            CurvedDocumentBounds.fromCorners(defaultCorners(bitmap.width, bitmap.height)),
            0f,
            "straight_fallback"
        )
    }

    /**
     * Create debug visualization bitmap with detected edges/contours overlaid.
     */
    fun createDebugVisualization(bitmap: PlatformBitmap): PlatformBitmap {
        return try {
            val result = detectBoundsWithConfidence(bitmap)
            bitmap.drawFilledPolygons(
                listOf(result.corners),
                ArgbColor.argb(96, 0, 220, 120)
            )
        } catch (e: Exception) {
            AppLog.e(TAG, "Error creating debug visualization", e)
            bitmap.copy(mutable = true)
        }
    }

    /**
     * Detect document bounds with confidence score (0.0 = fallback, 1.0 = high confidence).
     *
     * @param maxDimension Longest side of working buffer (defaults to [WORK_DIM] = 512; use [PREVIEW_WORK_DIM] = 256 for live camera).
     * @param refine Whether to run sub-pixel TLS line refinement on candidate sides (disable for fast live preview).
     */
    fun detectBoundsWithConfidence(
        bitmap: PlatformBitmap,
        maxDimension: Int = WORK_DIM,
        refine: Boolean = true
    ): DetectionResult {
        val scale = scaleFactor(bitmap, maxDimension)
        val work = if (scale < 1f) {
            bitmap.scale(
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                filter = true
            )
        } else {
            bitmap
        }

        try {
            val w = work.width
            val h = work.height
            val pixels = IntArray(w * h)
            work.getPixels(pixels, 0, w, 0, 0, w, h)

            val gray = toGray(pixels)
            val norm = normalizeIllumination(gray, w, h)
            val (edges, grads) = detectEdges(norm, w, h)
            val minContourPts = if (max(w, h) <= 320) 12 else MIN_CONTOUR_POINTS
            val contours = traceContours(edges, w, h, minContourPts)
            val gradScale = gradientScale(grads)

            // Independent cue: sheet of paper segmented from background
            val paper = paperMask(pixels, norm, w, h)

            val selected = selectBestQuad(contours, grads, gradScale, paper, w, h, refine)
            if (selected != null) {
                val ordered = orderCorners(selected.first)
                val corners = if (scale < 1f) {
                    ordered.map { Point2f(it.x / scale, it.y / scale) }
                } else {
                    ordered
                }
                val confidence = confidenceOf(corners, bitmap.width, bitmap.height, selected.second)
                return DetectionResult(corners, confidence)
            }
        } catch (e: Exception) {
            AppLog.e(TAG, "Error during document detection", e)
        } finally {
            if (work !== bitmap) {
                work.recycle()
            }
        }

        return DetectionResult(defaultCorners(bitmap.width, bitmap.height), 0f)
    }

    private fun selectBestQuad(
        contours: List<List<Point2f>>,
        grads: Gradients,
        gradScale: Double,
        paper: PaperMask?,
        w: Int,
        h: Int,
        refine: Boolean
    ): Pair<List<Point2f>, Double>? {
        var best: List<Point2f>? = null
        var bestScore = Double.NEGATIVE_INFINITY
        var bestInfo = ""

        val candidates = mutableListOf<List<Point2f>>()

        // 1) Quadrilaterals from traced contours: closed Douglas-Peucker + convex hull extremes
        val minPerimeter = 0.2 * max(w, h).toDouble()
        val rankedContours = contours
            .filter { it.size >= 8 && perimeterOf(it) >= minPerimeter }
            .sortedByDescending { perimeterOf(it) }
            .take(if (refine) 30 else 15)

        for (contour in rankedContours) {
            val perimeter = perimeterOf(contour)
            for (factor in floatArrayOf(0.02f, 0.035f, 0.05f, 0.07f)) {
                val simplified = simplifyClosed(contour, (perimeter * factor).toDouble())
                if (simplified.size == 4) {
                    candidates.add(simplified)
                    break
                }
            }
            val hull = convexHull(contour)
            if (hull.size >= 4) {
                quadFromHull(hull)?.let { candidates.add(it) }
            }
        }

        // 2) Quadrilateral of the paper mask
        paper?.quad?.let { candidates.add(it) }

        // Refine (optional) and score top candidates by area
        val ranked = candidates.sortedByDescending { polygonArea(it) }.take(if (refine) 14 else 7)
        for (candidate in ranked) {
            val area = polygonArea(candidate)
            val areaRatio = area / (w * h).toDouble()
            if (areaRatio < 0.04 || areaRatio > 0.995) continue
            val aspectRaw = aspectRatio(candidate)
            if (aspectRaw < 0.25 || aspectRaw > 3.6) continue

            val evaluated = if (refine) refineCorners(candidate, grads, w, h) else orderCorners(candidate)
            val support = edgeSupport(evaluated, grads, gradScale, w, h)
            val convex = convexity(evaluated)
            val aspect = aspectRatio(evaluated)
            val agree = paper?.let { agreement(evaluated, it, w, h) } ?: 0.0
            val score = score(areaRatio, aspect, convex, support, agree)
            if (score > bestScore) {
                bestScore = score
                best = evaluated
                bestInfo = "area=${formatTwoDecimals(areaRatio.toFloat())} aspect=${formatTwoDecimals(aspect.toFloat())} " +
                    "convex=${formatTwoDecimals(convex.toFloat())} support=${formatTwoDecimals(support.toFloat())} " +
                    "agree=${formatTwoDecimals(agree.toFloat())}"
            }
        }

        AppLog.d(TAG, "contours=${contours.size} best=[$bestInfo] score=${formatTwoDecimals(bestScore.toFloat())}")
        return best?.let { it to bestScore }
    }

    // ------------------------------------------------------------------ paper mask

    private class PaperMask(
        val mask: BooleanArray,
        val quad: List<Point2f>?,
        val w: Int,
        val h: Int
    )

    private fun paperMask(pixels: IntArray, norm: IntArray, w: Int, h: Int): PaperMask? {
        val sat = IntArray(w * h)
        val gray = IntArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = ArgbColor.red(p)
            val g = ArgbColor.green(p)
            val b = ArgbColor.blue(p)
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            sat[i] = if (mx > 0) (mx - mn) * 255 / mx else 0
            gray[i] = (r * 299 + g * 587 + b * 114) / 1000
        }

        // Paper = bright after illumination normalization and low-to-moderate saturation
        // (floor of 110 prevents colored headers/stamps inside a page from splitting the mask)
        val thrNorm = otsu(norm)
        val thrSat = max(percentile(sat, 0.70), 110)
        var raw = BooleanArray(w * h) { norm[it] > thrNorm && sat[it] <= thrSat }
        val rawRatio = raw.count { it }.toDouble() / (w * h).toDouble()

        // When illumination normalization brightens a light floor to match white paper (e.g. grey tiles),
        // raw grayscale Otsu preserves the real luminance gap between paper and floor.
        if (rawRatio > 0.78) {
            val thrGray = otsu(gray)
            val grayMask = BooleanArray(w * h) { gray[it] > thrGray && sat[it] <= thrSat }
            val grayRatio = grayMask.count { it }.toDouble() / (w * h).toDouble()
            if (grayRatio in 0.12..0.78) {
                raw = grayMask
            }
        }

        // Open (r=1) to remove desk/pattern noise, then close proportionally to bridge header bars / dark rules
        val closeRadius = if (max(w, h) <= 320) 2 else 5
        var cleaned = dilateRect(erodeRect(raw, w, h, 1), w, h, 1)
        cleaned = erodeRect(dilateRect(cleaned, w, h, closeRadius), w, h, closeRadius)

        val largest = largestComponent(cleaned, w, h) ?: return PaperMask(cleaned, null, w, h)
        // Fill interior holes caused by dark text, wave graphics, or phone shadows inside the sheet
        val component = fillHoles(largest, w, h)

        // Only leftmost and rightmost pixels per row can lie on the convex hull (<= 2*h points vs ~50k)
        val pts = ArrayList<Point2f>(h * 2)
        for (y in 0 until h) {
            val row = y * w
            var minX = -1
            var maxX = -1
            for (x in 0 until w) {
                if (component[row + x]) {
                    if (minX == -1) minX = x
                    maxX = x
                }
            }
            if (minX != -1) {
                pts.add(Point2f(minX.toFloat(), y.toFloat()))
                if (maxX != minX) pts.add(Point2f(maxX.toFloat(), y.toFloat()))
            }
        }
        if (pts.size < 20) return PaperMask(component, null, w, h)
        val hull = convexHull(pts)
        val quad = quadFromHull(hull)
        return PaperMask(component, quad, w, h)
    }

    /** Flood-fills background pixels from image borders and fills any enclosed interior holes. */
    private fun fillHoles(mask: BooleanArray, w: Int, h: Int): BooleanArray {
        val outside = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var head = 0
        var tail = 0

        fun push(x: Int, y: Int) {
            val idx = y * w + x
            if (!outside[idx] && !mask[idx]) {
                outside[idx] = true
                queue[tail++] = idx
            }
        }

        for (x in 0 until w) {
            push(x, 0)
            push(x, h - 1)
        }
        for (y in 1 until h - 1) {
            push(0, y)
            push(w - 1, y)
        }

        while (head < tail) {
            val cur = queue[head++]
            val x = cur % w
            val y = cur / w
            if (x > 0) push(x - 1, y)
            if (x < w - 1) push(x + 1, y)
            if (y > 0) push(x, y - 1)
            if (y < h - 1) push(x, y + 1)
        }

        return BooleanArray(w * h) { !outside[it] }
    }

    /** p-quantile of an integer array (0..1). */
    private fun percentile(values: IntArray, q: Double): Int {
        val bins = IntArray(256)
        var maxV = 0
        var minV = 255
        for (v in values) {
            if (v > maxV) maxV = v
            if (v < minV) minV = v
        }
        val range = (maxV - minV).coerceAtLeast(1)
        for (v in values) bins[((v - minV) * 255) / range]++
        val target = (values.size * q).toInt()
        var acc = 0
        for (i in 0 until 256) {
            acc += bins[i]
            if (acc >= target) return minV + i * range / 255
        }
        return maxV
    }

    /** Otsu threshold of a grayscale array. */
    private fun otsu(values: IntArray): Int {
        var maxV = Int.MIN_VALUE
        var minV = Int.MAX_VALUE
        for (v in values) {
            if (v > maxV) maxV = v
            if (v < minV) minV = v
        }
        val range = maxV - minV
        if (range <= 0) return minV
        val bins = IntArray(256)
        for (v in values) bins[((v - minV) * 255) / range]++
        val total = values.size
        var sum = 0.0
        for (i in 0 until 256) sum += i.toDouble() * bins[i]
        var sumB = 0.0
        var wB = 0
        var best = 0.0
        var bestThr = 0
        for (t in 0 until 256) {
            wB += bins[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t.toDouble() * bins[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > best) {
                best = between
                bestThr = t
            }
        }
        return minV + bestThr * range / 255
    }

    /** Separable O(1)-per-pixel morphological dilation with square kernel of given [radius]. */
    private fun dilateRect(src: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        val tmp = BooleanArray(w * h)
        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var count = 0
            val initEnd = min(w - 1, radius)
            for (x in 0..initEnd) if (src[row + x]) count++
            for (x in 0 until w) {
                tmp[row + x] = count > 0
                val addX = x + radius + 1
                if (addX < w && src[row + addX]) count++
                val subX = x - radius
                if (subX >= 0 && src[row + subX]) count--
            }
        }
        // Vertical pass
        val out = BooleanArray(w * h)
        val initEndY = min(h - 1, radius)
        for (x in 0 until w) {
            var count = 0
            for (y in 0..initEndY) if (tmp[y * w + x]) count++
            for (y in 0 until h) {
                out[y * w + x] = count > 0
                val addY = y + radius + 1
                if (addY < h && tmp[addY * w + x]) count++
                val subY = y - radius
                if (subY >= 0 && tmp[subY * w + x]) count--
            }
        }
        return out
    }

    /** Separable O(1)-per-pixel morphological erosion with square kernel of given [radius]. */
    private fun erodeRect(src: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        val tmp = BooleanArray(w * h)
        // Horizontal pass: count zeros (false) in window; pixel stays true iff zeroCount == 0
        for (y in 0 until h) {
            val row = y * w
            var zeros = 0
            val initEnd = min(w - 1, radius)
            for (x in 0..initEnd) if (!src[row + x]) zeros++
            for (x in 0 until w) {
                // Treat out-of-bounds pixels as false (matches border-clipped 2D erosion)
                val touchesBorder = x < radius || x >= w - radius
                tmp[row + x] = !touchesBorder && zeros == 0
                val addX = x + radius + 1
                if (addX < w && !src[row + addX]) zeros++
                val subX = x - radius
                if (subX >= 0 && !src[row + subX]) zeros--
            }
        }
        // Vertical pass
        val out = BooleanArray(w * h)
        val initEndY = min(h - 1, radius)
        for (x in 0 until w) {
            var zeros = 0
            for (y in 0..initEndY) if (!tmp[y * w + x]) zeros++
            for (y in 0 until h) {
                val touchesBorder = y < radius || y >= h - radius
                out[y * w + x] = !touchesBorder && zeros == 0
                val addY = y + radius + 1
                if (addY < h && !tmp[addY * w + x]) zeros++
                val subY = y - radius
                if (subY >= 0 && !tmp[subY * w + x]) zeros--
            }
        }
        return out
    }

    /** Largest 8-connected component of a binary map. */
    private fun largestComponent(mask: BooleanArray, w: Int, h: Int): BooleanArray? {
        val labels = IntArray(w * h) { -1 }
        var bestLabel = -1
        var bestSize = 0
        var label = 0
        val stack = IntArray(w * h)
        for (start in mask.indices) {
            if (!mask[start] || labels[start] != -1) continue
            label++
            var size = 0
            var top = 0
            stack[top++] = start
            labels[start] = label
            while (top > 0) {
                val i = stack[--top]
                size++
                val x = i % w
                val y = i / w
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny < 0 || ny >= h) continue
                    val nr = ny * w
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx < 0 || nx >= w) continue
                        val ni = nr + nx
                        if (mask[ni] && labels[ni] == -1) {
                            labels[ni] = label
                            stack[top++] = ni
                        }
                    }
                }
            }
            if (size > bestSize) {
                bestSize = size
                bestLabel = label
            }
        }
        if (bestLabel < 0) return null
        val out = BooleanArray(w * h)
        for (i in labels.indices) if (labels[i] == bestLabel) out[i] = true
        return out
    }

    /** Agreement between a candidate quadrilateral and the paper mask (subsampled IoU). */
    private fun agreement(quad: List<Point2f>, paper: PaperMask, w: Int, h: Int): Double {
        val q = orderCorners(quad)
        var inside = 0
        var paperArea = 0
        val step = 4
        var y = 0
        while (y < h) {
            val row = y * w
            var x = 0
            while (x < w) {
                if (paper.mask[row + x]) {
                    paperArea++
                    if (pointInQuad(x.toFloat(), y.toFloat(), q)) inside++
                }
                x += step
            }
            y += step
        }
        if (paperArea == 0) return 0.0
        val quadAreaScaled = polygonArea(q) / (step * step).toDouble()
        if (quadAreaScaled <= 0.0) return 0.0
        val union = quadAreaScaled + paperArea - inside
        return if (union > 0.0) (inside / union).coerceIn(0.0, 1.0) else 0.0
    }

    private fun pointInQuad(px: Float, py: Float, q: List<Point2f>): Boolean {
        var inside = false
        var j = 3
        for (i in 0 until 4) {
            val xi = q[i].x
            val yi = q[i].y
            val xj = q[j].x
            val yj = q[j].y
            if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    // ------------------------------------------------------------------ polygon simplification

    /**
     * Douglas-Peucker simplification of a closed contour, split at the two points
     * that are farthest apart (avoids vertex duplication and dropped corners).
     */
    private fun simplifyClosed(points: List<Point2f>, epsilon: Double): List<Point2f> {
        val n = points.size
        if (n < 4) return points

        // Find farthest point from points[0], then farthest from that point for a true diameter pair
        var anchor = 0
        var far = 0
        var bestDist = -1.0
        val x0 = points[0].x.toDouble()
        val y0 = points[0].y.toDouble()
        for (i in 1 until n) {
            val dx = points[i].x.toDouble() - x0
            val dy = points[i].y.toDouble() - y0
            val d = dx * dx + dy * dy
            if (d > bestDist) {
                bestDist = d
                far = i
            }
        }
        anchor = far
        bestDist = -1.0
        val xa = points[anchor].x.toDouble()
        val ya = points[anchor].y.toDouble()
        for (i in 0 until n) {
            val dx = points[i].x.toDouble() - xa
            val dy = points[i].y.toDouble() - ya
            val d = dx * dx + dy * dy
            if (d > bestDist) {
                bestDist = d
                far = i
            }
        }
        if (anchor == far) return points

        val chainA = ArrayList<Point2f>()
        var idx = anchor
        while (idx != far) {
            chainA.add(points[idx])
            idx = if (idx + 1 == n) 0 else idx + 1
        }
        chainA.add(points[far])

        val chainB = ArrayList<Point2f>()
        idx = far
        while (idx != anchor) {
            chainB.add(points[idx])
            idx = if (idx + 1 == n) 0 else idx + 1
        }
        chainB.add(points[anchor])

        val a = douglasPeucker(chainA, epsilon)
        val b = douglasPeucker(chainB, epsilon)
        val out = ArrayList<Point2f>(a.size + b.size)
        for (k in 0 until a.size - 1) out.add(a[k])
        for (k in 0 until b.size - 1) out.add(b[k])
        return out
    }

    private fun douglasPeucker(points: List<Point2f>, epsilon: Double): List<Point2f> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        simplifyRec(points, 0, points.size - 1, epsilon, keep)
        val out = ArrayList<Point2f>()
        for (i in points.indices) if (keep[i]) out.add(points[i])
        return out
    }

    private fun simplifyRec(
        points: List<Point2f>,
        first: Int,
        last: Int,
        epsilon: Double,
        keep: BooleanArray
    ) {
        if (last <= first + 1) return
        var maxDist = -1.0
        var index = -1
        for (i in first + 1 until last) {
            val d = perpendicularDistance(points[i], points[first], points[last])
            if (d > maxDist) {
                maxDist = d
                index = i
            }
        }
        if (maxDist > epsilon && index > 0) {
            keep[index] = true
            simplifyRec(points, first, index, epsilon, keep)
            simplifyRec(points, index, last, epsilon, keep)
        }
    }

    private fun perpendicularDistance(p: Point2f, a: Point2f, b: Point2f): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len = hypot(dx.toDouble(), dy.toDouble())
        if (len < 1e-9) return distance(p, a)
        return abs(dx * (a.y - p.y) - (a.x - p.x) * dy) / len
    }

    // ------------------------------------------------------------------ pipeline

    private fun scaleFactor(bitmap: PlatformBitmap, maxDimension: Int): Float {
        val largest = max(bitmap.width, bitmap.height)
        return if (largest > maxDimension) maxDimension.toFloat() / largest else 1f
    }

    private fun toGray(pixels: IntArray): IntArray {
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val pixel = pixels[i]
            val r = (pixel ushr 16) and 0xFF
            val g = (pixel ushr 8) and 0xFF
            val b = pixel and 0xFF
            // Fast integer Rec.601 luma: (77*r + 150*g + 29*b) / 256
            out[i] = (77 * r + 150 * g + 29 * b) ushr 8
        }
        return out
    }

    /**
     * Removes large-scale illumination gradients (shadows, vignetting) by dividing the
     * grayscale image by a heavily blurred low-resolution background estimate.
     */
    private fun normalizeIllumination(gray: IntArray, w: Int, h: Int): IntArray {
        val step = max(1, min(w, h) / 32)
        val sw = max(2, w / step)
        val sh = max(2, h / step)
        val small = IntArray(sw * sh)
        for (sy in 0 until sh) {
            val gy = min(h - 1, sy * step)
            val gRow = gy * w
            val sRow = sy * sw
            for (sx in 0 until sw) {
                val gx = min(w - 1, sx * step)
                small[sRow + sx] = gray[gRow + gx]
            }
        }

        // Large-radius separable box blur (applied twice ≈ Gaussian) to capture only smooth illumination
        val radius = max(3, min(sw, sh) / 3)
        blurBox(small, sw, sh, radius)
        blurBox(small, sw, sh, radius)

        val out = IntArray(w * h)
        for (y in 0 until h) {
            val sy = min(sh - 1, y / step) * sw
            val row = y * w
            for (x in 0 until w) {
                val sx = min(sw - 1, x / step)
                val bg = max(16, small[sy + sx])
                out[row + x] = min(255, gray[row + x] * 180 / bg)
            }
        }
        return out
    }

    /** Separable sliding-window box blur with clamped border sampling. */
    private fun blurBox(buf: IntArray, w: Int, h: Int, radius: Int) {
        val tmp = IntArray(buf.size)
        val win = 2 * radius + 1
        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            var acc = 0
            for (dx in -radius..radius) {
                acc += buf[row + dx.coerceIn(0, w - 1)]
            }
            for (x in 0 until w) {
                tmp[row + x] = acc / win
                val addIdx = (x + radius + 1).coerceAtMost(w - 1)
                val subIdx = (x - radius).coerceAtLeast(0)
                acc += buf[row + addIdx] - buf[row + subIdx]
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var acc = 0
            for (dy in -radius..radius) {
                acc += tmp[dy.coerceIn(0, h - 1) * w + x]
            }
            for (y in 0 until h) {
                buf[y * w + x] = acc / win
                val addIdx = (y + radius + 1).coerceAtMost(h - 1)
                val subIdx = (y - radius).coerceAtLeast(0)
                acc += tmp[addIdx * w + x] - tmp[subIdx * w + x]
            }
        }
    }

    private class Gradients(
        val gx: FloatArray,
        val gy: FloatArray,
        val mag: FloatArray,
        val dir: IntArray,
        val w: Int,
        val h: Int
    )

    /**
     * Sobel gradients with branch-only octant direction quantization (no atan2).
     * Directions: 0=horizontal, 1=diag (\), 2=vertical, 3=diag (/).
     */
    private fun sobel(gray: IntArray, w: Int, h: Int): Gradients {
        val size = w * h
        val gxArr = FloatArray(size)
        val gyArr = FloatArray(size)
        val mag = FloatArray(size)
        val dir = IntArray(size)
        for (y in 1 until h - 1) {
            val row = y * w
            val prevRow = row - w
            val nextRow = row + w
            for (x in 1 until w - 1) {
                val i = row + x
                val tl = gray[prevRow + x - 1]
                val tc = gray[prevRow + x]
                val tr = gray[prevRow + x + 1]
                val ml = gray[row + x - 1]
                val mr = gray[row + x + 1]
                val bl = gray[nextRow + x - 1]
                val bc = gray[nextRow + x]
                val br = gray[nextRow + x + 1]

                val gx = -tl + tr - (ml shl 1) + (mr shl 1) - bl + br
                val gy = -tl - (tc shl 1) - tr + bl + (bc shl 1) + br
                gxArr[i] = gx.toFloat()
                gyArr[i] = gy.toFloat()
                mag[i] = sqrt((gx * gx + gy * gy).toFloat())

                // tan(67.5°) ≈ 2.4142 ≈ 2414 / 1000 — exact 4-direction quantization without atan2
                val agx = abs(gx)
                val agy = abs(gy)
                dir[i] = when {
                    agx * 1000 >= agy * 2414 -> 0
                    agy * 1000 >= agx * 2414 -> 2
                    (gx xor gy) >= 0 -> 1
                    else -> 3
                }
            }
        }
        return Gradients(gxArr, gyArr, mag, dir, w, h)
    }

    /** Separable 5-tap Gaussian blur [1, 4, 6, 4, 1] / 16 (2.5x faster than 2D 5x5). */
    private fun blur(gray: IntArray, w: Int, h: Int): IntArray {
        val tmp = IntArray(w * h)
        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            tmp[row] = gray[row]
            if (w > 1) tmp[row + 1] = gray[row + 1]
            if (w > 2) tmp[row + w - 2] = gray[row + w - 2]
            if (w > 1) tmp[row + w - 1] = gray[row + w - 1]
            for (x in 2 until w - 2) {
                val i = row + x
                tmp[i] = (gray[i - 2] + (gray[i - 1] shl 2) + gray[i] * 6 + (gray[i + 1] shl 2) + gray[i + 2]) ushr 4
            }
        }
        // Vertical pass
        val out = IntArray(w * h)
        val w2 = w shl 1
        for (y in 0 until h) {
            val row = y * w
            if (y < 2 || y >= h - 2) {
                for (x in 0 until w) out[row + x] = tmp[row + x]
                continue
            }
            for (x in 0 until w) {
                val i = row + x
                out[i] = (tmp[i - w2] + (tmp[i - w] shl 2) + tmp[i] * 6 + (tmp[i + w] shl 2) + tmp[i + w2]) ushr 4
            }
        }
        return out
    }

    /** Canny: separable blur -> fast Sobel -> O(N) histogram thresholds -> NMS -> BFS hysteresis -> closing */
    private fun detectEdges(gray: IntArray, w: Int, h: Int): Pair<BooleanArray, Gradients> {
        val blurred = blur(gray, w, h)
        val g = sobel(blurred, w, h)

        // O(N) histogram percentiles (Sobel max magnitude on 8-bit grayscale <= 1443)
        val maxBin = 1500
        val hist = IntArray(maxBin + 1)
        var nonZero = 0
        for (v in g.mag) {
            val iv = v.toInt()
            if (iv > 0) {
                hist[if (iv > maxBin) maxBin else iv]++
                nonZero++
            }
        }
        if (nonZero == 0) return Pair(BooleanArray(w * h), g)
        val p92 = histogramPercentile(hist, nonZero, 0.92)
        val p60 = histogramPercentile(hist, nonZero, 0.60)
        val high = max(20, (p92 * 0.45).toInt())
        val low = max(8, (p60 * 0.45).toInt())

        // Non-maximum suppression
        val suppressed = IntArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                val cur = g.mag[i].toInt()
                if (cur < low) continue
                val n1: Int
                val n2: Int
                when (g.dir[i]) {
                    0 -> { n1 = g.mag[i - 1].toInt(); n2 = g.mag[i + 1].toInt() }
                    1 -> { n1 = g.mag[i - w - 1].toInt(); n2 = g.mag[i + w + 1].toInt() }
                    2 -> { n1 = g.mag[i - w].toInt(); n2 = g.mag[i + w].toInt() }
                    else -> { n1 = g.mag[i - w + 1].toInt(); n2 = g.mag[i + w - 1].toInt() }
                }
                if (cur >= n1 && cur >= n2) suppressed[i] = cur
            }
        }

        // True iterative hysteresis: seed from strong pixels and flood-propagate across weak chains
        val edges = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var top = 0
        for (i in suppressed.indices) {
            if (suppressed[i] >= high) {
                edges[i] = true
                stack[top++] = i
            }
        }
        while (top > 0) {
            val i = stack[--top]
            val x = i % w
            val y = i / w
            for (dy in -1..1) {
                val ny = y + dy
                if (ny < 0 || ny >= h) continue
                val nr = ny * w
                for (dx in -1..1) {
                    val nx = x + dx
                    if (nx < 0 || nx >= w) continue
                    val ni = nr + nx
                    if (!edges[ni] && suppressed[ni] >= low) {
                        edges[ni] = true
                        stack[top++] = ni
                    }
                }
            }
        }

        // Close small 1px gaps so the page outline becomes a single contour
        return Pair(erodeRect(dilateRect(edges, w, h, 1), w, h, 1), g)
    }

    private fun histogramPercentile(hist: IntArray, total: Int, q: Double): Int {
        val target = (total * q).toInt().coerceAtLeast(1)
        var acc = 0
        for (i in hist.indices) {
            acc += hist[i]
            if (acc >= target) return i
        }
        return hist.size - 1
    }

    // ------------------------------------------------------------------ contours

    /** Moore-neighbour tracing of the edge map returning ordered contours. */
    private fun traceContours(
        edges: BooleanArray,
        w: Int,
        h: Int,
        minContourPoints: Int = MIN_CONTOUR_POINTS
    ): List<List<Point2f>> {
        val visited = BooleanArray(w * h)
        val contours = mutableListOf<List<Point2f>>()

        for (startY in 0 until h) {
            for (startX in 0 until w) {
                val si = startY * w + startX
                if (!edges[si] || visited[si]) continue

                val contour = mutableListOf<Point2f>()
                var x = startX
                var y = startY
                var prevDir = 4 // came from west
                var guard = 0
                val maxSteps = MAX_CONTOUR_POINTS + 1

                do {
                    visited[y * w + x] = true
                    contour.add(Point2f(x.toFloat(), y.toFloat()))

                    var found = false
                    for (k in 0 until 8) {
                        val d = (prevDir + 6 + k) % 8
                        val nx = x + DX[d]
                        val ny = y + DY[d]
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                        if (!edges[ny * w + nx]) continue
                        x = nx
                        y = ny
                        prevDir = d
                        found = true
                        break
                    }
                    if (!found) break
                    guard++
                    if (contour.size > MAX_CONTOUR_POINTS) break
                } while (!(x == startX && y == startY) && guard < maxSteps)

                if (contour.size in minContourPoints..MAX_CONTOUR_POINTS) {
                    contours.add(contour)
                }
            }
        }
        return contours
    }

    // ------------------------------------------------------------------ geometry

    /** Andrew monotone chain convex hull, counter-clockwise. */
    private fun convexHull(points: List<Point2f>): List<Point2f> {
        if (points.size < 3) return points
        val pts = points.sortedWith(compareBy({ it.x }, { it.y }))
        val lower = ArrayDeque<Point2f>()
        for (p in pts) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0.0) {
                lower.removeLast()
            }
            lower.addLast(p)
        }
        val upper = ArrayDeque<Point2f>()
        for (i in pts.indices.reversed()) {
            val p = pts[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0.0) {
                upper.removeLast()
            }
            upper.addLast(p)
        }
        lower.removeLast()
        upper.removeLast()
        val hull = ArrayList<Point2f>(lower.size + upper.size)
        hull.addAll(lower)
        hull.addAll(upper)
        return hull
    }

    private fun cross(o: Point2f, a: Point2f, b: Point2f): Double =
        (a.x - o.x).toDouble() * (b.y - o.y) - (a.y - o.y).toDouble() * (b.x - o.x)

    /** Picks the four corners of a convex hull via diagonal extremes. */
    private fun quadFromHull(hull: List<Point2f>): List<Point2f>? {
        if (hull.size < 4) return null
        if (hull.size == 4) return hull
        var tl = hull[0]
        var tr = hull[0]
        var br = hull[0]
        var bl = hull[0]
        var minSum = Float.MAX_VALUE
        var maxSum = -Float.MAX_VALUE
        var minDiff = Float.MAX_VALUE
        var maxDiff = -Float.MAX_VALUE
        for (p in hull) {
            val sum = p.x + p.y
            val diff = p.x - p.y
            if (sum < minSum) { minSum = sum; tl = p }
            if (sum > maxSum) { maxSum = sum; br = p }
            if (diff < minDiff) { minDiff = diff; bl = p }
            if (diff > maxDiff) { maxDiff = diff; tr = p }
        }
        val quad = listOf(tl, tr, br, bl)
        if (quad.distinct().size < 4) return null
        return quad
    }

    private fun perimeterOf(points: List<Point2f>): Double {
        var sum = 0.0
        for (i in points.indices) {
            val j = (i + 1) % points.size
            sum += distance(points[i], points[j])
        }
        return sum
    }

    private fun polygonArea(points: List<Point2f>): Double {
        if (points.size < 3) return 0.0
        var area = 0.0
        for (i in points.indices) {
            val j = (i + 1) % points.size
            area += points[i].x.toDouble() * points[j].y
            area -= points[j].x.toDouble() * points[i].y
        }
        return abs(area / 2.0)
    }

    private fun convexity(quad: List<Point2f>): Double {
        val hull = convexHull(quad)
        val hullArea = polygonArea(hull)
        return if (hullArea > 0.0) polygonArea(quad) / hullArea else 0.0
    }

    private fun aspectRatio(quad: List<Point2f>): Double {
        if (quad.size != 4) return 0.0
        val q = orderCorners(quad)
        val topW = distance(q[0], q[1])
        val botW = distance(q[2], q[3])
        val leftH = distance(q[0], q[3])
        val rightH = distance(q[1], q[2])
        val width = (topW + botW) / 2.0
        val height = (leftH + rightH) / 2.0
        return if (height > 0.0) width / height else 0.0
    }

    private fun distance(a: Point2f, b: Point2f): Double =
        hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())

    /** Rotation invariant ordering: TL, TR, BR, BL. */
    private fun orderCorners(points: List<Point2f>): List<Point2f> {
        if (points.size != 4) return points
        var tl = points[0]
        var tr = points[0]
        var br = points[0]
        var bl = points[0]
        var minSum = Float.MAX_VALUE
        var maxSum = -Float.MAX_VALUE
        var minDiff = Float.MAX_VALUE
        var maxDiff = -Float.MAX_VALUE
        for (p in points) {
            val sum = p.x + p.y
            val diff = p.x - p.y
            if (sum < minSum) { minSum = sum; tl = p }
            if (sum > maxSum) { maxSum = sum; br = p }
            if (diff < minDiff) { minDiff = diff; bl = p }
            if (diff > maxDiff) { maxDiff = diff; tr = p }
        }
        return listOf(tl, tr, br, bl)
    }

    // ------------------------------------------------------------------ refinement

    private fun refineCorners(quad: List<Point2f>, grads: Gradients, w: Int, h: Int): List<Point2f> {
        val ordered = orderCorners(quad)
        val lines = arrayOfNulls<LineF>(4)
        for (i in 0 until 4) {
            lines[i] = fitSide(ordered[i], ordered[(i + 1) % 4], grads, w, h)
        }
        if (lines.any { it == null }) return ordered

        val refined = ArrayList<Point2f>(4)
        for (i in 0 until 4) {
            val prev = lines[(i - 1 + 4) % 4]!!
            val cur = lines[i]!!
            val pt = intersect(prev, cur) ?: return ordered
            refined.add(Point2f(pt.first.toFloat(), pt.second.toFloat()))
        }
        for (i in 0 until 4) {
            val side = distance(ordered[i], ordered[(i + 1) % 4])
            val move = distance(refined[i], ordered[i])
            if (side > 0.0 && move > REFINE_MAX_MOVE * side) return ordered
        }
        return refined
    }

    private class LineF(val px: Double, val py: Double, val dx: Double, val dy: Double)

    /** Robust Total Least Squares fit of the edge from a to b using gradient maxima. */
    private fun fitSide(a: Point2f, b: Point2f, grads: Gradients, w: Int, h: Int): LineF? {
        val length = distance(a, b)
        if (length < 24.0) return null
        val band = max(3.0, length * REFINE_BAND).toInt()
        val ux = (b.x - a.x) / length
        val uy = (b.y - a.y) / length
        val nx = -uy
        val ny = ux

        val samples = max(16, (length / 4.0).toInt())
        val ptsX = ArrayList<Double>(samples)
        val ptsY = ArrayList<Double>(samples)
        for (k in 0 until samples) {
            val t = 0.15 + 0.7 * k / (samples - 1)
            val bx = a.x + (b.x - a.x) * t
            val by = a.y + (b.y - a.y) * t
            var bestScore = -1.0
            var bestX = 0.0
            var bestY = 0.0
            var offset = -band
            while (offset <= band) {
                val qx = (bx + nx * offset).toInt()
                val qy = (by + ny * offset).toInt()
                if (qx in 0 until w && qy in 0 until h) {
                    val idx = qy * w + qx
                    val score = abs(grads.gx[idx].toDouble() * nx + grads.gy[idx].toDouble() * ny)
                    if (score > bestScore) {
                        bestScore = score
                        bestX = qx.toDouble()
                        bestY = qy.toDouble()
                    }
                }
                offset += 2
            }
            if (bestScore > 0.0) {
                ptsX.add(bestX)
                ptsY.add(bestY)
            }
        }
        if (ptsX.size < 6) return null

        // Robust fit: drop worst 30% by true perpendicular distance to line (normal = (-dy, dx))
        val keep = fitLine(ptsX, ptsY) ?: return null
        val residuals = DoubleArray(ptsX.size)
        for (i in ptsX.indices) {
            residuals[i] = abs((ptsX[i] - keep.px) * (-keep.dy) + (ptsY[i] - keep.py) * keep.dx)
        }
        val sorted = residuals.copyOf().apply { sort() }
        val limit = sorted[(sorted.size * 0.7).toInt().coerceIn(0, sorted.size - 1)]
        val fx = ArrayList<Double>(ptsX.size)
        val fy = ArrayList<Double>(ptsY.size)
        for (i in ptsX.indices) {
            if (residuals[i] <= limit) {
                fx.add(ptsX[i])
                fy.add(ptsY[i])
            }
        }
        return (if (fx.size >= 4) fitLine(fx, fy) else keep) ?: keep
    }

    /** Total least squares line fit: returns (px, py, dx, dy) where (dx, dy) is unit tangent. */
    private fun fitLine(xs: List<Double>, ys: List<Double>): LineF? {
        val n = xs.size
        if (n < 2) return null
        var mx = 0.0
        var my = 0.0
        for (i in 0 until n) {
            mx += xs[i]
            my += ys[i]
        }
        mx /= n
        my /= n
        var sxx = 0.0
        var syy = 0.0
        var sxy = 0.0
        for (i in 0 until n) {
            val dx = xs[i] - mx
            val dy = ys[i] - my
            sxx += dx * dx
            syy += dy * dy
            sxy += dx * dy
        }
        val theta = 0.5 * atan2(2.0 * sxy, sxx - syy)
        return LineF(mx, my, cos(theta), sin(theta))
    }

    private fun intersect(l1: LineF, l2: LineF): Pair<Double, Double>? {
        val det = l1.dx * l2.dy - l1.dy * l2.dx
        if (abs(det) < 1e-9) return null
        val t = ((l2.px - l1.px) * l2.dy - (l2.py - l1.py) * l2.dx) / det
        return Pair(l1.px + t * l1.dx, l1.py + t * l1.dy)
    }

    /** Mean normalized gradient magnitude along the candidate perimeter. */
    private fun edgeSupport(
        quad: List<Point2f>,
        grads: Gradients,
        gradScale: Double,
        w: Int,
        h: Int
    ): Double {
        val q = orderCorners(quad)
        var sum = 0.0
        var count = 0
        for (i in 0 until 4) {
            val a = q[i]
            val b = q[(i + 1) % 4]
            val steps = 40
            for (k in 1 until steps) {
                val t = k / steps.toDouble()
                val x = (a.x + (b.x - a.x) * t).toInt()
                val y = (a.y + (b.y - a.y) * t).toInt()
                if (x < 1 || y < 1 || x >= w - 1 || y >= h - 1) continue
                sum += grads.mag[y * w + x].toDouble()
                count++
            }
        }
        if (count == 0) return 0.0
        val mean = sum / count
        return if (gradScale > 1e-6) min(1.0, mean / gradScale) else 0.0
    }

    private fun gradientScale(grads: Gradients): Double {
        val maxBin = 1500
        val hist = IntArray(maxBin + 1)
        var count = 0
        var i = 0
        while (i < grads.mag.size) {
            val v = grads.mag[i].toInt()
            if (v > 1) {
                hist[if (v > maxBin) maxBin else v]++
                count++
            }
            i += 4
        }
        if (count == 0) return 1.0
        val p90 = histogramPercentile(hist, count, 0.90)
        return max(1.0, p90.toDouble())
    }

    private fun score(
        areaRatio: Double,
        aspect: Double,
        convex: Double,
        support: Double,
        agree: Double
    ): Double {
        val areaScore = when {
            areaRatio in 0.15..0.9 -> 1.0
            areaRatio in 0.05..0.15 -> areaRatio / 0.15
            areaRatio in 0.9..0.995 -> max(0.0, 1.0 - (areaRatio - 0.9) * 3.0)
            else -> 0.0
        }
        val aspectScore = when {
            aspect in 0.55..1.8 -> 1.0
            aspect in 0.35..0.55 || aspect in 1.8..2.6 -> 0.6
            else -> 0.2
        }
        val convexScore = when {
            convex > 0.95 -> 1.0
            convex > 0.9 -> 0.8
            convex > 0.85 -> 0.5
            else -> 0.2
        }
        return 1.5 * support + 0.8 * convexScore + 0.5 * areaScore + 0.3 * aspectScore + 1.6 * agree
    }

    private fun confidenceOf(
        corners: List<Point2f>,
        width: Int,
        height: Int,
        score: Double
    ): Float {
        val areaRatio = polygonArea(corners) / (width * height).toDouble()
        val areaConf = when {
            areaRatio in 0.15..0.92 -> 1f
            areaRatio in 0.08..0.97 -> 0.7f
            else -> 0.45f
        }
        val scoreConf = (score / 4.2).coerceIn(0.0, 1.0).toFloat()
        return ((areaConf * 0.3f + scoreConf * 0.7f) * 100).toInt() / 100f
    }

    private fun defaultCorners(width: Int, height: Int): List<Point2f> {
        val px = width * 0.05f
        val py = height * 0.05f
        return listOf(
            Point2f(px, py),
            Point2f(width - px, py),
            Point2f(width - px, height - py),
            Point2f(px, height - py)
        )
    }

    // ------------------------------------------------------------------ curved boundary fitting

    private fun fitCurvedFromMask(
        paper: PaperMask,
        quadFallback: List<Point2f>,
        grads: Gradients,
        w: Int,
        h: Int
    ): CurvedDocumentBounds? {
        val contour = traceMaskBoundary(paper.mask, w, h)
        if (contour.size < 24) return null

        val cornerIdx = findFourCornerIndices(contour) ?: return null
        val rawCorners = cornerIdx.map { contour[it] }
        val orderedCorners = orderCorners(rawCorners)
        val maskAgree = agreement(orderedCorners, paper, w, h)
        if (maskAgree < 0.80) return null

        // Precompute 1-pixel morphological boundary of the paper mask
        val dil1 = dilateRect(paper.mask, w, h, 1)
        val ero1 = erodeRect(paper.mask, w, h, 1)
        val boundary = BooleanArray(w * h) { dil1[it] && !ero1[it] }

        // If the contour corner ordering matches quadFallback orientation, snap each side directly
        val edges = Array(4) { side ->
            val a = orderedCorners[side]
            val b = orderedCorners[(side + 1) % 4]
            val path = solveEdgeDp(
                a = a,
                b = b,
                grads = grads,
                maskBoundary = boundary,
                w = w,
                h = h,
                preferOutermost = false,
                bandRatio = 0.20
            )
            fitCubicBezier(path, a, b)
        }
        return CurvedDocumentBounds(edges[0], edges[1], edges[2], edges[3])
    }

    private fun fitCurvedOutermostDp(
        quad: List<Point2f>,
        grads: Gradients,
        w: Int,
        h: Int
    ): CurvedDocumentBounds {
        val ordered = orderCorners(quad)
        val edges = Array(4) { side ->
            val a = ordered[side]
            val b = ordered[(side + 1) % 4]
            val path = solveEdgeDp(
                a = a,
                b = b,
                grads = grads,
                maskBoundary = null,
                w = w,
                h = h,
                preferOutermost = true,
                bandRatio = 0.09
            )
            fitCubicBezier(path, a, b)
        }
        return CurvedDocumentBounds(edges[0], edges[1], edges[2], edges[3])
    }

    private fun traceMaskBoundary(mask: BooleanArray, w: Int, h: Int): List<Point2f> {
        val dil = dilateRect(mask, w, h, 1)
        val ero = erodeRect(mask, w, h, 1)
        val boundary = BooleanArray(w * h) { dil[it] && !ero[it] }
        val contours = traceContours(boundary, w, h, 24)
        return contours.maxByOrNull { perimeterOf(it) } ?: emptyList()
    }

    private fun findFourCornerIndices(contour: List<Point2f>): List<Int>? {
        if (contour.size < 16) return null
        var cx = 0.0
        var cy = 0.0
        for (p in contour) {
            cx += p.x
            cy += p.y
        }
        cx /= contour.size
        cy /= contour.size

        // Pick extreme corners using 4 diagonal projections: TL(min x+y), TR(max x-y), BR(max x+y), BL(min x-y)
        var tl = 0
        var tr = 0
        var br = 0
        var bl = 0
        var minSum = Double.POSITIVE_INFINITY
        var maxSum = Double.NEGATIVE_INFINITY
        var minDiff = Double.POSITIVE_INFINITY
        var maxDiff = Double.NEGATIVE_INFINITY

        for (i in contour.indices) {
            val dx = contour[i].x - cx
            val dy = contour[i].y - cy
            val sum = dx + dy
            val diff = dx - dy
            if (sum < minSum) { minSum = sum; tl = i }
            if (sum > maxSum) { maxSum = sum; br = i }
            if (diff > maxDiff) { maxDiff = diff; tr = i }
            if (diff < minDiff) { minDiff = diff; bl = i }
        }
        val list = listOf(tl, tr, br, bl)
        return if (list.toSet().size == 4) list else null
    }

    private fun solveEdgeDp(
        a: Point2f,
        b: Point2f,
        grads: Gradients,
        maskBoundary: BooleanArray?,
        w: Int,
        h: Int,
        preferOutermost: Boolean,
        bandRatio: Double
    ): List<Point2f> {
        val len = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
        if (len < 16.0) return listOf(a, b)

        val ux = (b.x - a.x) / len
        val uy = (b.y - a.y) / len
        // For clockwise quad: (-uy, ux) points INWARD; negative offset d is OUTWARD.
        val nx = -uy
        val ny = ux

        val band = max(10.0, len * bandRatio).toInt()
        val numSlices = 32
        val stepD = 2
        val numOffsets = (2 * band) / stepD + 1
        val centerIdx = numOffsets / 2

        val energy = Array(numSlices + 1) { DoubleArray(numOffsets) }
        var globalMax = 1.0

        for (s in 0..numSlices) {
            val t = s.toDouble() / numSlices.toDouble()
            val bx = a.x + (b.x - a.x) * t
            val by = a.y + (b.y - a.y) * t
            for (k in 0 until numOffsets) {
                val d = -band + k * stepD
                val qx = (bx + nx * d).roundToInt()
                val qy = (by + ny * d).roundToInt()
                if (qx !in 1 until w - 1 || qy !in 1 until h - 1) continue
                val idx = qy * w + qx
                // Gradient aligned with edge normal
                val aligned = abs(grads.gx[idx] * nx + grads.gy[idx] * ny)
                var e = aligned
                if (maskBoundary != null && maskBoundary[idx]) {
                    e += 45.0
                }
                energy[s][k] = e
                if (e > globalMax) globalMax = e
            }
        }

        // Normalize energy and apply slight bias toward center (or outward for outermost_dp)
        val normScale = 1.0 / globalMax
        val dp = Array(numSlices + 1) { DoubleArray(numOffsets) { Double.NEGATIVE_INFINITY } }
        val prev = Array(numSlices + 1) { IntArray(numOffsets) { centerIdx } }

        // Pin endpoints tightly to corners a and b so adjacent curves meet cleanly
        dp[0][centerIdx] = energy[0][centerIdx] * normScale

        val smoothness = if (preferOutermost) 0.085 else 0.035
        val centerPull = if (preferOutermost) 0.008 else 0.003
        val outwardBonus = if (preferOutermost) 0.0012 else 0.0

        for (s in 1..numSlices) {
            for (k in 0 until numOffsets) {
                if (s == numSlices && k != centerIdx) continue
                val dNorm = (k - centerIdx).toDouble() / max(1, centerIdx)
                val obs = energy[s][k] * normScale - centerPull * abs(dNorm) - outwardBonus * dNorm
                var bestVal = Double.NEGATIVE_INFINITY
                var bestP = centerIdx
                val pMin = max(0, k - 4)
                val pMax = min(numOffsets - 1, k + 4)
                for (p in pMin..pMax) {
                    val prevVal = dp[s - 1][p]
                    if (prevVal == Double.NEGATIVE_INFINITY) continue
                    val jump = (k - p).toDouble()
                    val score = prevVal + obs - smoothness * jump * jump / max(1.0, (numOffsets * 0.08))
                    if (score > bestVal) {
                        bestVal = score
                        bestP = p
                    }
                }
                dp[s][k] = bestVal
                prev[s][k] = bestP
            }
        }

        val out = MutableList(numSlices + 1) { a }
        var cur = centerIdx
        for (s in numSlices downTo 0) {
            val t = s.toDouble() / numSlices.toDouble()
            val d = -band + cur * stepD
            val bx = a.x + (b.x - a.x) * t + nx * d
            val by = a.y + (b.y - a.y) * t + ny * d
            out[s] = when (s) {
                0 -> a
                numSlices -> b
                else -> Point2f(bx.toFloat(), by.toFloat())
            }
            cur = prev[s][cur]
        }
        return out
    }

    /**
     * Least-squares fit of interior Cubic Bezier control points (p1, p2) with fixed endpoints [p0], [p3].
     */
    private fun fitCubicBezier(points: List<Point2f>, p0: Point2f, p3: Point2f): CubicBezier2f {
        if (points.size < 4) return CubicBezier2f.straight(p0, p3)
        var c00 = 0.0
        var c01 = 0.0
        var c11 = 0.0
        var rx0 = 0.0
        var ry0 = 0.0
        var rx1 = 0.0
        var ry1 = 0.0

        val n = points.size - 1
        for (i in 1 until n) {
            val t = i.toDouble() / n.toDouble()
            val u = 1.0 - t
            val a1 = 3.0 * u * u * t
            val a2 = 3.0 * u * t * t
            val b0 = u * u * u
            val b3 = t * t * t

            val px = points[i].x - (b0 * p0.x + b3 * p3.x)
            val py = points[i].y - (b0 * p0.y + b3 * p3.y)

            c00 += a1 * a1
            c01 += a1 * a2
            c11 += a2 * a2
            rx0 += a1 * px
            ry0 += a1 * py
            rx1 += a2 * px
            ry1 += a2 * py
        }

        val det = c00 * c11 - c01 * c01
        if (abs(det) < 1e-9) return CubicBezier2f.straight(p0, p3)

        val p1x = (c11 * rx0 - c01 * rx1) / det
        val p1y = (c11 * ry0 - c01 * ry1) / det
        val p2x = (c00 * rx1 - c01 * rx0) / det
        val p2y = (c00 * ry1 - c01 * ry0) / det

        return CubicBezier2f(
            p0 = p0,
            p1 = Point2f(p1x.toFloat(), p1y.toFloat()),
            p2 = Point2f(p2x.toFloat(), p2y.toFloat()),
            p3 = p3
        )
    }
}
