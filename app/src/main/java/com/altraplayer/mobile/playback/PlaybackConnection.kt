package com.altraplayer.mobile.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.icy.IcyInfo
import com.altraplayer.mobile.PlaybackService
import com.altraplayer.mobile.data.MusicRepository
import com.altraplayer.mobile.data.SettingsRepository
import com.altraplayer.mobile.data.model.Song
import com.altraplayer.mobile.data.radio.RadioStation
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
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected = _isConnected.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying = _isPlaying.asStateFlow()

    private val _currentMediaId = MutableStateFlow<String?>(null)
    val currentMediaId = _currentMediaId.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs = _durationMs.asStateFlow()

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

    private val listener = object : Player.Listener {
        override fun onMetadata(metadata: Metadata) {
            // Only meaningful while a radio stream is current; ignore otherwise.
            if (_currentRadioStation.value == null) return
            for (i in 0 until metadata.length()) {
                (metadata.get(i) as? IcyInfo)?.title?.takeIf { it.isNotBlank() }?.let {
                    _radioTrackTitle.value = it
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            mediaItem?.mediaId?.toLongOrNull()?.let { songId ->
                scope.launch(Dispatchers.IO) { repository.incrementPlayCount(songId) }
            }
            refreshState()
            // Remember which track is current so a relaunch resumes here.
            persistPlaybackState()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            refreshState()
            persistQueue()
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
            },
            MoreExecutors.directExecutor(),
        )
    }

    private var persistTick = 0

    private fun startPositionLoop() {
        scope.launch {
            while (_isConnected.value) {
                controller?.let { c ->
                    _positionMs.value = c.currentPosition.coerceAtLeast(0)
                    _durationMs.value = c.duration.coerceAtLeast(0)
                }
                // Checkpoint playback state every ~3s so a relaunch (or a kill we
                // don't get notified of) resumes close to where we were.
                if (++persistTick % 6 == 0) persistPlaybackState()
                delay(500)
            }
        }
    }

    /** Persist current track, position, shuffle and repeat for resume-on-relaunch. */
    private fun persistPlaybackState() {
        val c = controller ?: return
        // Radio isn't a resumable music queue; leave the last music state intact.
        if (_currentRadioStation.value != null) return
        if (c.mediaItemCount == 0) return
        val index = c.currentMediaItemIndex.coerceAtLeast(0)
        val positionMs = c.currentPosition.coerceAtLeast(0)
        val shuffle = c.shuffleModeEnabled
        val repeat = c.repeatMode
        scope.launch(Dispatchers.IO) {
            settings.savePlaybackState(index, positionMs, shuffle, repeat)
        }
    }

    private fun refreshState() {
        val c = controller ?: return
        // Drive the play/pause button off playback *intent* (playWhenReady), not
        // the momentary isPlaying — which dips to false while the next track
        // buffers, flashing the icon on every track change. Treat a finished
        // queue as not-playing so the button doesn't read as playing at the end.
        _isPlaying.value = c.playWhenReady && c.playbackState != Player.STATE_ENDED
        _currentMediaId.value = c.currentMediaItem?.mediaId
        // Drop radio state the moment the current item stops being a radio stream
        // (e.g. the user played a library song), so the UI reverts to music mode.
        val isRadio = c.currentMediaItem?.mediaId?.startsWith(RADIO_ID_PREFIX) == true
        if (!isRadio) {
            _currentRadioStation.value = null
            _radioTrackTitle.value = null
            localQueueSnapshot = null
        }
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

    private fun persistQueue() {
        // Don't let a radio stream (which produces no numeric ids) overwrite the
        // saved music queue with an empty list — keep the last music queue on disk.
        if (_currentRadioStation.value != null) return
        val ids = _queueMediaIds.value.mapNotNull { it.toLongOrNull() }
        scope.launch(Dispatchers.IO) { repository.saveQueue(ids) }
    }

    // --- Commands ---

    /** Replace the queue with [songs] and start playing at [startIndex]. */
    fun playSongs(songs: List<Song>, startIndex: Int) {
        val c = controller ?: return
        if (songs.isEmpty()) return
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

    /** Turn on shuffle and play [songs] from a random starting track. */
    fun shufflePlay(songs: List<Song>) {
        val c = controller ?: return
        if (songs.isEmpty()) return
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
        if (c.playWhenReady) c.pause() else c.play()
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

    fun playIndex(index: Int) {
        val c = controller ?: return
        c.seekToDefaultPosition(index)
        c.play()
    }

    fun toggleShuffle() {
        val c = controller ?: return
        c.shuffleModeEnabled = !c.shuffleModeEnabled
        persistPlaybackState()
    }

    /** OFF -> ALL -> ONE -> OFF */
    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        persistPlaybackState()
    }

    fun moveQueueItem(from: Int, to: Int) {
        controller?.moveMediaItem(from, to)
    }

    fun removeQueueItem(index: Int) {
        controller?.removeMediaItem(index)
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
        val c = controller ?: return
        if (c.mediaItemCount > 0) return
        scope.launch {
            val savedIds = repository.loadQueue()
            val songs = savedIds.mapNotNull { songsById[it] }
            if (songs.isNotEmpty()) {
                // Resume on the track/position and with the shuffle+repeat the
                // user left off with.
                val saved = settings.loadPlaybackState()
                val startIndex = (saved?.index ?: 0).coerceIn(0, songs.lastIndex)
                val startPositionMs = saved?.positionMs ?: 0L
                c.setMediaItems(songs.map { it.toMediaItem() }, startIndex, startPositionMs)
                c.shuffleModeEnabled = saved?.shuffle ?: false
                c.repeatMode = saved?.repeatMode ?: Player.REPEAT_MODE_OFF
                c.prepare()
                // Restored paused; the user left off here.
                refreshState()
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

/** Media id for a radio [station], e.g. `radio:soma:groovesalad`. */
fun radioMediaId(station: RadioStation): String =
    "$RADIO_ID_PREFIX${station.serviceId}:${station.id}"

/** Build a live-stream [MediaItem] for a radio station (title + provider + artwork). */
private fun radioMediaItem(station: RadioStation, streamUrl: String): MediaItem =
    MediaItem.Builder()
        .setMediaId(radioMediaId(station))
        .setUri(streamUrl)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(station.title)
                .setStation(station.title)
                .setArtist(com.altraplayer.mobile.data.radio.RadioService.fromId(station.serviceId).displayName)
                .apply { station.imageUrl?.let { setArtworkUri(android.net.Uri.parse(it)) } }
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
                .setArtworkUri(artworkUri)
                // Track length isn't known to the player until an item is loaded;
                // stash it so the remote can show queue-item durations up front.
                .setExtras(android.os.Bundle().apply { putLong("durationMs", durationMs) })
                .build(),
        )
        .build()
