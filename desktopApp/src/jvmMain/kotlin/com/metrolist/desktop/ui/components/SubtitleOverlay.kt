package com.metrolist.desktop.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.state.playback.LyricsState
import com.metrolist.desktop.state.playback.PlayerState
import com.metrolist.shared.api.lyrics.LyricsUtils
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.lyrics.SubtitleCard
import com.metrolist.shared.ui.components.lyrics.rememberSubtitleCue
import java.awt.Cursor
import kotlin.math.roundToInt

@Composable
fun SubtitleOverlay(
    lyricsPositionState: State<Long>,
    offset: IntOffset,
    onOffsetChange: (IntOffset) -> Unit,
    modifier: Modifier = Modifier,
    bottomPadding: Dp = 120.dp,
    reservedBottom: Dp = MinBottomGap,
    onGestureActiveChange: (Boolean) -> Unit = {},
) {
    val latestOffset by rememberUpdatedState(offset)
    val latestOnOffsetChange by rememberUpdatedState(onOffsetChange)
    var liveTextSize by remember { mutableStateOf<Float?>(null) }
    val textSize = liveTextSize ?: Settings.shared.subtitleTextSize
    var hoverEdge by remember { mutableStateOf<ResizeEdge?>(null) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val maxDownPx = with(LocalDensity.current) { (bottomPadding - reservedBottom).roundToPx() }
    val latestMaxDownPx by rememberUpdatedState(maxDownPx)
    val latestOnGestureActiveChange by rememberUpdatedState(onGestureActiveChange)
    val gestureLayer = remember { LayerPosition() }
    val lyrics = LyricsState.currentLyricsEntries
    val hasPlaybackTiming = remember(lyrics) { LyricsUtils.hasPlaybackTiming(lyrics) }
    if (!hasPlaybackTiming) return

    val cue = rememberSubtitleCue(lyrics, lyricsPositionState)

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .padding(bottom = bottomPadding.coerceAtLeast(0.dp), start = 32.dp, end = 32.dp)
                .onSizeChanged { area = it },
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = cue.isVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier =
                Modifier
                    .offset { clampSubtitleOffset(offset, area, boxSize, maxDownPx) }
                    .onSizeChanged { boxSize = it },
        ) {
            Box {
                SubtitleCard(
                    cue = cue,
                    positionState = lyricsPositionState,
                    isPlaying = PlayerState.isPlaying,
                    textSize = textSize,
                    modifier =
                        Modifier
                            .wrapContentSize(Alignment.Center)
                            .widthIn(min = 160.dp, max = 800.dp * (textSize / DEFAULT_SUBTITLE_TEXT_SIZE)),
                )
                Box(
                    Modifier
                        .matchParentSize()
                        .subtitleBoxGestures(
                            layer = gestureLayer,
                            onActiveChange = { latestOnGestureActiveChange(it) },
                            offset = { clampSubtitleOffset(latestOffset, area, boxSize, latestMaxDownPx) },
                            onOffsetChange = { latestOnOffsetChange(clampSubtitleOffset(it, area, boxSize, latestMaxDownPx)) },
                            textSize = { liveTextSize ?: Settings.shared.subtitleTextSize },
                            onTextSizeChange = { liveTextSize = it },
                            onResizeEnd = {
                                liveTextSize?.let { Settings.shared.subtitleTextSize = it.roundToInt().toFloat() }
                                liveTextSize = null
                            },
                            onHoverEdgeChange = { hoverEdge = it },
                        )
                        // Always attached: a hover icon added while the pointer is already inside never takes effect.
                        .pointerHoverIcon(hoverEdge?.cursor ?: MoveCursor),
                )
            }
        }
    }
}

private const val DEFAULT_SUBTITLE_TEXT_SIZE = 16f
private val SubtitleTextSizeRange = 10f..40f
private val ResizeEdgeWidth = 12.dp
private val MouseMoveSlop = 3.dp
private val MinBottomGap = 16.dp
private val MoveCursor = PointerIcon(Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR))

private fun clampSubtitleOffset(
    offset: IntOffset,
    area: IntSize,
    box: IntSize,
    maxDown: Int,
): IntOffset {
    if (area == IntSize.Zero || box == IntSize.Zero) return offset
    val maxX = ((area.width - box.width) / 2).coerceAtLeast(0)
    val minY = -(area.height - box.height).coerceAtLeast(0)
    return IntOffset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(minY, maxOf(maxDown, minY)))
}

private data class ResizeEdge(
    val x: Int,
    val y: Int,
) {
    val cursor: PointerIcon
        get() =
            PointerIcon(
                Cursor.getPredefinedCursor(
                    when {
                        x != 0 && y != 0 -> if (x == y) Cursor.NW_RESIZE_CURSOR else Cursor.NE_RESIZE_CURSOR
                        x != 0 -> Cursor.E_RESIZE_CURSOR
                        else -> Cursor.N_RESIZE_CURSOR
                    },
                ),
            )
}

private fun resizeEdgeAt(
    position: Offset,
    size: IntSize,
    edgePx: Float,
): ResizeEdge? {
    // A short caption keeps most of its height for moving.
    val edgeX = minOf(edgePx, size.width / 5f)
    val edgeY = minOf(edgePx, size.height / 5f)
    val x =
        when {
            position.x < edgeX -> -1
            position.x > size.width - edgeX -> 1
            else -> 0
        }
    val y =
        when {
            position.y < edgeY -> -1
            position.y > size.height - edgeY -> 1
            else -> 0
        }
    return if (x == 0 && y == 0) null else ResizeEdge(x, y)
}

private fun Modifier.subtitleBoxGestures(
    layer: LayerPosition,
    onActiveChange: (Boolean) -> Unit,
    offset: () -> IntOffset,
    onOffsetChange: (IntOffset) -> Unit,
    textSize: () -> Float,
    onTextSizeChange: (Float) -> Unit,
    onResizeEnd: () -> Unit,
    onHoverEdgeChange: (ResizeEdge?) -> Unit,
): Modifier =
    onGloballyPositioned { layer.coordinates = it }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull() ?: continue
                    if (change.type != PointerType.Mouse || change.pressed) continue
                    onHoverEdgeChange(
                        if (event.type == PointerEventType.Exit) null else resizeEdgeAt(change.position, size, ResizeEdgeWidth.toPx()),
                    )
                }
            }
        }.pointerInput(Unit) {
            awaitEachGesture {
                // Only a gesture that took the box reports its end; a plain click passes through to the video.
                var active = false
                try {
                    val reportActive = { isActive: Boolean ->
                        active = isActive
                        onActiveChange(isActive)
                    }
                    boxGesture(layer, reportActive, offset, onOffsetChange, textSize, onTextSizeChange)
                } finally {
                    if (active) onActiveChange(false)
                    onResizeEnd()
                }
            }
        }

private suspend fun AwaitPointerEventScope.boxGesture(
    layer: LayerPosition,
    onActiveChange: (Boolean) -> Unit,
    offset: () -> IntOffset,
    onOffsetChange: (IntOffset) -> Unit,
    textSize: () -> Float,
    onTextSizeChange: (Float) -> Unit,
) {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    val downInWindow = layer.inWindow(down.position)
    val startSize = textSize()
    if (down.type != PointerType.Touch) {
        val edge = resizeEdgeAt(down.position, size, ResizeEdgeWidth.toPx())
        if (edge == null) {
            // Mouse-sized slop: the touch slop is so large on a short caption that a drag looked dead.
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: return
                if (!change.pressed) return
                if ((layer.inWindow(change.position) - downInWindow).getDistance() > MouseMoveSlop.toPx()) {
                    change.consume()
                    break
                }
            }
            onActiveChange(true)
            moveUntilRelease(down.id, offset(), downInWindow, layer, onOffsetChange)
            return
        }
        down.consume()
        onActiveChange(true)
        val startOffset = offset()
        val box = size
        drag(down.id) { change ->
            val travelled = layer.inWindow(change.position) - downInWindow
            change.consume()
            val ratioX = if (edge.x != 0) (box.width + travelled.x * edge.x) / box.width.toFloat() else 0f
            val ratioY = if (edge.y != 0) (box.height + travelled.y * edge.y) / box.height.toFloat() else 0f
            val newSize = (startSize * maxOf(ratioX, ratioY)).coerceIn(SubtitleTextSizeRange)
            val ratio = newSize / startSize
            onTextSizeChange(newSize)
            val shiftX = if (edge.x != 0) edge.x * box.width * (ratio - 1f) / 2f else 0f
            val shiftY = if (edge.y == 1) box.height * (ratio - 1f) else 0f
            onOffsetChange(IntOffset(startOffset.x + shiftX.roundToInt(), startOffset.y + shiftY.roundToInt()))
        }
        return
    }

    var pinching = false
    val interrupted =
        withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    pinching = true
                    break
                }
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null || !change.pressed) break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
            }
            true
        }
    when {
        pinching -> {
            onActiveChange(true)
            var zoom = 1f
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } < 2) break
                zoom *= event.calculateZoom()
                onTextSizeChange((startSize * zoom).coerceIn(SubtitleTextSizeRange))
                event.changes.forEach { it.consume() }
            }
        }

        interrupted == null -> {
            onActiveChange(true)
            moveUntilRelease(down.id, offset(), downInWindow, layer, onOffsetChange)
        }
    }
}

// Several pointer events can arrive per frame before the offset recomposes, so each step works from [start].
private suspend fun AwaitPointerEventScope.moveUntilRelease(
    pointerId: PointerId,
    start: IntOffset,
    downInWindow: Offset,
    layer: LayerPosition,
    onOffsetChange: (IntOffset) -> Unit,
) {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == pointerId } ?: return
        if (!change.pressed) return
        val travelled = layer.inWindow(change.position) - downInWindow
        change.consume()
        onOffsetChange(IntOffset(start.x + travelled.x.roundToInt(), start.y + travelled.y.roundToInt()))
    }
}

// Pointer positions are local to a layer that moves with the box, so travel is measured in window space.
private class LayerPosition {
    var coordinates: LayoutCoordinates? = null

    fun inWindow(local: Offset): Offset = coordinates?.takeIf { it.isAttached }?.localToWindow(local) ?: local
}
