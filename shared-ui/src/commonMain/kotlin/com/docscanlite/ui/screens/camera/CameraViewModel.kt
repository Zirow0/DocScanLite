package com.docscanlite.ui.screens.camera

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.core.utils.PlatformTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel for Camera Screen.
 * Manages flash mode, zoom ratio, manual tap-to-focus, grid/controls overlays,
 * and photo capture persistence.
 */
class CameraViewModel(
    private val storage: AppStorage
) : ViewModel() {

    private val _uiState = MutableStateFlow<CameraUiState>(CameraUiState.Ready)
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _controlsState = MutableStateFlow(CameraControlsState())
    val controlsState: StateFlow<CameraControlsState> = _controlsState.asStateFlow()

    fun cycleFlashMode() {
        _controlsState.update { current ->
            if (!current.capabilities.hasFlashUnit) return@update current
            val next = current.flashMode.next()
            AppLog.d("CameraViewModel", "Flash mode changed: ${current.flashMode} -> $next")
            current.copy(flashMode = next)
        }
    }

    fun setFlashMode(mode: CameraFlashMode) {
        _controlsState.update { current ->
            if (!current.capabilities.hasFlashUnit) return@update current
            AppLog.d("CameraViewModel", "Flash mode set to $mode")
            current.copy(flashMode = mode)
        }
    }

    fun setZoomRatio(ratio: Float) {
        _controlsState.update { current ->
            val clamped = ratio.coerceIn(
                current.capabilities.minZoomRatio,
                current.capabilities.maxZoomRatio
            )
            current.copy(zoomRatio = clamped)
        }
    }

    fun applyPinchZoom(scaleFactor: Float) {
        _controlsState.update { current ->
            val target = (current.zoomRatio * scaleFactor).coerceIn(
                current.capabilities.minZoomRatio,
                current.capabilities.maxZoomRatio
            )
            current.copy(zoomRatio = target)
        }
    }

    private var focusRequestCounter = 0L

    fun requestManualFocus(normalizedX: Float, normalizedY: Float) {
        val nx = normalizedX.coerceIn(0f, 1f)
        val ny = normalizedY.coerceIn(0f, 1f)
        val request = CameraFocusRequest(
            normalizedX = nx,
            normalizedY = ny,
            timestampMs = ++focusRequestCounter
        )
        AppLog.d("CameraViewModel", "Manual focus requested at (${(nx * 100).toInt()}%, ${(ny * 100).toInt()}%)")
        _controlsState.update { it.copy(focusRequest = request) }
    }

    fun clearFocusIndicator() {
        _controlsState.update { it.copy(focusRequest = null) }
    }

    fun toggleGrid() {
        _controlsState.update { it.copy(showGrid = !it.showGrid) }
    }

    fun toggleControlsPanel() {
        _controlsState.update { it.copy(showControlsPanel = !it.showControlsPanel) }
    }

    fun updateCapabilities(capabilities: CameraCapabilities) {
        _controlsState.update { current ->
            val clampedZoom = current.zoomRatio.coerceIn(
                capabilities.minZoomRatio,
                capabilities.maxZoomRatio
            )
            val flash = if (capabilities.hasFlashUnit) current.flashMode else CameraFlashMode.OFF
            current.copy(
                capabilities = capabilities,
                zoomRatio = clampedZoom,
                flashMode = flash
            )
        }
    }

    fun updateLiveBounds(bounds: LiveDetectedBounds?) {
        _controlsState.update { it.copy(liveBounds = bounds) }
    }

    fun onPhotoCaptured(tempImagePath: String) {
        viewModelScope.launch {
            _uiState.value = CameraUiState.Processing

            try {
                withContext(Dispatchers.IO) {
                    val permanentPath = storage.createDocumentImagePath()
                    val copied = storage.copyFile(tempImagePath, permanentPath, overwrite = true)
                    if (!copied) {
                        throw IllegalStateException("Failed to copy captured photo from $tempImagePath")
                    }
                    storage.deleteFile(tempImagePath)
                    AppLog.d("CameraViewModel", "Captured photo saved to $permanentPath")

                    withContext(Dispatchers.Main) {
                        _uiState.value = CameraUiState.PhotoCaptured(permanentPath)
                    }
                }
            } catch (e: Exception) {
                AppLog.e("CameraViewModel", "Photo capture failed", e)
                _uiState.value = CameraUiState.Error(e.message ?: "Unknown error occurred")
            }
        }
    }

    fun onCaptureError(message: String) {
        AppLog.e("CameraViewModel", "Camera error: $message")
        _uiState.value = CameraUiState.Error(message)
    }

    fun resetState() {
        _uiState.value = CameraUiState.Ready
    }
}

data class CameraControlsState(
    val flashMode: CameraFlashMode = CameraFlashMode.OFF,
    val zoomRatio: Float = 1.0f,
    val focusRequest: CameraFocusRequest? = null,
    val liveBounds: LiveDetectedBounds? = null,
    val showGrid: Boolean = false,
    val showControlsPanel: Boolean = false,
    val capabilities: CameraCapabilities = CameraCapabilities()
)

sealed class CameraUiState {
    data object Ready : CameraUiState()
    data object Processing : CameraUiState()
    data class PhotoCaptured(val imagePath: String) : CameraUiState()
    data class Error(val message: String) : CameraUiState()
}
