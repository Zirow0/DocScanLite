package com.docscanlite.ui.screens.edit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docscanlite.core.graphics.CurvedDocumentBounds
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Point2f
import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.core.utils.ImageUtils
import com.docscanlite.core.utils.PlatformTime
import com.docscanlite.domain.common.Result
import com.docscanlite.domain.model.Document
import com.docscanlite.domain.repository.DocumentRepository
import com.docscanlite.domain.usecase.SaveDocumentUseCase
import com.docscanlite.imageprocessing.ImageProcessor
import com.docscanlite.imageprocessing.detector.DocumentBoundsDetector
import com.docscanlite.imageprocessing.transform.PerspectiveTransform
import com.docscanlite.ui.screens.edit.adjust.AdjustViewModel
import com.docscanlite.ui.screens.edit.bounds.BoundsViewModel
import com.docscanlite.ui.screens.edit.crop.CropViewModel
import com.docscanlite.ui.screens.edit.filter.FilterViewModel
import com.docscanlite.ui.screens.edit.rotate.RotateViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

class EditViewModel(
    private val storage: AppStorage,
    private val boundsDetector: DocumentBoundsDetector,
    private val perspectiveTransform: PerspectiveTransform,
    private val saveDocumentUseCase: SaveDocumentUseCase,
    private val documentRepository: DocumentRepository
) : ViewModel() {

    private val boundsViewModel = BoundsViewModel(storage, perspectiveTransform)
    private val filterViewModel = FilterViewModel()
    private val adjustViewModel = AdjustViewModel()
    private val rotateViewModel = RotateViewModel(storage)
    private val cropViewModel = CropViewModel()

    private var currentDocumentId: String? = null
    private var savedOriginalPath: String? = null

    private val _uiState = MutableStateFlow<EditUiState>(EditUiState.Loading)
    val uiState: StateFlow<EditUiState> = _uiState.asStateFlow()

    private val _originalImagePath = MutableStateFlow<String?>(null)
    val originalImagePath: StateFlow<String?> = _originalImagePath.asStateFlow()

    private val _croppedImagePath = MutableStateFlow<String?>(null)
    val croppedImagePath: StateFlow<String?> = _croppedImagePath.asStateFlow()

    private val _imageWidth = MutableStateFlow(0)
    val imageWidth: StateFlow<Int> = _imageWidth.asStateFlow()

    private val _imageHeight = MutableStateFlow(0)
    val imageHeight: StateFlow<Int> = _imageHeight.asStateFlow()

    private val _documentName = MutableStateFlow<String?>(null)
    val documentName: StateFlow<String?> = _documentName.asStateFlow()

    private val _originalPreviewBitmap = MutableStateFlow<PlatformBitmap?>(null)
    val originalPreviewBitmap: StateFlow<PlatformBitmap?> = _originalPreviewBitmap.asStateFlow()

    private val _croppedPreviewBitmap = MutableStateFlow<PlatformBitmap?>(null)
    val croppedPreviewBitmap: StateFlow<PlatformBitmap?> = _croppedPreviewBitmap.asStateFlow()

    fun getBoundsViewModel() = boundsViewModel
    fun getFilterViewModel() = filterViewModel
    fun getAdjustViewModel() = adjustViewModel
    fun getRotateViewModel() = rotateViewModel
    fun getCropViewModel() = cropViewModel

    fun loadDocumentById(documentId: String) {
        viewModelScope.launch {
            _uiState.value = EditUiState.Loading

            when (val result = documentRepository.getDocumentById(documentId)) {
                is Result.Success -> {
                    withContext(Dispatchers.IO) {
                        val document = result.data
                        currentDocumentId = document.id

                        val originalExists = storage.fileExists(document.originalPath)
                        if (originalExists) {
                            _originalImagePath.value = document.originalPath
                            savedOriginalPath = document.originalPath
                        } else {
                            _originalImagePath.value = document.processedPath
                            savedOriginalPath = document.processedPath
                        }
                        _croppedImagePath.value = document.processedPath

                        withContext(Dispatchers.Main) {
                            _documentName.value = document.name
                        }

                        val pathToLoad = if (originalExists) document.originalPath else (document.processedPath ?: "")
                        val (width, height) = ImageUtils.getOrientedImageDimensions(pathToLoad)

                        withContext(Dispatchers.Main) {
                            _imageWidth.value = width
                            _imageHeight.value = height
                        }

                        if (originalExists) {
                            val originalBmp = ImageUtils.loadBitmapFromPath(document.originalPath, maxSize = 4096)
                            withContext(Dispatchers.Main) {
                                _originalPreviewBitmap.value = originalBmp
                            }
                        }

                        val procPath = document.processedPath
                        if (procPath != null && storage.fileExists(procPath)) {
                            val croppedBmp = ImageUtils.loadBitmapFromPath(procPath, maxSize = 4096)
                            withContext(Dispatchers.Main) {
                                _croppedPreviewBitmap.value = croppedBmp
                                if (!originalExists) {
                                    _originalPreviewBitmap.value = croppedBmp
                                }
                            }
                        }

                        val bounds = document.bounds
                        val parsedCurved = bounds?.let { CurvedDocumentBounds.fromFloatList(it) }
                        if (parsedCurved != null) {
                            boundsViewModel.setCurvedBounds(
                                bounds = parsedCurved,
                                enableCurvedMode = bounds.size == 24 || !parsedCurved.isEffectivelyStraight(3f),
                                mode = if (bounds.size == 24) "saved_curved" else "saved_quad"
                            )
                            boundsViewModel.setBoundsApplied(true)
                            boundsViewModel.setImageDimensions(width, height)
                        } else {
                            val bitmap = ImageUtils.loadBitmapFromPath(pathToLoad, maxSize = 2048)
                            if (bitmap != null) {
                                val detected = boundsDetector.detectCurvedBounds(bitmap)
                                boundsViewModel.setCurvedBounds(
                                    bounds = detected.curvedBounds,
                                    enableCurvedMode = !detected.curvedBounds.isEffectivelyStraight(3f),
                                    mode = detected.mode
                                )
                                boundsViewModel.setImageDimensions(bitmap.width, bitmap.height)
                                bitmap.recycle()
                            }
                        }

                        withContext(Dispatchers.Main) {
                            document.filterName?.let { name ->
                                FilterOption.entries.find { it.name == name }
                            }?.let { filterViewModel.setFilterFromDatabase(it) }

                            adjustViewModel.setAdjustmentsFromDatabase(
                                document.brightness,
                                document.contrast,
                                document.saturation
                            )
                            cropViewModel.setCropBoundsFromDatabase(document.cropBounds)
                            rotateViewModel.setRotationAngleFromDatabase(document.rotationAngle)

                            _uiState.value = EditUiState.Ready

                            if (filterViewModel.selectedFilter.value != FilterOption.NONE ||
                                adjustViewModel.brightness.value != 0f ||
                                adjustViewModel.contrast.value != 0f ||
                                adjustViewModel.saturation.value != 1f
                            ) {
                                generatePreview()
                            }
                        }
                    }
                }
                is Result.Error -> {
                    _uiState.value = EditUiState.Error(
                        result.exception.message ?: "Не вдалося завантажити документ"
                    )
                }
                is Result.Loading -> {}
            }
        }
    }

    fun loadImageFromPath(imagePath: String) {
        viewModelScope.launch {
            _uiState.value = EditUiState.Loading

            try {
                withContext(Dispatchers.IO) {
                    if (!storage.fileExists(imagePath)) {
                        withContext(Dispatchers.Main) {
                            _uiState.value = EditUiState.Error("Файл не знайдено: $imagePath")
                        }
                        return@withContext
                    }

                    val (width, height) = ImageUtils.getOrientedImageDimensions(imagePath)
                    withContext(Dispatchers.Main) {
                        _originalImagePath.value = imagePath
                        savedOriginalPath = imagePath
                        _imageWidth.value = width
                        _imageHeight.value = height
                    }

                    val originalBmp = ImageUtils.loadBitmapFromPath(imagePath, maxSize = 4096)
                    withContext(Dispatchers.Main) {
                        _originalPreviewBitmap.value = originalBmp
                        _croppedPreviewBitmap.value = null
                    }

                    val detectionBitmap = ImageUtils.loadBitmapFromPath(imagePath, maxSize = 2048)
                    if (detectionBitmap != null) {
                        val detected = boundsDetector.detectCurvedBounds(detectionBitmap)
                        AppLog.d(
                            "EditViewModel",
                            "Auto-detected curved bounds mode=${detected.mode} confidence=${detected.confidence} straight=${detected.curvedBounds.isEffectivelyStraight(3f)}"
                        )
                        boundsViewModel.setImageDimensions(detectionBitmap.width, detectionBitmap.height)
                        boundsViewModel.setCurvedBounds(
                            bounds = detected.curvedBounds,
                            enableCurvedMode = !detected.curvedBounds.isEffectivelyStraight(3f),
                            mode = detected.mode
                        )
                        detectionBitmap.recycle()

                        withContext(Dispatchers.Main) {
                            _uiState.value = EditUiState.Ready
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            _uiState.value = EditUiState.Error("Не вдалося завантажити зображення")
                        }
                    }
                }
            } catch (e: Exception) {
                _uiState.value = EditUiState.Error(e.message ?: "Невідома помилка")
            }
        }
    }

    fun applyBounds() {
        val imagePath = _originalImagePath.value ?: return

        viewModelScope.launch {
            _uiState.value = EditUiState.ProcessingBounds

            val croppedPath = boundsViewModel.applyBoundsTransform(imagePath)
            if (croppedPath != null) {
                _croppedImagePath.value = croppedPath
                withContext(Dispatchers.IO) {
                    val (width, height) = ImageUtils.getOrientedImageDimensions(croppedPath)
                    val croppedBmp = ImageUtils.loadBitmapFromPath(croppedPath, maxSize = 4096)
                    withContext(Dispatchers.Main) {
                        _imageWidth.value = width
                        _imageHeight.value = height
                        val old = _croppedPreviewBitmap.value
                        _croppedPreviewBitmap.value = croppedBmp
                        old?.recycle()
                    }
                }
                _uiState.value = EditUiState.Ready
            } else {
                _uiState.value = EditUiState.Error("Не вдалося трансформувати зображення")
            }
        }
    }

    fun applyCrop() {
        val cropBounds = cropViewModel.cropState.value.bounds ?: return
        val sourcePath = _croppedImagePath.value ?: _originalImagePath.value ?: return
        if (cropViewModel.cropState.value.mode == CropMode.NONE) return

        viewModelScope.launch {
            _uiState.value = EditUiState.ProcessingBounds
            try {
                withContext(Dispatchers.IO) {
                    val sourceBitmap = ImageUtils.loadBitmapFromPath(sourcePath, maxSize = 4096)
                        ?: return@withContext
                    val croppedBitmap = ImageProcessor.cropAndProcess(
                        sourceBitmap,
                        cropBounds.left,
                        cropBounds.top,
                        cropBounds.right,
                        cropBounds.bottom,
                        ImageProcessor.ProcessingOptions()
                    )
                    val croppedPath = storage.createDocumentImagePath()
                    ImageUtils.saveBitmap(croppedBitmap, croppedPath)

                    withContext(Dispatchers.Main) {
                        _croppedImagePath.value = croppedPath
                        _imageWidth.value = croppedBitmap.width
                        _imageHeight.value = croppedBitmap.height
                        val old = _croppedPreviewBitmap.value
                        _croppedPreviewBitmap.value = croppedBitmap
                        old?.recycle()
                        _uiState.value = EditUiState.Ready
                    }
                    sourceBitmap.recycle()
                }
            } catch (e: Exception) {
                _uiState.value = EditUiState.Error("Не вдалося обрізати зображення: ${e.message}")
            }
        }
    }

    fun rotateImage(degrees: Float) {
        val sourcePath = _croppedImagePath.value ?: _originalImagePath.value ?: return

        viewModelScope.launch {
            val result = rotateViewModel.rotateImage(sourcePath, degrees)
            if (result != null) {
                _croppedImagePath.value = result.newPath
                _imageWidth.value = result.newWidth
                _imageHeight.value = result.newHeight
                withContext(Dispatchers.IO) {
                    val croppedBmp = ImageUtils.loadBitmapFromPath(result.newPath, maxSize = 4096)
                    withContext(Dispatchers.Main) {
                        val old = _croppedPreviewBitmap.value
                        _croppedPreviewBitmap.value = croppedBmp
                        old?.recycle()
                    }
                }
                generatePreview()
            }
        }
    }

    fun generatePreview() {
        val imagePath = _croppedImagePath.value ?: _originalImagePath.value
        filterViewModel.generatePreview(
            imagePath,
            adjustViewModel.brightness.value,
            adjustViewModel.contrast.value,
            adjustViewModel.saturation.value
        )
    }

    fun saveDocument() {
        viewModelScope.launch {
            if (cropViewModel.cropState.value.mode != CropMode.NONE &&
                cropViewModel.cropState.value.bounds != null
            ) {
                applyCropAndSave()
                return@launch
            }

            if (!boundsViewModel.boundsApplied.value && boundsViewModel.corners.value.size == 4) {
                applyBoundsAndSave()
                return@launch
            }

            performSave()
        }
    }

    private fun applyCropAndSave() {
        val cropBounds = cropViewModel.cropState.value.bounds ?: return
        val sourcePath = _croppedImagePath.value ?: _originalImagePath.value ?: return
        if (cropViewModel.cropState.value.mode == CropMode.NONE) {
            performSave()
            return
        }

        viewModelScope.launch {
            _uiState.value = EditUiState.ProcessingBounds
            try {
                withContext(Dispatchers.IO) {
                    val sourceBitmap = ImageUtils.loadBitmapFromPath(sourcePath, maxSize = 4096)
                        ?: return@withContext
                    val croppedBitmap = ImageProcessor.cropAndProcess(
                        sourceBitmap,
                        cropBounds.left,
                        cropBounds.top,
                        cropBounds.right,
                        cropBounds.bottom,
                        ImageProcessor.ProcessingOptions()
                    )
                    sourceBitmap.recycle()

                    val croppedPath = storage.createDocumentImagePath()
                    ImageUtils.saveBitmap(croppedBitmap, croppedPath)
                    _croppedImagePath.value = croppedPath
                    _imageWidth.value = croppedBitmap.width
                    _imageHeight.value = croppedBitmap.height

                    withContext(Dispatchers.Main) {
                        val old = _croppedPreviewBitmap.value
                        _croppedPreviewBitmap.value = croppedBitmap
                        old?.recycle()
                    }
                    cropViewModel.setCropPreset(CropPreset.NONE, 0, 0)
                    _uiState.value = EditUiState.Ready

                    withContext(Dispatchers.Main) {
                        performSave()
                    }
                }
            } catch (e: Exception) {
                _uiState.value = EditUiState.Error("Не вдалося обрізати зображення: ${e.message}")
            }
        }
    }

    private fun applyBoundsAndSave() {
        val imagePath = _originalImagePath.value ?: return
        viewModelScope.launch {
            _uiState.value = EditUiState.ProcessingBounds
            val croppedPath = boundsViewModel.applyBoundsTransform(imagePath)
            if (croppedPath != null) {
                _croppedImagePath.value = croppedPath
                performSave()
            } else {
                _uiState.value = EditUiState.Error("Не вдалося трансформувати зображення")
            }
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun performSave() {
        viewModelScope.launch {
            _uiState.value = EditUiState.Saving

            try {
                withContext(Dispatchers.IO) {
                    val processedImagePath = _croppedImagePath.value ?: _originalImagePath.value
                    if (processedImagePath == null) {
                        withContext(Dispatchers.Main) {
                            _uiState.value = EditUiState.Error("Немає зображення для збереження")
                        }
                        return@withContext
                    }

                    val needsProcessing = filterViewModel.selectedFilter.value != FilterOption.NONE ||
                        adjustViewModel.brightness.value != 0f ||
                        adjustViewModel.contrast.value != 0f ||
                        adjustViewModel.saturation.value != 1f

                    val bitmap: PlatformBitmap = if (needsProcessing) {
                        val highResBitmap = ImageUtils.loadBitmapFromPath(processedImagePath, maxSize = 4096)
                            ?: return@withContext
                        val options = ImageProcessor.ProcessingOptions(
                            filter = mapFilterOption(filterViewModel.selectedFilter.value),
                            brightness = adjustViewModel.brightness.value,
                            contrast = adjustViewModel.contrast.value,
                            saturation = adjustViewModel.saturation.value
                        )
                        val processedBitmap = ImageProcessor.processBitmap(highResBitmap, options)
                        if (processedBitmap !== highResBitmap) {
                            highResBitmap.recycle()
                        }
                        processedBitmap
                    } else {
                        ImageUtils.loadBitmapFromPath(processedImagePath, maxSize = 4096)
                            ?: return@withContext
                    }

                    val now = PlatformTime.nowMillis()
                    val docId = currentDocumentId ?: Uuid.random().toString()
                    val permanentOriginalPath = savedOriginalPath ?: _originalImagePath.value ?: processedImagePath

                    val processedPath = storage.createDocumentImagePath()
                    ImageUtils.saveBitmap(bitmap, processedPath)

                    val thumbnailPath = storage.createThumbnailPath(docId)
                    ImageUtils.createThumbnail(processedPath, thumbnailPath)

                    val document = Document(
                        id = docId,
                        name = _documentName.value?.takeIf { it.isNotBlank() } ?: "Document_$now",
                        createdAt = now,
                        modifiedAt = now,
                        originalPath = permanentOriginalPath,
                        processedPath = processedPath,
                        thumbnailPath = thumbnailPath,
                        ocrText = null,
                        fileSize = storage.fileSize(processedPath),
                        width = bitmap.width,
                        height = bitmap.height,
                        tags = emptyList(),
                        bounds = boundsViewModel.getCornersAsList(),
                        filterName = filterViewModel.selectedFilter.value.name,
                        brightness = adjustViewModel.brightness.value,
                        contrast = adjustViewModel.contrast.value,
                        saturation = adjustViewModel.saturation.value,
                        cropBounds = cropViewModel.cropBounds.value,
                        rotationAngle = rotateViewModel.rotationAngle.value
                    )

                    bitmap.recycle()

                    when (val result = saveDocumentUseCase(document)) {
                        is Result.Success -> {
                            AppLog.d("EditViewModel", "Saved document id=${document.id} filter=${document.filterName} path=$processedPath")
                            withContext(Dispatchers.Main) {
                                _uiState.value = EditUiState.Saved(document.id)
                            }
                        }
                        is Result.Error -> {
                            withContext(Dispatchers.Main) {
                                _uiState.value = EditUiState.Error(
                                    result.exception.message ?: "Не вдалося зберегти документ"
                                )
                            }
                        }
                        is Result.Loading -> {}
                    }
                }
            } catch (e: Exception) {
                AppLog.e("EditViewModel", "Save failed", e)
                _uiState.value = EditUiState.Error(e.message ?: "Невідома помилка")
            }
        }
    }

    fun setDocumentName(name: String) {
        _documentName.value = name.trim()
    }

    private fun mapFilterOption(option: FilterOption): ImageProcessor.FilterType = when (option) {
        FilterOption.NONE -> ImageProcessor.FilterType.NONE
        FilterOption.AUTO_ENHANCE -> ImageProcessor.FilterType.AUTO_ENHANCE
        FilterOption.BLACK_AND_WHITE -> ImageProcessor.FilterType.BLACK_AND_WHITE
        FilterOption.GRAYSCALE -> ImageProcessor.FilterType.GRAYSCALE
        FilterOption.SEPIA -> ImageProcessor.FilterType.SEPIA
        FilterOption.DOCUMENT -> ImageProcessor.FilterType.AUTO_ENHANCE
    }

    override fun onCleared() {
        super.onCleared()
        filterViewModel.clearPreview()
        _originalPreviewBitmap.value?.recycle()
        _originalPreviewBitmap.value = null
        _croppedPreviewBitmap.value?.recycle()
        _croppedPreviewBitmap.value = null
    }
}
