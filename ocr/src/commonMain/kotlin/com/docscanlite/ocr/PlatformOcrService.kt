package com.docscanlite.ocr

import com.docscanlite.domain.common.Result
import com.docscanlite.domain.model.OcrResult

/**
 * Multiplatform OCR engine service
 */
interface PlatformOcrService {
    suspend fun recognizeFile(imagePath: String): Result<OcrResult>
    fun isReady(): Boolean
    fun close()
}
