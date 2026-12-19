package com.docscanlite.ui.screens.edit.rotate

import androidx.lifecycle.ViewModel
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.core.utils.ImageUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

class RotateViewModel(
    private val storage: AppStorage
) : ViewModel() {

    private val _rotationAngle = MutableStateFlow(0f)
    val rotationAngle: StateFlow<Float> = _rotationAngle.asStateFlow()

    fun setRotationAngleFromDatabase(angle: Float) {
        _rotationAngle.value = angle
    }

    suspend fun rotateImage(sourcePath: String, degrees: Float): RotateResult? = withContext(Dispatchers.IO) {
        try {
            val bitmap = ImageUtils.loadBitmapFromPath(sourcePath, maxSize = 4096)
                ?: return@withContext null

            val rotatedBitmap = bitmap.rotate(degrees)
            val rotatedPath = storage.createDocumentImagePath()
            ImageUtils.saveBitmap(rotatedBitmap, rotatedPath)

            val newAngle = (_rotationAngle.value + degrees) % 360f
            withContext(Dispatchers.Main) {
                _rotationAngle.value = if (newAngle < 0) newAngle + 360f else newAngle
            }

            val result = RotateResult(
                newPath = rotatedPath,
                newWidth = rotatedBitmap.width,
                newHeight = rotatedBitmap.height
            )

            if (rotatedBitmap !== bitmap) bitmap.recycle()
            rotatedBitmap.recycle()
            result
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun setRotationAngle(angle: Float) {
        _rotationAngle.value = angle
    }
}

data class RotateResult(
    val newPath: String,
    val newWidth: Int,
    val newHeight: Int
)
