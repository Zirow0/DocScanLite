package com.docscanlite.imageprocessing.detector

import com.docscanlite.core.graphics.CurvedDocumentBounds
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Point2f
import com.docscanlite.imageprocessing.transform.PerspectiveTransform
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CurvedBoundsDetectorTest {

    @Test
    fun curvedBoundsModelRoundTripAndHandleEdits() {
        val corners = listOf(
            Point2f(10f, 20f),
            Point2f(210f, 25f),
            Point2f(205f, 320f),
            Point2f(15f, 310f)
        )
        val straight = CurvedDocumentBounds.fromCorners(corners)
        assertTrue(straight.isEffectivelyStraight(1f))

        // Legacy 8-float compatibility
        val legacyFloats = corners.flatMap { listOf(it.x, it.y) }
        val fromLegacy = CurvedDocumentBounds.fromFloatList(legacyFloats)
        assertNotNull(fromLegacy)
        assertEquals(corners, fromLegacy.corners)

        // Pull top edge midpoint upward by 30px
        val bent = straight.withEdgeMidpoint(0, Point2f(110f, -7.5f))
        assertTrue(!bent.isEffectivelyStraight(3f))
        assertTrue(abs(bent.top.eval(0.5f).y - (-7.5f)) < 0.01f)
        assertEquals(corners, bent.corners) // corners stay fixed

        // 24-float serialization round-trip
        val serialized = bent.toFloatList()
        assertEquals(24, serialized.size)
        val restored = CurvedDocumentBounds.fromFloatList(serialized)
        assertNotNull(restored)
        assertEquals(bent.top.p1.y, restored.top.p1.y, 1e-3f)
        assertEquals(bent.top.p2.y, restored.top.p2.y, 1e-3f)

        // Move corner preserves curvature
        val moved = restored.withCorner(0, Point2f(20f, 40f))
        assertEquals(Point2f(20f, 40f), moved.corners[0])
        assertTrue(!moved.top.isStraight(3f))

        // Flatten resets edges to straight lines keeping corners
        val flat = moved.flattenToStraight()
        assertTrue(flat.isEffectivelyStraight(0.5f))
        assertEquals(moved.corners, flat.corners)
    }

    @Test
    fun productionCurvedDetectorAndCoonsDewarpOnWoodDesk() {
        val datasetDir = File(
            "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/eced7e0c-510a-4225-aa2f-d8c4c848939b/scratch/wood_desk_dataset/images"
        )
        if (!datasetDir.exists()) return

        val outDir = File(
            "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/eced7e0c-510a-4225-aa2f-d8c4c848939b/curved_app_integration"
        ).apply { mkdirs() }

        val detector = DocumentBoundsDetector()
        val transformer = PerspectiveTransform()

        val testFiles = listOf("sample_contract_p001_v03.jpg", "sample_contract_p002_v04.jpg")
        for (name in testFiles) {
            val file = File(datasetDir, name)
            if (!file.exists()) continue

            val img = ImageIO.read(file)
            val bmp = PlatformBitmap(img)
            val result = detector.detectCurvedBounds(bmp)
            val dewarped = transformer.transformCurved(bmp, result.curvedBounds)
            assertNotNull(dewarped, "transformCurved returned null for $name")

            println(
                "PROD $name -> mode=${result.mode} conf=${result.confidence} " +
                    "straight=${result.curvedBounds.isEffectivelyStraight(2f)} " +
                    "out=${dewarped.width}x${dewarped.height}"
            )

            // Render side-by-side: detected curved overlay | Coons Patch dewarped result
            val overlay = BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB)
            val g = overlay.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.drawImage(img, 0, 0, null)

            val b = result.curvedBounds
            val path = Path2D.Float().apply {
                moveTo(b.top.p0.x, b.top.p0.y)
                for (i in 0..3) {
                    val e = b.edge(i)
                    curveTo(e.p1.x, e.p1.y, e.p2.x, e.p2.y, e.p3.x, e.p3.y)
                }
                closePath()
            }
            g.color = Color(0, 188, 212)
            g.stroke = BasicStroke(4f)
            g.draw(path)

            // Draw Bezier handles and tangent lines
            g.stroke = BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(7f, 5f), 0f)
            g.color = Color(255, 179, 0, 210)
            for (i in 0..3) {
                val e = b.edge(i)
                g.drawLine(e.p0.x.toInt(), e.p0.y.toInt(), e.p1.x.toInt(), e.p1.y.toInt())
                g.drawLine(e.p3.x.toInt(), e.p3.y.toInt(), e.p2.x.toInt(), e.p2.y.toInt())
                g.fillOval((e.p1.x - 6).toInt(), (e.p1.y - 6).toInt(), 12, 12)
                g.fillOval((e.p2.x - 6).toInt(), (e.p2.y - 6).toInt(), 12, 12)
            }
            // Corners
            for (c in b.corners) {
                g.color = Color(0, 188, 212)
                g.fillOval((c.x - 10).toInt(), (c.y - 10).toInt(), 20, 20)
                g.color = Color.WHITE
                g.fillOval((c.x - 4).toInt(), (c.y - 4).toInt(), 8, 8)
            }
            g.dispose()

            val dewImg = dewarped.bufferedImage
            val gap = 24
            val header = 52
            val outW = overlay.width + gap + dewImg.width
            val outH = maxOf(overlay.height, dewImg.height) + header
            val canvas = BufferedImage(outW, outH, BufferedImage.TYPE_INT_RGB)
            val cg = canvas.createGraphics()
            cg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            cg.color = Color(20, 22, 26)
            cg.fillRect(0, 0, outW, outH)
            cg.color = Color.WHITE
            cg.font = Font(Font.MONOSPACED, Font.BOLD, 20)
            cg.drawString(
                "$name | mode=${result.mode} | conf=${result.confidence} | Coons dewarp ${dewImg.width}x${dewImg.height}",
                16,
                34
            )
            cg.drawImage(overlay, 0, header, null)
            cg.drawImage(dewImg, overlay.width + gap, header, null)
            cg.dispose()

            ImageIO.write(canvas, "png", File(outDir, "${file.nameWithoutExtension}_prod_curved_and_dewarp.png"))
            dewarped.recycle()
        }
    }
}
