package com.docscanlite.ui.screens.edit.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.docscanlite.core.graphics.PlatformBitmap

@Composable
fun TabContentWrapper(
    imagePath: String?,
    previewBitmap: PlatformBitmap?,
    panelContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    imageOverlay: @Composable BoxScope.() -> Unit = {}
) {
    ImageFrame(
        modifier = modifier,
        imageContent = {
            PreviewImage(
                imagePath = imagePath,
                previewBitmap = previewBitmap
            )
            imageOverlay()
        },
        panelContent = panelContent
    )
}

@Composable
fun TabContentWrapperCustomImage(
    imageContent: @Composable BoxScope.() -> Unit,
    panelContent: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    ImageFrame(
        modifier = modifier,
        imageContent = imageContent,
        panelContent = panelContent
    )
}
