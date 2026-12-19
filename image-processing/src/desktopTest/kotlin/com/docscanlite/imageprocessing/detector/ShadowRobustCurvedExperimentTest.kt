package com.docscanlite.imageprocessing.detector

import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Point2f
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.test.Test

/**
 * Practical experiment comparing shadow-resistant curved document boundary methods
 * across all 10 samples of the generated PDF dataset (including the failing
 * `sample_contract_p001_v03` — book_arch + light_desk + 51% shadow + glare + high noise).
 *
 * Methods evaluated:
 * - A_Baseline_Quad:           Current DocumentBoundsDetector (4 straight edges)
 * - D_Old_MaskInit:            Old HybridDP (paperMask corners + grad & maskBoundary)
 * - F_AInit_DP_GradOnly:       A corners + Viterbi DP on aligned Sobel gradient only
 * - G_AInit_DP_LogRetinex:     A corners + Log-domain Retinex illumination norm + DP + Bezier
 * - H_AInit_DP_Polarity_IRLS:  G + signed gradient polarity + Huber IRLS Cubic Bezier
 * - I_AInit_DP_Chroma_LogRet:  H + opponent color (Lab-like a/b) chromaticity gradient fusion
 */
class ShadowRobustCurvedExperimentTest {

    private data class CubicBezier(
        val p0: Point2f,
        val p1: Point2f,
        val p2: Point2f,
        val p3: Point2f
    ) {
        fun eval(t: Float): Point2f {
            val u = 1f - t
            val tt = t * t
            val uu = u * u
            val x = uu * u * p0.x + 3f * uu * t * p1.x + 3f * u * tt * p2.x + tt * t * p3.x
            val y = uu * u * p0.y + 3f * uu * t * p1.y + 3f * u * tt * p2.y + tt * t * p3.y
            return Point2f(x, y)
        }

        fun sample(steps: Int = 30): List<Point2f> =
            (0 until steps).map { k -> eval(k.toFloat() / steps.toFloat()) }
    }

    private data class SampleItem(
        val id: String,
        val label: String,
        val imageFile: File,
        val gtPolygon: List<Point2f>
    )

    private data class EvalResult(
        val meanErr: Double,
        val maxErr: Double,
        val iou: Double,
        val elapsedMs: Long,
        val polygon: List<Point2f>
    )

    private class FeatureMaps(
        val w: Int,
        val h: Int,
        val scale: Float,
        val gxRaw: FloatArray,
        val gyRaw: FloatArray,
        val gxLog: FloatArray,
        val gyLog: FloatArray,
        val chromaMag: FloatArray,
        val maskBoundary: BooleanArray,
        val paperMask: BooleanArray
    )

    @Test
    fun runShadowRobustExperimentOnPdfDataset() {
        val datasetDir = File(
            System.getProperty("dataset.dir")
                ?: System.getenv("DATASET_DIR")
                ?: "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/eced7e0c-510a-4225-aa2f-d8c4c848939b/scratch/sample_dataset"
        )
        if (!datasetDir.exists()) return

        val outDir = File(
            System.getProperty("out.dir")
                ?: System.getenv("OUT_DIR")
                ?: "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/eced7e0c-510a-4225-aa2f-d8c4c848939b/shadow_experiment"
        ).apply { mkdirs() }
        val renderAll = (System.getProperty("render.all") ?: System.getenv("RENDER_ALL")) == "true"
        val baseDetector = DocumentBoundsDetector()

        val manifestLines = File(datasetDir, "manifest.jsonl").readLines().filter { it.isNotBlank() }
        val samples = manifestLines.map { line ->
            val id = Regex("\"sample_id\"\\s*:\\s*\"([^\"]+)\"").find(line)!!.groupValues[1]
            val defType = Regex("\"deformation_type\"\\s*:\\s*\"([^\"]+)\"").find(line)!!.groupValues[1]
            val annText = File(datasetDir, "annotations/$id.json").readText()
            val bg = Regex("\"background_style\"\\s*:\\s*\"([^\"]+)\"").find(annText)?.groupValues?.get(1) ?: "?"
            SampleItem(
                id = id,
                label = "$defType | $bg",
                imageFile = File(datasetDir, "images/$id.jpg"),
                gtPolygon = parseContourPolygonFromJson(annText)
            )
        }

        val methods = listOf(
            "A_Baseline_Quad",
            "D_Old_MaskInit",
            "F_AInit_DP_GradOnly",
            "G_AInit_DP_LogRetinex",
            "H_AInit_DP_Polarity_IRLS",
            "I_AInit_DP_Chroma_LogRet",
            "J_Outermost_SignedDP"
        )

        // Warm up JIT
        val warmImg = ImageIO.read(samples.first().imageFile)
        val warmBmp = PlatformBitmap(warmImg)
        val warmCorners = baseDetector.detectBounds(warmBmp)
        val warmFm = buildFeatureMaps(warmBmp)
        runOldD(warmCorners, warmFm)
        runDpVariant(warmCorners, warmFm, useLog = false, usePolarity = false, useIrls = false, useChroma = false)
        runDpVariant(warmCorners, warmFm, useLog = true, usePolarity = true, useIrls = true, useChroma = true)
        runOutermostDp(warmCorners, warmFm)

        val sumErr = DoubleArray(methods.size)
        val sumMax = DoubleArray(methods.size)
        val sumIoU = DoubleArray(methods.size)
        val sumMs = LongArray(methods.size)

        val sb = StringBuilder()
        sb.appendLine("========================================================================================================================")
        sb.appendLine("SHADOW-RESISTANT CURVED BOUNDARY EXPERIMENT (10 PDF dataset samples, 900x1200)")
        sb.appendLine("========================================================================================================================")

        for (sample in samples) {
            val img = ImageIO.read(sample.imageFile)
            val bmp = PlatformBitmap(img)

            val tA = System.nanoTime()
            val cornersA = baseDetector.detectBounds(bmp)
            val msA = (System.nanoTime() - tA) / 1_000_000L
            val polyA = sampleStraightQuad(cornersA, 30)

            val tFm = System.nanoTime()
            val fm = buildFeatureMaps(bmp)
            val msFm = (System.nanoTime() - tFm) / 1_000_000L

            val tD = System.nanoTime()
            val polyD = runOldD(cornersA, fm)
            val msD = msFm + (System.nanoTime() - tD) / 1_000_000L

            val tF = System.nanoTime()
            val polyF = runDpVariant(cornersA, fm, useLog = false, usePolarity = false, useIrls = false, useChroma = false)
            val msF = msA + msFm + (System.nanoTime() - tF) / 1_000_000L

            val tG = System.nanoTime()
            val polyG = runDpVariant(cornersA, fm, useLog = true, usePolarity = false, useIrls = false, useChroma = false)
            val msG = msA + msFm + (System.nanoTime() - tG) / 1_000_000L

            val tH = System.nanoTime()
            val polyH = runDpVariant(cornersA, fm, useLog = true, usePolarity = true, useIrls = true, useChroma = false)
            val msH = msA + msFm + (System.nanoTime() - tH) / 1_000_000L

            val tI = System.nanoTime()
            val polyI = runDpVariant(cornersA, fm, useLog = true, usePolarity = true, useIrls = true, useChroma = true)
            val msI = msA + msFm + (System.nanoTime() - tI) / 1_000_000L

            val tJ = System.nanoTime()
            val polyJ = runOutermostDp(cornersA, fm)
            val msJ = msA + msFm + (System.nanoTime() - tJ) / 1_000_000L

            val polys = listOf(polyA, polyD, polyF, polyG, polyH, polyI, polyJ)
            val times = listOf(msA, msD, msF, msG, msH, msI, msJ)
            val evals = polys.indices.map { idx ->
                evaluatePolygon(polys[idx], sample.gtPolygon, img.width, img.height, times[idx])
            }

            sb.appendLine("\n${sample.id}  (${sample.label})")
            sb.appendLine("------------------------------------------------------------------------------------------------------------------------")
            for (idx in methods.indices) {
                val e = evals[idx]
                sumErr[idx] += e.meanErr
                sumMax[idx] += e.maxErr
                sumIoU[idx] += e.iou
                sumMs[idx] += e.elapsedMs
                sb.appendLine(
                    String.format(
                        "  %-25s | meanErr=%5.2fpx | maxErr=%6.1fpx | IoU=%.4f | %4dms",
                        methods[idx], e.meanErr, e.maxErr, e.iou, e.elapsedMs
                    )
                )
            }

            // Render detailed uncropped before/after overlay for the hard cases (or all when render.all=true)
            if (renderAll || sample.id == "sample_contract_p001_v03" || sample.id == "sample_contract_p002_v03" || sample.id == "sample_contract_p001_v04") {
                renderOverlay(
                    img = img,
                    title = "${sample.id} (${sample.label})",
                    gt = sample.gtPolygon,
                    oldD = evals[1],
                    newBest = evals[6],
                    baseA = evals[0],
                    outFile = File(outDir, "${sample.id}_before_after_uncropped.png")
                )
            }
        }

        val n = samples.size
        sb.appendLine("\n========================================================================================================================")
        sb.appendLine("SUMMARY AVERAGE ACROSS ALL $n PDF DATASET SAMPLES")
        sb.appendLine("------------------------------------------------------------------------------------------------------------------------")
        sb.appendLine(String.format("  %-25s | %-12s | %-12s | %-8s | %-7s", "Method", "Avg MeanErr", "Avg MaxErr", "Avg IoU", "Avg ms"))
        sb.appendLine("------------------------------------------------------------------------------------------------------------------------")
        for (idx in methods.indices) {
            sb.appendLine(
                String.format(
                    "  %-25s | %9.2f px | %9.1f px |   %.4f | %4d ms",
                    methods[idx], sumErr[idx] / n, sumMax[idx] / n, sumIoU[idx] / n, sumMs[idx] / n
                )
            )
        }
        sb.appendLine("========================================================================================================================")

        val report = sb.toString()
        println(report)
        File(outDir, "shadow_experiment_report.txt").writeText(report)
    }

    // ------------------------------------------------------------------ Feature extraction

    private fun buildFeatureMaps(bitmap: PlatformBitmap, workDim: Int = 512): FeatureMaps {
        val largest = max(bitmap.width, bitmap.height)
        val scale = if (largest > workDim) workDim.toFloat() / largest else 1f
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

            val gray = IntArray(w * h)
            val logL = FloatArray(w * h)
            val chanA = FloatArray(w * h) // opponent R - G (shadow-invariant)
            val chanB = FloatArray(w * h) // opponent B - (R+G)/2 (shadow-invariant)
            val sat = IntArray(w * h)

            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val y = (77 * r + 150 * g + 29 * b) ushr 8
                gray[i] = y
                // Log-luminance converts multiplicative shadows (I = R * L) into additive offsets
                logL[i] = ln((y + 12).toFloat())
                // Normalized opponent chromaticity cancels neutral shadow brightness drops
                val sum = (r + g + b + 30).toFloat()
                chanA[i] = (r - g) / sum * 255f
                chanB[i] = (b - 0.5f * (r + g)) / sum * 255f
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                sat[i] = if (mx > 0) (mx - mn) * 255 / mx else 0
            }

            // Old linear division normalization (for raw comparison & D_old)
            val norm = normalizeIllumination(gray, w, h)
            val blurredNorm = blur5(norm, w, h)
            val (gxRaw, gyRaw) = sobelInt(blurredNorm, w, h)

            // Multi-scale Retinex-like log-domain normalization: logL - largeBlur(logL)
            val logBlur = blurFloatLarge(logL, w, h)
            val logNorm = FloatArray(w * h) { (logL[it] - logBlur[it]) * 180f }
            val logSmooth = blurFloat5(logNorm, w, h)
            val (gxLog, gyLog) = sobelFloat(logSmooth, w, h)

            // Chromaticity gradient magnitude (invariant to cast shadows)
            val aSmooth = blurFloat5(chanA, w, h)
            val bSmooth = blurFloat5(chanB, w, h)
            val (gax, gay) = sobelFloat(aSmooth, w, h)
            val (gbx, gby) = sobelFloat(bSmooth, w, h)
            val chromaMag = FloatArray(w * h) { i ->
                val ma = sqrt(gax[i] * gax[i] + gay[i] * gay[i])
                val mb = sqrt(gbx[i] * gbx[i] + gby[i] * gby[i])
                max(ma, mb)
            }

            // Paper mask (for D_Old baseline)
            val thrNorm = otsu(norm)
            val rawMask = BooleanArray(w * h) { norm[it] > thrNorm && sat[it] <= 120 }
            var cleaned = dilateRect(erodeRect(rawMask, w, h, 1), w, h, 1)
            cleaned = erodeRect(dilateRect(cleaned, w, h, 4), w, h, 4)
            val largestComp = largestComponent(cleaned, w, h) ?: cleaned
            val dil1 = dilateRect(largestComp, w, h, 1)
            val ero1 = erodeRect(largestComp, w, h, 1)
            val boundary = BooleanArray(w * h) { dil1[it] && !ero1[it] }

            return FeatureMaps(w, h, scale, gxRaw, gyRaw, gxLog, gyLog, chromaMag, boundary, largestComp)
        } finally {
            if (work !== bitmap) work.recycle()
        }
    }

    // ------------------------------------------------------------------ Method D (old, broken on book_arch shadow)

    private fun runOldD(fallbackCorners: List<Point2f>, fm: FeatureMaps): List<Point2f> {
        val contour = traceOrderedMaskBoundary(fm.paperMask, fm.w, fm.h)
        val corners = if (contour.size >= 20) {
            findCornerIndicesOnContour(contour).map { contour[it] }
        } else {
            fallbackCorners.map { Point2f(it.x * fm.scale, it.y * fm.scale) }
        }
        val poly = ArrayList<Point2f>(120)
        for (side in 0 until 4) {
            val a = corners[side]
            val b = corners[(side + 1) % 4]
            val path = solveDP(
                a, b, fm,
                useLog = false,
                useMaskBoundary = true,
                usePolarity = false,
                useChroma = false,
                numSlices = 32,
                bandRatio = 0.20
            )
            val bez = fitCubicBezierToChain(path, useIrls = false)
            poly.addAll(bez.sample(30).map { Point2f(it.x / fm.scale, it.y / fm.scale) })
        }
        return poly
    }

    // ------------------------------------------------------------------ Improved Variants F, G, H, I

    private fun runDpVariant(
        cornersOrig: List<Point2f>,
        fm: FeatureMaps,
        useLog: Boolean,
        usePolarity: Boolean,
        useIrls: Boolean,
        useChroma: Boolean
    ): List<Point2f> {
        val corners = cornersOrig.map { Point2f(it.x * fm.scale, it.y * fm.scale) }
        val poly = ArrayList<Point2f>(120)
        for (side in 0 until 4) {
            val a = corners[side]
            val b = corners[(side + 1) % 4]
            val path = solveDP(
                a, b, fm,
                useLog = useLog,
                useMaskBoundary = false,
                usePolarity = usePolarity,
                useChroma = useChroma,
                numSlices = 34,
                bandRatio = 0.16
            )
            val bez = fitCubicBezierToChain(path, useIrls = useIrls)
            poly.addAll(bez.sample(30).map { Point2f(it.x / fm.scale, it.y / fm.scale) })
        }
        return poly
    }

    /**
     * Method J: Real-world scanner-inspired outermost-edge Viterbi DP.
     * - Initializes 4 sides from robust Canny/mask quad A (never collapses to shadow blobs).
     * - For each normal slice, computes aligned gradient on Log-Retinex luminance.
     * - Prefers the OUTERMOST strong edge (away from page center) so dark blue header bars
     *   and printed text lines inside the page cannot steal the boundary.
     * - Allows endpoints to float within ±7% so curled corners snap to the true tips.
     * - Fits Huber-IRLS Cubic Bezier per side, then intersects adjacent tangents/curves cleanly.
     */
    private fun runOutermostDp(cornersOrig: List<Point2f>, fm: FeatureMaps): List<Point2f> {
        val corners = cornersOrig.map { Point2f(it.x * fm.scale, it.y * fm.scale) }
        val poly = ArrayList<Point2f>(120)

        for (side in 0 until 4) {
            val a = corners[side]
            val b = corners[(side + 1) % 4]
            val len = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
            if (len < 16.0) continue
            val ux = (b.x - a.x) / len
            val uy = (b.y - a.y) / len
            // Clockwise quad: (-uy, ux) points INWARD toward page center; negative d is OUTWARD.
            val nx = -uy
            val ny = ux

            val band = max(12.0, len * 0.16).toInt()
            val numSlices = 36
            val stepD = 2
            val numOffsets = (2 * band) / stepD + 1
            val centerIdx = numOffsets / 2

            // Estimate robust edge strength threshold along this side from 75th percentile of slice maxima
            val sliceMax = DoubleArray(numSlices)
            for (s in 1 until numSlices) {
                val t = s.toDouble() / numSlices.toDouble()
                val bx = a.x + (b.x - a.x) * t
                val by = a.y + (b.y - a.y) * t
                var mx = 0.0
                for (d in -band..band step stepD) {
                    val qx = (bx + nx * d).roundToInt()
                    val qy = (by + ny * d).roundToInt()
                    if (qx in 1 until fm.w - 1 && qy in 1 until fm.h - 1) {
                        val idx = qy * fm.w + qx
                        val gAlign = abs(fm.gxLog[idx].toDouble() * nx + fm.gyLog[idx].toDouble() * ny)
                        if (gAlign > mx) mx = gAlign
                    }
                }
                sliceMax[s] = mx
            }
            val sortedMax = sliceMax.copyOfRange(1, numSlices).apply { sort() }
            val strongThr = max(28.0, sortedMax[(sortedMax.size * 0.50).toInt().coerceIn(0, sortedMax.lastIndex)] * 0.38)

            // Detect outermost strong peak per slice to bias DP away from interior header bars / text
            val outermostD = DoubleArray(numSlices + 1) { 0.0 }
            val hasOuter = BooleanArray(numSlices + 1) { false }
            for (s in 0..numSlices) {
                val t = s.toDouble() / numSlices.toDouble()
                val bx = a.x + (b.x - a.x) * t
                val by = a.y + (b.y - a.y) * t
                // Scan from most OUTWARD (-band) inward toward (+band)
                var d = -band
                while (d <= band) {
                    val qx = (bx + nx * d).roundToInt()
                    val qy = (by + ny * d).roundToInt()
                    if (qx in 1 until fm.w - 1 && qy in 1 until fm.h - 1) {
                        val idx = qy * fm.w + qx
                        val gAlign = abs(fm.gxLog[idx].toDouble() * nx + fm.gyLog[idx].toDouble() * ny)
                        if (gAlign >= strongThr) {
                            outermostD[s] = d.toDouble()
                            hasOuter[s] = true
                            break
                        }
                    }
                    d += stepD
                }
            }

            // Viterbi DP with free endpoints (±7% band) and outermost-edge reward
            val dp = Array(numSlices + 1) { DoubleArray(numOffsets) { 1e12 } }
            val prev = Array(numSlices + 1) { IntArray(numOffsets) { centerIdx } }
            val endMarginSteps = max(4, (band * 0.45 / stepD).toInt())

            for (oi in (centerIdx - endMarginSteps).coerceAtLeast(0)..(centerIdx + endMarginSteps).coerceAtMost(numOffsets - 1)) {
                val d = -band + oi * stepD
                dp[0][oi] = 0.6 * abs(d)
            }

            val maxJump = 4
            val smoothWeight = 4.2

            for (s in 1..numSlices) {
                val t = s.toDouble() / numSlices.toDouble()
                val bx = a.x + (b.x - a.x) * t
                val by = a.y + (b.y - a.y) * t

                val oiStart = if (s == numSlices) (centerIdx - endMarginSteps).coerceAtLeast(0) else 0
                val oiEnd = if (s == numSlices) (centerIdx + endMarginSteps).coerceAtMost(numOffsets - 1) else numOffsets - 1

                for (oi in oiStart..oiEnd) {
                    val d = -band + oi * stepD
                    val qx = (bx + nx * d).roundToInt()
                    val qy = (by + ny * d).roundToInt()
                    val nodeCost = if (qx in 1 until fm.w - 1 && qy in 1 until fm.h - 1) {
                        val idx = qy * fm.w + qx
                        val gAlign = abs(fm.gxLog[idx].toDouble() * nx + fm.gyLog[idx].toDouble() * ny)
                        val gradReward = min(150.0, gAlign) * 0.70
                        // Strong bonus for staying on/near the outermost strong edge (rejects inner header bars!)
                        val outerReward = if (hasOuter[s]) {
                            val distFromOuter = abs(d - outermostD[s])
                            if (distFromOuter <= 4.0) 130.0 else max(0.0, 90.0 - distFromOuter * 3.5)
                        } else {
                            0.0
                        }
                        // Penalize drifting far INWARD (d > 0) when strong outer boundary exists
                        val inwardPenalty = if (d > 6) (d - 6) * 1.4 else 0.0
                        -(gradReward + outerReward) + inwardPenalty + 0.08 * abs(d)
                    } else {
                        500.0
                    }

                    var bestPrevCost = 1e12
                    var bestPrevIdx = centerIdx
                    val pLo = max(0, oi - maxJump)
                    val pHi = min(numOffsets - 1, oi + maxJump)
                    for (pi in pLo..pHi) {
                        val diff = (oi - pi).toDouble()
                        val cand = dp[s - 1][pi] + smoothWeight * diff * diff
                        if (cand < bestPrevCost) {
                            bestPrevCost = cand
                            bestPrevIdx = pi
                        }
                    }
                    dp[s][oi] = bestPrevCost + nodeCost
                    prev[s][oi] = bestPrevIdx
                }
            }

            // Pick best terminal offset within end margin
            var bestEnd = centerIdx
            var bestEndCost = Double.MAX_VALUE
            for (oi in (centerIdx - endMarginSteps).coerceAtLeast(0)..(centerIdx + endMarginSteps).coerceAtMost(numOffsets - 1)) {
                val c = dp[numSlices][oi] + 0.6 * abs(-band + oi * stepD)
                if (c < bestEndCost) {
                    bestEndCost = c
                    bestEnd = oi
                }
            }

            val chosen = IntArray(numSlices + 1)
            chosen[numSlices] = bestEnd
            for (s in numSlices downTo 1) chosen[s - 1] = prev[s][chosen[s]]
            val chain = (0..numSlices).map { s ->
                val t = s.toDouble() / numSlices.toDouble()
                val d = -band + chosen[s] * stepD
                Point2f((a.x + (b.x - a.x) * t + nx * d).toFloat(), (a.y + (b.y - a.y) * t + ny * d).toFloat())
            }
            val bez = fitCubicBezierToChain(chain, useIrls = true)
            poly.addAll(bez.sample(30).map { Point2f(it.x / fm.scale, it.y / fm.scale) })
        }
        return poly
    }

    private fun solveDP(
        a: Point2f,
        b: Point2f,
        fm: FeatureMaps,
        useLog: Boolean,
        useMaskBoundary: Boolean,
        usePolarity: Boolean,
        useChroma: Boolean,
        numSlices: Int,
        bandRatio: Double
    ): List<Point2f> {
        val len = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
        if (len < 16.0) return listOf(a, b)
        val ux = (b.x - a.x) / len
        val uy = (b.y - a.y) / len
        // For clockwise contour (TL->TR->BR->BL), (-uy, ux) points INWARD toward page center.
        val nx = -uy
        val ny = ux
        val band = max(10.0, len * bandRatio).toInt()
        val stepD = 2
        val numOffsets = (2 * band) / stepD + 1
        val centerIdx = numOffsets / 2

        val gxArr = if (useLog) fm.gxLog else fm.gxRaw
        val gyArr = if (useLog) fm.gyLog else fm.gyRaw

        // Estimate dominant edge polarity along this side so DP resists inverted shadow/text edges
        val dominantSign = if (usePolarity) {
            var posSum = 0.0
            var negSum = 0.0
            for (s in 3 until numSlices - 2) {
                val t = s.toDouble() / numSlices.toDouble()
                val bx = a.x + (b.x - a.x) * t
                val by = a.y + (b.y - a.y) * t
                var bestAbs = 0.0
                var bestSigned = 0.0
                for (d in -band..band step 3) {
                    val qx = (bx + nx * d).roundToInt()
                    val qy = (by + ny * d).roundToInt()
                    if (qx in 1 until fm.w - 1 && qy in 1 until fm.h - 1) {
                        val idx = qy * fm.w + qx
                        val dot = gxArr[idx].toDouble() * nx + gyArr[idx].toDouble() * ny
                        if (abs(dot) > bestAbs) {
                            bestAbs = abs(dot)
                            bestSigned = dot
                        }
                    }
                }
                if (bestSigned > 0) posSum += bestAbs else negSum += bestAbs
            }
            if (posSum >= negSum) 1.0 else -1.0
        } else {
            0.0
        }

        val dp = Array(numSlices + 1) { DoubleArray(numOffsets) { 1e12 } }
        val prev = Array(numSlices + 1) { IntArray(numOffsets) { centerIdx } }
        dp[0][centerIdx] = 0.0

        val maxJump = 4
        val smoothWeight = if (useLog) 3.8 else 4.5
        val centerPrior = 0.08 // gentle tie-breaker preventing drift into uniform glare

        for (s in 1..numSlices) {
            val t = s.toDouble() / numSlices.toDouble()
            val bx = a.x + (b.x - a.x) * t
            val by = a.y + (b.y - a.y) * t

            val dStart = if (s == numSlices) centerIdx else 0
            val dEnd = if (s == numSlices) centerIdx else numOffsets - 1

            for (oi in dStart..dEnd) {
                val d = -band + oi * stepD
                val qx = (bx + nx * d).roundToInt()
                val qy = (by + ny * d).roundToInt()
                val nodeCost = if (qx in 1 until fm.w - 1 && qy in 1 until fm.h - 1) {
                    val idx = qy * fm.w + qx
                    val signedDot = gxArr[idx].toDouble() * nx + gyArr[idx].toDouble() * ny
                    val aligned = if (usePolarity) {
                        if (signedDot * dominantSign > 0) abs(signedDot) else abs(signedDot) * 0.20
                    } else {
                        abs(signedDot)
                    }
                    val gradCap = if (useLog) 240.0 else 220.0
                    val gradReward = min(gradCap, aligned) * 0.65
                    val chromaReward = if (useChroma) min(120.0, fm.chromaMag[idx].toDouble()) * 0.55 else 0.0
                    val maskReward = if (useMaskBoundary && fm.maskBoundary[idx]) 160.0 else 0.0
                    -(gradReward + chromaReward + maskReward) + centerPrior * abs(d)
                } else {
                    500.0
                }

                var bestPrevCost = 1e12
                var bestPrevIdx = centerIdx
                val pLo = max(0, oi - maxJump)
                val pHi = min(numOffsets - 1, oi + maxJump)
                for (pi in pLo..pHi) {
                    val diff = (oi - pi).toDouble()
                    val candidate = dp[s - 1][pi] + smoothWeight * diff * diff
                    if (candidate < bestPrevCost) {
                        bestPrevCost = candidate
                        bestPrevIdx = pi
                    }
                }
                dp[s][oi] = bestPrevCost + nodeCost
                prev[s][oi] = bestPrevIdx
            }
        }

        val chosen = IntArray(numSlices + 1)
        chosen[numSlices] = centerIdx
        for (s in numSlices downTo 1) chosen[s - 1] = prev[s][chosen[s]]
        return (0..numSlices).map { s ->
            val t = s.toDouble() / numSlices.toDouble()
            val d = -band + chosen[s] * stepD
            Point2f((a.x + (b.x - a.x) * t + nx * d).toFloat(), (a.y + (b.y - a.y) * t + ny * d).toFloat())
        }
    }

    // ------------------------------------------------------------------ Weighted / IRLS Cubic Bezier Fitting

    private fun fitCubicBezierToChain(chain: List<Point2f>, useIrls: Boolean): CubicBezier {
        val a = chain.first()
        val b = chain.last()
        if (chain.size < 4) {
            return CubicBezier(
                a,
                Point2f(a.x + (b.x - a.x) / 3f, a.y + (b.y - a.y) / 3f),
                Point2f(a.x + 2f * (b.x - a.x) / 3f, a.y + 2f * (b.y - a.y) / 3f),
                b
            )
        }
        val cumLen = DoubleArray(chain.size)
        for (i in 1 until chain.size) {
            cumLen[i] = cumLen[i - 1] + hypot((chain[i].x - chain[i - 1].x).toDouble(), (chain[i].y - chain[i - 1].y).toDouble())
        }
        val total = cumLen.last().coerceAtLeast(1.0)
        val ts = DoubleArray(chain.size - 2) { i -> cumLen[i + 1] / total }
        val pts = Array(chain.size - 2) { i -> chain[i + 1] }
        val weights = DoubleArray(pts.size) { 1.0 }

        var bez = solveWeightedBezier(a, b, ts, pts, weights)
        if (useIrls) {
            // 3 iterations of Huber IRLS to reject local edge glitches/noise spikes
            val delta = 3.5
            repeat(3) {
                for (i in pts.indices) {
                    val pred = bez.eval(ts[i].toFloat())
                    val err = hypot((pts[i].x - pred.x).toDouble(), (pts[i].y - pred.y).toDouble())
                    weights[i] = if (err <= delta) 1.0 else delta / err
                }
                bez = solveWeightedBezier(a, b, ts, pts, weights)
            }
        }
        return bez
    }

    private fun solveWeightedBezier(
        a: Point2f,
        b: Point2f,
        ts: DoubleArray,
        pts: Array<Point2f>,
        weights: DoubleArray
    ): CubicBezier {
        var a11 = 0.0
        var a12 = 0.0
        var a22 = 0.0
        var bx1 = 0.0
        var bx2 = 0.0
        var by1 = 0.0
        var by2 = 0.0
        for (i in pts.indices) {
            val w = weights[i]
            val t = ts[i]
            val u = 1.0 - t
            val b0 = u * u * u
            val b1 = 3.0 * u * u * t
            val b2 = 3.0 * u * t * t
            val b3 = t * t * t
            val rx = pts[i].x - b0 * a.x - b3 * b.x
            val ry = pts[i].y - b0 * a.y - b3 * b.y
            a11 += w * b1 * b1
            a12 += w * b1 * b2
            a22 += w * b2 * b2
            bx1 += w * b1 * rx
            bx2 += w * b2 * rx
            by1 += w * b1 * ry
            by2 += w * b2 * ry
        }
        val det = a11 * a22 - a12 * a12
        if (abs(det) < 1e-6) {
            return CubicBezier(
                a,
                Point2f(a.x + (b.x - a.x) / 3f, a.y + (b.y - a.y) / 3f),
                Point2f(a.x + 2f * (b.x - a.x) / 3f, a.y + 2f * (b.y - a.y) / 3f),
                b
            )
        }
        return CubicBezier(
            a,
            Point2f(((a22 * bx1 - a12 * bx2) / det).toFloat(), ((a22 * by1 - a12 * by2) / det).toFloat()),
            Point2f(((a11 * bx2 - a12 * bx1) / det).toFloat(), ((a11 * by2 - a12 * by1) / det).toFloat()),
            b
        )
    }

    // ------------------------------------------------------------------ Rendering & Evaluation

    private fun renderOverlay(
        img: BufferedImage,
        title: String,
        gt: List<Point2f>,
        oldD: EvalResult,
        newBest: EvalResult,
        baseA: EvalResult,
        outFile: File
    ) {
        val copy = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
        val g = copy.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.drawImage(img, 0, 0, null)

            // GT: dashed bright green
            g.color = Color(0, 235, 95)
            g.stroke = BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(14f, 10f), 0f)
            drawPoly(g, gt)

            // A (Baseline Quad): thin red
            g.color = Color(245, 70, 70)
            g.stroke = BasicStroke(2.5f)
            drawPoly(g, baseA.polygon)

            // Old D (broken on shadow): magenta dashed
            g.color = Color(255, 70, 220)
            g.stroke = BasicStroke(3.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(8f, 6f), 0f)
            drawPoly(g, oldD.polygon)

            // New Best I (A-init + LogRetinex + Polarity + Chroma + IRLS Bezier): thick cyan
            g.color = Color(0, 225, 255)
            g.stroke = BasicStroke(4f)
            drawPoly(g, newBest.polygon)

            // Legend banner
            g.color = Color(14, 16, 20, 220)
            g.fillRect(0, 0, img.width, 122)
            g.font = Font(Font.MONOSPACED, Font.BOLD, 20)
            g.color = Color.WHITE
            g.drawString(title, 16, 28)
            g.color = Color(255, 90, 90)
            g.drawString(String.format("A  (Quad):       err=%5.1fpx  IoU=%.3f", baseA.meanErr, baseA.iou), 16, 58)
            g.color = Color(255, 100, 230)
            g.drawString(String.format("D  (Old Mask):   err=%5.1fpx  IoU=%.3f", oldD.meanErr, oldD.iou), 16, 86)
            g.color = Color(40, 230, 255)
            g.drawString(String.format("J  (Outermost):  err=%5.1fpx  IoU=%.3f", newBest.meanErr, newBest.iou), 16, 114)
        } finally {
            g.dispose()
        }
        ImageIO.write(copy, "png", outFile)
    }

    private fun drawPoly(g: java.awt.Graphics2D, pts: List<Point2f>) {
        if (pts.size < 3) return
        val path = Path2D.Float().apply {
            moveTo(pts[0].x.toDouble(), pts[0].y.toDouble())
            for (i in 1 until pts.size) lineTo(pts[i].x.toDouble(), pts[i].y.toDouble())
            closePath()
        }
        g.draw(path)
    }

    private fun evaluatePolygon(pred: List<Point2f>, gt: List<Point2f>, w: Int, h: Int, ms: Long): EvalResult {
        fun oneWay(src: List<Point2f>, dst: List<Point2f>): Pair<Double, Double> {
            var sum = 0.0
            var worst = 0.0
            for (p in src) {
                var minD = Double.MAX_VALUE
                for (q in dst) {
                    val d = hypot((p.x - q.x).toDouble(), (p.y - q.y).toDouble())
                    if (d < minD) minD = d
                }
                sum += minD
                if (minD > worst) worst = minD
            }
            return (sum / src.size.coerceAtLeast(1)) to worst
        }
        val (m1, x1) = oneWay(gt, pred)
        val (m2, x2) = oneWay(pred, gt)
        val iou = polygonIoU(pred, gt, w, h)
        return EvalResult((m1 + m2) / 2.0, max(x1, x2), iou, ms, pred)
    }

    private fun polygonIoU(a: List<Point2f>, b: List<Point2f>, w: Int, h: Int): Double {
        var inter = 0
        var union = 0
        val step = 3
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val inA = pointInPolygon(x.toFloat(), y.toFloat(), a)
                val inB = pointInPolygon(x.toFloat(), y.toFloat(), b)
                if (inA && inB) inter++
                if (inA || inB) union++
                x += step
            }
            y += step
        }
        return if (union > 0) inter.toDouble() / union else 0.0
    }

    private fun pointInPolygon(px: Float, py: Float, poly: List<Point2f>): Boolean {
        var inside = false
        var j = poly.lastIndex
        for (i in poly.indices) {
            val xi = poly[i].x
            val yi = poly[i].y
            val xj = poly[j].x
            val yj = poly[j].y
            if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    private fun sampleStraightQuad(corners: List<Point2f>, stepsPerSide: Int): List<Point2f> {
        val out = ArrayList<Point2f>(4 * stepsPerSide)
        for (i in 0 until 4) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            for (k in 0 until stepsPerSide) {
                val t = k.toFloat() / stepsPerSide.toFloat()
                out.add(Point2f(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
            }
        }
        return out
    }

    private fun parseContourPolygonFromJson(json: String): List<Point2f> {
        val keyIdx = json.indexOf("\"contour_polygon\"")
        if (keyIdx < 0) return emptyList()
        val arrStart = json.indexOf('[', keyIdx)
        if (arrStart < 0) return emptyList()
        var depth = 0
        var arrEnd = -1
        for (i in arrStart until json.length) {
            when (json[i]) {
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) {
                        arrEnd = i
                        break
                    }
                }
            }
        }
        if (arrEnd < 0) return emptyList()
        val body = json.substring(arrStart, arrEnd + 1)
        val regex = Regex("""\[\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*]""")
        return regex.findAll(body).map { m ->
            Point2f(m.groupValues[1].toFloat(), m.groupValues[2].toFloat())
        }.toList()
    }

    // ------------------------------------------------------------------ Self-contained filter primitives

    private fun blurFloatLarge(src: FloatArray, w: Int, h: Int): FloatArray {
        val step = max(1, min(w, h) / 32)
        val sw = max(2, w / step)
        val sh = max(2, h / step)
        val small = FloatArray(sw * sh)
        for (sy in 0 until sh) {
            val gRow = min(h - 1, sy * step) * w
            val sRow = sy * sw
            for (sx in 0 until sw) small[sRow + sx] = src[gRow + min(w - 1, sx * step)]
        }
        val r = max(3, min(sw, sh) / 3)
        repeat(2) { boxBlurFloat(small, sw, sh, r) }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val sy = min(sh - 1, y / step) * sw
            val row = y * w
            for (x in 0 until w) out[row + x] = small[sy + min(sw - 1, x / step)]
        }
        return out
    }

    private fun boxBlurFloat(buf: FloatArray, w: Int, h: Int, radius: Int) {
        val tmp = FloatArray(buf.size)
        val win = (2 * radius + 1).toFloat()
        for (y in 0 until h) {
            val row = y * w
            var acc = 0f
            for (dx in -radius..radius) acc += buf[row + dx.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = acc / win
                acc += buf[row + (x + radius + 1).coerceAtMost(w - 1)] - buf[row + (x - radius).coerceAtLeast(0)]
            }
        }
        for (x in 0 until w) {
            var acc = 0f
            for (dy in -radius..radius) acc += tmp[dy.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                buf[y * w + x] = acc / win
                acc += tmp[(y + radius + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - radius).coerceAtLeast(0) * w + x]
            }
        }
    }

    private fun blurFloat5(src: FloatArray, w: Int, h: Int): FloatArray {
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                tmp[row + x] = if (x in 2 until w - 2) {
                    (src[row + x - 2] + 4f * src[row + x - 1] + 6f * src[row + x] +
                        4f * src[row + x + 1] + src[row + x + 2]) * 0.0625f
                } else src[row + x]
            }
        }
        val out = FloatArray(w * h)
        val w2 = w shl 1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                out[i] = if (y in 2 until h - 2) {
                    (tmp[i - w2] + 4f * tmp[i - w] + 6f * tmp[i] + 4f * tmp[i + w] + tmp[i + w2]) * 0.0625f
                } else tmp[i]
            }
        }
        return out
    }

    private fun sobelFloat(src: FloatArray, w: Int, h: Int): Pair<FloatArray, FloatArray> {
        val gx = FloatArray(w * h)
        val gy = FloatArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                gx[i] = -src[i - w - 1] + src[i - w + 1] - 2f * src[i - 1] + 2f * src[i + 1] - src[i + w - 1] + src[i + w + 1]
                gy[i] = -src[i - w - 1] - 2f * src[i - w] - src[i - w + 1] + src[i + w - 1] + 2f * src[i + w] + src[i + w + 1]
            }
        }
        return gx to gy
    }

    private fun sobelInt(src: IntArray, w: Int, h: Int): Pair<FloatArray, FloatArray> {
        val gx = FloatArray(w * h)
        val gy = FloatArray(w * h)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val i = row + x
                gx[i] = (-src[i - w - 1] + src[i - w + 1] - 2 * src[i - 1] + 2 * src[i + 1] - src[i + w - 1] + src[i + w + 1]).toFloat()
                gy[i] = (-src[i - w - 1] - 2 * src[i - w] - src[i - w + 1] + src[i + w - 1] + 2 * src[i + w] + src[i + w + 1]).toFloat()
            }
        }
        return gx to gy
    }

    private fun normalizeIllumination(gray: IntArray, w: Int, h: Int): IntArray {
        val step = max(1, min(w, h) / 32)
        val sw = max(2, w / step)
        val sh = max(2, h / step)
        val small = IntArray(sw * sh)
        for (sy in 0 until sh) {
            val gRow = min(h - 1, sy * step) * w
            val sRow = sy * sw
            for (sx in 0 until sw) small[sRow + sx] = gray[gRow + min(w - 1, sx * step)]
        }
        val r = max(3, min(sw, sh) / 3)
        repeat(2) { boxBlurInt(small, sw, sh, r) }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val sy = min(sh - 1, y / step) * sw
            val row = y * w
            for (x in 0 until w) {
                val bg = max(16, small[sy + min(sw - 1, x / step)])
                out[row + x] = min(255, gray[row + x] * 180 / bg)
            }
        }
        return out
    }

    private fun boxBlurInt(buf: IntArray, w: Int, h: Int, radius: Int) {
        val tmp = IntArray(buf.size)
        val win = 2 * radius + 1
        for (y in 0 until h) {
            val row = y * w
            var acc = 0
            for (dx in -radius..radius) acc += buf[row + dx.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = acc / win
                acc += buf[row + (x + radius + 1).coerceAtMost(w - 1)] - buf[row + (x - radius).coerceAtLeast(0)]
            }
        }
        for (x in 0 until w) {
            var acc = 0
            for (dy in -radius..radius) acc += tmp[dy.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                buf[y * w + x] = acc / win
                acc += tmp[(y + radius + 1).coerceAtMost(h - 1) * w + x] - tmp[(y - radius).coerceAtLeast(0) * w + x]
            }
        }
    }

    private fun blur5(gray: IntArray, w: Int, h: Int): IntArray {
        val tmp = IntArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                tmp[row + x] = if (x in 2 until w - 2) {
                    (gray[row + x - 2] + (gray[row + x - 1] shl 2) + gray[row + x] * 6 +
                        (gray[row + x + 1] shl 2) + gray[row + x + 2]) ushr 4
                } else gray[row + x]
            }
        }
        val out = IntArray(w * h)
        val w2 = w shl 1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                out[i] = if (y in 2 until h - 2) {
                    (tmp[i - w2] + (tmp[i - w] shl 2) + tmp[i] * 6 + (tmp[i + w] shl 2) + tmp[i + w2]) ushr 4
                } else tmp[i]
            }
        }
        return out
    }

    private fun otsu(values: IntArray): Int {
        var maxV = Int.MIN_VALUE
        var minV = Int.MAX_VALUE
        for (v in values) { if (v > maxV) maxV = v; if (v < minV) minV = v }
        val range = maxV - minV
        if (range <= 0) return minV
        val bins = IntArray(256)
        for (v in values) bins[((v - minV) * 255) / range]++
        var sum = 0.0
        for (i in 0 until 256) sum += i.toDouble() * bins[i]
        var sumB = 0.0
        var wB = 0
        var best = 0.0
        var bestThr = 0
        for (t in 0 until 256) {
            wB += bins[t]
            if (wB == 0) continue
            val wF = values.size - wB
            if (wF == 0) break
            sumB += t.toDouble() * bins[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > best) { best = between; bestThr = t }
        }
        return minV + bestThr * range / 255
    }

    private fun dilateRect(src: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        val tmp = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var c = 0
            for (x in 0..min(w - 1, r)) if (src[row + x]) c++
            for (x in 0 until w) {
                tmp[row + x] = c > 0
                if (x + r + 1 < w && src[row + x + r + 1]) c++
                if (x - r >= 0 && src[row + x - r]) c--
            }
        }
        val out = BooleanArray(w * h)
        for (x in 0 until w) {
            var c = 0
            for (y in 0..min(h - 1, r)) if (tmp[y * w + x]) c++
            for (y in 0 until h) {
                out[y * w + x] = c > 0
                if (y + r + 1 < h && tmp[(y + r + 1) * w + x]) c++
                if (y - r >= 0 && tmp[(y - r) * w + x]) c--
            }
        }
        return out
    }

    private fun erodeRect(src: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
        val tmp = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var z = 0
            for (x in 0..min(w - 1, r)) if (!src[row + x]) z++
            for (x in 0 until w) {
                tmp[row + x] = x >= r && x < w - r && z == 0
                if (x + r + 1 < w && !src[row + x + r + 1]) z++
                if (x - r >= 0 && !src[row + x - r]) z--
            }
        }
        val out = BooleanArray(w * h)
        for (x in 0 until w) {
            var z = 0
            for (y in 0..min(h - 1, r)) if (!tmp[y * w + x]) z++
            for (y in 0 until h) {
                out[y * w + x] = y >= r && y < h - r && z == 0
                if (y + r + 1 < h && !tmp[(y + r + 1) * w + x]) z++
                if (y - r >= 0 && !tmp[(y - r) * w + x]) z--
            }
        }
        return out
    }

    private fun largestComponent(mask: BooleanArray, w: Int, h: Int): BooleanArray? {
        val labels = IntArray(w * h) { -1 }
        val stack = IntArray(w * h)
        var bestLabel = -1
        var bestSize = 0
        var label = 0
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
                    if (ny !in 0 until h) continue
                    val nr = ny * w
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx !in 0 until w) continue
                        val ni = nr + nx
                        if (mask[ni] && labels[ni] == -1) {
                            labels[ni] = label
                            stack[top++] = ni
                        }
                    }
                }
            }
            if (size > bestSize) { bestSize = size; bestLabel = label }
        }
        if (bestLabel < 0) return null
        return BooleanArray(w * h) { labels[it] == bestLabel }
    }

    private fun traceOrderedMaskBoundary(mask: BooleanArray, w: Int, h: Int): List<Point2f> {
        var startX = -1
        var startY = -1
        outer@ for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                if (mask[row + x]) { startX = x; startY = y; break@outer }
            }
        }
        if (startX == -1) return emptyList()
        val dx = intArrayOf(-1, -1, 0, 1, 1, 1, 0, -1)
        val dy = intArrayOf(0, -1, -1, -1, 0, 1, 1, 1)
        val contour = ArrayList<Point2f>(2000)
        var cx = startX
        var cy = startY
        var backDir = 0
        for (step in 0 until w * h) {
            contour.add(Point2f(cx.toFloat(), cy.toFloat()))
            var found = false
            for (k in 1..8) {
                val dir = (backDir + k) % 8
                val nx = cx + dx[dir]
                val ny = cy + dy[dir]
                if (nx in 0 until w && ny in 0 until h && mask[ny * w + nx]) {
                    cx = nx; cy = ny; backDir = (dir + 4) % 8; found = true; break
                }
            }
            if (!found || (cx == startX && cy == startY && step > 4)) break
        }
        return contour
    }

    private fun findCornerIndicesOnContour(contour: List<Point2f>): List<Int> {
        var tl = 0; var tr = 0; var br = 0; var bl = 0
        var minSum = Float.MAX_VALUE; var maxSum = -Float.MAX_VALUE
        var minDiff = Float.MAX_VALUE; var maxDiff = -Float.MAX_VALUE
        for (i in contour.indices) {
            val p = contour[i]
            val sum = p.x + p.y
            val diff = p.x - p.y
            if (sum < minSum) { minSum = sum; tl = i }
            if (sum > maxSum) { maxSum = sum; br = i }
            if (diff < minDiff) { minDiff = diff; bl = i }
            if (diff > maxDiff) { maxDiff = diff; tr = i }
        }
        return listOf(tl, tr, br, bl)
    }
}
