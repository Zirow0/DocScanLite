package com.docscanlite.ui.screens.camera

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.core.utils.ImageUtils
import com.docscanlite.imageprocessing.detector.DocumentBoundsDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.awt.BasicStroke
import java.awt.Color as AwtColor
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt

enum class SyntheticDocumentPreset(val title: String) {
    PERSPECTIVE_INVOICE("Рахунок (кут)"),
    LOW_LIGHT_CONTRACT("Договір (тінь)"),
    CLEAN_NOTE("Нотатка A4")
}

sealed class DesktopCameraSource {
    data class Preset(val preset: SyntheticDocumentPreset) : DesktopCameraSource()
    data class CustomFile(val filePath: String) : DesktopCameraSource()
}

/**
 * Linux Desktop camera controller providing realistic document scenes & custom file loading
 * with live bounds detection, simulated zoom, manual tap-to-focus logging, and flash/torch illumination preview.
 */
class DesktopCameraController(
    private val storage: AppStorage,
    private val boundsDetector: DocumentBoundsDetector
) : CameraCaptureController {

    private val _source = MutableStateFlow<DesktopCameraSource>(
        DesktopCameraSource.Preset(SyntheticDocumentPreset.PERSPECTIVE_INVOICE)
    )
    val source: StateFlow<DesktopCameraSource> = _source.asStateFlow()

    fun selectPreset(preset: SyntheticDocumentPreset) {
        _source.value = DesktopCameraSource.Preset(preset)
        AppLog.d("DesktopCamera", "Selected synthetic camera preset: ${preset.name}")
    }

    fun setCustomPhotoFile(path: String): Boolean {
        val f = File(path)
        if (!f.exists()) return false
        _source.value = DesktopCameraSource.CustomFile(f.absolutePath)
        AppLog.d("DesktopCamera", "Loaded custom camera photo: ${f.absolutePath}")
        return true
    }

    fun renderCurrentFrame(
        zoomRatio: Float = 1.0f,
        applyFlashBoost: Boolean = false
    ): BufferedImage {
        val base = when (val current = _source.value) {
            is DesktopCameraSource.Preset -> generateSyntheticDocument(current.preset)
            is DesktopCameraSource.CustomFile -> {
                try {
                    ImageIO.read(File(current.filePath))
                        ?: generateSyntheticDocument(SyntheticDocumentPreset.PERSPECTIVE_INVOICE)
                } catch (e: Exception) {
                    generateSyntheticDocument(SyntheticDocumentPreset.PERSPECTIVE_INVOICE)
                }
            }
        }
        return applySimulatedOptics(base, zoomRatio, applyFlashBoost)
    }

    @Composable
    override fun CameraPreviewSurface(
        flashMode: CameraFlashMode,
        zoomRatio: Float,
        focusRequest: CameraFocusRequest?,
        captureTrigger: Int,
        onCapabilitiesChanged: (CameraCapabilities) -> Unit,
        onPermissionStateChanged: (Boolean) -> Unit,
        onLiveBoundsDetected: (LiveDetectedBounds?) -> Unit,
        onNavigateBack: () -> Unit,
        onPhotoCaptured: (String) -> Unit,
        onCaptureError: (String) -> Unit
    ) {
        val currentSource by _source.collectAsState()

        LaunchedEffect(Unit) {
            onPermissionStateChanged(true)
            onCapabilitiesChanged(
                CameraCapabilities(
                    minZoomRatio = 0.5f,
                    maxZoomRatio = 4.0f,
                    hasFlashUnit = true
                )
            )
        }

        // Run fast low-res preview DocumentBoundsDetector (256px, no sub-pixel refine) on live viewfinder
        LaunchedEffect(currentSource) {
            val detected = withContext(Dispatchers.Default) {
                try {
                    val frame = renderCurrentFrame(zoomRatio = 1.0f, applyFlashBoost = false)
                    val res = boundsDetector.detectPreviewBounds(PlatformBitmap(frame))
                    if (res.confidence >= 0.45f && res.corners.size == 4) {
                        LiveDetectedBounds(
                            corners = res.corners,
                            frameWidth = frame.width,
                            frameHeight = frame.height,
                            confidence = res.confidence,
                            isAlreadyZoomed = false
                        )
                    } else {
                        null
                    }
                } catch (e: Exception) {
                    AppLog.e("DesktopCamera", "Live bounds detection failed", e)
                    null
                }
            }
            onLiveBoundsDetected(detected)
        }

        LaunchedEffect(focusRequest?.timestampMs) {
            focusRequest?.let {
                AppLog.d(
                    "DesktopCamera",
                    "Simulated manual focus locked at (${(it.normalizedX * 100).roundToInt()}%, ${(it.normalizedY * 100).roundToInt()}%)"
                )
            }
        }

        LaunchedEffect(captureTrigger) {
            if (captureTrigger > 0) {
                try {
                    val flashBoost = flashMode == CameraFlashMode.ON || flashMode == CameraFlashMode.TORCH
                    val buffered = renderCurrentFrame(zoomRatio = zoomRatio, applyFlashBoost = flashBoost)
                    val tempPath = storage.createTempImagePath()
                    val saved = ImageUtils.saveBitmap(PlatformBitmap(buffered), tempPath, quality = 95)
                    if (saved) {
                        onPhotoCaptured(tempPath)
                    } else {
                        onCaptureError("Не вдалося зберегти знімок на Linux")
                    }
                } catch (e: Exception) {
                    onCaptureError(e.message ?: "Помилка генерації кадру")
                }
            }
        }

        val frameBitmap = remember(currentSource) {
            renderCurrentFrame(zoomRatio = 1.0f, applyFlashBoost = false).toComposeImageBitmap()
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF282019)),
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = frameBitmap,
                contentDescription = "Видошукач Linux камери",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = zoomRatio,
                        scaleY = zoomRatio
                    )
                    .testTag("camera_viewfinder")
            )

            // Subtle torch illumination simulation when TORCH mode is active
            if (flashMode == CameraFlashMode.TORCH) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFFFFF8E1).copy(alpha = 0.14f))
                )
            }
        }
    }

    @Composable
    override fun PlatformControlsContent() {
        val currentSource by _source.collectAsState()
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Сцена Linux-камери",
                color = Color(0xFF9CA3AF),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SyntheticDocumentPreset.entries.forEach { preset ->
                    val selected = (currentSource as? DesktopCameraSource.Preset)?.preset == preset
                    FilterChip(
                        selected = selected,
                        onClick = { selectPreset(preset) },
                        label = { Text(preset.title, fontSize = 11.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            labelColor = Color.White,
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.testTag("camera_preset_${preset.name}")
                    )
                }
            }
        }
    }

    companion object {
        private fun applySimulatedOptics(
            src: BufferedImage,
            zoomRatio: Float,
            flashBoost: Boolean
        ): BufferedImage {
            if (kotlin.math.abs(zoomRatio - 1.0f) < 0.02f && !flashBoost) return src
            val w = src.width
            val h = src.height
            val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = out.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                g.color = AwtColor(32, 36, 42)
                g.fillRect(0, 0, w, h)

                val scaledW = (w * zoomRatio).roundToInt()
                val scaledH = (h * zoomRatio).roundToInt()
                val dx = (w - scaledW) / 2
                val dy = (h - scaledH) / 2
                g.drawImage(src, dx, dy, scaledW, scaledH, null)

                if (flashBoost) {
                    g.color = AwtColor(255, 252, 235, 28)
                    g.fillRect(0, 0, w, h)
                }
            } finally {
                g.dispose()
            }
            return out
        }

        /**
         * Generates a crisp 900x1200 synthetic document photo with realistic contrast borders
         * so DocumentBoundsDetector, PerspectiveTransform, ImageFilter, and Tesseract OCR can all be tested.
         */
        fun generateSyntheticDocument(preset: SyntheticDocumentPreset): BufferedImage {
            val w = 900
            val h = 1200
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

                // Dark desk surface background for strong edge contrast
                val bgTop = if (preset == SyntheticDocumentPreset.LOW_LIGHT_CONTRACT) AwtColor(35, 30, 26) else AwtColor(42, 48, 56)
                val bgBot = if (preset == SyntheticDocumentPreset.LOW_LIGHT_CONTRACT) AwtColor(22, 18, 16) else AwtColor(26, 30, 36)
                g.paint = GradientPaint(0f, 0f, bgTop, 0f, h.toFloat(), bgBot)
                g.fillRect(0, 0, w, h)

                // Document quadrilateral corners
                val corners = when (preset) {
                    SyntheticDocumentPreset.PERSPECTIVE_INVOICE -> arrayOf(
                        145f to 150f,
                        755f to 120f,
                        800f to 1045f,
                        105f to 1070f
                    )
                    SyntheticDocumentPreset.LOW_LIGHT_CONTRACT -> arrayOf(
                        130f to 140f,
                        775f to 165f,
                        760f to 1055f,
                        115f to 1035f
                    )
                    SyntheticDocumentPreset.CLEAN_NOTE -> arrayOf(
                        110f to 110f,
                        790f to 110f,
                        790f to 1090f,
                        110f to 1090f
                    )
                }

                val paperPath = Path2D.Float().apply {
                    moveTo(corners[0].first.toDouble(), corners[0].second.toDouble())
                    for (i in 1..3) lineTo(corners[i].first.toDouble(), corners[i].second.toDouble())
                    closePath()
                }

                // Subtle drop shadow
                g.color = AwtColor(0, 0, 0, 90)
                val shadowTx = AffineTransform.getTranslateInstance(10.0, 14.0)
                g.fill(paperPath.createTransformedShape(shadowTx))

                // Paper sheet fill
                g.color = when (preset) {
                    SyntheticDocumentPreset.LOW_LIGHT_CONTRACT -> AwtColor(220, 214, 198)
                    else -> AwtColor(248, 249, 250)
                }
                g.fill(paperPath)

                // Clip text & header inside paper sheet so it never overflows skewed edges
                val oldClip = g.clip
                g.clip = paperPath

                // Header accent bar & crisp document typography
                g.color = AwtColor(33, 95, 185)
                g.fillRoundRect(190, 210, 500, 12, 6, 6)

                g.color = AwtColor(24, 28, 34)
                g.font = Font(Font.SANS_SERIF, Font.BOLD, 30)
                val heading = when (preset) {
                    SyntheticDocumentPreset.PERSPECTIVE_INVOICE -> "РАХУНОК-ФАКТУРА № 2026-12"
                    SyntheticDocumentPreset.LOW_LIGHT_CONTRACT -> "ДОГОВІР ПРО НАДАННЯ ПОСЛУГ"
                    SyntheticDocumentPreset.CLEAN_NOTE -> "ТЕХНІЧНА СПЕЦИФІКАЦІЯ"
                }
                g.drawString(heading, 190, 275)

                g.font = Font(Font.SANS_SERIF, Font.PLAIN, 22)
                g.color = AwtColor(60, 66, 74)
                val lines = listOf(
                    "DocScan Lite — Linux & Android KMP Verification",
                    "Дата створення: 18.12.2026",
                    "Статус: Автоматична перевірка границь і фільтрів",
                    "",
                    "1. Сканування документа з камери ........ OK",
                    "2. Детекція контуру (4 кути) ............ OK",
                    "3. Перспективне вирівнювання ............ OK",
                    "4. Ч/Б та авто-контраст фільтрація ...... OK",
                    "5. Збереження у Room SQLite та JPEG ..... OK"
                )
                var y = 345
                for (line in lines) {
                    if (line.isNotEmpty()) {
                        g.drawString(line, 190, y)
                    }
                    y += 46
                }

                // Stamp / signature box at bottom of document
                g.color = AwtColor(45, 115, 200)
                g.stroke = BasicStroke(3f)
                g.drawRoundRect(480, 860, 230, 95, 14, 14)
                g.font = Font(Font.SANS_SERIF, Font.BOLD, 20)
                g.drawString("ПЕРЕВІРЕНО", 525, 905)
                g.font = Font(Font.SANS_SERIF, Font.PLAIN, 16)
                g.drawString("DocScan Lite QA", 530, 935)
                g.clip = oldClip
            } finally {
                g.dispose()
            }
            return img
        }
    }
}
