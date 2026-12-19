package com.docscanlite.ui.screens.camera

import androidx.compose.runtime.Composable
import com.docscanlite.core.graphics.Point2f

/**
 * Supported camera flash / torch modes.
 */
enum class CameraFlashMode(val label: String) {
    OFF("Вимк"),
    AUTO("Авто"),
    ON("Увімк"),
    TORCH("Ліхтар");

    fun next(): CameraFlashMode = entries[(ordinal + 1) % entries.size]
}

/**
 * Manual tap-to-focus request in normalized viewfinder coordinates [0f..1f].
 */
data class CameraFocusRequest(
    val normalizedX: Float,
    val normalizedY: Float,
    val timestampMs: Long
)

/**
 * Live document quadrilateral detected on the camera preview stream.
 * [corners] are in pixel coordinates of the analyzed frame ([frameWidth] x [frameHeight]),
 * ordered TL, TR, BR, BL.
 */
data class LiveDetectedBounds(
    val corners: List<Point2f>,
    val frameWidth: Int,
    val frameHeight: Int,
    val confidence: Float,
    val isAlreadyZoomed: Boolean = false
)

/**
 * Hardware capabilities reported by the active camera implementation.
 */
data class CameraCapabilities(
    val minZoomRatio: Float = 0.5f,
    val maxZoomRatio: Float = 4.0f,
    val hasFlashUnit: Boolean = true
)

/**
 * Multiplatform camera viewfinder & capture controller.
 * On Android uses CameraX (PreviewView + ImageCapture + ImageAnalysis + FocusMeteringAction + Zoom + Flash/Torch);
 * on Linux Desktop provides simulated document scenes with live bounds detection, zoom, focus reticle & flash simulation.
 */
interface CameraCaptureController {

    /**
     * Renders the camera preview surface (and permission UI on Android if needed).
     * Shared HUD overlays (live bounds, flash, grid, zoom, focus reticle, shutter bar) are rendered by [CameraScreen].
     */
    @Composable
    fun CameraPreviewSurface(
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
    )

    /**
     * Optional platform-specific controls shown inside the camera tuning panel
     * (e.g. synthetic scene presets on Linux Desktop).
     */
    @Composable
    fun PlatformControlsContent() {}
}
