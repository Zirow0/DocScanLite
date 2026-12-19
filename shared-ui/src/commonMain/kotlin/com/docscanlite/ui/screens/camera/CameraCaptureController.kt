package com.docscanlite.ui.screens.camera

import androidx.compose.runtime.Composable

/**
 * Multiplatform camera viewport & capture controller.
 * On Android uses CameraX + runtime permission; on Linux Desktop provides simulated document
 * presets and custom image file injection controllable by both user and LLM agent.
 */
interface CameraCaptureController {
    @Composable
    fun CameraViewport(
        isCapturing: Boolean,
        onNavigateBack: () -> Unit,
        onCaptureStarted: () -> Unit,
        onPhotoCaptured: (String) -> Unit,
        onCaptureError: (String) -> Unit
    )
}
