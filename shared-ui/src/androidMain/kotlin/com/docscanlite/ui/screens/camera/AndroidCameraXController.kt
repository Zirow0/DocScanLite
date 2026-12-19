package com.docscanlite.ui.screens.camera

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.imageprocessing.detector.DocumentBoundsDetector
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.google.accompanist.permissions.shouldShowRationale
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class AndroidCameraXController(
    private val storage: AppStorage,
    private val boundsDetector: DocumentBoundsDetector
) : CameraCaptureController {

    @OptIn(ExperimentalPermissionsApi::class)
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
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val cameraPermission = rememberPermissionState(Manifest.permission.CAMERA)
        var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
        var camera by remember { mutableStateOf<Camera?>(null) }
        var previewView by remember { mutableStateOf<PreviewView?>(null) }
        val latestBoundsCallback by rememberUpdatedState(onLiveBoundsDetected)
        val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
        val mainHandler = remember { Handler(Looper.getMainLooper()) }
        val lastAnalysisMs = remember { AtomicLong(0L) }

        val isGranted = cameraPermission.status.isGranted

        LaunchedEffect(isGranted) {
            onPermissionStateChanged(isGranted)
            if (!isGranted) {
                cameraPermission.launchPermissionRequest()
            }
        }

        // Turn off torch and shut down analyzer executor cleanly when leaving the camera screen
        DisposableEffect(camera) {
            onDispose {
                camera?.cameraControl?.enableTorch(false)
            }
        }
        DisposableEffect(Unit) {
            onDispose {
                analysisExecutor.shutdown()
            }
        }

        // Apply flash mode & torch to CameraX
        LaunchedEffect(flashMode, camera, imageCapture) {
            val cam = camera ?: return@LaunchedEffect
            val capture = imageCapture ?: return@LaunchedEffect
            if (!cam.cameraInfo.hasFlashUnit()) return@LaunchedEffect

            cam.cameraControl.enableTorch(flashMode == CameraFlashMode.TORCH)
            capture.flashMode = when (flashMode) {
                CameraFlashMode.OFF, CameraFlashMode.TORCH -> ImageCapture.FLASH_MODE_OFF
                CameraFlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
                CameraFlashMode.ON -> ImageCapture.FLASH_MODE_ON
            }
        }

        // Apply zoom ratio to CameraX
        LaunchedEffect(zoomRatio, camera) {
            val cam = camera ?: return@LaunchedEffect
            val zoomState = cam.cameraInfo.zoomState.value
            val minZ = zoomState?.minZoomRatio ?: 1.0f
            val maxZ = zoomState?.maxZoomRatio ?: 4.0f
            cam.cameraControl.setZoomRatio(zoomRatio.coerceIn(minZ, maxZ))
        }

        // Apply manual tap-to-focus via CameraX FocusMeteringAction
        LaunchedEffect(focusRequest?.timestampMs, camera, previewView) {
            val req = focusRequest ?: return@LaunchedEffect
            val cam = camera ?: return@LaunchedEffect
            val view = previewView ?: return@LaunchedEffect
            if (view.width <= 0 || view.height <= 0) return@LaunchedEffect

            val point = view.meteringPointFactory.createPoint(
                req.normalizedX * view.width,
                req.normalizedY * view.height
            )
            val action = FocusMeteringAction.Builder(
                point,
                FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
            )
                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                .build()
            cam.cameraControl.startFocusAndMetering(action)
            AppLog.d("AndroidCameraX", "FocusMetering triggered at (${req.normalizedX}, ${req.normalizedY})")
        }

        // Trigger capture when shutter/confirm is pressed
        LaunchedEffect(captureTrigger) {
            if (captureTrigger > 0) {
                takePhoto(context, imageCapture, onPhotoCaptured, onCaptureError)
            }
        }

        when {
            isGranted -> {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            scaleType = PreviewView.ScaleType.FIT_CENTER
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            previewView = this
                        }
                    }
                )

                LaunchedEffect(previewView) {
                    val view = previewView ?: return@LaunchedEffect
                    val cameraProvider = ProcessCameraProvider.getInstance(context).get()
                    val preview = Preview.Builder()
                        .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                        .build()
                        .also { it.setSurfaceProvider(view.surfaceProvider) }

                    val capture = ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                        .setTargetAspectRatio(AspectRatio.RATIO_16_9)
                        .build()

                    val analysisResolution = androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            androidx.camera.core.resolutionselector.ResolutionStrategy(
                                android.util.Size(360, 480),
                                androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                            )
                        )
                        .build()

                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setResolutionSelector(analysisResolution)
                        .build()

                    analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        try {
                            val now = System.currentTimeMillis()
                            if (now - lastAnalysisMs.get() < 250L) return@setAnalyzer
                            lastAnalysisMs.set(now)

                            val rawBitmap = imageProxy.toBitmap()
                            val rotation = imageProxy.imageInfo.rotationDegrees
                            val upright = if (rotation != 0) {
                                val m = Matrix().apply { postRotate(rotation.toFloat()) }
                                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, m, false)
                                    .also { rawBitmap.recycle() }
                            } else {
                                rawBitmap
                            }

                            try {
                                val result = boundsDetector.detectPreviewBounds(PlatformBitmap(upright))
                                val live = if (result.confidence >= 0.45f && result.corners.size == 4) {
                                    LiveDetectedBounds(
                                        corners = result.corners,
                                        frameWidth = upright.width,
                                        frameHeight = upright.height,
                                        confidence = result.confidence,
                                        isAlreadyZoomed = true
                                    )
                                } else {
                                    null
                                }
                                mainHandler.post { latestBoundsCallback(live) }
                            } finally {
                                upright.recycle()
                            }
                        } catch (e: Exception) {
                            AppLog.e("AndroidCameraX", "Live analysis error", e)
                        } finally {
                            imageProxy.close()
                        }
                    }

                    try {
                        cameraProvider.unbindAll()
                        val boundCamera = cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            capture,
                            analysis
                        )
                        camera = boundCamera
                        imageCapture = capture

                        val zoomState = boundCamera.cameraInfo.zoomState.value
                        onCapabilitiesChanged(
                            CameraCapabilities(
                                minZoomRatio = zoomState?.minZoomRatio ?: 1.0f,
                                maxZoomRatio = zoomState?.maxZoomRatio ?: 4.0f,
                                hasFlashUnit = boundCamera.cameraInfo.hasFlashUnit()
                            )
                        )
                    } catch (e: Exception) {
                        onCaptureError(e.message ?: "Camera bind error")
                    }
                }
            }
            cameraPermission.status.shouldShowRationale -> {
                PermissionPrompt(
                    title = "Дозвіл на камеру",
                    message = "Для сканування документів потрібен доступ до камери",
                    actionLabel = "Надати дозвіл",
                    onAction = { cameraPermission.launchPermissionRequest() },
                    onCancel = onNavigateBack
                )
            }
            else -> {
                PermissionDenied(onNavigateBack = onNavigateBack)
            }
        }
    }

    private fun takePhoto(
        context: Context,
        imageCapture: ImageCapture?,
        onPhotoCaptured: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val tempFile = File(storage.createTempImagePath())
        val outputOptions = ImageCapture.OutputFileOptions.Builder(tempFile).build()
        val capture = imageCapture
        if (capture == null) {
            onError("Camera is not ready")
            return
        }
        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    onPhotoCaptured(tempFile.absolutePath)
                }

                override fun onError(exception: ImageCaptureException) {
                    onError(exception.message ?: "Photo capture failed")
                }
            }
        )
    }
}

@Composable
private fun PermissionPrompt(
    title: String,
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
    onCancel: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(32.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.headlineMedium)
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onAction) { Text(actionLabel) }
            TextButton(onClick = onCancel) { Text("Скасувати") }
        }
    }
}

@Composable
private fun PermissionDenied(onNavigateBack: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(32.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = null,
                modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.error
            )
            Text(text = "Дозвіл відхилено", style = MaterialTheme.typography.headlineMedium)
            Text(
                text = "Надайте дозвіл на камеру в налаштуваннях додатку",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onNavigateBack) { Text("Назад") }
        }
    }
}
