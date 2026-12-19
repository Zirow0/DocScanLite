package com.docscanlite.domain.repository

import com.docscanlite.domain.common.Result
import com.docscanlite.domain.model.OcrResult

/**
 * Repository interface for OCR operations
 * Domain layer contract to be implemented by data layer
 */
interface OcrRepository {

    /**
     * Process image file and extract text using OCR
     * @param imagePath Path to the image file to process
     * @return Result containing OCR result or error
     */
    suspend fun processImage(imagePath: String): Result<OcrResult>

    /**
     * Check if OCR service is ready to process images
     * @return true if ready, false otherwise
     */
    fun isReady(): Boolean
}
