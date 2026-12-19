package com.docscanlite.ocr

import android.content.Context
import android.graphics.Rect
import com.docscanlite.core.utils.ImageUtils
import com.docscanlite.domain.common.Result
import com.docscanlite.domain.model.BoundingBox
import com.docscanlite.domain.model.OcrResult as DomainOcrResult
import com.docscanlite.domain.model.TextBlock as DomainTextBlock
import com.docscanlite.domain.model.TextElement as DomainTextElement
import com.docscanlite.domain.model.TextLine as DomainTextLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidOcrService(context: Context) : PlatformOcrService {

    private val processor = OcrProcessor(context)

    override suspend fun recognizeFile(imagePath: String): Result<DomainOcrResult> = withContext(Dispatchers.IO) {
        val platformBitmap = ImageUtils.loadBitmapFromPath(imagePath)
            ?: return@withContext Result.Error(IllegalArgumentException("Failed to decode image: $imagePath"))

        try {
            processor.processImage(platformBitmap.androidBitmap).fold(
                onSuccess = { res ->
                    Result.Success(
                        DomainOcrResult(
                            text = res.text,
                            blocks = res.blocks.map { block ->
                                DomainTextBlock(
                                    text = block.text,
                                    boundingBox = block.boundingBox?.toBox(),
                                    lines = block.lines.map { line ->
                                        DomainTextLine(
                                            text = line.text,
                                            boundingBox = line.boundingBox?.toBox(),
                                            elements = line.elements.map { el ->
                                                DomainTextElement(
                                                    text = el.text,
                                                    boundingBox = el.boundingBox?.toBox(),
                                                    confidence = el.confidence
                                                )
                                            },
                                            confidence = line.confidence
                                        )
                                    },
                                    confidence = block.confidence
                                )
                            },
                            confidence = res.confidence,
                            processingTimeMs = res.processingTimeMs
                        )
                    )
                },
                onFailure = { e -> Result.Error(e) }
            )
        } finally {
            platformBitmap.recycle()
        }
    }

    override fun isReady(): Boolean = processor.isReady()

    override fun close() = processor.cleanup()

    private fun Rect.toBox(): BoundingBox = BoundingBox(left, top, right, bottom)
}
