package com.docscanlite.domain.usecase

import com.docscanlite.domain.common.Result
import com.docscanlite.domain.model.OcrResult
import com.docscanlite.domain.repository.OcrRepository

/**
 * Use case for processing an image with OCR to extract text
 */
class ProcessImageUseCase(
    private val ocrRepository: OcrRepository
) {
    suspend operator fun invoke(imagePath: String): Result<OcrResult> {
        return ocrRepository.processImage(imagePath)
    }
}
