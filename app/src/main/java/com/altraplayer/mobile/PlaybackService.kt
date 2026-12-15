package com.altraplayer.mobile

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.altraplayer.mobile.playback.AutoBrowseTree
import com.altraplayer.mobile.playback.EqualizerController
import com.altraplayer.mobile.playback.ListenCounter
import com.altraplayer.mobile.playback.RADIO_ID_PREFIX
import com.altraplayer.mobile.playback.resolveSavedQueue
import com.altraplayer.mobile.playback.toMediaItem
import com.altraplayer.mobile.remote.RemoteControlServer
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Hosts the ExoPlayer instance and exposes it as a [MediaSession] so the
 * system (notification, lock screen, Bluetooth, Android Auto) can control
 * playback and the app can keep playing in the background.
 *
 * Gapless playback is handled automatically by ExoPlayer for playlists —
 * as long as tracks are queued as media items, it decodes ahead and
 * transitions without a gap (and honors encoder-delay/padding on MP3/AAC).
 */
class PlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null
    private val browseTree by lazy { AutoBrowseTree(applicationContext) }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var audioManager: AudioManager? = null
    private var deviceCallback: AudioDeviceCallback? = null

    // Mirrors the "Resume on headset connect" setting.
    @Volatile private var resumeOnHeadsetConnect = false
    // The framework fires onAudioDevicesAdded once at registration with the
    // already-connected devices; ignore that so we only react to *new* ones.
    private var sawInitialDevices = false

    private var equalizerController: EqualizerController? = null

    // --- Remote control ---
    private var player: ExoPlayer? = null
    @Volatile private var remoteServer: RemoteControlServer? = null
    @Volatile private var remoteToken: String = ""
    // `runningPort` is the source of truth for what we intend to be serving (it's
    // set synchronously); `remoteServer` may briefly be null while a restart
    // thread rebinds, so we must not key restart decisions off it.
    private var runningPort = -1
    private var runningToken = ""

    override fun onCreate() {
        super.onCreate()

        // The EQ runs in-app as an audio processor in ExoPlayer's sink, so it
        // must exist before the player is built.
        val eq = EqualizerController(applicationContext.appContainer.settingsRepository, serviceScope)
        equalizerController = eq
        _equalizerController.value = eq
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(eq.processor))
                .build()
        }

        val exo = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            // Pause instead of blasting audio when headphones are unplugged.
            .setHandleAudioBecomingNoisy(true)
            .build()
        player = exo

        mediaSession = MediaLibrarySession.Builder(this, exo, sessionCallback)
            .build()

        exo.addListener(playbackErrorRecoveryListener)
        exo.addListener(icyMetadataListener)
        exo.addListener(persistListener)
        exo.addListener(playCountListener)

        observeResumeSetting()
        registerHeadsetResume(exo)

        // Remote control: broadcast on player events, tick position ~1 Hz.
        exo.addListener(remoteBroadcastListener)
        observeRemoteSetting(exo)
        mainHandler.postDelayed(positionTicker, POSITION_TICK_MS)
    }

    /**
     * By default [androidx.media3.session.MediaSessionService] stops itself here whenever nothing is
     * actively playing (`pauseAllPlayersAndStopSelf()`) — reasonable in general,
     * but it means swiping the app away while paused kills the process, taking
     * [registerHeadsetResume]'s in-process [AudioDeviceCallback] with it (that's
     * the *only* thing that can react to a bare "device connected" event with no
     * button press — see the class doc on [onPlaybackResumption]). Overriding
     * with an empty body — a pattern the Media3 docs call out as safe — keeps the
     * service (and that callback) alive across a swipe-away, matching how older
     * players like PlayerPro (which always show a notification, even paused)
     * behave. Trade-off: a persistent low-priority notification/process even
     * while idle, same as Spotify/YouTube Music.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
    }

    /**
     * Without this, a source/decoder error (e.g. a corrupt file, or a SAF
     * permission hiccup while ExoPlayer preloads the *next* queued item ahead of
     * the current track ending — the likely cause of playback appearing to
     * "freeze" a few seconds before a track ends) drops the player into
     * [Player.STATE_IDLE] with no automatic recovery: `playWhenReady` stays
     * true (so the UI still reads as playing) but nothing is prepared, and
     * `seekToNextMediaItem()` is a no-op on an idle player, so even "next"
     * appears to do nothing. Recover by skipping the failed item and
     * re-preparing so the queue keeps moving instead of silently stalling.
     */
    private val playbackErrorRecoveryListener = object : Player.Listener {
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val exo = player ?: return
            val badIndex = exo.currentMediaItemIndex
            val badItem = exo.currentMediaItem
            Log.e(TAG, "player error on item $badIndex (${badItem?.mediaMetadata?.title}), skipping to next item: ${error.errorCodeName}", error)
            if (exo.mediaItemCount == 0) return
            // Ask the timeline rather than using badIndex + 1, which ignores shuffle:
            // a track failing near its end looked like shuffle playing the next song
            // in the queue. REPEAT_MODE_ALL wraps so the queue keeps moving.
            val nextIndex = exo.currentTimeline.getNextWindowIndex(
                badIndex,
                Player.REPEAT_MODE_ALL,
                exo.shuffleModeEnabled,
            )
            // Move playback off the failed item *before* touching the playlist —
            // mutating the currently-active (still-erroring) item's period is
            // unsupported territory and previously caused this same track to
            // reload instead of skipping, then crash the app on a second error.
            if (nextIndex != badIndex) {
                exo.seekTo(nextIndex, 0L)
                exo.prepare()
                exo.play()
            }
            // Re-seat the failed item with a fresh copy afterwards so ExoPlayer
            // builds a new MediaSource/period for it — otherwise seeking back
            // onto it later (e.g. via "previous") hits the same dead period,
            // fails instantly, and this listener bounces past it again, making
            // "previous" look broken. Deferred to a fresh main-thread message:
            // doing this *inside* onPlayerError mutates the timeline while
            // Media3's MediaSessionImpl is still mid-flush building PlayerInfo
            // for this same error event, which throws an internal
            // IllegalStateException (confirmed via crash log — PlayerInfo
            // .Builder.build -> Assertions.checkState from onTimelineChanged)
            // and previously crashed the app outright.
            mainHandler.post {
                val p = player ?: return@post
                try {
                    if (badItem != null && badIndex in 0 until p.mediaItemCount && badIndex != p.currentMediaItemIndex) {
                        p.removeMediaItem(badIndex)
                        p.addMediaItem(badIndex, badItem)
                    }
                } catch (ex: Exception) {
                    Log.w(TAG, "failed to re-seat errored item: ${ex.message}")
                }
            }
        }
    }

    // --- Media resumption ---

    /**
     * Handles the system's "playback resumption" request. Unlike the in-process
     * [AudioDeviceCallback] above — which only fires while this service is alive —
     * this path lets the platform **cold-start** the app: when the user hits play
     * on a Bluetooth headset / wired remote / Android Auto (or taps the resumable
     * media notification), the system starts [PlaybackService] and calls this to
     * rebuild the last queue. That is how other players resume "even when they
     * appear not to be running": the media-button broadcast is delivered to
     * Media3's manifest-declared `MediaButtonReceiver`, which starts us.
     */
    private val sessionCallback = object : MediaLibrarySession.Callback {
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                try {
                    val resumption = buildResumptionQueue()
                    if (resumption != null) {
                        future.set(resumption)
                    } else {
                        // Nothing to resume — reject so the framework doesn't try
                        // to play an empty queue.
                        future.setException(UnsupportedOperationException("no saved queue"))
                    }
                } catch (ex: Exception) {
                    Log.e(TAG, "playback resumption failed: ${ex.message}")
                    future.setException(ex)
                }
            }
            return future
        }

        // --- Browsing (Android Auto and other media browsers) ---

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            // A "recent" root is the system asking what it could offer to resume.
            val root = if (params?.isRecent == true) browseTree.recentRoot() else browseTree.root()
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = launchFuture {
            val all = browseTree.children(parentId)
            if (all == null) {
                LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            } else {
                val paged = if (pageSize in 1 until Int.MAX_VALUE) {
                    all.drop((page.toLong() * pageSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).take(pageSize)
                } else {
                    all
                }
                LibraryResult.ofItemList(paged, params)
            }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = launchFuture {
            browseTree.item(mediaId)?.let { LibraryResult.ofItem(it, null) }
                ?: LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        }

        /**
         * A controller playing something. The app's own controller sends complete items
         * (with a uri) and goes through untouched; a browser like Android Auto sends only
         * a browse id, which [AutoBrowseTree.resolve] turns into the real queue.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val single = mediaItems.singleOrNull()
            if (single == null || single.localConfiguration != null) {
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            return launchFuture {
                if (single.mediaId == AutoBrowseTree.RESUME) {
                    return@launchFuture buildResumptionQueue()
                        ?: throw UnsupportedOperationException("no saved queue")
                }
                val resolved = browseTree.resolve(single.mediaId)
                    ?: throw UnsupportedOperationException("unknown media id ${single.mediaId}")
                player?.let { p ->
                    resolved.shuffle?.let { p.shuffleModeEnabled = it }
                    if (resolved.isRadio) p.repeatMode = Player.REPEAT_MODE_OFF
                }
                MediaSession.MediaItemsWithStartPosition(
                    resolved.items,
                    resolved.startIndex,
                    resolved.startPositionMs,
                )
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            if (mediaItems.all { it.localConfiguration != null }) {
                return Futures.immediateFuture(mediaItems)
            }
            return launchFuture {
                mediaItems.mapNotNull { item ->
                    if (item.localConfiguration != null) item else browseTree.songItemFor(item.mediaId)
                }.toMutableList()
            }
        }
    }

    /** Runs [block] on the service scope (main thread) and hands back its result as a future. */
    private fun <T> launchFuture(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        serviceScope.launch {
            try {
                future.set(block())
            } catch (ex: Exception) {
                if (ex is kotlinx.coroutines.CancellationException) {
                    future.cancel(false)
                } else {
                    Log.w(TAG, "library request failed: ${ex.message}")
                    future.setException(ex)
                }
            }
        }
        return future
    }

    /**
     * Rebuild the persisted queue for [onPlaybackResumption]. Loads the saved
     * song ids from Room, rescans the chosen folder to resolve them to playable
     * [Song]s (this service has no in-memory library snapshot), and restores the
     * track index + position the user left off with. Returns null when there is
     * nothing to resume.
     */
    private suspend fun buildResumptionQueue(): MediaSession.MediaItemsWithStartPosition? {
        val container = applicationContext.appContainer
        val repo = container.musicRepository
        val settings = container.settingsRepository

        val savedIds = repo.loadQueue()
        if (savedIds.isEmpty()) return null

        val appSettings = settings.settings.first()
        val snapshot = repo.scan(
            ignoreShortTracks = appSettings.ignoreShortTracks,
            relativePath = appSettings.musicFolderRelativePath,
            absolutePath = appSettings.musicFolderAbsolutePath,
        )
        val saved = settings.loadPlaybackState()
        val (songs, startIndex) =
            resolveSavedQueue(savedIds, saved?.index ?: 0, snapshot.songs.associateBy { it.id })
        if (songs.isEmpty()) return null

        val startPositionMs = saved?.positionMs ?: 0L

        // Shuffle/repeat aren't part of MediaItemsWithStartPosition; apply them to
        // the player so resumption honors the mode the user left off with.
        player?.let { p ->
            p.shuffleModeEnabled = saved?.shuffle ?: false
            p.repeatMode = saved?.repeatMode ?: Player.REPEAT_MODE_OFF
        }

        return MediaSession.MediaItemsWithStartPosition(
            songs.map { it.toMediaItem() },
            startIndex,
            startPositionMs,
        )
    }

    /**
     * Publishes the live ICY stream title ("Artist - Title") of a radio stream.
     * It has to be read here, off the real [ExoPlayer]: `Player.Listener.onMetadata`
     * is one of the callbacks a [androidx.media3.session.MediaController] does not
     * forward across the session, so `PlaybackConnection` never saw more than the
     * title the station started with. Cleared on every item transition so a new
     * station doesn't inherit the previous one's track.
     */
    private val icyMetadataListener = object : Player.Listener {
        override fun onMetadata(metadata: Metadata) {
            for (i in 0 until metadata.length()) {
                (metadata.get(i) as? IcyInfo)?.title?.takeIf { it.isNotBlank() }?.let {
                    _icyTitle.value = it
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            _icyTitle.value = null
        }
    }

    // --- Play counts ---

    /**
     * Counts a play once a track has been playing for half its length ([ListenCounter]). Lives on
     * the real player, like [persistListener], so playback the UI never saw (a Bluetooth cold
     * start) still counts. Checked on track change and pause, and each [positionTicker] tick.
     */
    private val listenCounter = ListenCounter { SystemClock.elapsedRealtime() }

    private val playCountListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val p = player ?: return
            val hint = mediaItem?.mediaMetadata?.extras?.getLong("durationMs") ?: 0L
            val duration = if (hint > 0) hint else p.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            recordPlay(listenCounter.onItemChanged(mediaItem?.mediaId, duration, p.isPlaying))
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            recordPlay(listenCounter.onIsPlayingChanged(isPlaying))
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val d = player?.duration ?: return
            if (playbackState == Player.STATE_READY && d != C.TIME_UNSET) listenCounter.onDurationKnown(d)
        }
    }

    /** Radio ids aren't song ids, so a stream never counts (it has no length anyway). */
    private fun recordPlay(mediaId: String?) {
        val songId = mediaId?.toLongOrNull() ?: return
        val repo = applicationContext.appContainer.musicRepository
        persistScope.launch { repo.incrementPlayCount(songId) }
    }

    // --- Resume-point persistence ---

    /**
     * Saves the queue and resume point (track, position, shuffle, repeat) off the
     * real player. This must live here rather than in `PlaybackConnection`: that
     * controller only exists once the UI has been opened, so playback cold-started
     * by a Bluetooth "play" ([onPlaybackResumption]) with no UI never saved its
     * progress, and the next resumption started from a stale, earlier track.
     *
     * Saved on every track change, seek, play/pause (including the pause on a
     * Bluetooth disconnect, via "audio becoming noisy") and mode change, plus a
     * periodic checkpoint while playing in [positionTicker].
     */
    private val persistListener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) persistQueue(p)
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                )
            ) {
                persistPlaybackState(p)
            }
        }
    }

    // Single-threaded, so writes land in the order they were issued (a stale
    // position can't overwrite a newer one), and never cancelled, so the save made
    // on the final pause still completes if the service is torn down right after.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private fun isRadio(p: Player) = p.currentMediaItem?.mediaId?.startsWith(RADIO_ID_PREFIX) == true

    private fun persistQueue(p: Player) {
        // A radio stream replaces the queue on the shared player; keep the last
        // music queue on disk instead of overwriting it.
        if (isRadio(p)) return
        val ids = (0 until p.mediaItemCount).mapNotNull { p.getMediaItemAt(it).mediaId.toLongOrNull() }
        val repo = applicationContext.appContainer.musicRepository
        persistScope.launch { repo.saveQueue(ids) }
    }

    private fun persistPlaybackState(p: Player) {
        if (isRadio(p) || p.mediaItemCount == 0) return
        // Read on the player's thread; only the write goes to the IO queue.
        val index = p.currentMediaItemIndex.coerceAtLeast(0)
        val positionMs = p.currentPosition.coerceAtLeast(0)
        val shuffle = p.shuffleModeEnabled
        val repeat = p.repeatMode
        val settings = applicationContext.appContainer.settingsRepository
        persistScope.launch { settings.savePlaybackState(index, positionMs, shuffle, repeat) }
    }

    // --- Remote control server ---

    /** Push status/queue to remotes whenever playback state changes. */
    private val remoteBroadcastListener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) {
            val srv = remoteServer ?: return
            if (events.containsAny(
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_VOLUME_CHANGED,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                )
            ) {
                srv.broadcastStatus()
            }
            // A timeline change is a real mutation of the item list — that warrants the full
            // snapshot. A media-item transition only moves the now-playing index, so it sends the
            // tiny queueindex frame; re-sending the whole queue on every track change was the
            // largest source of remote traffic and made "next" feel slow on thin clients.
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                srv.broadcastQueue()
            } else if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                srv.broadcastQueueIndex()
            }
        }
    }

    private var persistTick = 0

    /**
     * While playing, push position ~1 Hz (state events alone don't cover the
     * ticking clock), and checkpoint the resume point every few seconds so a kill
     * we get no event for still resumes close to where playback was.
     */
    private val positionTicker = object : Runnable {
        override fun run() {
            val p = player
            if (p?.isPlaying == true) {
                recordPlay(listenCounter.check())
                remoteServer?.broadcastStatus()
                if (++persistTick % PERSIST_EVERY_TICKS == 0) persistPlaybackState(p)
            }
            mainHandler.postDelayed(this, POSITION_TICK_MS)
        }
    }

    /** Start/stop/restart the server as the remote settings change. */
    private fun observeRemoteSetting(exo: ExoPlayer) {
        val settings = applicationContext.appContainer.settingsRepository
        serviceScope.launch {
            settings.settings.collect { s ->
                remoteToken = s.remoteToken
                if (s.remoteEnabled) {
                    when {
                        // First enable, or the port changed: (re)bind the socket.
                        runningPort != s.remotePort -> {
                            runningPort = s.remotePort
                            runningToken = s.remoteToken
                            restartRemote(exo, s.remotePort)
                        }
                        // Only the token rotated: kick clients so they re-auth —
                        // no rebind (which would race the old socket's teardown).
                        runningToken != s.remoteToken -> {
                            runningToken = s.remoteToken
                            remoteServer?.kickAll()
                        }
                    }
                } else if (runningPort != -1) {
                    runningPort = -1
                    runningToken = ""
                    stopRemote()
                }
            }
        }
    }

    /**
     * Stop any current server and start a fresh one on [port] — sequenced on a
     * single background thread so the new socket only binds *after* the old one
     * has fully released the port (avoids a bind race that would leave the server
     * dead but appearing started).
     */
    private fun restartRemote(exo: ExoPlayer, port: Int) {
        val old = remoteServer
        remoteServer = null
        Thread {
            if (old != null) try { old.stop(1000) } catch (_: Exception) {}
            try {
                val server = RemoteControlServer(
                    port = port,
                    player = exo,
                    playback = applicationContext.appContainer.playbackConnection,
                    mainHandler = mainHandler,
                    contentResolver = contentResolver,
                    tokenProvider = { remoteToken },
                )
                server.start()
                remoteServer = server
                Log.i(TAG, "remote server started on port $port")
            } catch (ex: Exception) {
                Log.e(TAG, "failed to start remote server: ${ex.message}")
                remoteServer = null
            }
        }.start()
    }

    private fun stopRemote() {
        val server = remoteServer ?: return
        remoteServer = null
        // stop() blocks up to the timeout — never on the main thread, and on a
        // plain thread so it still completes if the service scope is being torn down.
        Thread { try { server.stop(1000) } catch (_: Exception) {} }.start()
    }

    /** Keep [resumeOnHeadsetConnect] in sync with the persisted setting. */
    private fun observeResumeSetting() {
        val settings = applicationContext.appContainer.settingsRepository
        serviceScope.launch {
            settings.settings
                .map { it.resumeOnHeadsetConnect }
                .collect { resumeOnHeadsetConnect = it }
        }
    }

    /** Resume playback when a headphone/Bluetooth output device connects. */
    private fun registerHeadsetResume(player: ExoPlayer) {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = am
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                if (!sawInitialDevices) {
                    // Devices already connected when the service started — don't
                    // spontaneously start playing on launch.
                    sawInitialDevices = true
                    Log.d(TAG, "headset-resume: initial device snapshot, ignoring")
                    return
                }
                if (!resumeOnHeadsetConnect) {
                    Log.d(TAG, "headset-resume: setting disabled, ignoring")
                    return
                }
                if (addedDevices.none { it.isSink && isHeadphoneOutput(it.type) }) {
                    Log.d(TAG, "headset-resume: added device(s) not a headphone output, ignoring")
                    return
                }
                // Only resume if there's something loaded and we're not already
                // set to play.
                if (player.mediaItemCount == 0) {
                    Log.d(TAG, "headset-resume: no media loaded, nothing to resume")
                    return
                }
                if (player.playWhenReady) {
                    Log.d(TAG, "headset-resume: already set to play, ignoring")
                    return
                }
                // A live radio stream can drop into STATE_IDLE while paused (its
                // buffered/live window goes stale, or a network hiccup errors it
                // out) — something a paused local file essentially never does.
                // play() alone won't recover from that; it needs a fresh prepare().
                if (player.playbackState == Player.STATE_IDLE) {
                    Log.d(TAG, "headset-resume: player idle, re-preparing before play")
                    player.prepare()
                }
                Log.d(TAG, "headset-resume: resuming playback")
                player.play()
            }
        }
        deviceCallback = callback
        am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    }

    private fun isHeadphoneOutput(type: Int): Boolean = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        -> true
        AudioDeviceInfo.TYPE_BLE_HEADSET ->
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        else -> false
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaSession

    override fun onDestroy() {
        mainHandler.removeCallbacks(positionTicker)
        player?.let {
            persistPlaybackState(it)
            it.removeListener(persistListener)
            it.removeListener(playCountListener)
        }
        stopRemote()
        player?.removeListener(remoteBroadcastListener)
        player?.removeListener(playbackErrorRecoveryListener)
        deviceCallback?.let { audioManager?.unregisterAudioDeviceCallback(it) }
        deviceCallback = null
        audioManager = null
        equalizerController = null
        _equalizerController.value = null
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        player = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "PlaybackService"
        private const val POSITION_TICK_MS = 1000L
        private const val PERSIST_EVERY_TICKS = 3

        // Published as a same-process singleton (not a MediaSession custom
        // command) since PlaybackService has no `android:process` in the
        // manifest and runs in the app's default process alongside the UI. If
        // that ever changes, this needs to become a session command instead.
        // Same-process singleton, for the same reason as [equalizerController].
        private val _icyTitle = MutableStateFlow<String?>(null)
        val icyTitle: StateFlow<String?> = _icyTitle.asStateFlow()

        private val _equalizerController = MutableStateFlow<EqualizerController?>(null)
        val equalizerController: StateFlow<EqualizerController?> = _equalizerController.asStateFlow()
    }
}
