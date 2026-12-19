package com.docscanlite.ui.screens.edit.bounds

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.docscanlite.core.graphics.CurvedDocumentBounds
import com.docscanlite.core.graphics.PlatformBitmap
import com.docscanlite.core.graphics.Point2f
import com.docscanlite.ui.screens.edit.components.ImageFrameSimple
import com.docscanlite.ui.screens.edit.components.frames.CurvedFrameOverlay
import com.docscanlite.ui.screens.edit.components.frames.ImageTransform
import com.docscanlite.ui.screens.edit.components.frames.ZoomablePreviewImage

/**
 * Bounds Tab Content
 * Shows original image with draggable corner points and optional curved Bezier handles.
 */
@Composable
fun BoundsTabContent(
    previewBitmap: PlatformBitmap?,
    imageWidth: Int,
    imageHeight: Int,
    corners: List<Point2f>,
    curvedBounds: CurvedDocumentBounds? = null,
    isCurvedMode: Boolean = false,
    detectionMode: String? = null,
    onCornerDrag: (Int, Point2f) -> Unit,
    onControlPointDrag: (edgeIndex: Int, handleIndex: Int, newPos: Point2f) -> Unit = { _, _, _ -> },
    onEdgeMidpointDrag: (edgeIndex: Int, newMidpoint: Point2f) -> Unit = { _, _ -> },
    onCurvedModeChange: (Boolean) -> Unit = {},
    onFlattenCurves: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val activeBounds = curvedBounds ?: corners.takeIf { it.size == 4 }?.let { CurvedDocumentBounds.fromCorners(it) }

    ImageFrameSimple(modifier = modifier) {
        if (activeBounds != null) {
            BoundsEditor(
                previewBitmap = previewBitmap,
                imageWidth = imageWidth,
                imageHeight = imageHeight,
                bounds = activeBounds,
                isCurvedMode = isCurvedMode,
                detectionMode = detectionMode,
                onCornerDrag = onCornerDrag,
                onControlPointDrag = onControlPointDrag,
                onEdgeMidpointDrag = onEdgeMidpointDrag,
                onCurvedModeChange = onCurvedModeChange,
                onFlattenCurves = onFlattenCurves
            )
        } else {
            // Show cached bitmap without corners (while detecting)
            ZoomablePreviewImage(
                previewBitmap = previewBitmap,
                enableZoom = false
            )
        }
    }
}

@Composable
private fun BoundsEditor(
    previewBitmap: PlatformBitmap?,
    imageWidth: Int,
    imageHeight: Int,
    bounds: CurvedDocumentBounds,
    isCurvedMode: Boolean,
    detectionMode: String?,
    onCornerDrag: (Int, Point2f) -> Unit,
    onControlPointDrag: (edgeIndex: Int, handleIndex: Int, newPos: Point2f) -> Unit,
    onEdgeMidpointDrag: (edgeIndex: Int, newMidpoint: Point2f) -> Unit,
    onCurvedModeChange: (Boolean) -> Unit,
    onFlattenCurves: () -> Unit
) {
    var transform by remember { mutableStateOf(ImageTransform.Default) }

    Box(modifier = Modifier.fillMaxSize()) {
        // Layer 1: Cached preview image
        ZoomablePreviewImage(
            previewBitmap = previewBitmap,
            transform = transform,
            enableZoom = false,
            onTransformChange = { transform = it }
        )

        // Layer 2: Interactive curved or straight boundary overlay
        CurvedFrameOverlay(
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            bounds = bounds,
            curvedMode = isCurvedMode,
            transform = transform,
            onCornerDrag = onCornerDrag,
            onControlPointDrag = onControlPointDrag,
            onEdgeMidpointDrag = onEdgeMidpointDrag
        )

        // Layer 3: Compact floating mode toolbar
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp),
            shape = RoundedCornerShape(24.dp),
            color = Color(0xCC121417),
            tonalElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ModePillButton(
                    label = "Прямі",
                    selected = !isCurvedMode,
                    onClick = { onCurvedModeChange(false) },
                    modifier = Modifier.testTag("btn_bounds_straight")
                )
                ModePillButton(
                    label = "Криві",
                    selected = isCurvedMode,
                    onClick = { onCurvedModeChange(true) },
                    modifier = Modifier.testTag("btn_bounds_curved")
                )
                if (isCurvedMode && !bounds.isEffectivelyStraight(2f)) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .clickable(onClick = onFlattenCurves)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("btn_flatten_curves"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Straighten,
                            contentDescription = "Вирівняти",
                            tint = Color(0xFFFFB300),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Вирівняти",
                            color = Color(0xFFFFB300),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
                if (detectionMode != null && isCurvedMode) {
                    val badge = when (detectionMode) {
                        "native_grabcut" -> "GrabCut"
                        "mask_dp" -> "Авто"
                        "outermost_dp" -> "Тінь"
                        else -> null
                    }
                    if (badge != null) {
                        Row(
                            modifier = Modifier
                                .padding(start = 2.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = Color(0xFF00BCD4),
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = badge,
                                color = Color.White.copy(alpha = 0.78f),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModePillButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Color(0xFF00BCD4) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.White.copy(alpha = 0.85f),
            style = MaterialTheme.typography.labelMedium
        )
    }
}
