package com.docscanlite.imageprocessing.detector

import com.docscanlite.core.graphics.CurvedDocumentBounds
import com.docscanlite.core.graphics.PlatformBitmap

/**
 * Multiplatform bridge to the zero-dependency C++17 GrabCut curved document boundary detector
 * (`libdocscan_core.so`).
 *
 * Returns `null` when the native library is unavailable on the current platform so callers
 * seamlessly fall back to the pure-Kotlin detector.
 */
expect object NativeGrabCutBridge {
    val isAvailable: Boolean

    fun detectCurvedBounds(
        bitmap: PlatformBitmap,
        maxDim: Int = 200,
        iterations: Int = 3
    ): Pair<CurvedDocumentBounds, Float>?
}
