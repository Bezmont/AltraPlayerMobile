package com.altraplayer.mobile.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.altraplayer.mobile.appContainer
import com.altraplayer.mobile.data.radio.RadioService
import com.altraplayer.mobile.data.radio.RadioStation
import com.altraplayer.mobile.data.radio.RadioTrack
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Backs the Radio browser: loads the selected provider's station directory,
 * resolves + starts streams through the shared [com.altraplayer.mobile.playback.PlaybackConnection],
 * and fetches per-station play history. Kept separate from [LibraryViewModel] so
 * on-device library concerns and internet-radio concerns stay decoupled.
 */
class RadioViewModel(app: Application) : AndroidViewModel(app) {

    private val container = app.appContainer
    private val repo = container.radioRepository
    private val settingsRepo = container.settingsRepository
    val playback = container.playbackConnection

    /** Favorite station keys ("<serviceId>:<stationId>"). */
    val favorites: StateFlow<Set<String>> =
        settingsRepo.radioFavorites.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private val _selectedService = MutableStateFlow(RadioService.SOMA_FM)
    val selectedService: StateFlow<RadioService> = _selectedService.asStateFlow()

    /** All selectable providers (only SomaFM today). */
    val services: List<RadioService> = RadioService.entries

    private val _stations = MutableStateFlow<List<RadioStation>>(emptyList())
    val stations: StateFlow<List<RadioStation>> = _stations.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    /** Non-null when the last load failed and produced no stations to show. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /**
     * Emits a station that should be auto-opened in Now Playing, e.g. when a
     * single-station provider (KEXP, Classical KING) is selected and starts
     * playing on its own, without the user clicking a station row.
     */
    private val _autoOpenStation = MutableSharedFlow<RadioStation>(extraBufferCapacity = 1)
    val autoOpenStation: SharedFlow<RadioStation> = _autoOpenStation.asSharedFlow()

    /** Load the station directory for the current service (cached after first success). */
    fun load(forceRefresh: Boolean = false) {
        viewModelScope.launch { fetchStations(_selectedService.value, forceRefresh) }
    }

    fun selectService(service: RadioService) {
        if (service == _selectedService.value) return
        _selectedService.value = service
        _stations.value = emptyList()
        viewModelScope.launch {
            val list = fetchStations(service)
            // Single-station providers (KEXP, Classical KING) have nothing to pick
            // from, so selecting the service is itself the "play" action.
            if (service.singleStation) {
                list.firstOrNull()?.let { station ->
                    play(station)
                    _autoOpenStation.tryEmit(station)
                }
            }
        }
    }

    private suspend fun fetchStations(service: RadioService, forceRefresh: Boolean = false): List<RadioStation> {
        _isLoading.value = true
        _error.value = null
        val list = repo.stations(service, forceRefresh)
        _stations.value = list
        if (list.isEmpty()) _error.value = "Couldn't load stations. Check your connection and retry."
        _isLoading.value = false
        return list
    }

    /**
     * Resolve [station]'s stream URL (off the main thread) and start playing it. The station
     * already loaded just resumes: starting it afresh would throw away its rewind buffer.
     */
    fun play(station: RadioStation) {
        val current = playback.currentRadioStation.value
        if (current != null && favoriteKey(current) == favoriteKey(station)) {
            playback.resume()
            return
        }
        viewModelScope.launch {
            val url = repo.resolveStream(station)
            if (url != null) {
                playback.playRadio(station.copy(streamUrl = url), url)
                settingsRepo.setLastRadioStation(station.serviceId, station.id)
            } else {
                _error.value = "Couldn't start ${station.title}. Try again."
            }
        }
    }

    /**
     * Resume the last-played station when the Radio browser is opened, unless a
     * station is already streaming. Loads the directory if needed to resolve the
     * saved id to a full [RadioStation].
     */
    fun resumeLastStation() {
        if (playback.currentRadioStation.value != null) return
        viewModelScope.launch {
            val (serviceId, stationId) = settingsRepo.loadLastRadioStation() ?: return@launch
            val service = RadioService.fromId(serviceId)
            val list = repo.stations(service)
            val station = list.firstOrNull { it.id == stationId } ?: return@launch
            // Guard again in case something started while we were fetching.
            if (playback.currentRadioStation.value == null) play(station)
        }
    }

    /** Toggle a station's favorite flag (persisted). */
    fun toggleFavorite(station: RadioStation) {
        viewModelScope.launch { settingsRepo.toggleRadioFavorite(favoriteKey(station)) }
    }

    fun favoriteKey(station: RadioStation): String = "${station.serviceId}:${station.id}"

    /** Recently-played history for a station, newest first. Empty on failure. */
    suspend fun history(station: RadioStation): List<RadioTrack> =
        repo.history(RadioService.fromId(station.serviceId), station.id)
}
