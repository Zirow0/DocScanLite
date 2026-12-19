package com.docscanlite.ui.screens.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

/**
 * Multiplatform Camera Screen delegating hardware/simulated viewfinder to CameraCaptureController
 */
@Composable
fun CameraScreen(
    onNavigateBack: () -> Unit,
    onPhotoTaken: (String) -> Unit,
    viewModel: CameraViewModel = koinViewModel(),
    cameraController: CameraCaptureController = koinInject()
) {
    val uiState by viewModel.uiState.collectAsState()
    var isCapturing by remember { mutableStateOf(false) }

    LaunchedEffect(uiState) {
        when (val state = uiState) {
            is CameraUiState.PhotoCaptured -> {
                onPhotoTaken(state.imagePath)
                viewModel.resetState()
            }
            else -> {}
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        cameraController.CameraViewport(
            isCapturing = isCapturing || uiState is CameraUiState.Processing,
            onNavigateBack = onNavigateBack,
            onCaptureStarted = { isCapturing = true },
            onPhotoCaptured = { tempPath ->
                isCapturing = false
                viewModel.onPhotoCaptured(tempPath)
            },
            onCaptureError = { err ->
                isCapturing = false
                viewModel.onCaptureError(err)
            }
        )

        if (uiState is CameraUiState.Processing || isCapturing) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Color.White)
            }
        }
    }
}
