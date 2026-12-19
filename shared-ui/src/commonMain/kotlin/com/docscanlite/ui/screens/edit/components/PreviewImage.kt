package com.docscanlite.ui.screens.edit.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.ui.common.LocalFileImage
import com.docscanlite.ui.common.toComposeImageBitmap

@Composable
fun PreviewImage(
    imagePath: String?,
    previewBitmap: PlatformBitmap?,
    contentScale: ContentScale = ContentScale.Fit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        when {
            previewBitmap != null && !previewBitmap.isRecycled -> {
                val img = remember(previewBitmap) { previewBitmap.toComposeImageBitmap() }
                Image(
                    bitmap = img,
                    contentDescription = "Preview with filters",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = contentScale
                )
            }
            imagePath != null -> {
                LocalFileImage(
                    path = imagePath,
                    contentDescription = "Document",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = contentScale,
                    maxSize = 2048
                )
            }
        }
    }
}
