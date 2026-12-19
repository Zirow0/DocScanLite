package com.docscanlite.data.repository

import com.docscanlite.domain.common.Result
import com.docscanlite.domain.model.OcrResult
import com.docscanlite.domain.repository.OcrRepository
import com.docscanlite.ocr.PlatformOcrService

/**
 * Multiplatform implementation of OcrRepository delegating to PlatformOcrService
 */
class OcrRepositoryImpl(
    private val ocrService: PlatformOcrService
) : OcrRepository {

    override suspend fun processImage(imagePath: String): Result<OcrResult> =
        ocrService.recognizeFile(imagePath)

    override fun isReady(): Boolean = ocrService.isReady()
}
