package com.altraplayer.mobile.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * A proportional draggable scrollbar for lists with no natural alphabetical
 * order (e.g. the play queue). The thumb tracks scroll position; dragging it
 * scrubs through the list, with a preview bubble for the item under the thumb.
 *
 * Place inside the same [Box] as the list; drive [onScrollToIndex] with the
 * list state's `scrollToItem`. Hidden for short lists ([minItemsToShow]).
 */
@Composable
fun BoxScope.DraggableScrollbar(
    itemCount: Int,
    firstVisibleIndex: Int,
    onScrollToIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    minItemsToShow: Int = 12,
) {
    if (itemCount < minItemsToShow) return

    val density = LocalDensity.current
    val thumbHeightPx = with(density) { 56.dp.toPx() }

    var active by remember { mutableStateOf(false) }
    var trackHeight by remember { mutableFloatStateOf(0f) }

    val progress = if (itemCount <= 1) 0f
    else (firstVisibleIndex.toFloat() / (itemCount - 1)).coerceIn(0f, 1f)
    val maxOffset = (trackHeight - thumbHeightPx).coerceAtLeast(0f)
    val thumbOffset = progress * maxOffset

    // Drag events fire far faster than the display refreshes; collapse them to
    // at most one reposition per frame (snapshotFlow conflates to the latest
    // value) so the list actually composes and draws each step instead of
    // starving the frame and flashing blank.
    var scrubTarget by remember { mutableIntStateOf(-1) }
    LaunchedEffect(Unit) {
        snapshotFlow { scrubTarget }.collect { index ->
            if (index >= 0) onScrollToIndex(index)
        }
    }

    fun scrubTo(y: Float) {
        if (maxOffset <= 0f) return
        val fraction = ((y - thumbHeightPx / 2f) / maxOffset).coerceIn(0f, 1f)
        scrubTarget = (fraction * (itemCount - 1)).roundToInt().coerceIn(0, itemCount - 1)
    }

    Box(
        modifier = modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(28.dp)
            .onSizeChanged { trackHeight = it.height.toFloat() }
            .pointerInput(itemCount) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    active = true
                    scrubTo(down.position.y)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                            ?: event.changes.firstOrNull()
                        if (change == null || !change.pressed) break
                        scrubTo(change.position.y)
                        change.consume()
                    }
                    active = false
                }
            },
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, thumbOffset.roundToInt()) }
                .padding(end = 3.dp)
                .width(6.dp)
                .height(56.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(
                    if (active) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                ),
        )
    }
}
