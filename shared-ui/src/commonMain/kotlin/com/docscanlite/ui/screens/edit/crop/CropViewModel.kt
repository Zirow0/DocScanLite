package com.docscanlite.ui.screens.edit.crop

import androidx.lifecycle.ViewModel
import com.docscanlite.core.graphics.Rect2f
import com.docscanlite.ui.screens.edit.CropMode
import com.docscanlite.ui.screens.edit.CropPreset
import com.docscanlite.ui.screens.edit.CropState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class CropViewModel : ViewModel() {

    private val _cropState = MutableStateFlow(CropState())
    val cropState: StateFlow<CropState> = _cropState.asStateFlow()

    private val _cropBounds = MutableStateFlow<List<Float>?>(null)
    val cropBounds: StateFlow<List<Float>?> = _cropBounds.asStateFlow()

    fun setCropBoundsFromDatabase(bounds: List<Float>?) {
        _cropBounds.value = bounds
    }

    fun setCropPreset(preset: CropPreset, imageWidth: Int, imageHeight: Int) {
        val currentState = _cropState.value
        val newMode = when (preset) {
            CropPreset.NONE -> CropMode.NONE
            CropPreset.FREE -> CropMode.FREE
            else -> CropMode.PRESET
        }

        if (currentState.preset == preset && preset.canFlip && newMode == CropMode.PRESET) {
            val newIsVertical = !currentState.isVertical
            val newBounds = calculatePresetBounds(preset, newIsVertical, imageWidth, imageHeight)
            _cropState.value = currentState.copy(
                mode = newMode,
                isVertical = newIsVertical,
                bounds = newBounds
            )
            return
        }

        val newIsVertical = when {
            preset == CropPreset.FREE || preset == CropPreset.NONE -> currentState.isVertical
            preset.canFlip && currentState.mode == CropMode.PRESET -> currentState.isVertical
            else -> true
        }

        val newBounds = when (preset) {
            CropPreset.NONE -> null
            CropPreset.FREE -> currentState.bounds ?: Rect2f(0f, 0f, 1f, 1f)
            else -> calculatePresetBounds(preset, newIsVertical, imageWidth, imageHeight)
        }

        _cropState.value = currentState.copy(
            mode = newMode,
            preset = preset,
            isVertical = newIsVertical,
            bounds = newBounds
        )
    }

    fun updateCropBounds(newBounds: Rect2f) {
        _cropState.value = _cropState.value.copy(bounds = newBounds)
    }

    private fun calculatePresetBounds(
        preset: CropPreset,
        isVertical: Boolean,
        imageWidth: Int,
        imageHeight: Int
    ): Rect2f {
        val aspectRatio = preset.getAspectRatio(isVertical) ?: return Rect2f(0f, 0f, 1f, 1f)
        val imgWidth = imageWidth.toFloat()
        val imgHeight = imageHeight.toFloat()
        if (imgWidth <= 0 || imgHeight <= 0) return Rect2f(0f, 0f, 1f, 1f)

        val imageAspect = imgWidth / imgHeight
        val cropWidth: Float
        val cropHeight: Float

        if (aspectRatio > imageAspect) {
            cropWidth = 1f
            cropHeight = 1f / (aspectRatio / imageAspect)
        } else {
            cropHeight = 1f
            cropWidth = aspectRatio / imageAspect
        }

        val left = (1f - cropWidth) / 2f
        val top = (1f - cropHeight) / 2f
        return Rect2f(left, top, left + cropWidth, top + cropHeight)
    }

    fun setCropBounds(bounds: List<Float>?) {
        _cropBounds.value = bounds
    }
}
