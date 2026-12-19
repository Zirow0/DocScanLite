package com.docscanlite.ui.screens.edit.bounds

import androidx.lifecycle.ViewModel
import com.docscanlite.core.graphics.Point2f
import com.docscanlite.core.utils.AppStorage
import com.docscanlite.core.utils.ImageUtils
import com.docscanlite.imageprocessing.transform.PerspectiveTransform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.abs

class BoundsViewModel(
    private val storage: AppStorage,
    private val perspectiveTransform: PerspectiveTransform
) : ViewModel() {

    private val _corners = MutableStateFlow<List<Point2f>>(emptyList())
    val corners: StateFlow<List<Point2f>> = _corners.asStateFlow()

    private val _originalImageWidth = MutableStateFlow(0)
    val originalImageWidth: StateFlow<Int> = _originalImageWidth.asStateFlow()

    private val _originalImageHeight = MutableStateFlow(0)
    val originalImageHeight: StateFlow<Int> = _originalImageHeight.asStateFlow()

    private val _boundsApplied = MutableStateFlow(false)
    val boundsApplied: StateFlow<Boolean> = _boundsApplied.asStateFlow()

    private var lastAppliedCorners: List<Point2f> = emptyList()

    fun setCorners(corners: List<Point2f>) {
        _corners.value = corners
    }

    fun setImageDimensions(width: Int, height: Int) {
        _originalImageWidth.value = width
        _originalImageHeight.value = height
    }

    fun setBoundsApplied(applied: Boolean) {
        _boundsApplied.value = applied
        if (applied) {
            lastAppliedCorners = _corners.value.map { Point2f(it.x, it.y) }
        }
    }

    fun updateCorner(index: Int, newPosition: Point2f) {
        val currentCorners = _corners.value.toMutableList()
        if (index in currentCorners.indices) {
            currentCorners[index] = newPosition
            _corners.value = currentCorners
            if (cornersChanged()) {
                _boundsApplied.value = false
            }
        }
    }

    private fun cornersChanged(): Boolean {
        if (lastAppliedCorners.size != _corners.value.size) return true
        return _corners.value.zip(lastAppliedCorners).any { (current, applied) ->
            abs(current.x - applied.x) > 1f || abs(current.y - applied.y) > 1f
        }
    }

    suspend fun applyBoundsTransform(imagePath: String): String? = withContext(Dispatchers.IO) {
        try {
            val bitmap = ImageUtils.loadBitmapFromPath(imagePath, maxSize = 4096)
                ?: return@withContext null

            val transformedBitmap = perspectiveTransform.transform(bitmap, _corners.value)
            bitmap.recycle()

            if (transformedBitmap == null) return@withContext null

            val croppedPath = storage.createDocumentImagePath()
            ImageUtils.saveBitmap(transformedBitmap, croppedPath)

            withContext(Dispatchers.Main) {
                _boundsApplied.value = true
                lastAppliedCorners = _corners.value.map { Point2f(it.x, it.y) }
            }

            transformedBitmap.recycle()
            croppedPath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun getCornersAsList(): List<Float>? =
        if (_corners.value.size == 4) _corners.value.flatMap { listOf(it.x, it.y) } else null
}
