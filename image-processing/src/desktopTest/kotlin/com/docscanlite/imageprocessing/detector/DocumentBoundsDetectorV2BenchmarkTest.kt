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
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

class DocumentBoundsDetectorV2BenchmarkTest {

    private data class Scene(
        val id: String,
        val title: String,
        val image: BufferedImage,
        val groundTruth: List<Point2f> // TL, TR, BR, BL
    )

    private data class Metrics(
        val meanCornerErrPx: Double,
        val maxCornerErrPx: Double,
        val iou: Double,
        val confidence: Float,
        val elapsedMs: Long,
        val corners: List<Point2f>
    )

    @Test
    fun benchmarkV1VsUploadedV2AcrossSyntheticScenes() {
        val outDir = File("build/outputs/bounds-v2-benchmark").apply { mkdirs() }
        val v2Fixed = DocumentBoundsDetector()
        val v2Raw = DocumentBoundsDetectorV2()

        val scenes = listOf(
            scenePerspectiveInvoice(),
            sceneLowLightContract(),
            sceneCleanNoteRect(),
            sceneStrongShadowGradient(),
            sceneRotated22DegTexturedDesk(),
            sceneSpecularGlare(),
            sceneLowContrastLightDesk()
        )

        // Warm up JIT for fair steady-state timing of both detectors
        val warmupBitmap = PlatformBitmap(scenes.first().image)
        v2Raw.detectBoundsWithConfidence(warmupBitmap)
        v2Fixed.detectBoundsWithConfidence(warmupBitmap)

        val sb = StringBuilder()
        sb.appendLine("================================================================================================================")
        sb.appendLine(
            String.format(
                "%-28s | %-38s | %-38s",
                "Scene",
                "V2-raw (meanErr / maxErr / IoU / ms)",
                "V2-fixed (meanErr / maxErr / IoU / ms)"
            )
        )
        sb.appendLine("----------------------------------------------------------------------------------------------------------------")

        var rawIoUSum = 0.0
        var fixedIoUSum = 0.0
        var rawErrSum = 0.0
        var fixedErrSum = 0.0
        var rawMsSum = 0L
        var fixedMsSum = 0L

        for (scene in scenes) {
            val bitmap = PlatformBitmap(scene.image)

            val tRaw = System.nanoTime()
            val rRaw = v2Raw.detectBoundsWithConfidence(bitmap)
            val msRaw = (System.nanoTime() - tRaw) / 1_000_000L
            val mRaw = evaluate(rRaw.corners, rRaw.confidence, msRaw, scene.groundTruth, scene.image.width, scene.image.height)

            val tFix = System.nanoTime()
            val rFix = v2Fixed.detectBoundsWithConfidence(bitmap)
            val msFix = (System.nanoTime() - tFix) / 1_000_000L
            val mFix = evaluate(rFix.corners, rFix.confidence, msFix, scene.groundTruth, scene.image.width, scene.image.height)

            assertEquals(4, rFix.corners.size, "V2-fixed must always return 4 corners for ${scene.id}")

            rawIoUSum += mRaw.iou
            fixedIoUSum += mFix.iou
            rawErrSum += mRaw.meanCornerErrPx
            fixedErrSum += mFix.meanCornerErrPx
            rawMsSum += mRaw.elapsedMs
            fixedMsSum += mFix.elapsedMs

            sb.appendLine(
                String.format(
                    "%-28s | %5.1fpx / %5.1fpx / %.3f / %4dms (c=%.2f) | %5.1fpx / %5.1fpx / %.3f / %4dms (c=%.2f)",
                    scene.id,
                    mRaw.meanCornerErrPx, mRaw.maxCornerErrPx, mRaw.iou, mRaw.elapsedMs, mRaw.confidence,
                    mFix.meanCornerErrPx, mFix.maxCornerErrPx, mFix.iou, mFix.elapsedMs, mFix.confidence
                )
            )

            renderOverlay(scene, mRaw, mFix, File(outDir, "${scene.id}.png"))
        }

        val n = scenes.size
        sb.appendLine("----------------------------------------------------------------------------------------------------------------")
        sb.appendLine(
            String.format(
                "%-28s | avgErr=%5.1fpx IoU=%.3f avg=%4dms   | avgErr=%5.1fpx IoU=%.3f avg=%4dms",
                "AVERAGE ($n scenes)",
                rawErrSum / n, rawIoUSum / n, rawMsSum / n,
                fixedErrSum / n, fixedIoUSum / n, fixedMsSum / n
            )
        )
        sb.appendLine("================================================================================================================")

        val report = sb.toString()
        println(report)
        File(outDir, "benchmark_report.txt").writeText(report)
    }

    @Test
    fun benchmarkFastPreviewModeLatencyAndIoU() {
        val outDir = File("build/outputs/bounds-v2-benchmark").apply { mkdirs() }
        val detector = DocumentBoundsDetector()
        val scenes = listOf(
            scenePerspectiveInvoice(),
            sceneLowLightContract(),
            sceneCleanNoteRect(),
            sceneStrongShadowGradient(),
            sceneRotated22DegTexturedDesk(),
            sceneSpecularGlare(),
            sceneLowContrastLightDesk()
        )
        // Warm up JIT
        detector.detectPreviewBounds(PlatformBitmap(scenes.first().image))

        var errSum = 0.0
        var iouSum = 0.0
        var msSum = 0L
        val sb = StringBuilder()
        sb.appendLine("=== FAST PREVIEW MODE (256px, refine=false) ===")
        for (scene in scenes) {
            val bmp = PlatformBitmap(scene.image)
            val t0 = System.nanoTime()
            val res = detector.detectPreviewBounds(bmp)
            val ms = (System.nanoTime() - t0) / 1_000_000L
            val m = evaluate(res.corners, res.confidence, ms, scene.groundTruth, scene.image.width, scene.image.height)
            errSum += m.meanCornerErrPx
            iouSum += m.iou
            msSum += m.elapsedMs
            sb.appendLine(
                String.format(
                    "%-28s | err=%5.1fpx (max=%5.1fpx) IoU=%.3f %3dms (c=%.2f)",
                    scene.id, m.meanCornerErrPx, m.maxCornerErrPx, m.iou, m.elapsedMs, m.confidence
                )
            )
        }
        val n = scenes.size
        sb.appendLine(
            String.format(
                "PREVIEW AVERAGE (%d scenes)  | avgErr=%5.1fpx IoU=%.3f avg=%3dms",
                n, errSum / n, iouSum / n, msSum / n
            )
        )
        val report = sb.toString()
        println(report)
        File(outDir, "preview_benchmark.txt").writeText(report)
    }

    // ------------------------------------------------------------------ evaluation

    private fun evaluate(
        pred: List<Point2f>,
        confidence: Float,
        elapsedMs: Long,
        gt: List<Point2f>,
        w: Int,
        h: Int
    ): Metrics {
        val errs = (0 until 4).map { i ->
            hypot((pred[i].x - gt[i].x).toDouble(), (pred[i].y - gt[i].y).toDouble())
        }
        val iou = quadIoU(pred, gt, w, h)
        return Metrics(
            meanCornerErrPx = errs.average(),
            maxCornerErrPx = errs.maxOrNull() ?: 0.0,
            iou = iou,
            confidence = confidence,
            elapsedMs = elapsedMs,
            corners = pred
        )
    }

    private fun quadIoU(a: List<Point2f>, b: List<Point2f>, w: Int, h: Int): Double {
        var inter = 0
        var union = 0
        val step = 2
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val inA = pointInQuad(x.toFloat(), y.toFloat(), a)
                val inB = pointInQuad(x.toFloat(), y.toFloat(), b)
                if (inA && inB) inter++
                if (inA || inB) union++
                x += step
            }
            y += step
        }
        return if (union > 0) inter.toDouble() / union else 0.0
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

    private fun renderOverlay(scene: Scene, m1: Metrics, m2: Metrics, outFile: File) {
        val copy = BufferedImage(scene.image.width, scene.image.height, BufferedImage.TYPE_INT_RGB)
        val g = copy.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.drawImage(scene.image, 0, 0, null)

            // Ground Truth: dashed bright green
            g.color = Color(0, 230, 90)
            g.stroke = BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(12f, 8f), 0f)
            drawQuad(g, scene.groundTruth)

            // V1: red
            g.color = Color(235, 50, 50)
            g.stroke = BasicStroke(3f)
            drawQuad(g, m1.corners)

            // V2 (uploaded): cyan/blue
            g.color = Color(0, 150, 255)
            g.stroke = BasicStroke(4f)
            drawQuad(g, m2.corners)
            for (p in m2.corners) {
                g.fillOval((p.x - 8).toInt(), (p.y - 8).toInt(), 16, 16)
            }

            // Legend banner
            g.color = Color(0, 0, 0, 190)
            g.fillRect(0, 0, copy.width, 76)
            g.font = Font(Font.MONOSPACED, Font.BOLD, 18)
            g.color = Color.WHITE
            g.drawString(scene.title, 16, 26)
            g.color = Color(0, 230, 90)
            g.drawString("GT (green)", 16, 56)
            g.color = Color(255, 90, 90)
            g.drawString(String.format("V2-raw: err=%.1fpx IoU=%.2f (%dms)", m1.meanCornerErrPx, m1.iou, m1.elapsedMs), 150, 56)
            g.color = Color(60, 190, 255)
            g.drawString(String.format("V2-fix: err=%.1fpx IoU=%.2f (%dms)", m2.meanCornerErrPx, m2.iou, m2.elapsedMs), 520, 56)
        } finally {
            g.dispose()
        }
        ImageIO.write(copy, "png", outFile)
    }

    private fun drawQuad(g: java.awt.Graphics2D, pts: List<Point2f>) {
        if (pts.size != 4) return
        val path = Path2D.Float().apply {
            moveTo(pts[0].x.toDouble(), pts[0].y.toDouble())
            for (i in 1..3) lineTo(pts[i].x.toDouble(), pts[i].y.toDouble())
            closePath()
        }
        g.draw(path)
    }

    // ------------------------------------------------------------------ synthetic scenes

    private fun scenePerspectiveInvoice(): Scene {
        val corners = listOf(
            Point2f(145f, 150f),
            Point2f(755f, 120f),
            Point2f(800f, 1045f),
            Point2f(105f, 1070f)
        )
        return Scene(
            id = "01_perspective_invoice",
            title = "01. Perspective Invoice (dark desk)",
            image = renderDocScene(
                corners = corners,
                bgTop = Color(42, 48, 56),
                bgBot = Color(26, 30, 36),
                paperColor = Color(248, 249, 250),
                dropShadow = true
            ),
            groundTruth = corners
        )
    }

    private fun sceneLowLightContract(): Scene {
        val corners = listOf(
            Point2f(130f, 140f),
            Point2f(775f, 165f),
            Point2f(760f, 1055f),
            Point2f(115f, 1035f)
        )
        return Scene(
            id = "02_low_light_contract",
            title = "02. Low-Light Contract (warm paper)",
            image = renderDocScene(
                corners = corners,
                bgTop = Color(35, 30, 26),
                bgBot = Color(22, 18, 16),
                paperColor = Color(220, 214, 198),
                dropShadow = true
            ),
            groundTruth = corners
        )
    }

    private fun sceneCleanNoteRect(): Scene {
        val corners = listOf(
            Point2f(110f, 110f),
            Point2f(790f, 110f),
            Point2f(790f, 1090f),
            Point2f(110f, 1090f)
        )
        return Scene(
            id = "03_clean_note_rect",
            title = "03. Clean A4 Axis-Aligned",
            image = renderDocScene(
                corners = corners,
                bgTop = Color(42, 48, 56),
                bgBot = Color(26, 30, 36),
                paperColor = Color(248, 249, 250),
                dropShadow = false
            ),
            groundTruth = corners
        )
    }

    private fun sceneStrongShadowGradient(): Scene {
        val corners = listOf(
            Point2f(140f, 160f),
            Point2f(760f, 145f),
            Point2f(780f, 1035f),
            Point2f(120f, 1050f)
        )
        val img = renderDocScene(
            corners = corners,
            bgTop = Color(55, 58, 64),
            bgBot = Color(35, 38, 42),
            paperColor = Color(245, 245, 242),
            dropShadow = true
        )
        // Heavy diagonal shadow over the right half of the image
        val g = img.createGraphics()
        g.paint = GradientPaint(300f, 200f, Color(0, 0, 0, 0), 750f, 950f, Color(0, 0, 0, 175))
        g.fillRect(0, 0, img.width, img.height)
        g.dispose()
        return Scene(
            id = "04_strong_shadow",
            title = "04. Strong Diagonal Shadow",
            image = img,
            groundTruth = corners
        )
    }

    private fun sceneRotated22DegTexturedDesk(): Scene {
        val w = 900
        val h = 1200
        val cx = w / 2.0
        val cy = h / 2.0
        val angle = Math.toRadians(22.0)
        val pw = 260.0
        val ph = 370.0
        fun rot(dx: Double, dy: Double): Point2f {
            val rx = cx + dx * cos(angle) - dy * sin(angle)
            val ry = cy + dx * sin(angle) + dy * cos(angle)
            return Point2f(rx.toFloat(), ry.toFloat())
        }
        // Order: TL, TR, BR, BL
        val corners = listOf(rot(-pw, -ph), rot(pw, -ph), rot(pw, ph), rot(-pw, ph))
        val img = renderDocScene(
            corners = corners,
            bgTop = Color(92, 68, 46),
            bgBot = Color(68, 48, 32),
            paperColor = Color(246, 246, 244),
            dropShadow = true,
            woodTexture = true
        )
        return Scene(
            id = "05_rotated_22deg_wood",
            title = "05. Rotated 22deg on Wood Desk",
            image = img,
            groundTruth = corners
        )
    }

    private fun sceneSpecularGlare(): Scene {
        val corners = listOf(
            Point2f(150f, 180f),
            Point2f(750f, 165f),
            Point2f(770f, 1020f),
            Point2f(130f, 1040f)
        )
        val img = renderDocScene(
            corners = corners,
            bgTop = Color(38, 42, 48),
            bgBot = Color(28, 32, 38),
            paperColor = Color(242, 242, 240),
            dropShadow = true
        )
        // Bright specular highlight on desk corner
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(255, 255, 255)
        g.fillOval(30, 40, 85, 85)
        g.dispose()
        return Scene(
            id = "06_specular_glare",
            title = "06. Specular Glare Spot on Desk",
            image = img,
            groundTruth = corners
        )
    }

    private fun sceneLowContrastLightDesk(): Scene {
        val corners = listOf(
            Point2f(140f, 150f),
            Point2f(760f, 140f),
            Point2f(780f, 1040f),
            Point2f(120f, 1055f)
        )
        return Scene(
            id = "07_low_contrast_desk",
            title = "07. Low Contrast (white on light gray)",
            image = renderDocScene(
                corners = corners,
                bgTop = Color(198, 200, 204),
                bgBot = Color(184, 186, 192),
                paperColor = Color(248, 248, 248),
                dropShadow = false
            ),
            groundTruth = corners
        )
    }

    private fun renderDocScene(
        corners: List<Point2f>,
        bgTop: Color,
        bgBot: Color,
        paperColor: Color,
        dropShadow: Boolean,
        woodTexture: Boolean = false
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
                g.color = Color(45, 30, 18, 40)
                for (y in 0 until h step 18) {
                    g.fillRect(0, y, w, 4)
                }
            }

            val paperPath = Path2D.Float().apply {
                moveTo(corners[0].x.toDouble(), corners[0].y.toDouble())
                for (i in 1..3) lineTo(corners[i].x.toDouble(), corners[i].y.toDouble())
                closePath()
            }

            if (dropShadow) {
                g.color = Color(0, 0, 0, 90)
                val shadowTx = AffineTransform.getTranslateInstance(10.0, 14.0)
                g.fill(paperPath.createTransformedShape(shadowTx))
            }

            g.color = paperColor
            g.fill(paperPath)

            // Clip text inside the paper so it never overflows the sheet edge
            val oldClip = g.clip
            g.clip = paperPath
            g.color = Color(33, 95, 185)
            g.fillRoundRect(220, 240, 440, 12, 6, 6)
            g.color = Color(30, 34, 40)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 28)
            g.drawString("DOCUMENT SCAN TEST", 220, 300)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 20)
            for (lineIdx in 0..7) {
                g.drawString("Line ${lineIdx + 1}: Sample text inside document bounds", 220, 360 + lineIdx * 48)
            }
            g.clip = oldClip
        } finally {
            g.dispose()
        }
        return img
    }
}
