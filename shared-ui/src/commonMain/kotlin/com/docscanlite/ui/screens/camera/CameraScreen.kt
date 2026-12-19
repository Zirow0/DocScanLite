package com.docscanlite.ui.screens.camera

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import kotlin.math.abs
import kotlin.math.roundToInt

private val CameraBarBg = Color(0xFF121418)
private val CameraPillBg = Color(0xFF0A0C0F)
private val CameraCyan = Color(0xFF26C6DA)
private val CameraGold = Color(0xFFF6C344)
private val CameraConfirmBlue = Color(0xFFA8C7FA)

/**
 * Multiplatform Camera Screen with dark scanner HUD:
 * - Top bar: Close (X), Flash (OFF/AUTO/ON/TORCH), Grid overlay, Tuning controls
 * - Viewfinder: Tap-to-focus reticle, Pinch-to-zoom, 3x3 alignment grid, Zoom preset pill (0.5x / 1x / 2x)
 * - Bottom bar: Document stack shortcut, Cyan-ringed shutter button, Confirm button
 */
@Composable
fun CameraScreen(
    onNavigateBack: () -> Unit,
    onPhotoTaken: (String) -> Unit,
    viewModel: CameraViewModel = koinViewModel(),
    cameraController: CameraCaptureController = koinInject()
) {
    val uiState by viewModel.uiState.collectAsState()
    val controls by viewModel.controlsState.collectAsState()
    var isCapturing by remember { mutableStateOf(false) }
    var hasCameraPermission by remember { mutableStateOf(true) }
    var captureTrigger by remember { mutableIntStateOf(0) }
    var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }

    val busy = isCapturing || uiState is CameraUiState.Processing

    LaunchedEffect(uiState) {
        when (val state = uiState) {
            is CameraUiState.PhotoCaptured -> {
                onPhotoTaken(state.imagePath)
                viewModel.resetState()
            }
            else -> {}
        }
    }

    // Auto-hide manual focus reticle after 1.6 seconds
    LaunchedEffect(controls.focusRequest?.timestampMs) {
        if (controls.focusRequest != null) {
            delay(1600)
            viewModel.clearFocusIndicator()
        }
    }

    val triggerCapture = {
        if (!busy) {
            isCapturing = true
            captureTrigger++
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CameraBarBg)
            .statusBarsPadding()
    ) {
        if (hasCameraPermission) {
            CameraTopBar(
                flashMode = controls.flashMode,
                hasFlashUnit = controls.capabilities.hasFlashUnit,
                showGrid = controls.showGrid,
                showControlsPanel = controls.showControlsPanel,
                onClose = onNavigateBack,
                onCycleFlash = viewModel::cycleFlashMode,
                onToggleGrid = viewModel::toggleGrid,
                onToggleControls = viewModel::toggleControlsPanel
            )
        }

        // Center Viewfinder with touch gestures (tap-to-focus + pinch-to-zoom) and overlays
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF1A1714))
                .onSizeChanged { viewfinderSize = it }
                .pointerInput(hasCameraPermission) {
                    if (!hasCameraPermission) return@pointerInput
                    detectTapGestures { offset ->
                        if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                            viewModel.requestManualFocus(
                                normalizedX = offset.x / viewfinderSize.width.toFloat(),
                                normalizedY = offset.y / viewfinderSize.height.toFloat()
                            )
                        }
                    }
                }
                .pointerInput(hasCameraPermission) {
                    if (!hasCameraPermission) return@pointerInput
                    detectTransformGestures { _, _, zoom, _ ->
                        if (abs(zoom - 1f) > 0.005f) {
                            viewModel.applyPinchZoom(zoom)
                        }
                    }
                }
                .testTag("camera_viewfinder_container")
        ) {
            cameraController.CameraPreviewSurface(
                flashMode = controls.flashMode,
                zoomRatio = controls.zoomRatio,
                focusRequest = controls.focusRequest,
                captureTrigger = captureTrigger,
                onCapabilitiesChanged = viewModel::updateCapabilities,
                onPermissionStateChanged = { granted -> hasCameraPermission = granted },
                onLiveBoundsDetected = viewModel::updateLiveBounds,
                onNavigateBack = onNavigateBack,
                onPhotoCaptured = { tempPath ->
                    isCapturing = false
                    viewModel.onPhotoCaptured(tempPath)
                },
                onCaptureError = { err ->
                    isCapturing = false
                    viewModel.onCaptureError(err)
                }
            )

            if (hasCameraPermission) {
                // Live cyan document detection frame matching mockup
                controls.liveBounds?.let { live ->
                    LiveDocumentBoundsOverlay(
                        bounds = live,
                        zoomRatio = controls.zoomRatio,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("camera_live_bounds_overlay")
                    )
                }

                // Rule-of-thirds 3x3 grid overlay
                if (controls.showGrid) {
                    CameraGridOverlay(modifier = Modifier.fillMaxSize())
                }

                // Animated manual focus reticle
                controls.focusRequest?.let { req ->
                    ManualFocusReticle(
                        request = req,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("camera_focus_indicator")
                    )
                }

                // Active flash mode indicator badge (when flash is enabled)
                if (controls.flashMode != CameraFlashMode.OFF && !controls.showControlsPanel) {
                    Surface(
                        color = CameraPillBg.copy(alpha = 0.78f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 12.dp)
                            .testTag("camera_flash_badge")
                    ) {
                        Text(
                            text = "Спалах: ${controls.flashMode.label}",
                            color = CameraGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }

                // Collapsible tuning & platform controls drawer
                androidx.compose.animation.AnimatedVisibility(
                    visible = controls.showControlsPanel,
                    enter = fadeIn(tween(150)),
                    exit = fadeOut(tween(150)),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    CameraTuningPanel(
                        controls = controls,
                        onSelectFlash = viewModel::setFlashMode,
                        onZoomChange = viewModel::setZoomRatio,
                        platformContent = { cameraController.PlatformControlsContent() }
                    )
                }

                // Floating Zoom Preset Pill (0.5x | 1x | 2x) matching reference mockup
                ZoomPresetPill(
                    currentZoom = controls.zoomRatio,
                    minZoom = controls.capabilities.minZoomRatio,
                    maxZoom = controls.capabilities.maxZoomRatio,
                    onSelectZoom = viewModel::setZoomRatio,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 16.dp)
                )
            }

            if (busy) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = CameraCyan)
                }
            }
        }

        if (hasCameraPermission) {
            CameraBottomBar(
                isCapturing = busy,
                onGalleryClick = onNavigateBack,
                onCaptureClick = triggerCapture,
                onConfirmClick = triggerCapture
            )
        }
    }
}

@Composable
private fun CameraTopBar(
    flashMode: CameraFlashMode,
    hasFlashUnit: Boolean,
    showGrid: Boolean,
    showControlsPanel: Boolean,
    onClose: () -> Unit,
    onCycleFlash: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleControls: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(CameraBarBg)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left circular Close button
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(CameraPillBg)
                .testTag("btn_camera_back")
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Закрити камеру",
                tint = Color.White,
                modifier = Modifier.size(22.dp)
            )
        }

        // Right dark pill: Flash | Grid | Controls
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(24.dp))
                .background(CameraPillBg)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val flashIcon = when (flashMode) {
                CameraFlashMode.OFF -> Icons.Default.FlashOff
                CameraFlashMode.AUTO -> Icons.Default.FlashAuto
                CameraFlashMode.ON -> Icons.Default.FlashOn
                CameraFlashMode.TORCH -> Icons.Default.FlashlightOn
            }
            val flashTint = when {
                !hasFlashUnit -> Color.Gray
                flashMode == CameraFlashMode.OFF -> Color.White
                else -> CameraGold
            }
            IconButton(
                onClick = onCycleFlash,
                enabled = hasFlashUnit,
                modifier = Modifier
                    .size(42.dp)
                    .testTag("btn_camera_flash")
            ) {
                Icon(
                    imageVector = flashIcon,
                    contentDescription = "Спалах: ${flashMode.label}",
                    tint = flashTint,
                    modifier = Modifier.size(22.dp)
                )
            }

            IconButton(
                onClick = onToggleGrid,
                modifier = Modifier
                    .size(42.dp)
                    .testTag("btn_camera_grid")
            ) {
                Icon(
                    imageVector = Icons.Default.GridOn,
                    contentDescription = "Сітка",
                    tint = if (showGrid) CameraCyan else Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }

            IconButton(
                onClick = onToggleControls,
                modifier = Modifier
                    .size(42.dp)
                    .testTag("btn_camera_controls")
            ) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = "Налаштування камери",
                    tint = if (showControlsPanel) CameraCyan else Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun ZoomPresetPill(
    currentZoom: Float,
    minZoom: Float,
    maxZoom: Float,
    onSelectZoom: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val presets = remember(minZoom, maxZoom) {
        buildList {
            if (minZoom <= 0.65f) add(0.5f)
            add(1.0f)
            if (maxZoom >= 1.9f) add(2.0f)
        }
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(CameraPillBg.copy(alpha = 0.85f))
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .testTag("camera_zoom_pill"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        presets.forEach { preset ->
            val selected = abs(currentZoom - preset) < 0.15f
            val label = when (preset) {
                0.5f -> "0.5×"
                1.0f -> "1×"
                2.0f -> "2×"
                else -> "${(preset * 10f).roundToInt() / 10f}×"
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (selected) Color(0xFFECEEF2) else Color.Transparent)
                    .clickable { onSelectZoom(preset) }
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .testTag("btn_zoom_$preset"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (selected) CameraBarBg else Color.White,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun CameraTuningPanel(
    controls: CameraControlsState,
    onSelectFlash: (CameraFlashMode) -> Unit,
    onZoomChange: (Float) -> Unit,
    platformContent: @Composable () -> Unit
) {
    Surface(
        color = CameraBarBg.copy(alpha = 0.92f),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("camera_tuning_panel")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Flash mode chips
            if (controls.capabilities.hasFlashUnit) {
                Text(
                    text = "Спалах",
                    color = Color(0xFF9CA3AF),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CameraFlashMode.entries.forEach { mode ->
                        val selected = controls.flashMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectFlash(mode) },
                            label = { Text(mode.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                labelColor = Color.White,
                                selectedContainerColor = CameraGold,
                                selectedLabelColor = CameraBarBg
                            ),
                            modifier = Modifier.testTag("chip_flash_${mode.name}")
                        )
                    }
                }
            }

            // Smooth zoom slider
            val zoomLabel = "${(controls.zoomRatio * 10f).roundToInt() / 10f}×"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Зум",
                    color = Color(0xFF9CA3AF),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = zoomLabel,
                    color = CameraCyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("camera_zoom_value")
                )
            }
            Slider(
                value = controls.zoomRatio,
                onValueChange = onZoomChange,
                valueRange = controls.capabilities.minZoomRatio..controls.capabilities.maxZoomRatio,
                colors = SliderDefaults.colors(
                    thumbColor = CameraCyan,
                    activeTrackColor = CameraCyan,
                    inactiveTrackColor = Color(0xFF374151)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .testTag("slider_camera_zoom")
            )

            // Platform-specific controls (e.g. Linux synthetic document presets)
            platformContent()
        }
    }
}

@Composable
private fun LiveDocumentBoundsOverlay(
    bounds: LiveDetectedBounds,
    zoomRatio: Float,
    modifier: Modifier = Modifier
) {
    if (bounds.corners.size != 4 || bounds.frameWidth <= 0 || bounds.frameHeight <= 0) return

    Canvas(modifier = modifier) {
        val canvasW = size.width
        val canvasH = size.height
        val frameW = bounds.frameWidth.toFloat()
        val frameH = bounds.frameHeight.toFloat()

        // Exact ContentScale.Fit / PreviewView.ScaleType.FIT_CENTER mapping
        val baseScale = kotlin.math.min(canvasW / frameW, canvasH / frameH)
        val fittedW = frameW * baseScale
        val fittedH = frameH * baseScale
        val offsetX = (canvasW - fittedW) / 2f
        val offsetY = (canvasH - fittedH) / 2f

        val centerX = canvasW / 2f
        val centerY = canvasH / 2f
        val visualZoom = if (bounds.isAlreadyZoomed) 1f else zoomRatio

        val pts = bounds.corners.map { p ->
            val sx = offsetX + p.x * baseScale
            val sy = offsetY + p.y * baseScale
            Offset(
                x = centerX + (sx - centerX) * visualZoom,
                y = centerY + (sy - centerY) * visualZoom
            )
        }

        val quadPath = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            lineTo(pts[1].x, pts[1].y)
            lineTo(pts[2].x, pts[2].y)
            lineTo(pts[3].x, pts[3].y)
            close()
        }

        // Subtle cyan interior tint
        drawPath(
            path = quadPath,
            color = CameraCyan.copy(alpha = 0.08f)
        )

        // Crisp cyan perimeter matching mockup
        drawPath(
            path = quadPath,
            color = CameraCyan,
            style = Stroke(
                width = 3.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        // Solid cyan corner dots matching mockup
        val dotRadius = 7.dp.toPx()
        pts.forEach { corner ->
            drawCircle(
                color = CameraCyan,
                radius = dotRadius,
                center = corner
            )
        }
    }
}

@Composable
private fun CameraGridOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.testTag("camera_grid_overlay")) {
        val lineColor = Color.White.copy(alpha = 0.35f)
        val strokeWidth = 1.dp.toPx()
        val thirdW = size.width / 3f
        val thirdH = size.height / 3f

        drawLine(lineColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth)
        drawLine(lineColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth)
        drawLine(lineColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth)
        drawLine(lineColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth)
    }
}

@Composable
private fun ManualFocusReticle(
    request: CameraFocusRequest,
    modifier: Modifier = Modifier
) {
    val scale = remember(request.timestampMs) { Animatable(1.4f) }
    LaunchedEffect(request.timestampMs) {
        scale.animateTo(1.0f, animationSpec = tween(durationMillis = 220))
    }

    Canvas(modifier = modifier) {
        val cx = request.normalizedX * size.width
        val cy = request.normalizedY * size.height
        val radius = 30.dp.toPx() * scale.value
        val tick = 7.dp.toPx()

        // Outer ring
        drawCircle(
            color = CameraCyan,
            radius = radius,
            center = Offset(cx, cy),
            style = Stroke(width = 2.dp.toPx())
        )
        // 4 inward ticks
        drawLine(CameraCyan, Offset(cx - radius, cy), Offset(cx - radius + tick, cy), 2.dp.toPx())
        drawLine(CameraCyan, Offset(cx + radius, cy), Offset(cx + radius - tick, cy), 2.dp.toPx())
        drawLine(CameraCyan, Offset(cx, cy - radius), Offset(cx, cy - radius + tick), 2.dp.toPx())
        drawLine(CameraCyan, Offset(cx, cy + radius), Offset(cx, cy + radius - tick), 2.dp.toPx())
        // Center dot
        drawCircle(color = Color.White, radius = 2.5.dp.toPx(), center = Offset(cx, cy))
    }
}

@Composable
private fun CameraBottomBar(
    isCapturing: Boolean,
    onGalleryClick: () -> Unit,
    onCaptureClick: () -> Unit,
    onConfirmClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(CameraBarBg)
            .padding(horizontal = 28.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left: Stacked document thumbnail shortcut to Gallery
        Box(
            modifier = Modifier
                .size(52.dp)
                .clickable(onClick = onGalleryClick)
                .testTag("btn_camera_gallery"),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(46.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFFECEAE4))
                    .padding(horizontal = 6.dp, vertical = 8.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.fillMaxWidth(0.75f).height(2.5.dp).background(Color(0xFF9CA3AF)))
                    Box(Modifier.fillMaxWidth().height(2.dp).background(Color(0xFFD1D5DB)))
                    Box(Modifier.fillMaxWidth().height(2.dp).background(Color(0xFFD1D5DB)))
                    Box(Modifier.fillMaxWidth(0.85f).height(2.dp).background(Color(0xFFD1D5DB)))
                }
            }
        }

        // Center: Iconic cyan-ringed shutter button
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .clickable(enabled = !isCapturing, onClick = onCaptureClick)
                .testTag("btn_capture_photo"),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 3.5.dp.toPx()
                val ringRadius = (size.minDimension - stroke) / 2f
                // Subtle dark ring track
                drawCircle(
                    color = Color(0xFF374151),
                    radius = ringRadius,
                    style = Stroke(width = stroke)
                )
                // Bright cyan arc matching mockup
                drawArc(
                    color = if (isCapturing) Color.Gray else CameraCyan,
                    startAngle = -90f,
                    sweepAngle = 225f,
                    useCenter = false,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(if (isCapturing) Color.Gray else Color(0xFFF3F4F6))
            )
        }

        // Right: Rounded square confirm button
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (isCapturing) Color(0xFF4B5563) else CameraConfirmBlue)
                .clickable(enabled = !isCapturing, onClick = onConfirmClick)
                .testTag("btn_camera_confirm"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "Зробити фото",
                tint = Color(0xFF0F172A),
                modifier = Modifier.size(26.dp)
            )
        }
    }
}
