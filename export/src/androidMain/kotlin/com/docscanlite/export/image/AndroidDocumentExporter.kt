package com.docscanlite.export.image

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

class AndroidDocumentExporter(private val context: Context) : DocumentExporter {

    override fun shareOrExportImage(imagePath: String): String? {
        val imageFile = File(imagePath)
        if (!imageFile.exists()) return null

        return try {
            val sharedDir = File(context.cacheDir, "shared").apply { if (!exists()) mkdirs() }
            val ext = imageFile.extension.ifBlank { "jpg" }
            val sharedFile = File(sharedDir, "document_${System.currentTimeMillis()}.$ext")
            imageFile.copyTo(sharedFile, overwrite = true)

            val uri = FileProvider.getUriForFile(
                context,
                "com.docscanlite.fileprovider",
                sharedFile
            )

            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, null).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            sharedFile.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}
