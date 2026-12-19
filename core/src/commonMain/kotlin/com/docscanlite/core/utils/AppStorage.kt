package com.docscanlite.core.utils

import kotlin.math.roundToInt

/**
 * Platform-independent file and directory operations for DocScanLite
 */
interface AppStorage {
    val rootDirectoryPath: String
    val documentsDirectoryPath: String
    val thumbnailsDirectoryPath: String
    val tempDirectoryPath: String
    val exportDirectoryPath: String

    fun createTempImagePath(prefix: String = "JPEG_", suffix: String = ".jpg"): String
    fun createDocumentImagePath(prefix: String = "DOC_", suffix: String = ".jpg"): String
    fun createThumbnailPath(documentId: String): String
    fun copyFile(sourcePath: String, destinationPath: String, overwrite: Boolean = true): Boolean
    fun deleteFile(path: String): Boolean
    fun fileExists(path: String): Boolean
    fun fileSize(path: String): Long
    fun currentTimeMillis(): Long
}

/**
 * Pure Kotlin formatting helpers shared across platforms
 */
object FileUtils {
    fun formatFileSize(size: Long): String {
        val kb = size / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1.0 -> {
                val tenths = (mb * 100.0).roundToInt() / 100.0
                "$tenths MB"
            }
            kb >= 1.0 -> {
                val tenths = (kb * 10.0).roundToInt() / 10.0
                "$tenths KB"
            }
            else -> "$size B"
        }
    }
}
