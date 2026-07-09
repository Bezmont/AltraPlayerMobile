package com.altraplayer.mobile.ui.equalizer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.ui.LibraryViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerScreen(
    library: LibraryViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback = library.playback
    val state by playback.equalizerUiState.collectAsStateWithLifecycle()

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Equalizer") },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            SwitchRow(
                title = "Equalizer",
                subtitle = if (state.available) null else "Start playback to enable",
                checked = state.enabled,
                enabled = state.available,
                onChange = { playback.setEqEnabled(it) },
            )

            val capabilities = state.capabilities
            if (!state.available || capabilities == null) {
                ListItem(
                    headlineContent = { Text("Equalizer unavailable") },
                    supportingContent = {
                        Text("Start playback to initialize the audio session, or this device may not support it.")
                    },
                )
                return@Column
            }

            SectionHeader("Presets")
            PresetDropdown(
                presetNames = capabilities.presetNames,
                selectedLabel = state.activePresetName ?: "Custom",
                onSelect = { index -> playback.useEqPreset(index) },
            )

            SectionHeader("Bands")
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                capabilities.centerFreqsHz.forEachIndexed { band, hz ->
                    EqualizerBandBar(
                        label = formatFreq(hz),
                        value = state.bandLevelsMb.getOrElse(band) { 0 },
                        range = capabilities.bandLevelRangeMb,
                        onValueChange = { playback.setEqBandLevel(band, it) },
                        onValueChangeFinished = { playback.commitEqBandLevels() },
                        modifier = Modifier.fillMaxHeight().width(40.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, enabled = enabled, onCheckedChange = onChange) },
        modifier = Modifier.clickable(enabled = enabled) { onChange(!checked) },
    )
}

/** "Custom" is a status label, not a selectable option — only real device presets are tappable. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PresetDropdown(
    presetNames: List<String>,
    selectedLabel: String,
    onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            label = { Text("Preset") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            presetNames.forEachIndexed { index, name ->
                DropdownMenuItem(
                    text = { Text(name) },
                    onClick = { expanded = false; onSelect(index) },
                )
            }
        }
    }
}

/** [hz] < 1000 shown as e.g. "230 Hz"; otherwise as e.g. "3.6 kHz". */
private fun formatFreq(hz: Int): String =
    if (hz < 1000) "$hz Hz" else "${"%.1f".format(hz / 1000f)} kHz"

/** millibels -> "+3.0dB" / "-1.5dB" style label. */
private fun formatMb(levelMb: Int): String {
    val db = levelMb / 100f
    val sign = if (db >= 0) "+" else ""
    return "$sign${"%.1f".format(db)}dB"
}

/**
 * Vertical bar slider, since Compose Material3 has no built-in vertical
 * [androidx.compose.material3.Slider]. Drag-gesture handling mirrors
 * [com.altraplayer.mobile.ui.components.DraggableScrollbar]: `pointerInput` +
 * `awaitEachGesture`, `onSizeChanged` to map pixels to the value range. Value
 * changes fire continuously while dragging; [onValueChangeFinished] fires once
 * on release (commit point), matching the seek-bar scrub/commit pattern in
 * NowPlayingScreen.
 */
@Composable
private fun EqualizerBandBar(
    label: String,
    value: Int,
    range: IntRange,
    onValueChange: (Int) -> Unit,
    onValueChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var trackHeightPx by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val span = (range.last - range.first).coerceAtLeast(1)

    fun valueFromY(y: Float): Int {
        if (trackHeightPx <= 0f) return value
        val fraction = (1f - (y / trackHeightPx)).coerceIn(0f, 1f)
        return (range.first + fraction * span).roundToInt().coerceIn(range.first, range.last)
    }

    val fillFraction = ((value - range.first).toFloat() / span).coerceIn(0f, 1f)

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Text(formatMb(value), style = MaterialTheme.typography.labelSmall, maxLines = 1)
        Box(
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .onSizeChanged { trackHeightPx = it.height.toFloat() }
                .pointerInput(range) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        dragging = true
                        onValueChange(valueFromY(down.position.y))
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                            if (change == null || !change.pressed) break
                            onValueChange(valueFromY(change.position.y))
                            change.consume()
                        }
                        dragging = false
                        onValueChangeFinished()
                    }
                },
        ) {
            Box(
                Modifier
                    .fillMaxHeight(fillFraction)
                    .width(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(
                        if (dragging) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                    ),
            )
        }
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}
