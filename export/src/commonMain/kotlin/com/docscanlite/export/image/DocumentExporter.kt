package com.docscanlite.export.image

/**
 * Multiplatform document image sharing / export service
 */
interface DocumentExporter {
    /**
     * Shares or exports the image at [imagePath].
     * On Android opens the system share sheet; on Linux copies to the Exports directory.
     * @return Destination path or status description on success, null on failure.
     */
    fun shareOrExportImage(imagePath: String): String?
}
