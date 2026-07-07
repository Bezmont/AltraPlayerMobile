package com.altraplayer.mobile.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** A jump target: the [label] letter and the item [index] it maps to. */
data class ScrollSection(val label: String, val index: Int)

/**
 * Build A–Z (plus "#") index sections from an already-sorted list. Each distinct
 * leading letter maps to the index of its first item.
 */
fun buildAlphabetSections(count: Int, labelAt: (Int) -> String): List<ScrollSection> {
    val sections = ArrayList<ScrollSection>()
    var last: String? = null
    for (i in 0 until count) {
        val ch = labelAt(i).trim().firstOrNull()?.uppercaseChar()
        val label = if (ch != null && ch.isLetter()) ch.toString() else "#"
        if (label != last) {
            sections.add(ScrollSection(label, i))
            last = label
        }
    }
    return sections
}

/**
 * An A–Z fast-scroll rail pinned to the right edge. Dragging along it (or
 * tapping) jumps the list to the matching letter, with a magnified preview
 * bubble and a light haptic tick as the letter changes.
 *
 * Place inside the same [Box] that holds the list; drive [onJumpTo] with the
 * list/grid state's `scrollToItem`.
 */
@Composable
fun BoxScope.AlphabetScrollbar(
    sections: List<ScrollSection>,
    firstVisibleIndex: Int,
    onJumpTo: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (sections.size < 2) return

    val haptics = LocalHapticFeedback.current
    var active by remember { mutableStateOf(false) }
    var activeLabel by remember { mutableStateOf<String?>(null) }
    var railHeight by remember { mutableIntStateOf(0) }

    // The section currently at the top of the list, for passive highlighting.
    val currentLabel = sections.lastOrNull { it.index <= firstVisibleIndex }?.label
        ?: sections.first().label
    val highlightLabel = activeLabel ?: currentLabel

    fun handleAt(y: Float) {
        if (railHeight <= 0) return
        val fraction = (y / railHeight).coerceIn(0f, 1f)
        val idx = (fraction * sections.size).toInt().coerceIn(0, sections.lastIndex)
        val section = sections[idx]
        if (section.label != activeLabel) {
            activeLabel = section.label
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        onJumpTo(section.index)
    }

    // Magnified preview while dragging.
    if (active && activeLabel != null) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(96.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = activeLabel!!,
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }

    Column(
        modifier = modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
            .width(28.dp)
            .padding(vertical = 8.dp)
            .onSizeChanged { railHeight = it.height }
            .pointerInput(sections) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    active = true
                    handleAt(down.position.y)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                            ?: event.changes.firstOrNull()
                        if (change == null || !change.pressed) break
                        handleAt(change.position.y)
                        change.consume()
                    }
                    active = false
                    activeLabel = null
                }
            },
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        sections.forEach { section ->
            val selected = section.label == highlightLabel
            Text(
                text = section.label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            )
        }
    }
}
