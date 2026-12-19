package com.docscanlite.ui.screens.edit.bounds

import androidx.lifecycle.ViewModel
import com.docscanlite.core.graphics.CurvedDocumentBounds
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

    private val _curvedBounds = MutableStateFlow<CurvedDocumentBounds?>(null)
    val curvedBounds: StateFlow<CurvedDocumentBounds?> = _curvedBounds.asStateFlow()

    private val _isCurvedMode = MutableStateFlow(false)
    val isCurvedMode: StateFlow<Boolean> = _isCurvedMode.asStateFlow()

    private val _detectionMode = MutableStateFlow<String?>(null)
    val detectionMode: StateFlow<String?> = _detectionMode.asStateFlow()

    private val _originalImageWidth = MutableStateFlow(0)
    val originalImageWidth: StateFlow<Int> = _originalImageWidth.asStateFlow()

    private val _originalImageHeight = MutableStateFlow(0)
    val originalImageHeight: StateFlow<Int> = _originalImageHeight.asStateFlow()

    private val _boundsApplied = MutableStateFlow(false)
    val boundsApplied: StateFlow<Boolean> = _boundsApplied.asStateFlow()

    private var lastAppliedFloatBounds: List<Float> = emptyList()

    fun setCorners(corners: List<Point2f>) {
        _corners.value = corners
        if (corners.size == 4) {
            _curvedBounds.value = CurvedDocumentBounds.fromCorners(corners)
        } else {
            _curvedBounds.value = null
        }
    }

    fun setCurvedBounds(
        bounds: CurvedDocumentBounds,
        enableCurvedMode: Boolean = !bounds.isEffectivelyStraight(tolerancePx = 3f),
        mode: String? = null
    ) {
        _curvedBounds.value = bounds
        _corners.value = bounds.corners
        _isCurvedMode.value = enableCurvedMode
        if (mode != null) _detectionMode.value = mode
    }

    fun setCurvedMode(enabled: Boolean) {
        val current = _curvedBounds.value ?: (_corners.value.takeIf { it.size == 4 }?.let { CurvedDocumentBounds.fromCorners(it) })
        if (current != null && !enabled) {
            val flattened = current.flattenToStraight()
            _curvedBounds.value = flattened
            _corners.value = flattened.corners
        } else if (current != null && _curvedBounds.value == null) {
            _curvedBounds.value = current
        }
        _isCurvedMode.value = enabled
        if (boundsChanged()) {
            _boundsApplied.value = false
        }
    }

    fun flattenCurves() {
        val current = _curvedBounds.value ?: return
        val flattened = current.flattenToStraight()
        _curvedBounds.value = flattened
        _corners.value = flattened.corners
        if (boundsChanged()) {
            _boundsApplied.value = false
        }
    }

    fun setImageDimensions(width: Int, height: Int) {
        _originalImageWidth.value = width
        _originalImageHeight.value = height
    }

    fun setBoundsApplied(applied: Boolean) {
        _boundsApplied.value = applied
        if (applied) {
            lastAppliedFloatBounds = getCornersAsList() ?: emptyList()
        }
    }

    fun updateCorner(index: Int, newPosition: Point2f) {
        val curved = _curvedBounds.value
        if (curved != null && index in 0..3) {
            val updated = curved.withCorner(index, newPosition)
            _curvedBounds.value = updated
            _corners.value = updated.corners
            if (boundsChanged()) {
                _boundsApplied.value = false
            }
            return
        }
        val currentCorners = _corners.value.toMutableList()
        if (index in currentCorners.indices) {
            currentCorners[index] = newPosition
            _corners.value = currentCorners
            if (boundsChanged()) {
                _boundsApplied.value = false
            }
        }
    }

    fun updateControlPoint(edgeIndex: Int, handleIndex: Int, newPosition: Point2f) {
        val current = _curvedBounds.value ?: return
        val updated = current.withControlPoint(edgeIndex, handleIndex, newPosition)
        _curvedBounds.value = updated
        _corners.value = updated.corners
        if (!_isCurvedMode.value) _isCurvedMode.value = true
        if (boundsChanged()) {
            _boundsApplied.value = false
        }
    }

    fun updateEdgeMidpoint(edgeIndex: Int, newMidpoint: Point2f) {
        val current = _curvedBounds.value ?: return
        val updated = current.withEdgeMidpoint(edgeIndex, newMidpoint)
        _curvedBounds.value = updated
        _corners.value = updated.corners
        if (!_isCurvedMode.value) _isCurvedMode.value = true
        if (boundsChanged()) {
            _boundsApplied.value = false
        }
    }

    private fun boundsChanged(): Boolean {
        val current = getCornersAsList() ?: return true
        if (lastAppliedFloatBounds.size != current.size) return true
        return current.zip(lastAppliedFloatBounds).any { (cur, applied) ->
            abs(cur - applied) > 1f
        }
    }

    suspend fun applyBoundsTransform(imagePath: String): String? = withContext(Dispatchers.IO) {
        try {
            val bitmap = ImageUtils.loadBitmapFromPath(imagePath, maxSize = 4096)
                ?: return@withContext null

            val curved = _curvedBounds.value
            val transformedBitmap = if (curved != null && _isCurvedMode.value && !curved.isEffectivelyStraight(2f)) {
                perspectiveTransform.transformCurved(bitmap, curved)
            } else {
                perspectiveTransform.transform(bitmap, _corners.value)
            }
            bitmap.recycle()

            if (transformedBitmap == null) return@withContext null

            val croppedPath = storage.createDocumentImagePath()
            ImageUtils.saveBitmap(transformedBitmap, croppedPath)

            withContext(Dispatchers.Main) {
                _boundsApplied.value = true
                lastAppliedFloatBounds = getCornersAsList() ?: emptyList()
            }

            transformedBitmap.recycle()
            croppedPath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun getCornersAsList(): List<Float>? {
        val curved = _curvedBounds.value
        if (curved != null && _isCurvedMode.value && !curved.isEffectivelyStraight(tolerancePx = 1f)) {
            return curved.toFloatList()
        }
        return if (_corners.value.size == 4) _corners.value.flatMap { listOf(it.x, it.y) } else null
    }
}
