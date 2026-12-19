package com.docscanlite.ui.screens.edit.filter

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.utils.ImageUtils
import com.docscanlite.imageprocessing.ImageProcessor
import com.docscanlite.ui.screens.edit.FilterOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FilterViewModel : ViewModel() {

    private val _selectedFilter = MutableStateFlow(FilterOption.NONE)
    val selectedFilter: StateFlow<FilterOption> = _selectedFilter.asStateFlow()

    private val _previewBitmap = MutableStateFlow<PlatformBitmap?>(null)
    val previewBitmap: StateFlow<PlatformBitmap?> = _previewBitmap.asStateFlow()

    private var previewJob: Job? = null

    fun setFilterFromDatabase(filter: FilterOption) {
        _selectedFilter.value = filter
    }

    fun setFilter(
        filter: FilterOption,
        imagePath: String?,
        brightness: Float = 0f,
        contrast: Float = 0f,
        saturation: Float = 1f
    ) {
        _selectedFilter.value = filter
        generatePreview(imagePath, brightness, contrast, saturation)
    }

    fun generatePreview(
        imagePath: String?,
        brightness: Float = 0f,
        contrast: Float = 0f,
        saturation: Float = 1f
    ) {
        previewJob?.cancel()
        if (imagePath == null) return

        val needsProcessing = _selectedFilter.value != FilterOption.NONE ||
            brightness != 0f ||
            contrast != 0f ||
            saturation != 1f

        if (!needsProcessing) {
            clearPreview()
            return
        }

        previewJob = viewModelScope.launch {
            try {
                val processedBitmap = withContext(Dispatchers.IO) {
                    val bitmap = ImageUtils.loadBitmapFromPath(imagePath, maxSize = 1024)
                        ?: return@withContext null

                    val options = ImageProcessor.ProcessingOptions(
                        filter = mapFilterOption(_selectedFilter.value),
                        brightness = brightness,
                        contrast = contrast,
                        saturation = saturation
                    )

                    val out = ImageProcessor.processBitmap(bitmap, options)
                    if (out !== bitmap) {
                        bitmap.recycle()
                    }
                    out
                }

                val old = _previewBitmap.value
                _previewBitmap.value = processedBitmap
                if (old != null && old !== processedBitmap) {
                    old.recycle()
                }
            } catch (e: Exception) {
                e.printStackTrace()
                clearPreview()
            }
        }
    }

    fun clearPreview() {
        val old = _previewBitmap.value
        _previewBitmap.value = null
        old?.recycle()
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
        clearPreview()
    }
}
