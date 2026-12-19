package com.docscanlite.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.utils.ImageUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

expect fun PlatformBitmap.toComposeImageBitmap(): ImageBitmap

@Composable
fun LocalFileImage(
    path: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    maxSize: Int = 1024
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = path, key2 = maxSize) {
        value = if (path.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                val loaded = ImageUtils.loadBitmapFromPath(path, maxSize = maxSize)
                val composeBmp = loaded?.toComposeImageBitmap()
                composeBmp
            }
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        bitmap?.let { img ->
            Image(
                bitmap = img,
                contentDescription = contentDescription,
                modifier = Modifier.matchParentSize(),
                contentScale = contentScale
            )
        }
    }
}
