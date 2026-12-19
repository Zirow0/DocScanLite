package com.docscanlite.ui.screens.boundsedit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docscanlite.core.graphics.Point2f
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.core.utils.ImageUtils
import com.docscanlite.core.utils.PlatformTime
import com.docscanlite.domain.common.Result
import com.docscanlite.domain.model.Document
import com.docscanlite.domain.usecase.SaveDocumentUseCase
import com.docscanlite.imageprocessing.detector.DocumentBoundsDetector
import com.docscanlite.imageprocessing.transform.PerspectiveTransform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class BoundsEditViewModel(
    private val storage: AppStorage,
    private val boundsDetector: DocumentBoundsDetector,
    private val perspectiveTransform: PerspectiveTransform,
    private val saveDocumentUseCase: SaveDocumentUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow<BoundsEditUiState>(BoundsEditUiState.Loading)
    val uiState: StateFlow<BoundsEditUiState> = _uiState.asStateFlow()

    private val _corners = MutableStateFlow<List<Point2f>>(emptyList())
    val corners: StateFlow<List<Point2f>> = _corners.asStateFlow()

    private var currentImageWidth: Int = 0
    private var currentImageHeight: Int = 0

    fun loadImage(imagePath: String) {
        viewModelScope.launch {
            _uiState.value = BoundsEditUiState.Loading
            try {
                withContext(Dispatchers.IO) {
                    val bitmap = ImageUtils.loadBitmapFromPath(imagePath, maxSize = 2048)
                    if (bitmap != null) {
                        currentImageWidth = bitmap.width
                        currentImageHeight = bitmap.height
                        val detected = boundsDetector.detectBounds(bitmap)
                        val w = bitmap.width
                        val h = bitmap.height
                        bitmap.recycle()
                        withContext(Dispatchers.Main) {
                            _corners.value = detected
                            _uiState.value = BoundsEditUiState.Ready(imagePath, w, h)
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            _uiState.value = BoundsEditUiState.Error("Failed to load image")
                        }
                    }
                }
            } catch (e: Exception) {
                _uiState.value = BoundsEditUiState.Error(e.message ?: "Unknown error occurred")
            }
        }
    }

    fun updateCorner(index: Int, newPosition: Point2f) {
        val currentCorners = _corners.value.toMutableList()
        if (index in currentCorners.indices) {
            val minMargin = 10f
            val maxX = (currentImageWidth - minMargin).coerceAtLeast(minMargin)
            val maxY = (currentImageHeight - minMargin).coerceAtLeast(minMargin)
            currentCorners[index] = Point2f(
                newPosition.x.coerceIn(minMargin, maxX),
                newPosition.y.coerceIn(minMargin, maxY)
            )
            _corners.value = currentCorners
        }
    }

    fun confirmBounds(imagePath: String) {
        viewModelScope.launch {
            _uiState.value = BoundsEditUiState.Processing
            try {
                withContext(Dispatchers.IO) {
                    val bitmap = ImageUtils.loadBitmapFromPath(imagePath, maxSize = 4096)
                    if (bitmap == null) {
                        withContext(Dispatchers.Main) {
                            _uiState.value = BoundsEditUiState.Error("Failed to load image")
                        }
                        return@withContext
                    }

                    val transformedBitmap = perspectiveTransform.transform(bitmap, _corners.value)
                    bitmap.recycle()

                    if (transformedBitmap == null) {
                        withContext(Dispatchers.Main) {
                            _uiState.value = BoundsEditUiState.Error("Failed to transform image")
                        }
                        return@withContext
                    }

                    val now = PlatformTime.nowMillis()
                    val processedPath = storage.createDocumentImagePath()
                    ImageUtils.saveBitmap(transformedBitmap, processedPath)

                    val thumbnailPath = storage.createThumbnailPath(now.toString())
                    ImageUtils.createThumbnail(processedPath, thumbnailPath)

                    val document = Document(
                        name = "Document_$now",
                        createdAt = now,
                        modifiedAt = now,
                        originalPath = imagePath,
                        processedPath = processedPath,
                        thumbnailPath = thumbnailPath,
                        ocrText = null,
                        fileSize = storage.fileSize(processedPath),
                        width = transformedBitmap.width,
                        height = transformedBitmap.height,
                        tags = emptyList()
                    )
                    transformedBitmap.recycle()

                    when (val result = saveDocumentUseCase(document)) {
                        is Result.Success -> {
                            withContext(Dispatchers.Main) {
                                _uiState.value = BoundsEditUiState.Success(document.id)
                            }
                        }
                        is Result.Error -> {
                            withContext(Dispatchers.Main) {
                                _uiState.value = BoundsEditUiState.Error(
                                    result.exception.message ?: "Failed to save document"
                                )
                            }
                        }
                        is Result.Loading -> {}
                    }
                }
            } catch (e: Exception) {
                _uiState.value = BoundsEditUiState.Error(e.message ?: "Unknown error occurred")
            }
        }
    }
}

sealed class BoundsEditUiState {
    data object Loading : BoundsEditUiState()
    data class Ready(val imagePath: String, val imageWidth: Int, val imageHeight: Int) : BoundsEditUiState()
    data object Processing : BoundsEditUiState()
    data class Success(val documentId: String) : BoundsEditUiState()
    data class Error(val message: String) : BoundsEditUiState()
}
