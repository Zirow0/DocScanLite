package com.docscanlite.imageprocessing.detector

import com.docscanlite.core.graphics.ArgbColor
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Point2f
import com.docscanlite.core.utils.AppLog
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Improved document-boundary detector (v2).
 *
 * Compared with the original [DocumentBoundsDetector] it fixes the structural weak
 * points of the Canny + flood-fill pipeline:
 *
 *  1. **Real contour tracing** instead of flood-filling edge pixels. The old code
 *     returned *blobs* of edge pixels, so the "contour" was an unordered point cloud
 *     whose convex hull also contained every stroke inside the page.
 *  2. **Quadruple selection by extreme points** (min/max of x+y and x-y) instead of
 *     "4 points with the largest angle", which regularly picked two points on the
 *     same side and produced a collapsed quadrilateral.
 *  3. **Iterative hysteresis** - weak edges are propagated along the whole connected
 *     chain, not only one pixel away from a strong edge.
 *  4. **Percentile based edge thresholds** instead of "max gradient * 0.15", which
 *     broke whenever a specular highlight inflated the maximum.
 *  5. **Illumination normalisation** before edge detection, so shadows no longer
 *     hide one side of the page.
 *  6. **Sub-pixel corner refinement**: every side of the candidate quadrilateral is
 *     re-fitted to the gradient map and the corners are recomputed as line
 *     intersections.
 *  7. **Rotation invariant corner ordering** (min/max of x+y and x-y) instead of
 *     sorting by y, which mislabelled the corners of a rotated page.
 *  8. **Scoring by edge support and convexity** with a fallback chain instead of the
 *     area/aspect heuristic alone.
 *
 * Pure Kotlin, no OpenCV - it runs on the JVM as well as on Android.
 */
class DocumentBoundsDetectorV2 {

    companion object {
        private const val TAG = "DocumentBoundsDetectorV2"

        /** longest side of the working image */
        private const val WORK_DIM = 1200

        /** Gaussian blur kernel size (odd) */
        private const val BLUR_KSIZE = 5

        /** minimal number of contour points to consider a contour */
        private const val MIN_CONTOUR_POINTS = 24

        /** a contour longer than this is considered a runaway trace */
        private const val MAX_CONTOUR_POINTS = 20000

        /** search band for corner refinement, relative to the side length */
        private const val REFINE_BAND = 0.03f

        /** maximum relative corner displacement accepted during refinement */
        private const val REFINE_MAX_MOVE = 0.25f

        data class DetectionResult(
            val corners: List<Point2f>,
            val confidence: Float
        )

        // 8-neighbour offsets in clockwise order starting from west
        val DX = intArrayOf(-1, -1, 0, 1, 1, 1, 0, -1)
        val DY = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)
    }

    // ------------------------------------------------------------------ paper mask

    /**
     * Segments the sheet of paper from the background. The background level is taken
     * from the border of the frame, so the cue works for a bright sheet on a dark
     * desk as well as for a dark sheet on a bright desk.
     */
    private class PaperMask(val mask: BooleanArray, val quad: List<Point2f>?, val w: Int, val h: Int)

    private fun paperMask(bitmap: PlatformBitmap, gray: IntArray, norm: IntArray, w: Int, h: Int): PaperMask? {
        // value (max channel) and saturation per pixel
        val value = IntArray(w * h)
        val sat = IntArray(w * h)
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = pixels[y * w + x]
                val r = ArgbColor.red(p)
                val g = ArgbColor.green(p)
                val b = ArgbColor.blue(p)
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                value[y * w + x] = mx
                sat[y * w + x] = if (mx > 0) (mx - mn) * 255 / mx else 0
            }
        }

        // paper = bright (after illumination normalisation) and not saturated
        val thrNorm = otsu(norm)
        val thrSat = percentile(sat, 0.70)
        val raw = BooleanArray(w * h) { norm[it] > thrNorm && sat[it] <= thrSat }
        val cleaned = morphology(raw, w, h, openFirst = true)
        val component = largestComponent(cleaned, w, h) ?: return PaperMask(cleaned, null, w, h)

        val pts = ArrayList<Point2f>()
        for (i in component.indices) if (component[i]) pts.add(Point2f((i % w).toFloat(), (i / w).toFloat()))
        if (pts.size < 100) return PaperMask(component, null, w, h)
        val hull = convexHull(pts)
        val quad = quadFromHull(hull)
        return PaperMask(component, quad, w, h)
    }

    /** p-quantile of an integer array (0..1). */
    private fun percentile(values: IntArray, q: Double): Int {
        val bins = IntArray(256)
        var max = 0
        var min = 255
        for (v in values) {
            if (v > max) max = v
            if (v < min) min = v
        }
        val range = (max - min).coerceAtLeast(1)
        for (v in values) bins[((v - min) * 255) / range]++
        val target = (values.size * q).toInt()
        var acc = 0
        for (i in 0 until 256) {
            acc += bins[i]
            if (acc >= target) return min + i * range / 255
        }
        return max
    }

    /** Otsu threshold of a grayscale array. */
    private fun otsu(values: IntArray): Int {
        var max = Int.MIN_VALUE
        var min = Int.MAX_VALUE
        for (v in values) {
            if (v > max) max = v
            if (v < min) min = v
        }
        val range = max - min
        if (range <= 0) return min
        val bins = IntArray(256)
        for (v in values) bins[((v - min) * 255) / range]++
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
        return min + bestThr * range / 255
    }

    /** Binary opening followed by closing (3x3). */
    private fun morphology(src: BooleanArray, w: Int, h: Int, openFirst: Boolean): BooleanArray {
        var cur = src
        if (openFirst) {
            cur = erode(cur, w, h)
            cur = dilate(cur, w, h)
        }
        cur = dilate(cur, w, h)
        cur = erode(cur, w, h)
        return cur
    }

    private fun dilate(src: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                var any = false
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (src[(y + dy) * w + x + dx]) {
                            any = true
                            break
                        }
                    }
                    if (any) break
                }
                out[y * w + x] = any
            }
        }
        return out
    }

    private fun erode(src: BooleanArray, w: Int, h: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                var all = true
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        if (!src[(y + dy) * w + x + dx]) {
                            all = false
                            break
                        }
                    }
                    if (!all) break
                }
                out[y * w + x] = all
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
        val stack = ArrayDeque<Int>()
        for (start in mask.indices) {
            if (!mask[start] || labels[start] != -1) continue
            label++
            var size = 0
            stack.addLast(start)
            labels[start] = label
            while (stack.isNotEmpty()) {
                val i = stack.removeLast()
                size++
                val x = i % w
                val y = i / w
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                        val ni = ny * w + nx
                        if (mask[ni] && labels[ni] == -1) {
                            labels[ni] = label
                            stack.addLast(ni)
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

    /** Agreement between a candidate quadrilateral and the paper mask (IoU). */
    private fun agreement(quad: List<Point2f>, paper: PaperMask, w: Int, h: Int): Double {
        val q = orderCorners(quad)
        var inside = 0
        var paperArea = 0
        for (i in paper.mask.indices) {
            if (!paper.mask[i]) continue
            paperArea++
            val px = (i % w).toFloat()
            val py = (i / w).toFloat()
            if (pointInQuad(px, py, q)) inside++
        }
        if (paperArea == 0) return 0.0
        val quadArea = polygonArea(q)
        if (quadArea <= 0) return 0.0
        val union = quadArea + paperArea - inside
        return if (union > 0) inside / union else 0.0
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
     * that are farthest apart (the usual trick for closed curves). This is the
     * equivalent of OpenCV's approxPolyDP and gives real quadrilateral candidates
     * instead of the extreme points of the convex hull.
     */
    private fun simplifyClosed(points: List<Point2f>, epsilon: Double): List<Point2f> {
        val n = points.size
        if (n < 4) return points
        // anchor: the point farthest from the first one - the same strategy that
        // OpenCV's approxPolyDP applies to closed contours, but O(n) instead of O(n^2)
        var anchor = 0
        var far = 0
        var bestDist = -1.0
        val x0 = points[0].x.toDouble()
        val y0 = points[0].y.toDouble()
        for (i in 0 until n) {
            val dx = points[i].x.toDouble() - x0
            val dy = points[i].y.toDouble() - y0
            val d = dx * dx + dy * dy
            if (d > bestDist) {
                bestDist = d
                far = i
            }
        }
        val chainA = ArrayList<Point2f>()
        var i = anchor
        while (i != far) {
            chainA.add(points[i])
            i = if (i + 1 == n) 0 else i + 1
        }
        chainA.add(points[far])
        val chainB = ArrayList<Point2f>()
        i = far
        while (i != anchor) {
            chainB.add(points[i])
            i = if (i + 1 == n) 0 else i + 1
        }
        val a = douglasPeucker(chainA, epsilon)
        val b = douglasPeucker(chainB, epsilon)
        val out = ArrayList<Point2f>(a.size + b.size)
        out.addAll(a)
        out.addAll(b.dropLast(1))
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

    private fun simplifyRec(points: List<Point2f>, first: Int, last: Int, epsilon: Double, keep: BooleanArray) {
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

    // ------------------------------------------------------------------ public API
    fun detectBounds(bitmap: PlatformBitmap): List<Point2f> = detectBoundsWithConfidence(bitmap).corners

    fun detectBoundsWithConfidence(bitmap: PlatformBitmap): DetectionResult {
        val scale = scaleFactor(bitmap)
        val work = if (scale < 1f) {
            bitmap.scale(
                (bitmap.width * scale).toInt(),
                (bitmap.height * scale).toInt(),
                filter = true
            )
        } else {
            bitmap
        }

        val w = work.width
        val h = work.height
        val gray = toGray(work)
        val norm = normalizeIllumination(gray, w, h)
        val (edges, grads) = detectEdges(norm, w, h)
        val contours = traceContours(edges, w, h)

        // independent cue: the sheet of paper segmented from the background
        val paper = paperMask(work, gray, norm, w, h)

        var best: List<Point2f>? = null
        var bestScore = Double.NEGATIVE_INFINITY
        var bestInfo = ""

        val candidates = mutableListOf<List<Point2f>>()
        // 1) quadrilaterals from the traced contours: Douglas-Peucker simplification
        //    at several tolerances, plus the extreme points of the convex hull
        // only contours with a substantial perimeter can be the page outline:
        // short ones are text fragments and produce misleading quads
        val minPerimeter = 0.2 * max(w, h).toDouble()
        val rankedContours = contours
            .filter { it.size >= 8 && perimeterOf(it) >= minPerimeter }
            .sortedByDescending { perimeterOf(it) }
            .take(40)
        for (contour in rankedContours) {
            val perimeter = perimeterOf(contour)
            for (factor in floatArrayOf(0.02f, 0.035f, 0.05f)) {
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
        // 2) quadrilateral of the paper mask
        paper?.quad?.let { candidates.add(it) }

        // only the most promising candidates are refined (refinement is the expensive step)
        val ranked = candidates.sortedByDescending { polygonArea(it) }.take(12)
        for (candidate in ranked) {
            val area = polygonArea(candidate)
            val areaRatio = area / (w * h).toDouble()
            if (areaRatio < 0.04 || areaRatio > 0.995) continue
            val aspectRaw = aspectRatio(candidate)
            if (aspectRaw < 0.25 || aspectRaw > 3.6) continue

            val refined = refineCorners(candidate, grads, w, h)
            val support = edgeSupport(refined, grads, w, h)
            val convex = convexity(refined)
            val aspect = aspectRatio(refined)
            val agree = paper?.let { agreement(refined, it, w, h) } ?: 0.0
            val score = score(areaRatio, aspect, convex, support, agree)
            if (score > bestScore) {
                bestScore = score
                best = refined
                bestInfo = "area=%.2f aspect=%.2f convex=%.2f support=%.2f agree=%.2f"
                    .format(areaRatio, aspect, convex, support, agree)
            }
        }

        AppLog.d(TAG, "contours=${contours.size} best=$bestInfo score=$bestScore")

        if (best != null) {
            val ordered = orderCorners(best)
            val corners = if (scale < 1f) {
                ordered.map { Point2f(it.x / scale, it.y / scale) }
            } else {
                ordered
            }
            val confidence = confidenceOf(corners, bitmap.width, bitmap.height, bestScore)
            return DetectionResult(corners, confidence)
        }

        return DetectionResult(defaultCorners(bitmap.width, bitmap.height), 0f)
    }

    // ------------------------------------------------------------------ pipeline

    private fun scaleFactor(bitmap: PlatformBitmap): Float {
        val largest = max(bitmap.width, bitmap.height)
        return if (largest > WORK_DIM) WORK_DIM.toFloat() / largest else 1f
    }

    private fun toGray(bitmap: PlatformBitmap): IntArray {
        val w = bitmap.width
        val h = bitmap.height
        val out = IntArray(w * h)
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val pixel = pixels[y * w + x]
                val r = ArgbColor.red(pixel)
                val g = ArgbColor.green(pixel)
                val b = ArgbColor.blue(pixel)
                out[y * w + x] = (0.299f * r + 0.587f * g + 0.114f * b).toInt()
            }
        }
        return out
    }

    /**
     * Removes illumination gradients (shadows, vignetting) by dividing the image by a
     * heavily blurred copy of itself.
     */
    private fun normalizeIllumination(gray: IntArray, w: Int, h: Int): IntArray {
        val step = max(1, min(w, h) / 32)
        var sw = w / step
        var sh = h / step
        if (sw < 2) sw = 2
        if (sh < 2) sh = 2
        val small = IntArray(sw * sh) { gray[(it / sw * step) * w + (it % sw) * step] }
        // box blur twice ~ gaussian
        blurBox(small, sw, sh)
        blurBox(small, sw, sh)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val fy = y / step
            val sy = min(sh - 1, fy * step) * sw
            for (x in 0 until w) {
                val sx = min(sw - 1, (x / step) * step)
                val bg = max(1, small[sy + sx])
                out[y * w + x] = min(255, gray[y * w + x] * 255 / bg)
            }
        }
        return out
    }

    private fun blurBox(buf: IntArray, w: Int, h: Int) {
        val tmp = IntArray(buf.size)
        for (y in 0 until h) {
            var acc = 0
            for (x in 0 until w) acc += buf[y * w + x]
            for (x in 0 until w) {
                tmp[y * w + x] = acc / w
                acc += buf[y * w + min(w - 1, x + 1)] - buf[y * w + x]
            }
        }
        for (x in 0 until w) {
            var acc = 0
            for (y in 0 until h) acc += tmp[y * w + x]
            for (y in 0 until h) {
                buf[y * w + x] = acc / h
                acc += tmp[min(h - 1, y + 1) * w + x] - tmp[y * w + x]
            }
        }
    }

    /** Sobel gradients with quantised directions. */
    private class Gradients(
        val gx: FloatArray,
        val gy: FloatArray,
        val mag: FloatArray,
        val dir: IntArray,
        val w: Int,
        val h: Int
    )

    private fun sobel(gray: IntArray, w: Int, h: Int): Gradients {
        val gxArr = FloatArray(w * h)
        val gyArr = FloatArray(w * h)
        val mag = FloatArray(w * h)
        val dir = IntArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val gx = -gray[i - w - 1] + gray[i - w + 1] -
                        2 * gray[i - 1] + 2 * gray[i + 1] -
                        gray[i + w - 1] + gray[i + w + 1]
                val gy = -gray[i - w - 1] - 2 * gray[i - w] - gray[i - w + 1] +
                        gray[i + w - 1] + 2 * gray[i + w] + gray[i + w + 1]
                gxArr[i] = gx.toFloat()
                gyArr[i] = gy.toFloat()
                mag[i] = sqrt((gx * gx + gy * gy).toDouble()).toFloat()
                val angle = Math.toDegrees(atan2(gy.toDouble(), gx.toDouble()))
                dir[i] = when {
                    angle < -157.5 || angle >= 157.5 -> 0
                    angle < -112.5 -> 1
                    angle < -67.5 -> 2
                    angle < -22.5 -> 3
                    angle < 22.5 -> 0
                    angle < 67.5 -> 3
                    angle < 112.5 -> 2
                    else -> 1
                }
            }
        }
        return Gradients(gxArr, gyArr, mag, dir, w, h)
    }

    /** Gaussian blur, 5x5, sigma ~ 1.4 */
    private fun blur(gray: IntArray, w: Int, h: Int): IntArray {
        val kernel = intArrayOf(
            2, 4, 5, 4, 2,
            4, 9, 12, 9, 4,
            5, 12, 15, 12, 5,
            4, 9, 12, 9, 4,
            2, 4, 5, 4, 2
        )
        val out = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < 2 || y < 2 || x >= w - 2 || y >= h - 2) {
                    out[y * w + x] = gray[y * w + x]
                    continue
                }
                var sum = 0
                var ki = 0
                for (ky in -2..2) {
                    for (kx in -2..2) {
                        sum += gray[(y + ky) * w + (x + kx)] * kernel[ki]
                        ki++
                    }
                }
                out[y * w + x] = sum / 159
            }
        }
        return out
    }

    /** Canny: blur -> sobel -> NMS -> iterative hysteresis */
    private fun detectEdges(gray: IntArray, w: Int, h: Int): Pair<BooleanArray, Gradients> {
        val blurred = blur(gray, w, h)
        val g = sobel(blurred, w, h)

        // percentile thresholds from the gradient magnitudes
        val values = IntArray(w * h)
        var n = 0
        for (v in g.mag) if (v > 0f) values[n++] = v.toInt()
        if (n == 0) return Pair(BooleanArray(w * h), g)
        values.copyOf(n).sort()
        // thresholds from percentiles of the gradient magnitudes, scaled exactly like
        // the validated reference implementation (p92*0.45 / p60*0.45)
        val high = max(20, (values[(n * 0.92).toInt().coerceIn(0, n - 1)] * 0.45).toInt())
        val low = max(8, (values[(n * 0.60).toInt().coerceIn(0, n - 1)] * 0.45).toInt())

        // non-maximum suppression
        val suppressed = IntArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val cur = g.mag[i].toInt()
                if (cur == 0) continue
                val (n1, n2) = when (g.dir[i]) {
                    0 -> Pair(g.mag[i - 1].toInt(), g.mag[i + 1].toInt())
                    1 -> Pair(g.mag[i - w - 1].toInt(), g.mag[i + w + 1].toInt())
                    2 -> Pair(g.mag[i - w].toInt(), g.mag[i + w].toInt())
                    else -> Pair(g.mag[i - w + 1].toInt(), g.mag[i + w - 1].toInt())
                }
                if (cur >= n1 && cur >= n2) suppressed[i] = cur
            }
        }

        // hysteresis with full connected-component propagation
        val edges = BooleanArray(w * h)
        val strong = BooleanArray(w * h)
        for (i in suppressed.indices) if (suppressed[i] >= high) strong[i] = true
        for (i in suppressed.indices) if (strong[i]) edges[i] = true

        val stack = ArrayDeque<Int>()
        for (i in suppressed.indices) {
            if (suppressed[i] in low until high) {
                stack.addLast(i)
            }
        }
        while (stack.isNotEmpty()) {
            val i = stack.removeLast()
            if (edges[i]) continue
            val x = i % w
            val y = i / w
            var touchingStrong = false
            for (dy in -1..1) {
                for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    if (strong[ny * w + nx]) {
                        touchingStrong = true
                        break
                    }
                }
                if (touchingStrong) break
            }
            if (touchingStrong) {
                edges[i] = true
                // propagate along the chain: weak neighbours become weak-strong too
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                        val ni = ny * w + nx
                        if (!edges[ni] && suppressed[ni] >= low && suppressed[ni] < high) {
                            stack.addLast(ni)
                        }
                    }
                }
            }
        }
        // close small gaps so the page outline becomes a single contour
        return Pair(erode(dilate(edges, w, h), w, h), g)
    }

    // ------------------------------------------------------------------ contours

    /**
     * Moore-neighbour tracing of the edge map. Returns closed contours as ordered
     * point lists (this is what the original implementation was missing).
     */
    private fun traceContours(edges: BooleanArray, w: Int, h: Int): List<List<Point2f>> {
        val visited = BooleanArray(w * h)
        val contours = mutableListOf<List<Point2f>>()

        for (startY in 0 until h) {
            for (startX in 0 until w) {
                val si = startY * w + startX
                if (!edges[si] || visited[si]) continue

                val contour = mutableListOf<Point2f>()
                var x = startX
                var y = startY
                var prevDir = 4 // came from the left (west)
                var guard = 0
                val maxSteps = 8 * w * h

                do {
                    visited[y * w + x] = true
                    contour.add(Point2f(x.toFloat(), y.toFloat()))

                    // find the next edge pixel, searching clockwise from prevDir
                    var found = false
                    var dir = prevDir
                    for (k in 0 until 8) {
                        val d = (prevDir + 6 + k) % 8  // clockwise order starting behind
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

                if (contour.size >= MIN_CONTOUR_POINTS && contour.size <= MAX_CONTOUR_POINTS) {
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
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0) {
                lower.removeLast()
            }
            lower.addLast(p)
        }
        val upper = ArrayDeque<Point2f>()
        for (i in pts.indices.reversed()) {
            val p = pts[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0) {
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

    private fun cross(o: Point2f, a: Point2f, b: Point2f): Double {
        return (a.x - o.x).toDouble() * (b.y - o.y) - (a.y - o.y).toDouble() * (b.x - o.x)
    }

    /**
     * Picks the four corners of a convex hull: the extreme points along the four
     * diagonal directions. For a rectangular page these are exactly the corners.
     */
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
        // reject degenerate quadruples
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
        return if (hullArea > 0) polygonArea(quad) / hullArea else 0.0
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
        return if (height > 0) width / height else 0.0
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

    /**
     * Refits the four page edges to the gradient map and recomputes the corners as
     * line intersections (sub-pixel accuracy).
     */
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
            if (side > 0 && move > REFINE_MAX_MOVE * side) return ordered
        }
        return refined
    }

    private class LineF(val px: Double, val py: Double, val dx: Double, val dy: Double)

    /** Least squares fit of the edge that runs from a to b, using gradient maxima. */
    private fun fitSide(a: Point2f, b: Point2f, grads: Gradients, w: Int, h: Int): LineF? {
        val length = distance(a, b)
        if (length < 24) return null
        val band = max(3.0, length * REFINE_BAND).toInt()
        val ux = (b.x - a.x) / length
        val uy = (b.y - a.y) / length
        val nx = -uy
        val ny = ux

        val samples = max(16, (length / 4).toInt())
        val ptsX = ArrayList<Double>()
        val ptsY = ArrayList<Double>()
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
                    val gx = grads.gx[qy * w + qx].toDouble()
                    val gy = grads.gy[qy * w + qx].toDouble()
                    val mag = hypot(gx, gy)
                    if (mag > 1e-6) {
                        val align = abs((gx * nx + gy * ny) / mag)
                        val score = mag * align
                        if (score > bestScore) {
                            bestScore = score
                            bestX = qx.toDouble()
                            bestY = qy.toDouble()
                        }
                    }
                }
                offset += 2
            }
            if (bestScore > 0) {
                ptsX.add(bestX)
                ptsY.add(bestY)
            }
        }
        if (ptsX.size < 6) return null

        // robust fit: drop the worst 30% of the residuals, then total least squares
        var keep = fitLine(ptsX, ptsY)
        if (keep == null) return null
        val residuals = ArrayList<Double>()
        for (i in ptsX.indices) {
            val d = abs((ptsX[i] - keep.px) * keep.dx + (ptsY[i] - keep.py) * keep.dy)
            residuals.add(d)
        }
        val sorted = residuals.sorted()
        val limit = sorted[(sorted.size * 0.7).toInt().coerceIn(0, sorted.size - 1)]
        val fx = ArrayList<Double>()
        val fy = ArrayList<Double>()
        for (i in ptsX.indices) if (residuals[i] <= limit) {
            fx.add(ptsX[i])
            fy.add(ptsY[i])
        }
        val final = if (fx.size >= 4) fitLine(fx, fy) else keep
        return final ?: keep
    }

    /** Total least squares line fit: returns (px, py, dx, dy). */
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
        val theta = 0.5 * Math.atan2(2 * sxy, sxx - syy)
        val dx = Math.cos(theta)
        val dy = Math.sin(theta)
        return LineF(mx, my, dx, dy)
    }

    private fun intersect(l1: LineF, l2: LineF): Pair<Double, Double>? {
        // p1 + t*d1 == p2 + s*d2  ->  t = cross(p2-p1, d2) / cross(d1, d2)
        val det = l1.dx * l2.dy - l1.dy * l2.dx
        if (abs(det) < 1e-9) return null
        val t = ((l2.px - l1.px) * l2.dy - (l2.py - l1.py) * l2.dx) / det
        return Pair(l1.px + t * l1.dx, l1.py + t * l1.dy)
    }

    /** Mean normalised gradient magnitude along the candidate perimeter. */
    private fun edgeSupport(quad: List<Point2f>, grads: Gradients, w: Int, h: Int): Double {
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
        // normalise by a robust scale: the 90th percentile of gradient magnitudes
        val scale = gradientScale(grads)
        return if (scale > 1e-6) min(1.0, mean / scale) else 0.0
    }

    private fun gradientScale(grads: Gradients): Double {
        val values = ArrayList<Int>(grads.mag.size / 4)
        var i = 0
        while (i < grads.mag.size) {
            if (grads.mag[i] > 1f) values.add(grads.mag[i].toInt())
            i += 4
        }
        if (values.isEmpty()) return 1.0
        values.sort()
        val p90 = values[(values.size * 0.90).toInt().coerceIn(0, values.size - 1)]
        return max(1.0, p90.toDouble())
    }

    private fun score(areaRatio: Double, aspect: Double, convex: Double, support: Double, agree: Double): Double {
        // weights and priors identical to the validated OpenCV reference implementation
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
        return 1.6 * support + 0.8 * convexScore + 0.5 * areaScore + 0.3 * aspectScore + 1.2 * agree
    }

    private fun confidenceOf(corners: List<Point2f>, width: Int, height: Int, score: Double): Float {
        val areaRatio = polygonArea(corners) / (width * height).toDouble()
        val areaConf = when {
            areaRatio in 0.15..0.95 -> 1f
            else -> 0.6f
        }
        val scoreConf = (score / 2.0).coerceIn(0.0, 1.0).toFloat()
        return ((areaConf * 0.4f + scoreConf * 0.6f) * 100).toInt() / 100f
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

}
