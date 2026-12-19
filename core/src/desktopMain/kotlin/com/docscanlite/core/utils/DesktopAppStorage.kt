package com.docscanlite.core.utils

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal actual fun platformLogDebug(tag: String, message: String) {
    println("[D/$tag] $message")
}

internal actual fun platformLogError(tag: String, message: String, throwable: Throwable?) {
    System.err.println("[E/$tag] $message")
    throwable?.printStackTrace()
}

class DesktopAppStorage(
    private val baseDir: File = defaultDesktopDataDir()
) : AppStorage {

    override val rootDirectoryPath: String
        get() = ensureDir(baseDir).absolutePath

    override val documentsDirectoryPath: String
        get() = ensureDir(File(baseDir, "Documents")).absolutePath

    override val thumbnailsDirectoryPath: String
        get() = ensureDir(File(baseDir, "Thumbnails")).absolutePath

    override val tempDirectoryPath: String
        get() = ensureDir(File(baseDir, "Temp")).absolutePath

    override val exportDirectoryPath: String
        get() = ensureDir(File(baseDir, "Exports")).absolutePath

    override fun createTempImagePath(prefix: String, suffix: String): String {
        val ts = timestamp()
        return File.createTempFile("${prefix}${ts}_", suffix, File(tempDirectoryPath)).absolutePath
    }

    override fun createDocumentImagePath(prefix: String, suffix: String): String {
        val ts = timestamp()
        return File(documentsDirectoryPath, "${prefix}${ts}_${System.nanoTime() % 100000}$suffix").absolutePath
    }

    override fun createThumbnailPath(documentId: String): String =
        File(thumbnailsDirectoryPath, "thumb_${documentId}.jpg").absolutePath

    override fun copyFile(sourcePath: String, destinationPath: String, overwrite: Boolean): Boolean =
        try {
            val dest = File(destinationPath)
            dest.parentFile?.mkdirs()
            File(sourcePath).copyTo(dest, overwrite = overwrite)
            true
        } catch (e: Exception) {
            false
        }

    override fun deleteFile(path: String): Boolean =
        try {
            val f = File(path)
            f.exists() && f.delete()
        } catch (e: Exception) {
            false
        }

    override fun fileExists(path: String): Boolean = File(path).exists()

    override fun fileSize(path: String): Long = File(path).takeIf { it.exists() }?.length() ?: 0L

    override fun currentTimeMillis(): Long = System.currentTimeMillis()

    private fun ensureDir(dir: File): File {
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    companion object {
        fun defaultDesktopDataDir(): File {
            val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
            val parent = if (xdg != null) File(xdg) else File(System.getProperty("user.home"), ".local/share")
            return File(parent, "docscanlite")
        }
    }
}
