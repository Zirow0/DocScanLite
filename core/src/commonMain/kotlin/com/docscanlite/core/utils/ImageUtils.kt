package com.docscanlite.core.utils

import com.docscanlite.core.graphics.PlatformBitmap

/**
 * Multiplatform image decoding, scaling, orientation handling, and JPEG encoding
 */
expect object ImageUtils {
    fun getImageDimensions(path: String): Pair<Int, Int>
    fun getOrientedImageDimensions(path: String): Pair<Int, Int>
    fun createThumbnail(sourcePath: String, thumbnailPath: String, maxSize: Int = 512): Boolean
    fun loadBitmapWithOrientation(path: String, maxSize: Int): PlatformBitmap
    fun loadScaledBitmap(path: String, reqWidth: Int, reqHeight: Int): PlatformBitmap?
    fun loadBitmapFromPath(path: String, maxSize: Int = 2048): PlatformBitmap?
    fun saveBitmap(bitmap: PlatformBitmap, destinationPath: String, quality: Int = 95): Boolean
}
