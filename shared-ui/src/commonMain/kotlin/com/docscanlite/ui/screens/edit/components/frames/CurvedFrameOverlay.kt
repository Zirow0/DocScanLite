package com.docscanlite.ui.screens.edit.components.frames

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.docscanlite.core.graphics.CurvedDocumentBounds
import com.docscanlite.core.graphics.Point2f

/**
 * Interactive curved document boundary overlay.
 *
 * Renders a 4-edge Cubic Bezier boundary with an outer dimming scrim and provides:
 * - 4 draggable corner handles (preserving adjacent edge curvature when dragged)
 * - In [curvedMode]:
 *   - 4 draggable edge-midpoint handles to bend an entire edge smoothly in one gesture
 *   - 8 draggable Bezier control-point handles with dashed tangent guides for fine tuning
 */
@Composable
fun CurvedFrameOverlay(
    imageWidth: Int,
    imageHeight: Int,
    bounds: CurvedDocumentBounds,
    curvedMode: Boolean,
    transform: ImageTransform = ImageTransform.Default,
    onCornerDrag: (Int, Point2f) -> Unit,
    onControlPointDrag: (edgeIndex: Int, handleIndex: Int, newPos: Point2f) -> Unit,
    onEdgeMidpointDrag: (edgeIndex: Int, newMidpoint: Point2f) -> Unit,
    modifier: Modifier = Modifier,
    frameColor: Color = Color(0xFF00BCD4),
    handleColor: Color = Color(0xFFFFB300),
    strokeWidth: Dp = 2.5.dp
) {
    if (imageWidth <= 0 || imageHeight <= 0) return

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        val containerWidthPx = constraints.maxWidth.toFloat()
        val containerHeightPx = constraints.maxHeight.toFloat()

        val imageAspect = imageWidth.toFloat() / imageHeight.toFloat()
        val containerAspect = containerWidthPx / containerHeightPx

        val (displayWidthPx, displayHeightPx) = if (imageAspect > containerAspect) {
            containerWidthPx to containerWidthPx / imageAspect
        } else {
            containerHeightPx * imageAspect to containerHeightPx
        }

        val density = LocalDensity.current
        val displayWidthDp = with(density) { displayWidthPx.toDp() }
        val displayHeightDp = with(density) { displayHeightPx.toDp() }

        val scaleX = displayWidthPx / imageWidth
        val scaleY = displayHeightPx / imageHeight

        Box(
            modifier = Modifier
                .width(displayWidthDp)
                .height(displayHeightDp)
                .graphicsLayer {
                    this.scaleX = transform.scale
                    this.scaleY = transform.scale
                    this.translationX = transform.offsetX
                    this.translationY = transform.offsetY
                }
        ) {
            // Layer 1: Dimmed exterior scrim + Bezier boundary + tangent guides
            Canvas(modifier = Modifier.fillMaxSize()) {
                fun toScreen(p: Point2f) = Offset(p.x * scaleX, p.y * scaleY)

                val docPath = Path().apply {
                    val start = toScreen(bounds.top.p0)
                    moveTo(start.x, start.y)
                    for (i in 0..3) {
                        val e = bounds.edge(i)
                        val c1 = toScreen(e.p1)
                        val c2 = toScreen(e.p2)
                        val end = toScreen(e.p3)
                        cubicTo(c1.x, c1.y, c2.x, c2.y, end.x, end.y)
                    }
                    close()
                }

                // Dim outside the detected document region using EvenOdd fill
                val scrimPath = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(0f, 0f, size.width, size.height))
                    addPath(docPath)
                }
                drawPath(
                    path = scrimPath,
                    color = Color.Black.copy(alpha = 0.42f)
                )

                // Dashed tangent lines when editing Bezier handles
                if (curvedMode) {
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                    for (i in 0..3) {
                        val e = bounds.edge(i)
                        drawLine(
                            color = handleColor.copy(alpha = 0.65f),
                            start = toScreen(e.p0),
                            end = toScreen(e.p1),
                            strokeWidth = 1.25.dp.toPx(),
                            pathEffect = dash
                        )
                        drawLine(
                            color = handleColor.copy(alpha = 0.65f),
                            start = toScreen(e.p3),
                            end = toScreen(e.p2),
                            strokeWidth = 1.25.dp.toPx(),
                            pathEffect = dash
                        )
                    }
                }

                // Crisp main boundary curve
                drawPath(
                    path = docPath,
                    color = frameColor,
                    style = Stroke(
                        width = strokeWidth.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            }

            // Layer 2: 8 Bezier control point handles (only in curved editing mode)
            if (curvedMode) {
                for (edgeIdx in 0..3) {
                    for (handleIdx in 0..1) {
                        val point = bounds.controlPoint(edgeIdx, handleIdx)
                        DraggablePointHandle(
                            point = point,
                            scaleX = scaleX,
                            scaleY = scaleY,
                            imageWidth = imageWidth,
                            imageHeight = imageHeight,
                            transform = transform,
                            density = density,
                            touchSize = 44.dp,
                            onDrag = { newPos -> onControlPointDrag(edgeIdx, handleIdx, newPos) },
                            modifier = Modifier.testTag("bezier_handle_${edgeIdx}_$handleIdx")
                        ) { center ->
                            drawCircle(
                                color = Color.Black.copy(alpha = 0.45f),
                                radius = 7.5.dp.toPx(),
                                center = center
                            )
                            drawCircle(
                                color = handleColor,
                                radius = 6.dp.toPx(),
                                center = center
                            )
                            drawCircle(
                                color = Color.White,
                                radius = 2.5.dp.toPx(),
                                center = center
                            )
                        }
                    }
                }

                // Layer 3: 4 edge midpoint handles for quick one-finger edge bending
                for (edgeIdx in 0..3) {
                    val mid = bounds.edge(edgeIdx).eval(0.5f)
                    DraggablePointHandle(
                        point = mid,
                        scaleX = scaleX,
                        scaleY = scaleY,
                        imageWidth = imageWidth,
                        imageHeight = imageHeight,
                        transform = transform,
                        density = density,
                        touchSize = 48.dp,
                        onDrag = { newMid -> onEdgeMidpointDrag(edgeIdx, newMid) },
                        modifier = Modifier.testTag("edge_mid_$edgeIdx")
                    ) { center ->
                        val r = 7.dp.toPx()
                        val diamond = Path().apply {
                            moveTo(center.x, center.y - r)
                            lineTo(center.x + r, center.y)
                            lineTo(center.x, center.y + r)
                            lineTo(center.x - r, center.y)
                            close()
                        }
                        drawPath(diamond, color = frameColor.copy(alpha = 0.9f))
                        drawPath(diamond, color = Color.White, style = Stroke(width = 1.5.dp.toPx()))
                    }
                }
            }

            // Layer 4: 4 main corner handles (always visible, highest touch priority)
            bounds.corners.forEachIndexed { index, corner ->
                DraggablePointHandle(
                    point = corner,
                    scaleX = scaleX,
                    scaleY = scaleY,
                    imageWidth = imageWidth,
                    imageHeight = imageHeight,
                    transform = transform,
                    density = density,
                    touchSize = 56.dp,
                    onDrag = { newPos -> onCornerDrag(index, newPos) },
                    modifier = Modifier.testTag("corner_handle_$index")
                ) { center ->
                    drawCircle(
                        color = frameColor.copy(alpha = 0.35f),
                        radius = 12.dp.toPx(),
                        center = center
                    )
                    drawCircle(
                        color = frameColor,
                        radius = 12.dp.toPx(),
                        center = center,
                        style = Stroke(width = 3.dp.toPx())
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 4.dp.toPx(),
                        center = center
                    )
                }
            }
        }
    }
}

@Composable
private fun DraggablePointHandle(
    point: Point2f,
    scaleX: Float,
    scaleY: Float,
    imageWidth: Int,
    imageHeight: Int,
    transform: ImageTransform,
    density: Density,
    touchSize: Dp,
    onDrag: (Point2f) -> Unit,
    modifier: Modifier = Modifier,
    drawVisual: androidx.compose.ui.graphics.drawscope.DrawScope.(center: Offset) -> Unit
) {
    val xDp = with(density) { (point.x * scaleX).toDp() }
    val yDp = with(density) { (point.y * scaleY).toDp() }

    val currentPoint by rememberUpdatedState(point)
    var dragPos by remember { mutableStateOf(point) }

    val minMargin = 4f
    val maxX = (imageWidth - minMargin).coerceAtLeast(minMargin)
    val maxY = (imageHeight - minMargin).coerceAtLeast(minMargin)

    Box(
        modifier = modifier
            .offset(x = xDp - touchSize / 2, y = yDp - touchSize / 2)
            .size(touchSize)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = {
                        dragPos = Point2f(
                            currentPoint.x.coerceIn(minMargin, maxX),
                            currentPoint.y.coerceIn(minMargin, maxY)
                        )
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val dx = (dragAmount.x / transform.scale) / scaleX
                        val dy = (dragAmount.y / transform.scale) / scaleY
                        val next = Point2f(
                            (dragPos.x + dx).coerceIn(minMargin, maxX),
                            (dragPos.y + dy).coerceIn(minMargin, maxY)
                        )
                        dragPos = next
                        onDrag(next)
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawVisual(Offset(size.width / 2f, size.height / 2f))
        }
    }
}
