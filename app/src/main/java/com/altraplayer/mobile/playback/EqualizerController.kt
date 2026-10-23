package com.altraplayer.mobile.playback

import com.altraplayer.mobile.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The equalizer's band layout and presets — fixed, since the EQ is in-app. */
data class EqualizerCapabilities(
    val numberOfBands: Int,
    val bandLevelRangeMb: IntRange,
    val centerFreqsHz: List<Int>,
    val presetNames: List<String>,
)

data class EqualizerUiState(
    /** False until saved settings have been loaded onto the processor. */
    val available: Boolean = false,
    val capabilities: EqualizerCapabilities? = null,
    val enabled: Boolean = false,
    val bandLevelsMb: List<Int> = emptyList(),
    /** Null means "Custom" — cleared as soon as any band is dragged. */
    val activePresetName: String? = null,
)

/**
 * Drives [processor], the in-app EQ in ExoPlayer's audio sink (see
 * [EqAudioProcessor] for why the platform `Equalizer` was dropped), and holds
 * the UI state. Band levels are persisted raw (millibels) as the restore
 * source of truth; the preset name is only a cosmetic "currently selected" hint.
 */
class EqualizerController(
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope,
) {
    val processor = EqAudioProcessor(CENTER_FREQS_HZ)

    private val capabilities = EqualizerCapabilities(
        numberOfBands = CENTER_FREQS_HZ.size,
        bandLevelRangeMb = -1500..1500,
        centerFreqsHz = CENTER_FREQS_HZ,
        presetNames = PRESETS.map { it.first },
    )

    private val _uiState = MutableStateFlow(EqualizerUiState())
    val uiState: StateFlow<EqualizerUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            val saved = settingsRepository.settings.first()
            val bandLevels = saved.eqBandLevels
                .takeIf { it.size == capabilities.numberOfBands }
                ?: List(capabilities.numberOfBands) { 0 }
            processor.setParams(saved.eqEnabled, bandLevels)
            _uiState.value = EqualizerUiState(
                available = true,
                capabilities = capabilities,
                enabled = saved.eqEnabled,
                bandLevelsMb = bandLevels,
                activePresetName = saved.eqPresetName.takeIf { it in capabilities.presetNames },
            )
        }
    }

    fun setEnabled(enabled: Boolean) {
        val state = _uiState.value
        if (!state.available) return
        _uiState.value = state.copy(enabled = enabled)
        processor.setParams(enabled, state.bandLevelsMb)
        scope.launch { settingsRepository.setEqEnabled(enabled) }
    }

    /** Live-updates a band while dragging; not persisted until [commitBandLevels]. */
    fun setBandLevel(band: Int, levelMb: Int) {
        val state = _uiState.value
        if (band !in state.bandLevelsMb.indices) return
        val levels = state.bandLevelsMb.toMutableList().apply { this[band] = levelMb }
        _uiState.value = state.copy(bandLevelsMb = levels, activePresetName = null)
        processor.setParams(state.enabled, levels)
    }

    /** Persist the current band levels — call once on drag release. */
    fun commitBandLevels() {
        val state = _uiState.value
        scope.launch {
            settingsRepository.setEqBandLevels(state.bandLevelsMb)
            settingsRepository.setEqPresetName(state.activePresetName ?: "")
        }
    }

    fun usePreset(index: Int) {
        val state = _uiState.value
        if (!state.available) return
        val (name, levels) = PRESETS.getOrNull(index) ?: return
        _uiState.value = state.copy(bandLevelsMb = levels, activePresetName = name)
        processor.setParams(state.enabled, levels)
        scope.launch {
            settingsRepository.setEqBandLevels(levels)
            settingsRepository.setEqPresetName(name)
        }
    }

    private companion object {
        val CENTER_FREQS_HZ = listOf(60, 230, 910, 3600, 14000)

        // The stock Android (AOSP bundle) preset curves for these five bands, in
        // millibels, so names and shapes match what the platform EQ offered —
        // except "Normal", which is truly flat (the stock one bakes in a curve).
        val PRESETS: List<Pair<String, List<Int>>> = listOf(
            "Normal" to listOf(0, 0, 0, 0, 0),
            "Classical" to listOf(500, 300, -200, 400, 400),
            "Dance" to listOf(600, 0, 200, 400, 100),
            "Flat" to listOf(0, 0, 0, 0, 0),
            "Folk" to listOf(300, 0, 0, 200, -100),
            "Heavy Metal" to listOf(400, 100, 900, 300, 0),
            "Hip Hop" to listOf(500, 300, 0, 100, 300),
            "Jazz" to listOf(400, 200, -200, 200, 500),
            "Pop" to listOf(-100, 200, 500, 100, -200),
            "Rock" to listOf(500, 300, -100, 300, 500),
        )
    }
}
