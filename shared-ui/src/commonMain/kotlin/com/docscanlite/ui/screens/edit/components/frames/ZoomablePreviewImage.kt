package com.docscanlite.ui.screens.edit.components.frames

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.ui.common.toComposeImageBitmap

@Composable
fun ZoomablePreviewImage(
    previewBitmap: PlatformBitmap?,
    transform: ImageTransform = ImageTransform.Default,
    enableZoom: Boolean = false,
    onTransformChange: (ImageTransform) -> Unit = {},
    contentScale: ContentScale = ContentScale.Fit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        val imageModifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = transform.scale
                scaleY = transform.scale
                translationX = transform.offsetX
                translationY = transform.offsetY
            }
            .then(
                if (enableZoom) {
                    Modifier.pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (transform.scale * zoom).coerceIn(
                                ImageTransform.MIN_SCALE,
                                ImageTransform.MAX_SCALE
                            )
                            onTransformChange(
                                ImageTransform(
                                    scale = newScale,
                                    offsetX = transform.offsetX + pan.x,
                                    offsetY = transform.offsetY + pan.y
                                )
                            )
                        }
                    }
                } else {
                    Modifier
                }
            )

        if (previewBitmap != null && !previewBitmap.isRecycled) {
            val img = remember(previewBitmap) { previewBitmap.toComposeImageBitmap() }
            Image(
                bitmap = img,
                contentDescription = "Документ",
                contentScale = contentScale,
                modifier = imageModifier
            )
        }
    }
}
