package com.docscanlite.core.utils

import com.docscanlite.core.graphics.PlatformBitmap
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.FileImageOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

actual object ImageUtils {
    private const val THUMBNAIL_QUALITY = 85

    actual fun getImageDimensions(path: String): Pair<Int, Int> {
        val file = File(path)
        if (!file.exists()) return Pair(0, 0)
        ImageIO.createImageInputStream(file)?.use { stream ->
            val readers = ImageIO.getImageReaders(stream)
            if (readers.hasNext()) {
                val reader = readers.next()
                try {
                    reader.input = stream
                    return Pair(reader.getWidth(0), reader.getHeight(0))
                } finally {
                    reader.dispose()
                }
            }
        }
        val img = ImageIO.read(file) ?: return Pair(0, 0)
        return Pair(img.width, img.height)
    }

    actual fun getOrientedImageDimensions(path: String): Pair<Int, Int> =
        getImageDimensions(path)

    actual fun createThumbnail(sourcePath: String, thumbnailPath: String, maxSize: Int): Boolean =
        try {
            val bitmap = loadBitmapWithOrientation(sourcePath, maxSize)
            val saved = saveBitmap(bitmap, thumbnailPath, THUMBNAIL_QUALITY)
            bitmap.recycle()
            saved
        } catch (e: Exception) {
            false
        }

    actual fun loadBitmapWithOrientation(path: String, maxSize: Int): PlatformBitmap {
        val file = File(path)
        val raw = ImageIO.read(file)
            ?: throw IllegalArgumentException("Failed to decode image: $path")
        val argb = toArgb(raw)
        val smallerSide = min(argb.width, argb.height)
        if (maxSize > 0 && smallerSide > maxSize) {
            val ratio = maxSize.toDouble() / smallerSide.toDouble()
            val newW = (argb.width * ratio).roundToInt().coerceAtLeast(1)
            val newH = (argb.height * ratio).roundToInt().coerceAtLeast(1)
            return PlatformBitmap(argb).scale(newW, newH, filter = true)
        }
        return PlatformBitmap(argb)
    }

    actual fun loadScaledBitmap(path: String, reqWidth: Int, reqHeight: Int): PlatformBitmap? =
        try {
            val file = File(path)
            val raw = ImageIO.read(file) ?: return null
            val argb = PlatformBitmap(toArgb(raw))
            if (argb.width <= reqWidth && argb.height <= reqHeight) {
                argb
            } else {
                val ratio = min(
                    reqWidth.toDouble() / max(1, argb.width),
                    reqHeight.toDouble() / max(1, argb.height)
                )
                argb.scale(
                    (argb.width * ratio).roundToInt().coerceAtLeast(1),
                    (argb.height * ratio).roundToInt().coerceAtLeast(1),
                    filter = true
                )
            }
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
            if (destinationPath.endsWith(".png", ignoreCase = true)) {
                ImageIO.write(bitmap.bufferedImage, "png", dest)
            } else {
                // Convert ARGB -> RGB before JPEG write so JDK JPEGImageWriter never rejects alpha channel
                val src = bitmap.bufferedImage
                val rgb = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB)
                val g = rgb.createGraphics()
                try {
                    g.drawImage(src, 0, 0, Color.WHITE, null)
                } finally {
                    g.dispose()
                }
                val writers = ImageIO.getImageWritersByFormatName("jpeg")
                if (writers.hasNext()) {
                    val writer = writers.next()
                    try {
                        val param = writer.defaultWriteParam.apply {
                            if (canWriteCompressed()) {
                                compressionMode = ImageWriteParam.MODE_EXPLICIT
                                compressionQuality = (quality.coerceIn(1, 100) / 100f)
                            }
                        }
                        FileImageOutputStream(dest).use { out ->
                            writer.output = out
                            writer.write(null, IIOImage(rgb, null, null), param)
                        }
                    } finally {
                        writer.dispose()
                    }
                } else {
                    ImageIO.write(rgb, "jpg", dest)
                }
            }
            true
        } catch (e: Exception) {
            AppLog.e("ImageUtils", "Failed to save bitmap to $destinationPath", e)
            false
        }

    private fun toArgb(src: BufferedImage): BufferedImage {
        if (src.type == BufferedImage.TYPE_INT_ARGB) return src
        val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.drawImage(src, 0, 0, null)
        } finally {
            g.dispose()
        }
        return out
    }
}
