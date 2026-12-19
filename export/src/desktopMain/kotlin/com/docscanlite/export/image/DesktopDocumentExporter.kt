package com.docscanlite.export.image

import com.docscanlite.core.utils.AppLog
import com.docscanlite.core.utils.AppStorage
import java.io.File

class DesktopDocumentExporter(private val storage: AppStorage) : DocumentExporter {

    override fun shareOrExportImage(imagePath: String): String? {
        val src = File(imagePath)
        if (!src.exists()) return null

        return try {
            val ext = src.extension.ifBlank { "jpg" }
            val dest = File(storage.exportDirectoryPath, "export_${System.currentTimeMillis()}.$ext")
            dest.parentFile?.mkdirs()
            src.copyTo(dest, overwrite = true)
            AppLog.d("DesktopDocumentExporter", "Exported document image to ${dest.absolutePath}")
            dest.absolutePath
        } catch (e: Exception) {
            AppLog.e("DesktopDocumentExporter", "Export failed", e)
            null
        }
    }
}
