package com.docscanlite.core.utils

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.docscanlite.core.graphics.PlatformBitmap
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min

actual object ImageUtils {
    private const val THUMBNAIL_QUALITY = 85

    actual fun getImageDimensions(path: String): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        return Pair(options.outWidth, options.outHeight)
    }

    actual fun getOrientedImageDimensions(path: String): Pair<Int, Int> {
        val (width, height) = getImageDimensions(path)
        return when (getImageOrientation(path)) {
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE -> Pair(height, width)
            else -> Pair(width, height)
        }
    }

    private fun getImageOrientation(path: String): Int =
        try {
            ExifInterface(path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

    actual fun createThumbnail(sourcePath: String, thumbnailPath: String, maxSize: Int): Boolean =
        try {
            val bitmap = loadBitmapWithOrientation(sourcePath, maxSize)
            val dest = File(thumbnailPath)
            dest.parentFile?.mkdirs()
            FileOutputStream(dest).use { out ->
                bitmap.androidBitmap.compress(Bitmap.CompressFormat.JPEG, THUMBNAIL_QUALITY, out)
            }
            bitmap.recycle()
            true
        } catch (e: Exception) {
            false
        }

    actual fun loadBitmapWithOrientation(path: String, maxSize: Int): PlatformBitmap {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        val smallerSide = min(options.outWidth, options.outHeight)
        val scale = if (maxSize > 0) (smallerSide / maxSize).coerceAtLeast(1) else 1

        options.inJustDecodeBounds = false
        options.inSampleSize = scale
        val bitmap = BitmapFactory.decodeFile(path, options)
            ?: throw IllegalArgumentException("Failed to decode image: $path")
        return PlatformBitmap(rotateBitmapIfNeeded(bitmap, path))
    }

    private fun rotateBitmapIfNeeded(bitmap: Bitmap, path: String): Bitmap {
        val orientation = getImageOrientation(path)
        if (orientation == ExifInterface.ORIENTATION_NORMAL) return bitmap
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated != bitmap) bitmap.recycle()
        return rotated
    }

    actual fun loadScaledBitmap(path: String, reqWidth: Int, reqHeight: Int): PlatformBitmap? =
        try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, options)
            var inSampleSize = 1
            if (options.outHeight > reqHeight || options.outWidth > reqWidth) {
                val halfHeight = options.outHeight / 2
                val halfWidth = options.outWidth / 2
                while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                    inSampleSize *= 2
                }
            }
            options.inSampleSize = inSampleSize
            options.inJustDecodeBounds = false
            val decoded = BitmapFactory.decodeFile(path, options) ?: return null
            PlatformBitmap(rotateBitmapIfNeeded(decoded, path))
        } catch (e: Exception) {
            null
        }

    actual fun loadBitmapFromPath(path: String, maxSize: Int): PlatformBitmap? =
        try {
            loadBitmapWithOrientation(path, maxSize)
        } catch (e: Exception) {
            null
        }

    actual fun saveBitmap(bitmap: PlatformBitmap, destinationPath: String, quality: Int): Boolean =
        try {
            val dest = File(destinationPath)
            dest.parentFile?.mkdirs()
            FileOutputStream(dest).use { out ->
                val format = if (destinationPath.endsWith(".png", ignoreCase = true)) {
                    Bitmap.CompressFormat.PNG
                } else {
                    Bitmap.CompressFormat.JPEG
                }
                bitmap.androidBitmap.compress(format, quality, out)
            }
            true
        } catch (e: Exception) {
            false
        }
}
