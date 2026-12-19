package com.docscanlite.ui.screens.camera

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.AppStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel for Camera Screen
 * Handles photo capture persistence and navigation to document editing
 */
class CameraViewModel(
    private val storage: AppStorage
) : ViewModel() {

    private val _uiState = MutableStateFlow<CameraUiState>(CameraUiState.Ready)
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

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

sealed class CameraUiState {
    data object Ready : CameraUiState()
    data object Processing : CameraUiState()
    data class PhotoCaptured(val imagePath: String) : CameraUiState()
    data class Error(val message: String) : CameraUiState()
}
