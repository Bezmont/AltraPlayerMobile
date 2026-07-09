package com.altraplayer.mobile.playback

import android.media.audiofx.Equalizer
import android.util.Log
import com.altraplayer.mobile.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Device-reported equalizer shape — queried fresh on every [EqualizerController.attach]. */
data class EqualizerCapabilities(
    val numberOfBands: Int,
    val bandLevelRangeMb: IntRange,
    val centerFreqsHz: List<Int>,
    val presetNames: List<String>,
)

data class EqualizerUiState(
    /** False until attached to a live audio session (or the device lacks the effect). */
    val available: Boolean = false,
    val capabilities: EqualizerCapabilities? = null,
    val enabled: Boolean = false,
    val bandLevelsMb: List<Int> = emptyList(),
    /** Null means "Custom" — cleared as soon as any band is dragged. */
    val activePresetName: String? = null,
)

/**
 * Wraps one [Equalizer] instance attached to [PlaybackService]'s live audio
 * session. The session id can change during the player's lifetime, so
 * [attach] is called again (releasing the prior instance) whenever it does —
 * see `AnalyticsListener.onAudioSessionIdChanged` in `PlaybackService`.
 *
 * Presets are device/vendor-specific and not portable across devices or
 * reinstalls, so only the preset *name* is persisted as a cosmetic "currently
 * selected" hint — restoring a session always applies saved band levels
 * directly via [setBandLevel], never [usePreset] by index.
 */
class EqualizerController(
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private var equalizer: Equalizer? = null
    private var attachedSessionId: Int? = null

    private val _uiState = MutableStateFlow(EqualizerUiState())
    val uiState: StateFlow<EqualizerUiState> = _uiState.asStateFlow()

    /** No-op if already attached to this exact session — cheap to call from a general event listener. */
    fun attach(sessionId: Int) {
        if (sessionId == attachedSessionId && equalizer != null) return
        Log.d(TAG, "attach: sessionId=$sessionId")
        attachedSessionId = sessionId
        equalizer?.release()
        equalizer = null

        val eq = try {
            Equalizer(0, sessionId)
        } catch (e: Exception) {
            Log.w(TAG, "Equalizer unavailable on this device: ${e.javaClass.simpleName}: ${e.message}")
            _uiState.value = EqualizerUiState()
            return
        }
        equalizer = eq

        val capabilities = try {
            EqualizerCapabilities(
                numberOfBands = eq.numberOfBands.toInt(),
                bandLevelRangeMb = eq.bandLevelRange.let { it[0].toInt()..it[1].toInt() },
                centerFreqsHz = (0 until eq.numberOfBands).map { eq.getCenterFreq(it.toShort()) / 1000 },
                // Some vendor implementations return preset names with a stray
                // trailing null/non-printable byte — strip it so the UI doesn't
                // render mojibake.
                presetNames = (0 until eq.numberOfPresets).map {
                    eq.getPresetName(it.toShort()).trimEnd { c -> c.code < 0x20 || c.code == 0xFFFD }
                },
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query equalizer capabilities: ${e.javaClass.simpleName}: ${e.message}")
            eq.release()
            equalizer = null
            _uiState.value = EqualizerUiState()
            return
        }
        Log.d(TAG, "attach: capabilities=$capabilities")

        scope.launch {
            val saved = settingsRepository.settings.first()
            eq.setEnabled(saved.eqEnabled)

            val bandLevels = if (saved.eqBandLevels.size == capabilities.numberOfBands) {
                saved.eqBandLevels.forEachIndexed { band, level ->
                    eq.setBandLevel(band.toShort(), level.toShort())
                }
                saved.eqBandLevels
            } else {
                (0 until capabilities.numberOfBands).map { eq.getBandLevel(it.toShort()).toInt() }
            }

            val activePresetName = saved.eqPresetName
                .takeIf { it.isNotEmpty() && it in capabilities.presetNames }

            _uiState.value = EqualizerUiState(
                available = true,
                capabilities = capabilities,
                enabled = saved.eqEnabled,
                bandLevelsMb = bandLevels,
                activePresetName = activePresetName,
            )
            Log.d(TAG, "attach: ready, enabled=${saved.eqEnabled}, bandLevels=$bandLevels")
        }
    }

    fun release() {
        equalizer?.release()
        equalizer = null
        attachedSessionId = null
        _uiState.value = EqualizerUiState()
    }

    fun setEnabled(enabled: Boolean) {
        equalizer?.setEnabled(enabled) ?: return
        _uiState.value = _uiState.value.copy(enabled = enabled)
        scope.launch { settingsRepository.setEqEnabled(enabled) }
    }

    /** Live-updates a band while dragging; not persisted until [commitBandLevels]. */
    fun setBandLevel(band: Int, levelMb: Int) {
        val eq = equalizer ?: return
        eq.setBandLevel(band.toShort(), levelMb.toShort())
        val state = _uiState.value
        val levels = state.bandLevelsMb.toMutableList()
        if (band !in levels.indices) return
        levels[band] = levelMb
        _uiState.value = state.copy(bandLevelsMb = levels, activePresetName = null)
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
        val eq = equalizer ?: return
        val state = _uiState.value
        val capabilities = state.capabilities ?: return
        val presetName = capabilities.presetNames.getOrNull(index) ?: return

        // Vendor "Normal" presets often aren't actually flat (they bake in a
        // house curve) — force true 0mB on every band instead of trusting the
        // device, since users expect "Normal" to mean "no coloration."
        val levels = if (presetName.equals("Normal", ignoreCase = true)) {
            val flat = List(capabilities.numberOfBands) { 0 }
            flat.forEachIndexed { band, level -> eq.setBandLevel(band.toShort(), level.toShort()) }
            flat
        } else {
            eq.usePreset(index.toShort())
            // Presets don't always land exactly on their nominal values — read
            // back what was actually applied.
            (0 until capabilities.numberOfBands).map { eq.getBandLevel(it.toShort()).toInt() }
        }

        _uiState.value = state.copy(bandLevelsMb = levels, activePresetName = presetName)
        scope.launch {
            settingsRepository.setEqBandLevels(levels)
            settingsRepository.setEqPresetName(presetName)
        }
    }

    companion object {
        private const val TAG = "EqualizerController"
    }
}
