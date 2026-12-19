package com.docscanlite.imageprocessing.detector

import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Point2f
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test

/**
 * Research & benchmark suite comparing the current 4-corner straight-line detector (Baseline)
 * against 4 curved-boundary detection alternatives across 6 synthetic curved & control scenes:
 *
 * - Method A (Baseline): Current DocumentBoundsDetector (4 straight edges)
 * - Method B (NormalGrad+Bezier): Normal-strip gradient maxima + robust Cubic Bezier per side
 * - Method C (MaskContour+Bezier): Paper-mask outer silhouette split at 4 corners + Cubic Bezier
 * - Method D (HybridDP+Bezier): Dynamic Programming (Viterbi) shortest path on gradient+mask strip + Cubic Bezier
 * - Method E (AdaptivePolyline): Mask contour + Douglas-Peucker adaptive multi-vertex polygon
 */
class CurvedBoundsBenchmarkTest {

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
            val uuu = uu * u
            val ttt = tt * t
            val x = uuu * p0.x + 3f * uu * t * p1.x + 3f * u * tt * p2.x + ttt * p3.x
            val y = uuu * p0.y + 3f * uu * t * p1.y + 3f * u * tt * p2.y + ttt * p3.y
            return Point2f(x, y)
        }

        fun sample(steps: Int = 30): List<Point2f> =
            (0 until steps).map { k -> eval(k.toFloat() / steps.toFloat()) }
    }

    private data class CurvedScene(
        val id: String,
        val title: String,
        val image: BufferedImage,
        val gtPolygon: List<Point2f> // Dense ground-truth boundary (240 pts)
    )

    private data class MethodResult(
        val name: String,
        val polygon: List<Point2f>, // Dense sampled boundary for evaluation & rendering
        val controlPoints: Int,
        val elapsedMs: Long
    )

    private data class EvalMetrics(
        val meanBoundaryErrPx: Double,
        val maxBoundaryErrPx: Double,
        val iou: Double,
        val elapsedMs: Long,
        val controlPoints: Int
    )

    @Test
    fun benchmarkCurvedBoundaryAlternatives() {
        val outDir = File("build/outputs/curved-bounds-benchmark").apply { mkdirs() }
        val baseDetector = DocumentBoundsDetector()

        val scenes = listOf(
            sceneBookPageArch(),
            sceneCurledReceipt(),
            sceneWavySCurvePage(),
            sceneFoldedCornerSheet(),
            sceneCurvedShadowWood(),
            sceneFlatPerspectiveControl()
        )

        val methodNames = listOf(
            "A_Baseline_Quad",
            "B_NormalGrad_Bezier",
            "C_MaskContour_Bezier",
            "D_HybridDP_Bezier",
            "E_Adaptive_Polyline"
        )

        // Warm up JIT on scene 0
        val warmBmp = PlatformBitmap(scenes.first().image)
        runMethodA(baseDetector, warmBmp)
        runMethodB(baseDetector, warmBmp)
        runMethodC(baseDetector, warmBmp)
        runMethodD(baseDetector, warmBmp)
        runMethodE(baseDetector, warmBmp)

        val totalsErr = DoubleArray(methodNames.size)
        val totalsMax = DoubleArray(methodNames.size)
        val totalsIoU = DoubleArray(methodNames.size)
        val totalsMs = LongArray(methodNames.size)
        val totalsPts = IntArray(methodNames.size)

        val sb = StringBuilder()
        sb.appendLine("=================================================================================================================================")
        sb.appendLine("CURVED BOUNDARY DETECTION BENCHMARK (6 scenes, 900x1200)")
        sb.appendLine("Metrics per cell: meanEdgeErr(px) / maxEdgeErr(px) / IoU / time(ms)")
        sb.appendLine("=================================================================================================================================")

        for (scene in scenes) {
            val bmp = PlatformBitmap(scene.image)
            val results = listOf(
                runMethodA(baseDetector, bmp),
                runMethodB(baseDetector, bmp),
                runMethodC(baseDetector, bmp),
                runMethodD(baseDetector, bmp),
                runMethodE(baseDetector, bmp)
            )
            val metrics = results.map { res ->
                evaluatePolygon(res.polygon, scene.gtPolygon, scene.image.width, scene.image.height, res.elapsedMs, res.controlPoints)
            }

            sb.appendLine("\nScene: ${scene.id} (${scene.title})")
            sb.appendLine("---------------------------------------------------------------------------------------------------------------------------------")
            for (i in methodNames.indices) {
                val m = metrics[i]
                totalsErr[i] += m.meanBoundaryErrPx
                totalsMax[i] += m.maxBoundaryErrPx
                totalsIoU[i] += m.iou
                totalsMs[i] += m.elapsedMs
                totalsPts[i] += m.controlPoints
                sb.appendLine(
                    String.format(
                        "  %-22s | meanErr=%5.2fpx | maxErr=%6.1fpx | IoU=%.4f | %4dms | ctrlPts=%2d",
                        methodNames[i], m.meanBoundaryErrPx, m.maxBoundaryErrPx, m.iou, m.elapsedMs, m.controlPoints
                    )
                )
            }

            renderComparisonOverlay(scene, results, metrics, File(outDir, "${scene.id}.png"))
        }

        val n = scenes.size
        sb.appendLine("\n=================================================================================================================================")
        sb.appendLine("SUMMARY AVERAGE ACROSS $n SCENES")
        sb.appendLine("---------------------------------------------------------------------------------------------------------------------------------")
        sb.appendLine(
            String.format(
                "  %-22s | %-13s | %-13s | %-8s | %-7s | %-8s",
                "Method", "Avg MeanErr", "Avg MaxErr", "Avg IoU", "Avg ms", "Avg Pts"
            )
        )
        sb.appendLine("---------------------------------------------------------------------------------------------------------------------------------")
        for (i in methodNames.indices) {
            sb.appendLine(
                String.format(
                    "  %-22s | %10.2f px | %10.1f px |   %.4f | %4d ms | %5.1f",
                    methodNames[i],
                    totalsErr[i] / n,
                    totalsMax[i] / n,
                    totalsIoU[i] / n,
                    totalsMs[i] / n,
                    totalsPts[i].toDouble() / n
                )
            )
        }
        sb.appendLine("=================================================================================================================================")

        val report = sb.toString()
        println(report)
        File(outDir, "curved_benchmark_report.txt").writeText(report)
    }

    @Test
    fun generateSideBySideProcessedComparison() {
        val outDir = File("build/outputs/curved-bounds-benchmark").apply { mkdirs() }
        renderSideBySideForScene(sceneCurledReceipt(), "Оригінал (зігнутий чек)", File(outDir, "comparison_A_vs_B_vs_D.png"))
        renderSideBySideForScene(sceneFoldedCornerSheet(), "Оригінал (загнутий кут)", File(outDir, "comparison_folded_corner.png"))
    }

    @Test
    fun evaluateOnGeneratedPdfDataset() {
        val datasetDir = File("/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/eced7e0c-510a-4225-aa2f-d8c4c848939b/scratch/sample_dataset")
        if (!datasetDir.exists()) return

        val outDir = File("/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/eced7e0c-510a-4225-aa2f-d8c4c848939b/dataset_preview").apply { mkdirs() }
        val baseDetector = DocumentBoundsDetector()

        val sampleIds = listOf(
            "sample_contract_p001_v01" to "flat | light_desk",
            "sample_contract_p001_v03" to "book_arch | light_desk",
            "sample_contract_p001_v04" to "curled_receipt | dark_desk",
            "sample_contract_p001_v05" to "wavy_s_curve | wood_desk"
        )

        val panels = mutableListOf<BufferedImage>()
        val summary = StringBuilder()
        summary.appendLine("=== REAL PDF DATASET EVALUATION (GT vs A vs B vs D) ===")

        for ((id, label) in sampleIds) {
            val imgFile = File(datasetDir, "images/$id.jpg")
            val annFile = File(datasetDir, "annotations/$id.json")
            val img = ImageIO.read(imgFile)
            val gtPoly = parseContourPolygonFromJson(annFile.readText())

            val bmp = PlatformBitmap(img)
            val resA = runMethodA(baseDetector, bmp)
            val resB = runMethodB(baseDetector, bmp)
            val resD = runMethodD(baseDetector, bmp)

            val mA = evaluatePolygon(resA.polygon, gtPoly, img.width, img.height, resA.elapsedMs, resA.controlPoints)
            val mB = evaluatePolygon(resB.polygon, gtPoly, img.width, img.height, resB.elapsedMs, resB.controlPoints)
            val mD = evaluatePolygon(resD.polygon, gtPoly, img.width, img.height, resD.elapsedMs, resD.controlPoints)

            summary.appendLine(
                String.format(
                    "%-26s | A: %5.1fpx IoU=%.3f | B: %5.1fpx IoU=%.3f | D: %5.1fpx IoU=%.3f",
                    label, mA.meanBoundaryErrPx, mA.iou, mB.meanBoundaryErrPx, mB.iou, mD.meanBoundaryErrPx, mD.iou
                )
            )

            val overlay = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
            val g = overlay.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.drawImage(img, 0, 0, null)

                // GT: dashed green
                g.color = Color(0, 235, 95)
                g.stroke = BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(14f, 10f), 0f)
                drawPoly(g, gtPoly)

                // A (Baseline Quad): red
                g.color = Color(245, 60, 60)
                g.stroke = BasicStroke(4f)
                drawPoly(g, resA.polygon)

                // B (NormalGrad + Bezier): bright orange/gold
                g.color = Color(255, 185, 30)
                g.stroke = BasicStroke(4f)
                drawPoly(g, resB.polygon)

                // D (HybridDP + Bezier): cyan
                g.color = Color(0, 215, 245)
                g.stroke = BasicStroke(3.5f)
                drawPoly(g, resD.polygon)

                // Header legend
                g.color = Color(14, 16, 20, 215)
                g.fillRect(0, 0, img.width, 118)
                g.font = Font(Font.MONOSPACED, Font.BOLD, 22)
                g.color = Color.WHITE
                g.drawString(label, 16, 30)
                g.color = Color(255, 90, 90)
                g.drawString(String.format("A (Quad):   err=%4.1fpx  IoU=%.3f", mA.meanBoundaryErrPx, mA.iou), 16, 62)
                g.color = Color(255, 195, 55)
                g.drawString(String.format("B (GradBz): err=%4.1fpx  IoU=%.3f", mB.meanBoundaryErrPx, mB.iou), 16, 88)
                g.color = Color(40, 225, 250)
                g.drawString(String.format("D (HybDP):  err=%4.1fpx  IoU=%.3f", mD.meanBoundaryErrPx, mD.iou), 16, 112)
            } finally {
                g.dispose()
            }

            ImageIO.write(overlay, "png", File(outDir, "${id}_AB_overlay.png"))
            panels.add(overlay)
        }

        // Stitch 2x2 grid collage for easy visual inspection
        val pw = 600
        val ph = 800
        val gap = 16
        val grid = BufferedImage(pw * 2 + gap * 3, ph * 2 + gap * 3, BufferedImage.TYPE_INT_RGB)
        val gg = grid.createGraphics()
        try {
            gg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            gg.color = Color(20, 22, 26)
            gg.fillRect(0, 0, grid.width, grid.height)
            panels.forEachIndexed { idx, p ->
                val col = idx % 2
                val row = idx / 2
                gg.drawImage(p, gap + col * (pw + gap), gap + row * (ph + gap), pw, ph, null)
            }
        } finally {
            gg.dispose()
        }
        ImageIO.write(grid, "png", File(outDir, "pdf_dataset_AB_overlay_grid.png"))
        println(summary.toString())
        File(outDir, "pdf_dataset_eval.txt").writeText(summary.toString())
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

    private fun renderSideBySideForScene(scene: CurvedScene, inputLabel: String, outFile: File) {
        val baseDetector = DocumentBoundsDetector()
        val perspective = com.docscanlite.imageprocessing.transform.PerspectiveTransform()
        val bmp = PlatformBitmap(scene.image)

        // --- A: Baseline 4-corner quad + planar homography ---
        val tA = System.nanoTime()
        val cornersA = baseDetector.detectBounds(bmp)
        val processedA = (perspective.transform(bmp, cornersA)?.bufferedImage) ?: scene.image
        val msA = (System.nanoTime() - tA) / 1_000_000L

        // --- B: NormalGrad + Cubic Bezier + Coons Patch Dewarp ---
        val tB = System.nanoTime()
        val wbB = buildWorkBuffer(bmp)
        val cornersBScaled = cornersA.map { Point2f(it.x * wbB.scale, it.y * wbB.scale) }
        val edgesB = (0 until 4).map { side ->
            val a = cornersBScaled[side]
            val b = cornersBScaled[(side + 1) % 4]
            val samples = medianSmoothOffsets(sampleNormalGradientPoints(a, b, wbB, numSlices = 28, bandRatio = 0.16))
            val bez = fitCubicBezier(a, b, samples)
            CubicBezier(
                Point2f(bez.p0.x / wbB.scale, bez.p0.y / wbB.scale),
                Point2f(bez.p1.x / wbB.scale, bez.p1.y / wbB.scale),
                Point2f(bez.p2.x / wbB.scale, bez.p2.y / wbB.scale),
                Point2f(bez.p3.x / wbB.scale, bez.p3.y / wbB.scale)
            )
        }
        val processedB = dewarpCoonsPatch(scene.image, edgesB, outW = 600, outH = 880)
        val msB = (System.nanoTime() - tB) / 1_000_000L

        // --- D: Hybrid DP (Viterbi) + Cubic Bezier + Coons Patch Dewarp ---
        val tD = System.nanoTime()
        val wbD = buildWorkBuffer(bmp)
        val contourD = traceOrderedMaskBoundary(wbD.paperMask, wbD.w, wbD.h)
        val cornersD = findCornerIndicesOnContour(contourD).map { contourD[it] }
        val edgesD = (0 until 4).map { side ->
            val a = cornersD[side]
            val b = cornersD[(side + 1) % 4]
            val path = solveDynamicProgrammingEdge(a, b, wbD, numSlices = 32, bandRatio = 0.20)
            val bez = fitCubicBezierToChain(path)
            CubicBezier(
                Point2f(bez.p0.x / wbD.scale, bez.p0.y / wbD.scale),
                Point2f(bez.p1.x / wbD.scale, bez.p1.y / wbD.scale),
                Point2f(bez.p2.x / wbD.scale, bez.p2.y / wbD.scale),
                Point2f(bez.p3.x / wbD.scale, bez.p3.y / wbD.scale)
            )
        }
        val processedD = dewarpCoonsPatch(scene.image, edgesD, outW = 600, outH = 880)
        val msD = (System.nanoTime() - tD) / 1_000_000L

        // Compose 4-column side-by-side visual comparison (Input | A | B | D)
        val panelW = 460
        val panelH = 660
        val headerH = 74
        val gap = 16
        val totalW = gap + 4 * (panelW + gap)
        val totalH = headerH + panelH + gap * 2

        val canvas = BufferedImage(totalW, totalH, BufferedImage.TYPE_INT_RGB)
        val g = canvas.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.color = Color(20, 22, 26)
            g.fillRect(0, 0, totalW, totalH)

            val panels = listOf(
                Triple(inputLabel, Color.WHITE, scene.image),
                Triple("A. Baseline Quad (${msA}ms)", Color(255, 100, 100), processedA),
                Triple("B. NormalGrad+Bezier (${msB}ms)", Color(255, 190, 70), processedB),
                Triple("D. HybridDP+Bezier (${msD}ms)", Color(50, 220, 240), processedD)
            )

            g.font = Font(Font.SANS_SERIF, Font.BOLD, 20)
            panels.forEachIndexed { idx, (label, color, img) ->
                val x0 = gap + idx * (panelW + gap)
                g.color = color
                g.drawString(label, x0 + 6, 46)

                val scale = min(panelW.toDouble() / img.width, panelH.toDouble() / img.height)
                val dw = (img.width * scale).roundToInt()
                val dh = (img.height * scale).roundToInt()
                val dx = x0 + (panelW - dw) / 2
                val dy = headerH + (panelH - dh) / 2

                g.color = Color(34, 38, 46)
                g.fillRect(x0, headerH, panelW, panelH)
                g.drawImage(img, dx, dy, dw, dh, null)
                g.color = color
                g.stroke = BasicStroke(2f)
                g.drawRect(x0, headerH, panelW, panelH)
            }
        } finally {
            g.dispose()
        }

        ImageIO.write(canvas, "png", outFile)
    }

    /**
     * Bilinear Coons Patch dewarping from 4 clockwise CubicBezier edges (Top, Right, Bottom, Left).
     */
    private fun dewarpCoonsPatch(
        src: BufferedImage,
        clockwiseEdges: List<CubicBezier>,
        outW: Int,
        outH: Int
    ): BufferedImage {
        val top = clockwiseEdges[0]       // TL -> TR
        val right = clockwiseEdges[1]     // TR -> BR
        val botCW = clockwiseEdges[2]     // BR -> BL
        val leftCW = clockwiseEdges[3]    // BL -> TL

        val bottom = CubicBezier(botCW.p3, botCW.p2, botCW.p1, botCW.p0) // BL -> BR
        val left = CubicBezier(leftCW.p3, leftCW.p2, leftCW.p1, leftCW.p0) // TL -> BL

        val tl = top.p0
        val tr = top.p3
        val bl = bottom.p0
        val br = bottom.p3

        val sw = src.width
        val sh = src.height
        val out = BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB)

        // Pre-evaluate 1D boundary tables for O(1) lookup per pixel
        val topPts = Array(outW) { x -> top.eval(x.toFloat() / (outW - 1)) }
        val botPts = Array(outW) { x -> bottom.eval(x.toFloat() / (outW - 1)) }
        val leftPts = Array(outH) { y -> left.eval(y.toFloat() / (outH - 1)) }
        val rightPts = Array(outH) { y -> right.eval(y.toFloat() / (outH - 1)) }

        for (y in 0 until outH) {
            val v = y.toFloat() / (outH - 1)
            val omv = 1f - v
            val lv = leftPts[y]
            val rv = rightPts[y]
            for (x in 0 until outW) {
                val u = x.toFloat() / (outW - 1)
                val omu = 1f - u
                val tu = topPts[x]
                val bu = botPts[x]

                val sx = omv * tu.x + v * bu.x + omu * lv.x + u * rv.x -
                    (omu * omv * tl.x + u * omv * tr.x + omu * v * bl.x + u * v * br.x)
                val sy = omv * tu.y + v * bu.y + omu * lv.y + u * rv.y -
                    (omu * omv * tl.y + u * omv * tr.y + omu * v * bl.y + u * v * br.y)

                out.setRGB(x, y, sampleBilinear(src, sx, sy, sw, sh))
            }
        }
        return out
    }

    private fun sampleBilinear(img: BufferedImage, x: Float, y: Float, w: Int, h: Int): Int {
        val ix = x.toInt().coerceIn(0, w - 2)
        val iy = y.toInt().coerceIn(0, h - 2)
        val fx = (x - ix).coerceIn(0f, 1f)
        val fy = (y - iy).coerceIn(0f, 1f)
        val c00 = img.getRGB(ix, iy)
        val c10 = img.getRGB(ix + 1, iy)
        val c01 = img.getRGB(ix, iy + 1)
        val c11 = img.getRGB(ix + 1, iy + 1)

        fun lerpChannel(shift: Int): Int {
            val v00 = (c00 ushr shift) and 0xFF
            val v10 = (c10 ushr shift) and 0xFF
            val v01 = (c01 ushr shift) and 0xFF
            val v11 = (c11 ushr shift) and 0xFF
            val top = v00 + (v10 - v00) * fx
            val bot = v01 + (v11 - v01) * fx
            return (top + (bot - top) * fy).roundToInt().coerceIn(0, 255)
        }
        val r = lerpChannel(16)
        val g = lerpChannel(8)
        val b = lerpChannel(0)
        return (r shl 16) or (g shl 8) or b
    }

    // ------------------------------------------------------------------ Shared low-res preprocessing helper

    private class WorkBuffer(
        val w: Int,
        val h: Int,
        val scale: Float,
        val gx: FloatArray,
        val gy: FloatArray,
        val mag: FloatArray,
        val paperMask: BooleanArray,
        val maskBoundary: BooleanArray
    )

    private fun buildWorkBuffer(bitmap: PlatformBitmap, workDim: Int = 512): WorkBuffer {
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
            val sat = IntArray(w * h)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                gray[i] = (77 * r + 150 * g + 29 * b) ushr 8
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                sat[i] = if (mx > 0) (mx - mn) * 255 / mx else 0
            }

            // Illumination normalization
            val norm = normalizeIllumination(gray, w, h)

            // Separable 5-tap blur + Sobel
            val blurred = blur5(norm, w, h)
            val gx = FloatArray(w * h)
            val gy = FloatArray(w * h)
            val mag = FloatArray(w * h)
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val i = row + x
                    val dx = -blurred[i - w - 1] + blurred[i - w + 1] -
                        2 * blurred[i - 1] + 2 * blurred[i + 1] -
                        blurred[i + w - 1] + blurred[i + w + 1]
                    val dy = -blurred[i - w - 1] - 2 * blurred[i - w] - blurred[i - w + 1] +
                        blurred[i + w - 1] + 2 * blurred[i + w] + blurred[i + w + 1]
                    gx[i] = dx.toFloat()
                    gy[i] = dy.toFloat()
                    mag[i] = sqrt((dx * dx + dy * dy).toFloat())
                }
            }

            // Otsu + saturation paper mask + closing(r=4) + largest component
            val thrNorm = otsu(norm)
            val rawMask = BooleanArray(w * h) { norm[it] > thrNorm && sat[it] <= 120 }
            var cleaned = dilateRect(erodeRect(rawMask, w, h, 1), w, h, 1)
            cleaned = erodeRect(dilateRect(cleaned, w, h, 4), w, h, 4)
            val largestComp = largestComponent(cleaned, w, h) ?: cleaned

            // 1px morphological gradient of paper mask (outer silhouette)
            val dilated1 = dilateRect(largestComp, w, h, 1)
            val eroded1 = erodeRect(largestComp, w, h, 1)
            val boundary = BooleanArray(w * h) { dilated1[it] && !eroded1[it] }

            return WorkBuffer(w, h, scale, gx, gy, mag, largestComp, boundary)
        } finally {
            if (work !== bitmap) work.recycle()
        }
    }

    // ------------------------------------------------------------------ Method A: Baseline (Current 4-corner straight quad)

    private fun runMethodA(detector: DocumentBoundsDetector, bitmap: PlatformBitmap): MethodResult {
        val t0 = System.nanoTime()
        val corners = detector.detectBounds(bitmap)
        val poly = sampleStraightQuad(corners, stepsPerSide = 30)
        val ms = (System.nanoTime() - t0) / 1_000_000L
        return MethodResult("A_Baseline_Quad", poly, controlPoints = 4, elapsedMs = ms)
    }

    // ------------------------------------------------------------------ Method B: Normal-strip Gradient Maxima + Cubic Bezier

    private fun runMethodB(detector: DocumentBoundsDetector, bitmap: PlatformBitmap): MethodResult {
        val t0 = System.nanoTime()
        val cornersOrig = detector.detectBounds(bitmap)
        val wb = buildWorkBuffer(bitmap)
        val corners = cornersOrig.map { Point2f(it.x * wb.scale, it.y * wb.scale) }

        val poly = ArrayList<Point2f>(120)
        for (side in 0 until 4) {
            val a = corners[side]
            val b = corners[(side + 1) % 4]
            val samples = sampleNormalGradientPoints(a, b, wb, numSlices = 28, bandRatio = 0.16)
            val smoothed = medianSmoothOffsets(samples)
            val bezier = fitCubicBezier(a, b, smoothed)
            poly.addAll(bezier.sample(30).map { Point2f(it.x / wb.scale, it.y / wb.scale) })
        }
        val ms = (System.nanoTime() - t0) / 1_000_000L
        return MethodResult("B_NormalGrad_Bezier", poly, controlPoints = 12, elapsedMs = ms)
    }

    private fun sampleNormalGradientPoints(
        a: Point2f,
        b: Point2f,
        wb: WorkBuffer,
        numSlices: Int,
        bandRatio: Double
    ): List<Pair<Float, Point2f>> {
        val len = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
        if (len < 16.0) return emptyList()
        val ux = (b.x - a.x) / len
        val uy = (b.y - a.y) / len
        val nx = -uy
        val ny = ux
        val band = max(8.0, len * bandRatio).toInt()

        val result = ArrayList<Pair<Float, Point2f>>(numSlices)
        for (k in 1 until numSlices) {
            val t = k.toFloat() / numSlices.toFloat()
            val bx = a.x + (b.x - a.x) * t
            val by = a.y + (b.y - a.y) * t
            var bestScore = -1.0
            var bestPt = Point2f(bx, by)
            for (d in -band..band step 2) {
                val qx = (bx + nx * d).roundToInt()
                val qy = (by + ny * d).roundToInt()
                if (qx in 1 until wb.w - 1 && qy in 1 until wb.h - 1) {
                    val idx = qy * wb.w + qx
                    val gAlign = abs(wb.gx[idx].toDouble() * nx + wb.gy[idx].toDouble() * ny)
                    // Small preference for staying close to chord when gradients tie
                    val score = gAlign * (1.0 - 0.15 * abs(d) / band.toDouble())
                    if (score > bestScore) {
                        bestScore = score
                        bestPt = Point2f(qx.toFloat(), qy.toFloat())
                    }
                }
            }
            if (bestScore > 15.0) {
                result.add(t to bestPt)
            }
        }
        return result
    }

    private fun medianSmoothOffsets(samples: List<Pair<Float, Point2f>>): List<Pair<Float, Point2f>> {
        if (samples.size < 5) return samples
        val out = ArrayList<Pair<Float, Point2f>>(samples.size)
        for (i in samples.indices) {
            val lo = max(0, i - 2)
            val hi = min(samples.size - 1, i + 2)
            val xs = (lo..hi).map { samples[it].second.x }.sorted()
            val ys = (lo..hi).map { samples[it].second.y }.sorted()
            val mid = xs.size / 2
            out.add(samples[i].first to Point2f(xs[mid], ys[mid]))
        }
        return out
    }

    // ------------------------------------------------------------------ Method C: Paper-Mask Contour + 4-Edge Split + Cubic Bezier

    private fun runMethodC(detector: DocumentBoundsDetector, bitmap: PlatformBitmap): MethodResult {
        val t0 = System.nanoTime()
        val wb = buildWorkBuffer(bitmap)
        val contour = traceOrderedMaskBoundary(wb.paperMask, wb.w, wb.h)
        if (contour.size < 20) {
            val fallback = sampleStraightQuad(detector.detectBounds(bitmap), 30)
            return MethodResult("C_MaskContour_Bezier", fallback, 12, (System.nanoTime() - t0) / 1_000_000L)
        }

        // Locate 4 extreme corners directly on the ordered silhouette contour
        val cornerIndices = findCornerIndicesOnContour(contour)
        val poly = ArrayList<Point2f>(120)
        for (side in 0 until 4) {
            val startIdx = cornerIndices[side]
            val endIdx = cornerIndices[(side + 1) % 4]
            val chain = extractContourArc(contour, startIdx, endIdx)
            if (chain.size >= 4) {
                val bezier = fitCubicBezierToChain(chain)
                poly.addAll(bezier.sample(30).map { Point2f(it.x / wb.scale, it.y / wb.scale) })
            }
        }
        val ms = (System.nanoTime() - t0) / 1_000_000L
        return MethodResult("C_MaskContour_Bezier", poly, controlPoints = 12, elapsedMs = ms)
    }

    // ------------------------------------------------------------------ Method D: Hybrid DP (Viterbi) on Gradient + Mask Strip + Cubic Bezier

    private fun runMethodD(detector: DocumentBoundsDetector, bitmap: PlatformBitmap): MethodResult {
        val t0 = System.nanoTime()
        val wb = buildWorkBuffer(bitmap)
        val contour = traceOrderedMaskBoundary(wb.paperMask, wb.w, wb.h)

        // Initialize corners from mask silhouette (more accurate than straight-line corners on curved pages!)
        val corners = if (contour.size >= 20) {
            findCornerIndicesOnContour(contour).map { contour[it] }
        } else {
            detector.detectBounds(bitmap).map { Point2f(it.x * wb.scale, it.y * wb.scale) }
        }

        val poly = ArrayList<Point2f>(120)
        for (side in 0 until 4) {
            val a = corners[side]
            val b = corners[(side + 1) % 4]
            val dpPath = solveDynamicProgrammingEdge(a, b, wb, numSlices = 32, bandRatio = 0.20)
            val bezier = fitCubicBezierToChain(dpPath)
            poly.addAll(bezier.sample(30).map { Point2f(it.x / wb.scale, it.y / wb.scale) })
        }
        val ms = (System.nanoTime() - t0) / 1_000_000L
        return MethodResult("D_HybridDP_Bezier", poly, controlPoints = 12, elapsedMs = ms)
    }

    /**
     * Viterbi / Dynamic Programming globally optimal edge path from corner [a] to [b]
     * combining aligned gradient strength AND paper-mask silhouette boundary with quadratic smoothness.
     */
    private fun solveDynamicProgrammingEdge(
        a: Point2f,
        b: Point2f,
        wb: WorkBuffer,
        numSlices: Int,
        bandRatio: Double
    ): List<Point2f> {
        val len = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
        if (len < 16.0) return listOf(a, b)
        val ux = (b.x - a.x) / len
        val uy = (b.y - a.y) / len
        val nx = -uy
        val ny = ux
        val band = max(10.0, len * bandRatio).toInt()
        val stepD = 2
        val numOffsets = (2 * band) / stepD + 1
        val centerIdx = numOffsets / 2

        val dp = Array(numSlices + 1) { DoubleArray(numOffsets) { 1e12 } }
        val prev = Array(numSlices + 1) { IntArray(numOffsets) { centerIdx } }

        // Anchor endpoints strictly at corners a (slice 0) and b (slice numSlices)
        dp[0][centerIdx] = 0.0

        val maxJump = 4 // max offset step change per slice
        val smoothWeight = 4.5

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
                val nodeCost = if (qx in 1 until wb.w - 1 && qy in 1 until wb.h - 1) {
                    val idx = qy * wb.w + qx
                    val gAlign = abs(wb.gx[idx].toDouble() * nx + wb.gy[idx].toDouble() * ny)
                    val gradReward = min(220.0, gAlign) * 0.65
                    val maskReward = if (wb.maskBoundary[idx]) 160.0 else 0.0
                    -(gradReward + maskReward)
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

        // Backtrack optimal path from slice numSlices down to 0
        val path = ArrayList<Point2f>(numSlices + 1)
        val chosen = IntArray(numSlices + 1)
        chosen[numSlices] = centerIdx
        for (s in numSlices downTo 1) {
            chosen[s - 1] = prev[s][chosen[s]]
        }
        for (s in 0..numSlices) {
            val t = s.toDouble() / numSlices.toDouble()
            val d = -band + chosen[s] * stepD
            path.add(Point2f((a.x + (b.x - a.x) * t + nx * d).toFloat(), (a.y + (b.y - a.y) * t + ny * d).toFloat()))
        }
        return path
    }

    // ------------------------------------------------------------------ Method E: Adaptive Multi-Point Polyline (Douglas-Peucker)

    private fun runMethodE(detector: DocumentBoundsDetector, bitmap: PlatformBitmap): MethodResult {
        val t0 = System.nanoTime()
        val wb = buildWorkBuffer(bitmap)
        val contour = traceOrderedMaskBoundary(wb.paperMask, wb.w, wb.h)
        if (contour.size < 20) {
            val fallback = sampleStraightQuad(detector.detectBounds(bitmap), 30)
            return MethodResult("E_Adaptive_Polyline", fallback, 4, (System.nanoTime() - t0) / 1_000_000L)
        }
        val perim = polylinePerimeter(contour)
        val simplified = simplifyClosedDP(contour, perim * 0.0045)
        val scaledPoly = simplified.map { Point2f(it.x / wb.scale, it.y / wb.scale) }
        val dense = resampleClosedPolygon(scaledPoly, totalPoints = 120)
        val ms = (System.nanoTime() - t0) / 1_000_000L
        return MethodResult("E_Adaptive_Polyline", dense, controlPoints = simplified.size, elapsedMs = ms)
    }

    // ------------------------------------------------------------------ Cubic Bezier Least Squares Fitting

    /**
     * Exact least-squares Cubic Bezier fit for interior control points P1, P2 with fixed endpoints P0=a, P3=b.
     * Solves a 2x2 linear system independently for X and Y in O(N) time.
     */
    private fun fitCubicBezier(a: Point2f, b: Point2f, samples: List<Pair<Float, Point2f>>): CubicBezier {
        if (samples.size < 4) {
            return CubicBezier(
                a,
                Point2f(a.x + (b.x - a.x) / 3f, a.y + (b.y - a.y) / 3f),
                Point2f(a.x + 2f * (b.x - a.x) / 3f, a.y + 2f * (b.y - a.y) / 3f),
                b
            )
        }
        var a11 = 0.0
        var a12 = 0.0
        var a22 = 0.0
        var bx1 = 0.0
        var bx2 = 0.0
        var by1 = 0.0
        var by2 = 0.0

        for ((tf, pt) in samples) {
            val t = tf.toDouble()
            val u = 1.0 - t
            val b0 = u * u * u
            val b1 = 3.0 * u * u * t
            val b2 = 3.0 * u * t * t
            val b3 = t * t * t
            val rx = pt.x - b0 * a.x - b3 * b.x
            val ry = pt.y - b0 * a.y - b3 * b.y
            a11 += b1 * b1
            a12 += b1 * b2
            a22 += b2 * b2
            bx1 += b1 * rx
            bx2 += b2 * rx
            by1 += b1 * ry
            by2 += b2 * ry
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
        val p1x = ((a22 * bx1 - a12 * bx2) / det).toFloat()
        val p2x = ((a11 * bx2 - a12 * bx1) / det).toFloat()
        val p1y = ((a22 * by1 - a12 * by2) / det).toFloat()
        val p2y = ((a11 * by2 - a12 * by1) / det).toFloat()
        return CubicBezier(a, Point2f(p1x, p1y), Point2f(p2x, p2y), b)
    }

    private fun fitCubicBezierToChain(chain: List<Point2f>): CubicBezier {
        if (chain.size < 4) return fitCubicBezier(chain.first(), chain.last(), emptyList())
        // Chord-length parameterization
        val cumLen = DoubleArray(chain.size)
        for (i in 1 until chain.size) {
            cumLen[i] = cumLen[i - 1] + hypot((chain[i].x - chain[i - 1].x).toDouble(), (chain[i].y - chain[i - 1].y).toDouble())
        }
        val total = cumLen.last().coerceAtLeast(1.0)
        val samples = (1 until chain.size - 1).map { i ->
            (cumLen[i] / total).toFloat() to chain[i]
        }
        return fitCubicBezier(chain.first(), chain.last(), samples)
    }

    // ------------------------------------------------------------------ Contour tracing & geometry helpers

    /** Moore-neighbor boundary tracing of a filled binary mask (guaranteed closed clockwise silhouette). */
    private fun traceOrderedMaskBoundary(mask: BooleanArray, w: Int, h: Int): List<Point2f> {
        var startX = -1
        var startY = -1
        outer@ for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                if (mask[row + x]) {
                    startX = x
                    startY = y
                    break@outer
                }
            }
        }
        if (startX == -1) return emptyList()

        // 8-neighbors clockwise starting from West: W, NW, N, NE, E, SE, S, SW
        val dx = intArrayOf(-1, -1, 0, 1, 1, 1, 0, -1)
        val dy = intArrayOf(0, -1, -1, -1, 0, 1, 1, 1)

        val contour = ArrayList<Point2f>(2000)
        var cx = startX
        var cy = startY
        var backDir = 0 // came from West (since we scanned left-to-right, top-to-bottom)
        val maxSteps = w * h

        for (step in 0 until maxSteps) {
            contour.add(Point2f(cx.toFloat(), cy.toFloat()))
            var found = false
            for (k in 1..8) {
                val dir = (backDir + k) % 8
                val nx = cx + dx[dir]
                val ny = cy + dy[dir]
                if (nx in 0 until w && ny in 0 until h && mask[ny * w + nx]) {
                    cx = nx
                    cy = ny
                    backDir = (dir + 4) % 8
                    found = true
                    break
                }
            }
            if (!found || (cx == startX && cy == startY && step > 4)) break
        }
        return contour
    }

    /** Finds the 4 corner indices (TL, TR, BR, BL in clockwise order) on an ordered contour. */
    private fun findCornerIndicesOnContour(contour: List<Point2f>): List<Int> {
        var tl = 0
        var tr = 0
        var br = 0
        var bl = 0
        var minSum = Float.MAX_VALUE
        var maxSum = -Float.MAX_VALUE
        var minDiff = Float.MAX_VALUE
        var maxDiff = -Float.MAX_VALUE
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

    private fun extractContourArc(contour: List<Point2f>, startIdx: Int, endIdx: Int): List<Point2f> {
        val n = contour.size
        val out = ArrayList<Point2f>()
        var idx = startIdx
        var guard = 0
        while (idx != endIdx && guard < n) {
            out.add(contour[idx])
            idx = (idx + 1) % n
            guard++
        }
        out.add(contour[endIdx])
        return out
    }

    private fun simplifyClosedDP(points: List<Point2f>, epsilon: Double): List<Point2f> {
        val n = points.size
        if (n < 5) return points
        var far = 0
        var best = -1.0
        for (i in 1 until n) {
            val d = hypot((points[i].x - points[0].x).toDouble(), (points[i].y - points[0].y).toDouble())
            if (d > best) { best = d; far = i }
        }
        val a = dpSimplify(extractContourArc(points, 0, far), epsilon)
        val b = dpSimplify(extractContourArc(points, far, 0), epsilon)
        return a.dropLast(1) + b.dropLast(1)
    }

    private fun dpSimplify(pts: List<Point2f>, eps: Double): List<Point2f> {
        if (pts.size < 3) return pts
        val keep = BooleanArray(pts.size)
        keep[0] = true
        keep[pts.lastIndex] = true
        fun rec(lo: Int, hi: Int) {
            if (hi <= lo + 1) return
            var maxD = -1.0
            var idx = -1
            val ax = pts[lo].x.toDouble()
            val ay = pts[lo].y.toDouble()
            val bx = pts[hi].x.toDouble()
            val by = pts[hi].y.toDouble()
            val len = hypot(bx - ax, by - ay).coerceAtLeast(1e-9)
            for (i in lo + 1 until hi) {
                val d = abs((bx - ax) * (ay - pts[i].y) - (ax - pts[i].x) * (by - ay)) / len
                if (d > maxD) { maxD = d; idx = i }
            }
            if (maxD > eps && idx > 0) {
                keep[idx] = true
                rec(lo, idx)
                rec(idx, hi)
            }
        }
        rec(0, pts.lastIndex)
        return pts.indices.filter { keep[it] }.map { pts[it] }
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

    private fun resampleClosedPolygon(poly: List<Point2f>, totalPoints: Int): List<Point2f> {
        if (poly.size < 3) return poly
        val perim = polylinePerimeter(poly).coerceAtLeast(1.0)
        val step = perim / totalPoints
        val out = ArrayList<Point2f>(totalPoints)
        var acc = 0.0
        var nextTarget = 0.0
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            val segLen = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
            while (nextTarget <= acc + segLen && out.size < totalPoints) {
                val t = if (segLen > 1e-6) ((nextTarget - acc) / segLen).toFloat() else 0f
                out.add(Point2f(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
                nextTarget += step
            }
            acc += segLen
        }
        return out
    }

    private fun polylinePerimeter(pts: List<Point2f>): Double {
        var sum = 0.0
        for (i in pts.indices) {
            val j = (i + 1) % pts.size
            sum += hypot((pts[j].x - pts[i].x).toDouble(), (pts[j].y - pts[i].y).toDouble())
        }
        return sum
    }

    // ------------------------------------------------------------------ Evaluation & Visualization

    private fun evaluatePolygon(
        pred: List<Point2f>,
        gt: List<Point2f>,
        w: Int,
        h: Int,
        elapsedMs: Long,
        controlPoints: Int
    ): EvalMetrics {
        // Symmetric Chamfer-like boundary error (mean & max distance from GT boundary to pred boundary and vice versa)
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
        val meanErr = (m1 + m2) / 2.0
        val maxErr = max(x1, x2)

        // Exact polygon IoU via rasterized mask (step=2)
        val iou = polygonIoU(pred, gt, w, h)
        return EvalMetrics(meanErr, maxErr, iou, elapsedMs, controlPoints)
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

    private fun renderComparisonOverlay(
        scene: CurvedScene,
        results: List<MethodResult>,
        metrics: List<EvalMetrics>,
        outFile: File
    ) {
        val copy = BufferedImage(scene.image.width, scene.image.height, BufferedImage.TYPE_INT_RGB)
        val g = copy.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.drawImage(scene.image, 0, 0, null)

            // Ground Truth: thick dashed green
            g.color = Color(0, 235, 95)
            g.stroke = BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(12f, 8f), 0f)
            drawPoly(g, scene.gtPolygon)

            // A (Baseline straight quad): red
            g.color = Color(240, 65, 65)
            g.stroke = BasicStroke(3f)
            drawPoly(g, results[0].polygon)

            // B (NormalGrad+Bezier): orange
            g.color = Color(255, 170, 40)
            g.stroke = BasicStroke(2.5f)
            drawPoly(g, results[1].polygon)

            // D (HybridDP+Bezier): bright cyan
            g.color = Color(0, 210, 240)
            g.stroke = BasicStroke(3.5f)
            drawPoly(g, results[3].polygon)

            // Legend header
            g.color = Color(0, 0, 0, 200)
            g.fillRect(0, 0, copy.width, 98)
            g.font = Font(Font.MONOSPACED, Font.BOLD, 16)
            g.color = Color.WHITE
            g.drawString(scene.title, 14, 24)

            g.color = Color(240, 85, 85)
            g.drawString(String.format("A BaseQuad: %.1fpx IoU=%.3f (%dms)", metrics[0].meanBoundaryErrPx, metrics[0].iou, metrics[0].elapsedMs), 14, 48)
            g.color = Color(255, 180, 60)
            g.drawString(String.format("B GradBez:  %.1fpx IoU=%.3f (%dms)", metrics[1].meanBoundaryErrPx, metrics[1].iou, metrics[1].elapsedMs), 460, 48)
            g.color = Color(0, 225, 250)
            g.drawString(String.format("D HybridDP: %.1fpx IoU=%.3f (%dms)", metrics[3].meanBoundaryErrPx, metrics[3].iou, metrics[3].elapsedMs), 14, 74)
            g.color = Color(190, 140, 255)
            g.drawString(String.format("C MaskBez:  %.1fpx | E Poly: %.1fpx", metrics[2].meanBoundaryErrPx, metrics[4].meanBoundaryErrPx), 460, 74)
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

    // ------------------------------------------------------------------ 6 Curved & Control Synthetic Scenes

    private fun sceneBookPageArch(): CurvedScene {
        // Classic open book right page: strong arch on top/bottom (~65px sagitta), curved spine on left
        val top = CubicBezier(Point2f(140f, 200f), Point2f(310f, 110f), Point2f(580f, 125f), Point2f(770f, 165f))
        val right = CubicBezier(Point2f(770f, 165f), Point2f(790f, 460f), Point2f(795f, 760f), Point2f(780f, 1045f))
        val bottom = CubicBezier(Point2f(780f, 1045f), Point2f(570f, 995f), Point2f(300f, 985f), Point2f(135f, 1075f))
        val left = CubicBezier(Point2f(135f, 1075f), Point2f(155f, 780f), Point2f(155f, 480f), Point2f(140f, 200f))
        val gt = top.sample(60) + right.sample(60) + bottom.sample(60) + left.sample(60)
        return CurvedScene(
            id = "01_book_page_arch",
            title = "01. Open Book Page Arch (gutter shadow)",
            image = renderCurvedDoc(gt, Color(38, 40, 46), Color(24, 26, 30), Color(246, 244, 238), gutterShadow = true),
            gtPolygon = gt
        )
    }

    private fun sceneCurledReceipt(): CurvedScene {
        // Curled receipt: barrel-bowed left/right and curved top/bottom
        val top = CubicBezier(Point2f(210f, 145f), Point2f(370f, 195f), Point2f(530f, 195f), Point2f(690f, 145f))
        val right = CubicBezier(Point2f(690f, 145f), Point2f(755f, 440f), Point2f(750f, 760f), Point2f(685f, 1065f))
        val bottom = CubicBezier(Point2f(685f, 1065f), Point2f(530f, 1015f), Point2f(370f, 1015f), Point2f(215f, 1065f))
        val left = CubicBezier(Point2f(215f, 1065f), Point2f(155f, 760f), Point2f(150f, 440f), Point2f(210f, 145f))
        val gt = top.sample(60) + right.sample(60) + bottom.sample(60) + left.sample(60)
        return CurvedScene(
            id = "02_curled_receipt",
            title = "02. Curled Receipt (concave top/bot, convex sides)",
            image = renderCurvedDoc(gt, Color(44, 38, 34), Color(26, 22, 20), Color(242, 240, 232)),
            gtPolygon = gt
        )
    }

    private fun sceneWavySCurvePage(): CurvedScene {
        // S-wave top and bottom edges (both convex and concave inflection on the same edge!)
        val top = CubicBezier(Point2f(130f, 175f), Point2f(340f, 95f), Point2f(560f, 255f), Point2f(770f, 170f))
        val right = CubicBezier(Point2f(770f, 170f), Point2f(755f, 470f), Point2f(790f, 760f), Point2f(775f, 1045f))
        val bottom = CubicBezier(Point2f(775f, 1045f), Point2f(560f, 1120f), Point2f(340f, 965f), Point2f(125f, 1045f))
        val left = CubicBezier(Point2f(125f, 1045f), Point2f(145f, 750f), Point2f(115f, 460f), Point2f(130f, 175f))
        val gt = top.sample(60) + right.sample(60) + bottom.sample(60) + left.sample(60)
        return CurvedScene(
            id = "03_wavy_s_curve_page",
            title = "03. Wavy S-Curve Page (inflection points)",
            image = renderCurvedDoc(gt, Color(40, 46, 54), Color(24, 28, 34), Color(248, 248, 246)),
            gtPolygon = gt
        )
    }

    private fun sceneFoldedCornerSheet(): CurvedScene {
        // Sheet with gentle curve + sharply bent/folded top-right corner
        val pts = ArrayList<Point2f>(240)
        // Top edge up to fold
        val topA = CubicBezier(Point2f(130f, 160f), Point2f(310f, 145f), Point2f(480f, 145f), Point2f(640f, 160f))
        // Sharp dog-ear fold cutting corner
        val fold = CubicBezier(Point2f(640f, 160f), Point2f(685f, 215f), Point2f(730f, 270f), Point2f(775f, 325f))
        val right = CubicBezier(Point2f(775f, 325f), Point2f(785f, 560f), Point2f(780f, 810f), Point2f(770f, 1050f))
        val bottom = CubicBezier(Point2f(770f, 1050f), Point2f(560f, 1095f), Point2f(340f, 1095f), Point2f(130f, 1050f))
        val left = CubicBezier(Point2f(130f, 1050f), Point2f(120f, 750f), Point2f(120f, 450f), Point2f(130f, 160f))
        pts.addAll(topA.sample(45))
        pts.addAll(fold.sample(25))
        pts.addAll(right.sample(55))
        pts.addAll(bottom.sample(60))
        pts.addAll(left.sample(55))
        return CurvedScene(
            id = "04_folded_corner_sheet",
            title = "04. Dog-Ear Folded Corner + Bowed Bottom",
            image = renderCurvedDoc(pts, Color(42, 48, 56), Color(26, 30, 36), Color(246, 247, 249)),
            gtPolygon = pts
        )
    }

    private fun sceneCurvedShadowWood(): CurvedScene {
        // Curved book page on textured wood desk with strong diagonal shadow
        val top = CubicBezier(Point2f(145f, 195f), Point2f(340f, 120f), Point2f(560f, 125f), Point2f(765f, 175f))
        val right = CubicBezier(Point2f(765f, 175f), Point2f(795f, 470f), Point2f(790f, 770f), Point2f(765f, 1050f))
        val bottom = CubicBezier(Point2f(765f, 1050f), Point2f(560f, 995f), Point2f(340f, 990f), Point2f(140f, 1065f))
        val left = CubicBezier(Point2f(140f, 1065f), Point2f(120f, 760f), Point2f(125f, 460f), Point2f(145f, 195f))
        val gt = top.sample(60) + right.sample(60) + bottom.sample(60) + left.sample(60)
        return CurvedScene(
            id = "05_curved_shadow_wood",
            title = "05. Curved Page + Diagonal Shadow on Wood",
            image = renderCurvedDoc(gt, Color(92, 68, 46), Color(64, 46, 30), Color(244, 242, 236), woodTexture = true, diagonalShadow = true),
            gtPolygon = gt
        )
    }

    private fun sceneFlatPerspectiveControl(): CurvedScene {
        val corners = listOf(Point2f(145f, 150f), Point2f(755f, 120f), Point2f(800f, 1045f), Point2f(105f, 1070f))
        val gt = sampleStraightQuad(corners, 60)
        return CurvedScene(
            id = "06_flat_control",
            title = "06. Flat Skewed Invoice (Control)",
            image = renderCurvedDoc(gt, Color(42, 48, 56), Color(26, 30, 36), Color(248, 249, 250)),
            gtPolygon = gt
        )
    }

    private fun renderCurvedDoc(
        polygon: List<Point2f>,
        bgTop: Color,
        bgBot: Color,
        paperColor: Color,
        woodTexture: Boolean = false,
        gutterShadow: Boolean = false,
        diagonalShadow: Boolean = false
    ): BufferedImage {
        val w = 900
        val h = 1200
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.paint = GradientPaint(0f, 0f, bgTop, 0f, h.toFloat(), bgBot)
            g.fillRect(0, 0, w, h)

            if (woodTexture) {
                g.color = Color(45, 30, 18, 45)
                for (y in 0 until h step 18) g.fillRect(0, y, w, 4)
            }

            val paperPath = Path2D.Float().apply {
                moveTo(polygon[0].x.toDouble(), polygon[0].y.toDouble())
                for (i in 1 until polygon.size) lineTo(polygon[i].x.toDouble(), polygon[i].y.toDouble())
                closePath()
            }

            // Drop shadow
            g.color = Color(0, 0, 0, 95)
            g.fill(paperPath.createTransformedShape(AffineTransform.getTranslateInstance(10.0, 14.0)))

            g.color = paperColor
            g.fill(paperPath)

            val oldClip = g.clip
            g.clip = paperPath

            // Book spine gutter shading on left edge
            if (gutterShadow) {
                g.paint = GradientPaint(135f, 0f, Color(0, 0, 0, 85), 255f, 0f, Color(0, 0, 0, 0))
                g.fillRect(120, 0, 150, h)
            }

            // Realistic curved text lines inside the page
            g.color = Color(33, 95, 185)
            g.fillRoundRect(230, 250, 420, 10, 5, 5)
            g.color = Color(35, 40, 48)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 26)
            g.drawString("CURVED DOCUMENT SCAN", 230, 310)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 19)
            for (k in 0..9) {
                val wave = (sin(k * 0.4) * 8.0).roundToInt()
                g.drawString("Line ${k + 1}: Sample printed text on curved page surface", 230, 365 + k * 52 + wave)
            }

            g.clip = oldClip

            if (diagonalShadow) {
                g.paint = GradientPaint(280f, 180f, Color(0, 0, 0, 0), 760f, 960f, Color(0, 0, 0, 155))
                g.fillRect(0, 0, w, h)
            }
        } finally {
            g.dispose()
        }
        return img
    }

    // ------------------------------------------------------------------ Self-contained fast image-processing primitives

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
        repeat(2) { boxBlur(small, sw, sh, r) }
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

    private fun boxBlur(buf: IntArray, w: Int, h: Int, radius: Int) {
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
}
