package com.docscanlite.imageprocessing.detector

import com.docscanlite.core.graphics.ArgbColor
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
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test

class RealLowLightDiagnosticTest {

    @Test
    fun diagnoseAll15LowLightPhotos() {
        val uploadDir = File(
            System.getenv("UPLOAD_DIR")
                ?: "/home/antigravity/upload/140ef065-53f7-48d6-bef3-c789853711d8"
        )
        if (!uploadDir.exists()) return

        val files = uploadDir.listFiles { f -> f.extension.lowercase() == "jpg" }
            ?.sortedBy { it.name }
            ?: return

        val outDir = File(
            System.getenv("OUT_DIR")
                ?: "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/eced7e0c-510a-4225-aa2f-d8c4c848939b/lowlight_diag"
        ).apply { mkdirs() }

        val detector = DocumentBoundsDetector()
        val sb = StringBuilder()
        sb.appendLine("============================================================================================================================")
        sb.appendLine("REAL LOW-LIGHT PHOTOS DIAGNOSTIC (${files.size} photos)")
        sb.appendLine("============================================================================================================================")

        val thumbW = 360
        val thumbH = 520
        val cols = 5
        val rows = (files.size + cols - 1) / cols
        val grid = BufferedImage(cols * thumbW, rows * thumbH, BufferedImage.TYPE_INT_RGB)
        val gg = grid.createGraphics()
        gg.color = Color(18, 20, 24)
        gg.fillRect(0, 0, grid.width, grid.height)

        val preRemoveShadows = System.getenv("PRE_REMOVE_SHADOWS") == "true"

        files.forEachIndexed { idx, file ->
            val rawOrig = ImageIO.read(file)
            val detOrigBmp = PlatformBitmap(rawOrig)
            val detBmp = if (preRemoveShadows) {
                com.docscanlite.imageprocessing.filter.ImageFilter.removeShadows(detOrigBmp, strength = 0.85f)
            } else {
                detOrigBmp
            }
            val raw = detBmp.bufferedImage
            val t0 = System.nanoTime()
            val quadRes = detector.detectBoundsWithConfidence(detBmp)
            val curvedRes = detector.detectCurvedBounds(detBmp)
            val ms = (System.nanoTime() - t0) / 1_000_000L

            // Mirror detector's working buffer (512px) to inspect internal illumination / mask / edge stats
            val scale = 512f / max(raw.width, raw.height).toFloat()
            val work = detBmp.scale(
                (raw.width * scale).toInt().coerceAtLeast(1),
                (raw.height * scale).toInt().coerceAtLeast(1),
                filter = true
            )
            val w = work.width
            val h = work.height
            val px = IntArray(w * h)
            work.getPixels(px, 0, w, 0, 0, w, h)
            val gray = IntArray(w * h) { i ->
                val p = px[i]
                (ArgbColor.red(p) * 299 + ArgbColor.green(p) * 587 + ArgbColor.blue(p) * 114) / 1000
            }
            val sat = IntArray(w * h) { i ->
                val p = px[i]
                val r = ArgbColor.red(p)
                val g = ArgbColor.green(p)
                val b = ArgbColor.blue(p)
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                if (mx > 0) (mx - mn) * 255 / mx else 0
            }
            val sortedG = gray.sortedArray()
            val gP05 = sortedG[(sortedG.size * 0.05).toInt()]
            val gMed = sortedG[sortedG.size / 2]
            val gP95 = sortedG[(sortedG.size * 0.95).toInt()]

            val norm = normalizeIllumCopy(gray, w, h)
            val thrNorm = otsu(norm)
            val thrSat = max(percentile(sat, 0.70), 110)
            val rawMask = BooleanArray(w * h) { norm[it] > thrNorm && sat[it] <= thrSat }
            val maskAreaRatio = rawMask.count { it }.toDouble() / (w * h).toDouble()

            val normSorted = norm.sortedArray()
            val nP05 = normSorted[(normSorted.size * 0.05).toInt()]
            val nMed = normSorted[normSorted.size / 2]
            val nP95 = normSorted[(normSorted.size * 0.95).toInt()]

            val quadAreaRatio = polygonArea(quadRes.corners) / (raw.width.toDouble() * raw.height.toDouble())
            val curvedAreaRatio = polygonArea(curvedRes.curvedBounds.toPolygon(12)) / (raw.width.toDouble() * raw.height.toDouble())
            val isStraight = curvedRes.curvedBounds.isEffectivelyStraight(3f)

            val shortName = file.name.removePrefix("DOC_").removeSuffix(".jpg")
            sb.appendLine(
                String.format(
                    "%-18s | %4dx%-4d | gray=[%3d/%3d/%3d] | norm=[%3d/%3d/%3d] | thrN=%3d thrS=%3d mask=%.2f | quadArea=%.2f curvedArea=%.2f | mode=%-17s conf=%.2f str=%-5s | %4dms",
                    shortName, raw.width, raw.height,
                    gP05, gMed, gP95,
                    nP05, nMed, nP95,
                    thrNorm, thrSat, maskAreaRatio,
                    quadAreaRatio, curvedAreaRatio,
                    curvedRes.mode, curvedRes.confidence, isStraight, ms
                )
            )

            // Draw thumbnail with uncropped overlay
            val cell = BufferedImage(thumbW, thumbH, BufferedImage.TYPE_INT_RGB)
            val cg = cell.createGraphics()
            cg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            cg.color = Color(20, 22, 26)
            cg.fillRect(0, 0, thumbW, thumbH)

            val headerH = 44
            val availW = thumbW - 8
            val availH = thumbH - headerH - 8
            val fitScale = min(availW.toFloat() / raw.width, availH.toFloat() / raw.height)
            val drawW = (raw.width * fitScale).toInt()
            val drawH = (raw.height * fitScale).toInt()
            val ox = (thumbW - drawW) / 2
            val oy = headerH + (availH - drawH) / 2

            cg.drawImage(raw, ox, oy, drawW, drawH, null)

            // Straight Quad A (red dashed)
            val qPath = Path2D.Float().apply {
                val c = quadRes.corners
                moveTo(ox + c[0].x * fitScale, oy + c[0].y * fitScale)
                for (i in 1..3) lineTo(ox + c[i].x * fitScale, oy + c[i].y * fitScale)
                closePath()
            }
            cg.color = Color(255, 82, 82)
            cg.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(6f, 4f), 0f)
            cg.draw(qPath)

            // Curved bounds (cyan solid)
            val b = curvedRes.curvedBounds
            val cPath = Path2D.Float().apply {
                moveTo(ox + b.top.p0.x * fitScale, oy + b.top.p0.y * fitScale)
                for (i in 0..3) {
                    val e = b.edge(i)
                    curveTo(
                        ox + e.p1.x * fitScale, oy + e.p1.y * fitScale,
                        ox + e.p2.x * fitScale, oy + e.p2.y * fitScale,
                        ox + e.p3.x * fitScale, oy + e.p3.y * fitScale
                    )
                }
                closePath()
            }
            cg.color = Color(0, 229, 255)
            cg.stroke = BasicStroke(2.5f)
            cg.draw(cPath)

            cg.color = Color.WHITE
            cg.font = Font(Font.MONOSPACED, Font.BOLD, 12)
            cg.drawString("$shortName (${curvedRes.mode})", 6, 16)
            cg.color = if (curvedRes.confidence >= 0.7f) Color(120, 240, 140) else Color(255, 180, 90)
            cg.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
            cg.drawString("c=${"%.2f".format(curvedRes.confidence)} qA=${"%.2f".format(quadAreaRatio)} g=$gMed m=${"%.2f".format(maskAreaRatio)}", 6, 33)
            cg.dispose()

            val col = idx % cols
            val row = idx / cols
            gg.drawImage(cell, col * thumbW, row * thumbH, null)

            // Save 3-panel internal diagnostics for all photos when SAVE_ALL_STRIPS=true
            if (System.getenv("SAVE_ALL_STRIPS") == "true" || idx in listOf(0, 4, 8, 10, 12, 13, 14)) {
                saveStageStrip(
                    raw = raw,
                    norm = norm,
                    rawMask = rawMask,
                    w = w,
                    h = h,
                    quad = quadRes.corners,
                    curved = curvedRes.curvedBounds,
                    title = "$shortName | mode=${curvedRes.mode} conf=${curvedRes.confidence} gray=$gP05/$gMed/$gP95 thrN=$thrNorm mask=${"%.2f".format(maskAreaRatio)}",
                    outFile = File(outDir, "diag_${shortName}.png")
                )
            }
            work.recycle()
        }

        gg.dispose()
        ImageIO.write(grid, "png", File(outDir, "all_15_lowlight_grid.png"))

        val report = sb.toString()
        println(report)
        File(outDir, "lowlight_diag_report.txt").writeText(report)
    }

    private fun saveStageStrip(
        raw: BufferedImage,
        norm: IntArray,
        rawMask: BooleanArray,
        w: Int,
        h: Int,
        quad: List<Point2f>,
        curved: com.docscanlite.core.graphics.CurvedDocumentBounds,
        title: String,
        outFile: File
    ) {
        val normImg = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val maskImg = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val v = norm[i].coerceIn(0, 255)
                normImg.setRGB(x, y, (v shl 16) or (v shl 8) or v)
                maskImg.setRGB(x, y, if (rawMask[i]) 0xFFFFFF else 0x15181C)
            }
        }
        val origSmall = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val og = origSmall.createGraphics()
        og.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        og.drawImage(raw, 0, 0, w, h, null)
        val sx = w.toFloat() / raw.width
        val sy = h.toFloat() / raw.height
        og.color = Color(255, 82, 82)
        og.stroke = BasicStroke(2f)
        val qp = Path2D.Float().apply {
            moveTo(quad[0].x * sx, quad[0].y * sy)
            for (i in 1..3) lineTo(quad[i].x * sx, quad[i].y * sy)
            closePath()
        }
        og.draw(qp)
        og.color = Color(0, 229, 255)
        og.stroke = BasicStroke(2.5f)
        val cp = Path2D.Float().apply {
            moveTo(curved.top.p0.x * sx, curved.top.p0.y * sy)
            for (i in 0..3) {
                val e = curved.edge(i)
                curveTo(e.p1.x * sx, e.p1.y * sy, e.p2.x * sx, e.p2.y * sy, e.p3.x * sx, e.p3.y * sy)
            }
            closePath()
        }
        og.draw(cp)
        og.dispose()

        val header = 38
        val gap = 8
        val strip = BufferedImage(w * 3 + gap * 2, h + header, BufferedImage.TYPE_INT_RGB)
        val g = strip.createGraphics()
        g.color = Color(18, 20, 24)
        g.fillRect(0, 0, strip.width, strip.height)
        g.color = Color.WHITE
        g.font = Font(Font.MONOSPACED, Font.BOLD, 14)
        g.drawString(title, 10, 24)
        g.drawImage(origSmall, 0, header, null)
        g.drawImage(normImg, w + gap, header, null)
        g.drawImage(maskImg, (w + gap) * 2, header, null)
        g.dispose()
        ImageIO.write(strip, "png", outFile)
    }

    private fun normalizeIllumCopy(gray: IntArray, w: Int, h: Int): IntArray {
        val step = max(1, max(w, h) / 64)
        val sw = max(1, (w + step - 1) / step)
        val sh = max(1, (h + step - 1) / step)
        val small = IntArray(sw * sh)
        for (sy in 0 until sh) {
            val y = min(h - 1, sy * step)
            for (sx in 0 until sw) {
                val x = min(w - 1, sx * step)
                small[sy * sw + sx] = gray[y * w + x]
            }
        }
        val radius = max(3, min(sw, sh) / 3)
        blurBox(small, sw, sh, radius)
        blurBox(small, sw, sh, radius)
        return IntArray(w * h) { idx ->
            val y = idx / w
            val x = idx % w
            val sx = min(sw - 1, x / step)
            val sy = min(sh - 1, y / step)
            val bg = max(16, small[sy * sw + sx])
            min(255, gray[idx] * 180 / bg)
        }
    }

    private fun blurBox(buf: IntArray, w: Int, h: Int, radius: Int) {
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

    private fun percentile(values: IntArray, q: Double): Int {
        val hist = IntArray(256)
        for (v in values) hist[v.coerceIn(0, 255)]++
        val target = (values.size * q).toInt()
        var acc = 0
        for (i in 0..255) {
            acc += hist[i]
            if (acc >= target) return i
        }
        return 255
    }

    private fun otsu(values: IntArray): Int {
        val hist = IntArray(256)
        for (v in values) hist[v.coerceIn(0, 255)]++
        val total = values.size.toDouble()
        var sum = 0.0
        for (t in 0..255) sum += t * hist[t]
        var sumB = 0.0
        var wB = 0.0
        var maxVar = -1.0
        var threshold = 128
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0.0) continue
            val wF = total - wB
            if (wF == 0.0) break
            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB * wF * (mB - mF) * (mB - mF)
            if (between > maxVar) {
                maxVar = between
                threshold = t
            }
        }
        return threshold
    }

    private fun polygonArea(pts: List<Point2f>): Double {
        var s = 0.0
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            s += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return abs(s) * 0.5
    }
}
