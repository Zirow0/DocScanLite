package com.docscanlite.ui.common

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.docscanlite.core.graphics.PlatformBitmap

actual fun PlatformBitmap.toComposeImageBitmap(): ImageBitmap =
    this.bufferedImage.toComposeImageBitmap()
