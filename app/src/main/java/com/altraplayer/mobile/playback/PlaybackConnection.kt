package com.altraplayer.mobile.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.altraplayer.mobile.PlaybackService
import com.altraplayer.mobile.data.MusicRepository
import com.altraplayer.mobile.data.SettingsRepository
import com.altraplayer.mobile.data.model.Song
import com.altraplayer.mobile.data.radio.RadioRepository
import com.altraplayer.mobile.data.radio.RadioService
import com.altraplayer.mobile.data.radio.RadioStation
import com.altraplayer.mobile.playback.radiobuffer.RadioRewind
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * App-wide holder for the [MediaController] that talks to [PlaybackService].
 * Exposes playback state as flows so any screen (mini player, Now Playing,
 * queue) reflects the single source of truth, and offers the command surface
 * the UI needs. Lives for the whole process in the app container.
 */
class PlaybackConnection(
    private val context: Context,
    private val repository: MusicRepository,
    private val settings: SettingsRepository,
    private val radioRepository: RadioRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected = _isConnected.asStateFlow()

    // False until startup hydration has settled: the controller is connected, the
    // first library scan has finished, and the saved queue has been put back on
    // the player (or found to be absent). Screens that render the queue show a
    // loading state until then instead of briefly rendering an empty player.
    // Never goes back to false.
    private val _isRestored = MutableStateFlow(false)
    val isRestored = _isRestored.asStateFlow()

    // A restore requested by a scan that finished before the controller connected;
    // run as soon as it does.
    private var pendingRestore: Map<Long, Song>? = null

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying = _isPlaying.asStateFlow()

    private val _currentMediaId = MutableStateFlow<String?>(null)
    val currentMediaId = _currentMediaId.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs = _durationMs.asStateFlow()

    /** Place in the radio rewind buffer; null unless a buffered station is loaded. */
    private val _radioRewind = MutableStateFlow<RadioRewind?>(null)
    val radioRewind = _radioRewind.asStateFlow()

    /** Whether a station is streaming or recording, playing or paused, so [stopRadio] has something to do. */
    private val _canStopRadio = MutableStateFlow(false)
    val canStopRadio = _canStopRadio.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled = _shuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode = _repeatMode.asStateFlow()

    private val _queueMediaIds = MutableStateFlow<List<String>>(emptyList())
    val queueMediaIds = _queueMediaIds.asStateFlow()

    // Timeline indices in the order they will actually play (i.e. respecting
    // shuffle). Identity [0, 1, 2, …] when shuffle is off. Lets the UI present
    // the *real* next/previous track when swiping through Now Playing.
    private val _playbackOrder = MutableStateFlow<List<Int>>(emptyList())
    val playbackOrder = _playbackOrder.asStateFlow()

    // Emits whenever the user starts fresh playback (Play All, Shuffle, tapping a
    // song). The UI observes this to jump to the Now Playing screen.
    private val _openNowPlaying = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val openNowPlaying = _openNowPlaying.asSharedFlow()

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex = _currentIndex.asStateFlow()

    // The station currently streaming, or null when playing library audio. Set by
    // [playRadio] and cleared by [refreshState] as soon as the current media item
    // is no longer a radio stream (e.g. the user starts a song).
    private val _currentRadioStation = MutableStateFlow<RadioStation?>(null)
    val currentRadioStation = _currentRadioStation.asStateFlow()

    // Live track title parsed from the stream's ICY metadata ("Artist - Title").
    private val _radioTrackTitle = MutableStateFlow<String?>(null)
    val radioTrackTitle = _radioTrackTitle.asStateFlow()

    // True when radio mode was entered (e.g. via the remote's pick-nothing
    // "playtype" toggle, see [enterRadioMode]) but there was no last-played
    // station to resume — Now Playing shows a "No station loaded" placeholder
    // until the user either picks a station from the Radio browser or exits
    // back to library via [exitRadioMode].
    private val _radioNoStationLoaded = MutableStateFlow(false)
    val radioNoStationLoaded = _radioNoStationLoaded.asStateFlow()

    // Equalizer state lives in PlaybackService (attached to the live audio
    // session); this flattens its own StateFlow-of-a-StateFlow into one always-
    // current flow the UI can collect directly.
    val equalizerUiState: StateFlow<EqualizerUiState> =
        PlaybackService.equalizerController
            .flatMapLatest { it?.uiState ?: flowOf(EqualizerUiState()) }
            .stateIn(scope, SharingStarted.WhileSubscribed(5000), EqualizerUiState())

    // Number of items in the *local music* queue: the live player queue normally,
    // or the snapshot preserved while radio plays. Drives the drawer's Local Queue
    // entry (shown only when > 0).
    private val _localQueueCount = MutableStateFlow(0)
    val localQueueCount = _localQueueCount.asStateFlow()

    // The music queue captured when radio took over the shared player, so
    // [returnToLocalQueue] can restore exactly where the user left off.
    private data class LocalQueueSnapshot(
        val items: List<MediaItem>,
        val index: Int,
        val positionMs: Long,
        val shuffle: Boolean,
        val repeat: Int,
    )
    private var localQueueSnapshot: LocalQueueSnapshot? = null

    // Whether there is a last-played station [enterRadioMode] could resume — i.e.
    // whether it's worth offering a "switch to radio" button while music plays.
    private val _hasRadioStationToResume = MutableStateFlow(false)
    val hasRadioStationToResume = _hasRadioStationToResume.asStateFlow()

    init {
        // The live ICY title comes from PlaybackService's own player listener:
        // `onMetadata` is not forwarded to a MediaController, so listening for it
        // here would only ever report the title the stream started with.
        scope.launch {
            PlaybackService.icyTitle.collect { title ->
                if (_currentRadioStation.value != null) _radioTrackTitle.value = title
            }
        }
        scope.launch {
            _hasRadioStationToResume.value = settings.loadLastRadioStation() != null
        }
    }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Play counts are recorded by PlaybackService (ListenCounter), not here.
            refreshState()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            refreshState()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            refreshState()
        }
    }

    fun connect() {
        if (controllerFuture != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                val c = future.get()
                controller = c
                c.addListener(listener)
                _isConnected.value = true
                refreshState()
                startPositionLoop()
                pendingRestore?.let {
                    pendingRestore = null
                    restoreQueueIfEmpty(it)
                }
            },
            MoreExecutors.directExecutor(),
        )
    }

    // Persisting the queue and resume point is done by PlaybackService on the
    // real player, not here: this controller only exists while the UI has been
    // opened, so playback started from Bluetooth with no UI went unsaved.
    private fun startPositionLoop() {
        scope.launch {
            while (_isConnected.value) {
                controller?.let { c ->
                    _positionMs.value = c.currentPosition.coerceAtLeast(0)
                    _durationMs.value = c.duration.coerceAtLeast(0)
                    updateRadioRewind(c)
                }
                delay(500)
            }
        }
    }

    private fun refreshState() {
        val c = controller ?: return
        // Drive the play/pause button off playback *intent* (playWhenReady), not
        // the momentary isPlaying — which dips to false while the next track
        // buffers, flashing the icon on every track change. Treat a finished
        // queue as not-playing so the button doesn't read as playing at the end.
        // STATE_IDLE also reads as not-playing: it's what an unrecovered player
        // error leaves behind, and playWhenReady alone would otherwise still
        // claim "playing" while nothing is actually loaded.
        _isPlaying.value = c.playWhenReady &&
            c.playbackState != Player.STATE_ENDED &&
            c.playbackState != Player.STATE_IDLE
        _currentMediaId.value = c.currentMediaItem?.mediaId
        // Drop radio state the moment the current item stops being a radio stream
        // (e.g. the user played a library song), so the UI reverts to music mode.
        val isRadio = c.currentMediaItem?.mediaId?.startsWith(RADIO_ID_PREFIX) == true
        if (!isRadio) {
            _currentRadioStation.value = null
            _radioTrackTitle.value = null
            localQueueSnapshot = null
        } else if (_currentRadioStation.value == null) {
            // A stream started from outside the app (Android Auto) never went through
            // playRadio, so rebuild the station from the media item for Now Playing.
            c.currentMediaItem?.let { item ->
                _currentRadioStation.value = stationFromMediaItem(item)
                _radioNoStationLoaded.value = false
                _hasRadioStationToResume.value = true
            }
        }
        // Idle but still wanting to play is a failed stream, which may yet be reconnecting.
        _canStopRadio.value = isRadio && (c.playbackState != Player.STATE_IDLE || c.playWhenReady)
        // The local music queue is the live player queue, unless radio has taken
        // over the player — then it's the snapshot we set aside.
        _localQueueCount.value = if (isRadio) (localQueueSnapshot?.items?.size ?: 0) else c.mediaItemCount
        _shuffleEnabled.value = c.shuffleModeEnabled
        _repeatMode.value = c.repeatMode
        _currentIndex.value = c.currentMediaItemIndex.coerceAtLeast(0)
        // Reset position together with duration so a track change doesn't briefly
        // show the previous position against the new (shorter) duration — which
        // snaps the progress bar to the end.
        _positionMs.value = c.currentPosition.coerceAtLeast(0)
        _durationMs.value = c.duration.coerceAtLeast(0)
        updateRadioRewind(c)
        _queueMediaIds.value = buildList {
            for (i in 0 until c.mediaItemCount) {
                add(c.getMediaItemAt(i).mediaId)
            }
        }
        // Walk the timeline in shuffle order (REPEAT_OFF so it terminates after
        // one full pass) to expose the true play order.
        val timeline = c.currentTimeline
        _playbackOrder.value = if (timeline.isEmpty) {
            emptyList()
        } else {
            buildList {
                val count = timeline.windowCount
                var i = timeline.getFirstWindowIndex(c.shuffleModeEnabled)
                while (i != C.INDEX_UNSET && size < count) {
                    add(i)
                    i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, c.shuffleModeEnabled)
                }
            }
        }
    }

    /** Where "live" is in the current window, or null if this isn't a rewindable station. */
    private fun radioLivePosition(c: MediaController): Long? {
        if (c.currentMediaItem?.mediaId?.startsWith(RADIO_ID_PREFIX) != true) return null
        // An unbuffered station (buffer set to 0) isn't seekable.
        if (!c.isCurrentMediaItemLive || !c.isCurrentMediaItemSeekable) return null
        return c.currentTimeline.getWindow(c.currentMediaItemIndex, Timeline.Window()).defaultPositionMs
    }

    private fun updateRadioRewind(
        c: MediaController,
        // No state yet means the station has only just started, which is live.
        wasLive: Boolean = _radioRewind.value?.isLive ?: true,
    ) {
        _radioRewind.value = radioLivePosition(c)?.let { RadioRewind.of(c.currentPosition, it, wasLive) }
    }

    // --- Commands ---

    /** Play the station from [behindLiveMs] ago; 0 is live. */
    fun seekRadio(behindLiveMs: Long) {
        val c = controller ?: return
        val live = radioLivePosition(c) ?: return
        val target = RadioRewind.positionFor(behindLiveMs, live)
        if (target == null) c.seekToDefaultPosition() else c.seekTo(target)
        updateRadioRewind(c, wasLive = target == null)
    }

    /** Step through the radio buffer; negative goes back. */
    fun skipRadio(deltaMs: Long) {
        val c = controller ?: return
        val live = radioLivePosition(c) ?: return
        seekRadio(live - c.currentPosition - deltaMs)
    }

    /** Replace the queue with [songs] and start playing at [startIndex]. */
    fun playSongs(songs: List<Song>, startIndex: Int) {
        val c = controller ?: return
        if (songs.isEmpty()) return
        _radioNoStationLoaded.value = false
        c.setMediaItems(songs.map { it.toMediaItem() }, startIndex.coerceIn(0, songs.lastIndex), 0L)
        c.prepare()
        c.play()
        _openNowPlaying.tryEmit(Unit)
    }

    /**
     * Replace the queue with a single live radio [station] stream and play it.
     * Unlike [playSongs] this does **not** emit [openNowPlaying] — the radio UI
     * navigates to its own station screen explicitly. Turns shuffle off (a
     * one-item stream has no order) and clears any ICY title until the stream
     * reports one.
     */
    fun playRadio(station: RadioStation, streamUrl: String) {
        val c = controller ?: return
        _radioNoStationLoaded.value = false
        // Preserve the current *music* queue (contents, track, position, modes) the
        // first time radio takes over the shared player, so the user can return to
        // it. Don't overwrite it when switching radio → radio.
        val leavingMusic = c.currentMediaItem?.mediaId?.startsWith(RADIO_ID_PREFIX) != true
        if (leavingMusic && c.mediaItemCount > 0) {
            localQueueSnapshot = LocalQueueSnapshot(
                items = (0 until c.mediaItemCount).map { c.getMediaItemAt(it) },
                index = c.currentMediaItemIndex.coerceAtLeast(0),
                positionMs = c.currentPosition.coerceAtLeast(0),
                shuffle = c.shuffleModeEnabled,
                repeat = c.repeatMode,
            )
        }
        c.shuffleModeEnabled = false
        c.repeatMode = Player.REPEAT_MODE_OFF
        _radioTrackTitle.value = null
        _currentRadioStation.value = station
        _radioRewind.value = null
        _hasRadioStationToResume.value = true
        c.setMediaItem(radioMediaItem(station, streamUrl))
        c.prepare()
        c.play()
    }

    /**
     * Restore the music queue that was playing when radio took over, at the same
     * track and position, and resume it. No-op if nothing was preserved. Used by
     * the drawer's Local Queue entry to switch back from radio.
     */
    fun returnToLocalQueue() {
        val c = controller ?: return
        val snap = localQueueSnapshot ?: return
        localQueueSnapshot = null
        _currentRadioStation.value = null
        _radioTrackTitle.value = null
        c.setMediaItems(snap.items, snap.index, snap.positionMs)
        c.shuffleModeEnabled = snap.shuffle
        c.repeatMode = snap.repeat
        c.prepare()
        c.play()
    }

    /**
     * Enter radio mode without picking a station — resumes the last-played
     * station (mirroring [com.altraplayer.mobile.ui.RadioViewModel.resumeLastStation]),
     * or shows a "No station loaded" placeholder if there is none or it fails to
     * resolve. Used by the remote control's two-way, pick-nothing "playtype"
     * command; there is no in-app UI entry point for this (the Radio browser's
     * station list is how the app itself picks a station).
     */
    fun enterRadioMode(onSettled: () -> Unit = {}) {
        if (_currentRadioStation.value != null || _radioNoStationLoaded.value) {
            onSettled()
            return
        }
        scope.launch {
            val last = settings.loadLastRadioStation()
            val station = last?.let { (serviceId, stationId) ->
                radioRepository.stations(RadioService.fromId(serviceId)).firstOrNull { it.id == stationId }
            }
            val url = station?.let { radioRepository.resolveStream(it) }
            if (station != null && url != null) {
                playRadio(station.copy(streamUrl = url), url)
            } else {
                controller?.pause()
                _radioNoStationLoaded.value = true
            }
            onSettled()
        }
    }

    /**
     * Leave radio mode, whether a station is actually streaming or the
     * "No station loaded" placeholder is showing — the counterpart to
     * [enterRadioMode] for the remote's "playtype" command.
     */
    fun exitRadioMode() {
        if (_currentRadioStation.value != null) {
            returnToLocalQueue()
        } else if (_radioNoStationLoaded.value) {
            _radioNoStationLoaded.value = false
        }
    }

    /** Turn on shuffle and play [songs] from a random starting track. */
    fun shufflePlay(songs: List<Song>) {
        val c = controller ?: return
        if (songs.isEmpty()) return
        _radioNoStationLoaded.value = false
        c.shuffleModeEnabled = true
        val start = songs.indices.random()
        c.setMediaItems(songs.map { it.toMediaItem() }, start, 0L)
        c.prepare()
        c.play()
        _openNowPlaying.tryEmit(Unit)
    }

    fun playNext(songs: List<Song>) {
        val c = controller ?: return
        if (songs.isEmpty()) return
        // "Play next" inserts right after the current track in linear order; with shuffle on
        // the shuffled order wouldn't play them next, so turn shuffle off first.
        if (c.shuffleModeEnabled) c.shuffleModeEnabled = false
        val insertIndex = (c.currentMediaItemIndex + 1).coerceIn(0, c.mediaItemCount)
        c.addMediaItems(insertIndex, songs.map { it.toMediaItem() })
        if (c.mediaItemCount == songs.size) {
            c.prepare()
        }
    }

    fun addToQueue(songs: List<Song>) {
        val c = controller ?: return
        if (songs.isEmpty()) return
        val wasEmpty = c.mediaItemCount == 0
        c.addMediaItems(songs.map { it.toMediaItem() })
        if (wasEmpty) c.prepare()
    }

    fun togglePlayPause() {
        val c = controller ?: return
        // An idle player (failed or dropped stream) can still have playWhenReady set; the button
        // shows "play" then, so act on that and re-prepare.
        if (c.playbackState == Player.STATE_IDLE) {
            c.prepare()
            c.play()
        } else if (c.playWhenReady) {
            c.pause()
        } else {
            c.play()
        }
    }

    /**
     * Stop streaming and delete the rewind buffer (see `PlaybackService.SessionPlayer.stop`). The
     * station stays loaded; play reconnects at live.
     */
    fun stopRadio() {
        val c = controller ?: return
        if (c.currentMediaItem?.mediaId?.startsWith(RADIO_ID_PREFIX) == true) c.stop()
    }

    /** Make sure the loaded item is playing, without restarting it. */
    fun resume() {
        val c = controller ?: return
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    fun next() {
        controller?.seekToNextMediaItem()
    }

    fun previous() {
        controller?.seekToPreviousMediaItem()
    }

    fun seekTo(ms: Long) {
        controller?.seekTo(ms)
        _positionMs.value = ms
    }

    fun playIndex(index: Int, play: Boolean = true, disableShuffle: Boolean = false) {
        val c = controller ?: return
        if (disableShuffle && c.shuffleModeEnabled) c.shuffleModeEnabled = false
        c.seekToDefaultPosition(index)
        if (play) c.play()
    }

    fun toggleShuffle() {
        val c = controller ?: return
        c.shuffleModeEnabled = !c.shuffleModeEnabled
    }

    /** OFF -> ALL -> ONE -> OFF */
    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun moveQueueItem(from: Int, to: Int, disableShuffle: Boolean = false) {
        val c = controller ?: return
        if (disableShuffle && c.shuffleModeEnabled) c.shuffleModeEnabled = false
        c.moveMediaItem(from, to)
    }

    /**
     * "Play next" for a track already in the queue: moves it to just after the
     * current track. Like [playNext], turns shuffle off, since the shuffled order
     * wouldn't play it next.
     */
    fun moveToPlayNext(index: Int) {
        val c = controller ?: return
        val current = c.currentMediaItemIndex
        if (index !in 0 until c.mediaItemCount || index == current) return
        if (c.shuffleModeEnabled) c.shuffleModeEnabled = false
        // Removing an earlier item shifts the current one down by one.
        val target = if (index < current) current else current + 1
        if (target != index) c.moveMediaItem(index, target)
    }

    /** Applies a series of `moveMediaItem(from, to)` steps (see `ui/queue/QueueSelection.kt`). */
    fun applyQueueMoves(moves: List<Pair<Int, Int>>, disableShuffle: Boolean = false) {
        val c = controller ?: return
        if (moves.isEmpty()) return
        if (disableShuffle && c.shuffleModeEnabled) c.shuffleModeEnabled = false
        moves.forEach { (from, to) -> c.moveMediaItem(from, to) }
    }

    /** Removes `[from, toExclusive)` runs of the queue, given last run first so indices stay valid. */
    fun removeQueueRuns(runs: List<Pair<Int, Int>>) {
        val c = controller ?: return
        runs.forEach { (from, toExclusive) -> c.removeMediaItems(from, toExclusive) }
    }

    /**
     * Removes the queue item at [index] and returns what [restoreQueueItem] needs to put it
     * back (for the queue screen's Undo), or null if nothing was removed.
     */
    fun removeQueueItem(index: Int): RemovedQueueItem? {
        val c = controller ?: return null
        if (index !in 0 until c.mediaItemCount) return null
        val removed = RemovedQueueItem(
            index = index,
            mediaItem = c.getMediaItemAt(index),
            wasCurrent = index == c.currentMediaItemIndex,
            positionMs = c.currentPosition,
            wasPlaying = c.playWhenReady,
        )
        c.removeMediaItem(index)
        return removed
    }

    /**
     * Undo of [removeQueueItem]: re-inserts the item at its old index. [mediaItem] overrides the
     * captured one (the UI rebuilds it from the song, since items read back through a controller
     * may not carry their uri). If the removed track was the one playing, playback goes back to it
     * where it left off.
     */
    fun restoreQueueItem(removed: RemovedQueueItem, mediaItem: MediaItem = removed.mediaItem) {
        val c = controller ?: return
        val wasEmpty = c.mediaItemCount == 0
        val index = removed.index.coerceIn(0, c.mediaItemCount)
        c.addMediaItem(index, mediaItem)
        if (removed.wasCurrent) {
            c.seekTo(index, removed.positionMs)
            if (wasEmpty) c.prepare()
            c.playWhenReady = removed.wasPlaying
        } else if (wasEmpty) {
            c.prepare()
        }
    }

    fun clearQueue() {
        controller?.clearMediaItems()
        scope.launch(Dispatchers.IO) {
            repository.saveQueue(emptyList())
            settings.savePlaybackState(0, 0L, shuffle = false, repeatMode = Player.REPEAT_MODE_OFF)
        }
    }

    /** After the library is loaded, rebuild the persisted queue if idle. */
    fun restoreQueueIfEmpty(songsById: Map<Long, Song>) {
        val c = controller
        if (c == null) {
            // The scan beat the controller connection; restore once connected
            // rather than dropping the saved queue.
            pendingRestore = songsById
            return
        }
        if (c.mediaItemCount > 0) {
            _isRestored.value = true
            return
        }
        scope.launch {
            try {
                val savedIds = repository.loadQueue()
                val saved = settings.loadPlaybackState()
                val (songs, startIndex) = resolveSavedQueue(savedIds, saved?.index ?: 0, songsById)
                if (songs.isNotEmpty()) {
                    // Resume on the track/position and with the shuffle+repeat the
                    // user left off with.
                    val startPositionMs = saved?.positionMs ?: 0L
                    c.setMediaItems(songs.map { it.toMediaItem() }, startIndex, startPositionMs)
                    c.shuffleModeEnabled = saved?.shuffle ?: false
                    c.repeatMode = saved?.repeatMode ?: Player.REPEAT_MODE_OFF
                    c.prepare()
                    // Restored paused; the user left off here.
                    refreshState()
                }
            } finally {
                // Set only after refreshState has published the restored queue, so
                // no frame sees "restored" alongside a still-empty queue.
                _isRestored.value = true
            }
        }
    }

    // --- Equalizer ---

    fun setEqEnabled(enabled: Boolean) {
        PlaybackService.equalizerController.value?.setEnabled(enabled)
    }

    fun setEqBandLevel(band: Int, levelMb: Int) {
        PlaybackService.equalizerController.value?.setBandLevel(band, levelMb)
    }

    fun commitEqBandLevels() {
        PlaybackService.equalizerController.value?.commitBandLevels()
    }

    fun useEqPreset(index: Int) {
        PlaybackService.equalizerController.value?.usePreset(index)
    }
}

/** Prefix marking a [MediaItem] as a live radio stream rather than a library song. */
const val RADIO_ID_PREFIX = "radio:"

/**
 * The saved queue as playable songs, plus the saved index moved onto that list. Songs no longer
 * in the library are dropped, so the saved index (a position in the *full* saved list) has to
 * be remapped: it lands on the same track, or the next surviving one if that track is gone.
 * Using it unmapped resumed on a track shifted back by however many earlier songs were missing.
 */
internal fun <T> resolveSavedQueue(
    savedIds: List<Long>,
    savedIndex: Int,
    songsById: Map<Long, T>,
): Pair<List<T>, Int> {
    val kept = savedIds.withIndex().mapNotNull { (i, id) -> songsById[id]?.let { i to it } }
    val songs = kept.map { it.second }
    val start = kept.indexOfFirst { it.first >= savedIndex }.let { if (it < 0) songs.lastIndex else it }
    return songs to start.coerceAtLeast(0)
}

/** A queue item taken out by [PlaybackConnection.removeQueueItem], kept so the removal can be undone. */
data class RemovedQueueItem(
    val index: Int,
    val mediaItem: MediaItem,
    val wasCurrent: Boolean,
    val positionMs: Long,
    val wasPlaying: Boolean,
)

/** Media id for a radio [station], e.g. `radio:soma:groovesalad`. */
fun radioMediaId(station: RadioStation): String =
    "$RADIO_ID_PREFIX${station.serviceId}:${station.id}"

/** The [RadioStation] a radio [MediaItem] (see [radioMediaItem]) was built from, as far as it says. */
private fun stationFromMediaItem(item: MediaItem): RadioStation {
    val (serviceId, stationId) = item.mediaId.removePrefix(RADIO_ID_PREFIX).split(":", limit = 2)
        .let { it[0] to it.getOrElse(1) { "" } }
    val md = item.mediaMetadata
    return RadioStation(
        serviceId = serviceId,
        id = stationId,
        title = (md.station ?: md.title)?.toString().orEmpty(),
        description = "",
        imageUrl = md.artworkUri?.toString(),
        playlistUrl = null,
        streamUrl = item.localConfiguration?.uri?.toString(),
    )
}

/** Build a live-stream [MediaItem] for a radio station (title + provider + artwork). */
internal fun radioMediaItem(station: RadioStation, streamUrl: String): MediaItem =
    MediaItem.Builder()
        .setMediaId(radioMediaId(station))
        .setUri(streamUrl)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(station.title)
                .setStation(station.title)
                .setArtist(com.altraplayer.mobile.data.radio.RadioService.fromId(station.serviceId).displayName)
                .apply { station.imageUrl?.let { setArtworkUri(android.net.Uri.parse(it)) } }
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                .build(),
        )
        .build()

/** Map a [Song] to a Media3 [MediaItem], carrying metadata + artwork. */
fun Song.toMediaItem(): MediaItem =
    MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                // Our shareable proxy rather than MediaStore's uri, which other apps
                // (Android Auto, other controllers) can't read.
                .setArtworkUri(albumArtShareUri(albumId))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                // Track length isn't known to the player until an item is loaded;
                // stash it so the remote can show queue-item durations up front.
                .setExtras(android.os.Bundle().apply { putLong("durationMs", durationMs) })
                .build(),
        )
        .build()
