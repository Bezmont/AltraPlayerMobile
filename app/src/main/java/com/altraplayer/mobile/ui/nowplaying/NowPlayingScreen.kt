package com.altraplayer.mobile.ui.nowplaying

import android.content.res.Configuration
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay30
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.data.nameKey
import com.altraplayer.mobile.data.radio.RadioService
import com.altraplayer.mobile.data.radio.RadioTrack
import com.altraplayer.mobile.playback.radiobuffer.RadioRewind
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.RadioViewModel
import com.altraplayer.mobile.ui.components.Artwork
import com.altraplayer.mobile.ui.formatDuration
import com.altraplayer.mobile.ui.lyrics.LyricsState
import com.altraplayer.mobile.ui.lyrics.rememberLyrics
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlin.math.abs

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingScreen(
    library: LibraryViewModel,
    radio: RadioViewModel,
    onCollapse: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onOpenLyrics: () -> Unit,
    onGoToAlbum: (Long) -> Unit,
    onGoToArtist: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback = LocalPlayback.current
    val songsById by library.songsById.collectAsStateWithLifecycle()
    val favorites by library.favoriteIdSet.collectAsStateWithLifecycle()
    val equalizerUiState by playback.equalizerUiState.collectAsStateWithLifecycle()
    val settings by library.settings.collectAsStateWithLifecycle()
    val zoomEnabled = settings.artworkZoomEnabled
    val zoom = rememberArtZoomState()

    // Radio state: while a station streams, it drives artwork/track-info/
    // transport instead of `song` (which stays null for a radio media id).
    val currentRadioStation by playback.currentRadioStation.collectAsStateWithLifecycle()
    val radioTrackTitle by playback.radioTrackTitle.collectAsStateWithLifecycle()
    val radioRewind by playback.radioRewind.collectAsStateWithLifecycle()
    val canStopRadio by playback.canStopRadio.collectAsStateWithLifecycle()
    // Radio mode can be active with nothing actually streaming — entered via the
    // remote's pick-nothing "playtype" toggle when there's no last-played station
    // to resume (see PlaybackConnection.enterRadioMode). Treat it as radio for
    // layout purposes, but show a placeholder instead of station chrome.
    val radioNoStationLoaded by playback.radioNoStationLoaded.collectAsStateWithLifecycle()
    val isRadio = currentRadioStation != null || radioNoStationLoaded
    val noStationLoaded = isRadio && currentRadioStation == null
    val supportsHistory = currentRadioStation?.let { RadioService.fromId(it.serviceId).supportsHistory } ?: false

    var showHistory by remember(currentRadioStation?.id) { mutableStateOf(false) }
    var history by remember(currentRadioStation?.id) { mutableStateOf<List<RadioTrack>>(emptyList()) }
    var loadingHistory by remember(currentRadioStation?.id) { mutableStateOf(true) }

    // Refetch promptly when the live track changes, then keep polling on a timer
    // — only for providers that actually have a history API.
    LaunchedEffect(currentRadioStation?.id, radioTrackTitle) {
        val station = currentRadioStation ?: return@LaunchedEffect
        if (!RadioService.fromId(station.serviceId).supportsHistory) return@LaunchedEffect
        history = radio.history(station)
        loadingHistory = false
    }
    LaunchedEffect(currentRadioStation?.id) {
        val station = currentRadioStation ?: return@LaunchedEffect
        if (!RadioService.fromId(station.serviceId).supportsHistory) return@LaunchedEffect
        while (true) {
            delay(HISTORY_REFRESH_MS)
            history = radio.history(station)
        }
    }

    val currentMediaId by playback.currentMediaId.collectAsStateWithLifecycle()
    val isPlaying by playback.isPlaying.collectAsStateWithLifecycle()
    val positionMs by playback.positionMs.collectAsStateWithLifecycle()
    val durationMs by playback.durationMs.collectAsStateWithLifecycle()
    val shuffleEnabled by playback.shuffleEnabled.collectAsStateWithLifecycle()
    val repeatMode by playback.repeatMode.collectAsStateWithLifecycle()
    val queueIds by playback.queueMediaIds.collectAsStateWithLifecycle()
    val currentIndex by playback.currentIndex.collectAsStateWithLifecycle()
    val playbackOrder by playback.playbackOrder.collectAsStateWithLifecycle()
    // Cross-mode switching: the preserved music queue to go back to while radio
    // streams, and whether there's a station worth going (back) to while it doesn't.
    val localQueueCount by playback.localQueueCount.collectAsStateWithLifecycle()
    val hasRadioStationToResume by playback.hasRadioStationToResume.collectAsStateWithLifecycle()

    val song = remember(currentMediaId, songsById) {
        currentMediaId?.toLongOrNull()?.let { songsById[it] }
    }

    // While the app is resuming into Now Playing before playback state has
    // hydrated — e.g. it was cold-started by a Bluetooth "play", so the
    // MediaController is still reconnecting and/or the library scan that resolves
    // the current media id to a Song hasn't finished, or the saved queue hasn't
    // been put back on the player yet — show a loading screen rather than a
    // half-populated "Nothing playing" UI that flickers into the real track a
    // moment later. Radio needs no library lookup, so it's exempt; once restore
    // has settled and no scan is running, a still-null song means the queue is
    // genuinely empty and falls through to the normal "Nothing playing" render.
    val isRestored by playback.isRestored.collectAsStateWithLifecycle()
    val libraryLoading by library.isLoading.collectAsStateWithLifecycle()
    if (!isRadio && song == null && (!isRestored || libraryLoading)) {
        Box(
            modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        return
    }

    // The songs behind the swipeable artwork pager, laid out in *playback*
    // order (so swiping respects shuffle). Kept 1:1 with [playbackOrder] — one
    // (possibly null) song per timeline index — so a page maps straight back to
    // its timeline index for playback.
    val orderedSongs = remember(playbackOrder, queueIds, songsById) {
        playbackOrder.map { ti -> queueIds.getOrNull(ti)?.toLongOrNull()?.let(songsById::get) }
    }
    // Which page currently plays.
    val currentPage = remember(playbackOrder, currentIndex) {
        playbackOrder.indexOf(currentIndex).coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = currentPage) {
        orderedSongs.size.coerceAtLeast(1)
    }

    // Committing a swipe (settling on a new page) moves to that track. Drop the
    // initial settled value (the page we opened on) so only real swipes — not
    // the first layout — can drive playback. If the player is stopped/paused,
    // swiping selects the track without starting playback.
    LaunchedEffect(pagerState, playbackOrder) {
        snapshotFlow { pagerState.settledPage }.drop(1).collect { page ->
            val timelineIndex = playbackOrder.getOrNull(page)
            if (timelineIndex != null && timelineIndex != currentIndex) {
                playback.playIndex(timelineIndex, play = playback.isPlaying.value)
            }
        }
    }
    // Track changes from anywhere else (buttons, gapless advance, notification)
    // move the pager to match. In playback order the next/previous track is
    // always the adjacent page, so this is a smooth (pre-loaded) slide.
    LaunchedEffect(currentPage, orderedSongs.size) {
        if (orderedSongs.isEmpty()) return@LaunchedEffect
        val target = currentPage.coerceIn(0, orderedSongs.lastIndex)
        if (pagerState.currentPage == target) return@LaunchedEffect
        if (abs(target - pagerState.currentPage) == 1) {
            pagerState.animateScrollToPage(target)
        } else {
            pagerState.scrollToPage(target)
        }
    }
    val isFavorite = song?.id in favorites

    // Only offer lyrics once the file has been checked and found to have some.
    // Radio has no file to read, so it's never asked about.
    val hasLyrics = rememberLyrics(if (isRadio) null else song) is LyricsState.Found

    val fallback = MaterialTheme.colorScheme.surface
    val dominant = rememberDominantColor(
        if (isRadio) currentRadioStation?.imageUrl?.let { Uri.parse(it) } else song?.artworkUri,
        fallback,
    )
    // Choose text/icon color that contrasts with the backdrop.
    val onBackdrop = if (dominant.luminance() < 0.5f) Color.White else Color.Black

    var infoMenu by remember { mutableStateOf(false) }

    // Local scrubbing state so dragging the slider feels responsive.
    var scrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    val sliderValue = if (scrubbing) scrubValue else positionMs.toFloat()
    val maxValue = durationMs.coerceAtLeast(1L).toFloat()

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Turning the setting off closes a zoom that's open.
    LaunchedEffect(zoomEnabled) { if (!zoomEnabled) zoom.close() }

    // --- Reusable content blocks (capture the state above) so portrait and
    //     landscape share exactly the same widgets/behaviour. ---

    val topBar: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCollapse) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = onBackdrop)
            }
            Spacer(Modifier.weight(1f))
            Switch(
                checked = equalizerUiState.enabled,
                enabled = equalizerUiState.available,
                onCheckedChange = { playback.setEqEnabled(it) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = onBackdrop,
                    uncheckedThumbColor = onBackdrop.copy(alpha = 0.7f),
                ),
            )
            IconButton(onClick = onOpenEqualizer) {
                Icon(Icons.Filled.Equalizer, contentDescription = "Edit equalizer", tint = onBackdrop)
            }
        }
    }

    // Swipeable artwork: drag horizontally to scrub through the queue (art follows
    // the finger and snaps back if reversed), swipe up for the queue, double-tap to
    // play/pause. Neighbouring pages are pre-composed so the incoming art is already
    // decoded and the music-note fallback never flashes between tracks.
    val artwork: @Composable (Modifier) -> Unit = { boxModifier ->
        Box(modifier = boxModifier, contentAlignment = Alignment.Center) {
            if (isRadio) {
                // In landscape, history has its own space in the right column
                // (see the layout assembly below) instead of replacing artwork.
                if (showHistory && supportsHistory && !landscape) {
                    RadioHistoryList(history, loadingHistory, onBackdrop, modifier = Modifier.fillMaxSize())
                } else if (noStationLoaded) {
                    // No live stream to double-tap play/pause — just the fallback
                    // note icon (Artwork(uri = null)) with no gesture handling.
                    Artwork(
                        uri = null,
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                        shape = RectangleShape,
                    )
                } else {
                    Artwork(
                        uri = currentRadioStation?.imageUrl?.let { Uri.parse(it) },
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                            .pinchToZoom(zoom, zoomEnabled)
                            .pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = { playback.togglePlayPause() })
                            },
                        shape = RectangleShape,
                    )
                }
            } else {
                var dragY by remember { mutableFloatStateOf(0f) }
                val artGestures = Modifier
                    .pinchToZoom(zoom, zoomEnabled)
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { playback.togglePlayPause() })
                    }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (dragY < -100) onOpenQueue()
                                dragY = 0f
                            },
                            // A pinch starting mid-drag consumes the events and cancels it.
                            onDragCancel = { dragY = 0f },
                        ) { _, dragAmount -> dragY += dragAmount }
                    }
                if (orderedSongs.isEmpty()) {
                    Artwork(
                        uri = song?.artworkUri,
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f).then(artGestures),
                        shape = RectangleShape,
                    )
                } else {
                    HorizontalPager(
                        state = pagerState,
                        beyondViewportPageCount = 2,
                        modifier = Modifier.fillMaxWidth(),
                    ) { page ->
                        Artwork(
                            uri = orderedSongs.getOrNull(page)?.artworkUri,
                            modifier = Modifier.fillMaxWidth().aspectRatio(1f).then(artGestures),
                            shape = RectangleShape,
                        )
                    }
                }
            }
        }
    }

    val trackInfo: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = when {
                        noStationLoaded -> "Radio"
                        isRadio -> currentRadioStation?.title ?: ""
                        else -> song?.title ?: "Nothing playing"
                    },
                    style = if (landscape) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = onBackdrop,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().basicMarquee(),
                )
                Text(
                    text = if (noStationLoaded) {
                        "No station loaded"
                    } else if (isRadio) {
                        // Prefer the live ICY title; fall back to the provider's
                        // last-playing text, then the newest history entry (for
                        // providers that have one), then just the service name.
                        val station = currentRadioStation
                        radioTrackTitle?.takeIf { it.isNotBlank() }
                            ?: station?.lastPlaying?.takeIf { it.isNotBlank() }
                            ?: history.firstOrNull()?.let { "${it.artist} - ${it.title}".trim(' ', '-') }
                                ?.takeIf { it.isNotBlank() }
                            ?: station?.let { RadioService.fromId(it.serviceId).displayName }
                            ?: ""
                    } else {
                        listOfNotNull(song?.artist, song?.album, song?.year?.takeIf { it > 0 }?.toString())
                            .joinToString(" • ")
                    },
                    style = if (landscape) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                    color = onBackdrop.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.fillMaxWidth().basicMarquee(),
                )
            }
            // The album/artist shortcut menu has nothing to point at for a radio
            // stream (no Song) — omit it entirely rather than show a dead button.
            if (!isRadio) {
                Box {
                    IconButton(onClick = { infoMenu = true }, enabled = song != null) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More options", tint = onBackdrop)
                    }
                    DropdownMenu(expanded = infoMenu, onDismissRequest = { infoMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Go To Album") },
                            onClick = { infoMenu = false; song?.let { onGoToAlbum(it.albumId) } },
                        )
                        DropdownMenuItem(
                            text = { Text("Go To Artist") },
                            onClick = { infoMenu = false; song?.let { onGoToArtist(it.artist.nameKey().hashCode().toLong()) } },
                        )
                    }
                }
            }
        }
    }

    val seekBar: @Composable () -> Unit = {
        // Radio has no track position; with the buffer on, it shows how far back from live.
        if (isRadio) {
            radioRewind?.let { RadioSeekBar(it, onBackdrop, onSeek = playback::seekRadio) }
        } else {
            Slider(
                value = sliderValue.coerceIn(0f, maxValue),
                onValueChange = { scrubbing = true; scrubValue = it },
                onValueChangeFinished = {
                    playback.seekTo(scrubValue.toLong())
                    scrubbing = false
                },
                valueRange = 0f..maxValue,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Row(Modifier.fillMaxWidth()) {
                Text(formatDuration(sliderValue.toLong()), style = MaterialTheme.typography.labelMedium, color = onBackdrop)
                Spacer(Modifier.weight(1f))
                Text("-" + formatDuration((maxValue - sliderValue).toLong()), style = MaterialTheme.typography.labelMedium, color = onBackdrop)
            }
        }
    }

    val transport: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = if (isRadio && radioRewind == null) Arrangement.Center else Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A live stream has no previous/next track; a buffered one can step in time.
            val rewind = radioRewind.takeIf { isRadio }
            if (rewind != null) {
                val enabled = rewind.availableMs > RadioRewind.LIVE_TOLERANCE_MS
                IconButton(
                    onClick = { playback.skipRadio(-30_000) },
                    enabled = enabled,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        Icons.Filled.Replay30,
                        contentDescription = "Back 30 seconds",
                        tint = onBackdrop.copy(alpha = if (enabled) 1f else 0.4f),
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            if (!isRadio) {
                IconButton(onClick = { playback.previous() }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous", tint = onBackdrop, modifier = Modifier.size(40.dp))
                }
            }
            // Nothing loaded to toggle — the play/pause button would otherwise
            // silently resume whatever local queue is paused underneath.
            if (!noStationLoaded) {
                IconButton(onClick = { playback.togglePlayPause() }, modifier = Modifier.size(76.dp)) {
                    Icon(
                        if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = onBackdrop,
                        modifier = Modifier.size(64.dp),
                    )
                }
            }
            if (isRadio && !noStationLoaded) {
                IconButton(
                    onClick = { playback.stopRadio() },
                    enabled = canStopRadio,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        Icons.Filled.Stop,
                        contentDescription = "Stop",
                        tint = onBackdrop.copy(alpha = if (canStopRadio) 1f else 0.4f),
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            if (rewind != null) {
                IconButton(
                    onClick = { playback.skipRadio(30_000) },
                    enabled = !rewind.isLive,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        Icons.Filled.Forward30,
                        contentDescription = "Forward 30 seconds",
                        tint = onBackdrop.copy(alpha = if (rewind.isLive) 0.4f else 1f),
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            if (!isRadio) {
                IconButton(onClick = { playback.next() }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Filled.SkipNext, contentDescription = "Next", tint = onBackdrop, modifier = Modifier.size(40.dp))
                }
            }
        }
    }

    val secondary: @Composable () -> Unit = {
        if (noStationLoaded) {
            // The only way in is the remote's pick-nothing "playtype" command;
            // give the user an explicit way back out within the app too.
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                TextButton(onClick = { playback.exitRadioMode() }) {
                    Text("Back to Library", color = onBackdrop)
                }
            }
        } else if (isRadio) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                if (supportsHistory) {
                    TextButton(onClick = { showHistory = !showHistory }) {
                        Icon(Icons.Filled.History, contentDescription = null, tint = onBackdrop)
                        Spacer(Modifier.size(8.dp))
                        Text(if (showHistory) "Now Playing" else "Play History", color = onBackdrop)
                    }
                }
                // Back to the music queue radio took the player from — only when
                // one was preserved to return to.
                if (localQueueCount > 0) {
                    TextButton(onClick = { playback.returnToLocalQueue() }) {
                        Icon(Icons.Filled.LibraryMusic, contentDescription = null, tint = onBackdrop)
                        Spacer(Modifier.size(8.dp))
                        Text("Local Queue", color = onBackdrop)
                    }
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                val activeTint = MaterialTheme.colorScheme.primary
                // Shuffle-on fills the whole button rather than just tinting the
                // glyph — against the album-art backdrop a recolored icon reads as
                // decoration, a filled circle reads as "on".
                IconButton(
                    onClick = { playback.toggleShuffle() },
                    colors = if (shuffleEnabled) {
                        IconButtonDefaults.iconButtonColors(
                            containerColor = activeTint,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        IconButtonDefaults.iconButtonColors(
                            contentColor = onBackdrop.copy(alpha = 0.7f),
                        )
                    },
                ) {
                    Icon(Icons.Filled.Shuffle, contentDescription = "Shuffle")
                }
                IconButton(onClick = { song?.let { library.toggleFavorite(it.id) } }) {
                    Icon(
                        if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = "Favorite",
                        tint = if (isFavorite) activeTint else onBackdrop.copy(alpha = 0.7f),
                    )
                }
                IconButton(onClick = onOpenLyrics, enabled = hasLyrics) {
                    Icon(
                        Icons.Filled.Lyrics,
                        contentDescription = "Lyrics",
                        tint = onBackdrop.copy(alpha = if (hasLyrics) 0.7f else 0.3f),
                    )
                }
                IconButton(onClick = { playback.cycleRepeat() }) {
                    Icon(
                        if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                        contentDescription = "Repeat",
                        tint = if (repeatMode == Player.REPEAT_MODE_OFF) onBackdrop.copy(alpha = 0.7f) else activeTint,
                    )
                }
                IconButton(onClick = onOpenQueue) {
                    Icon(
                        Icons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = "Queue",
                        tint = onBackdrop.copy(alpha = 0.7f),
                    )
                }
                // Counterpart to radio's "Local Queue": hand the player back to
                // the last-played station. Hidden when there's none to resume.
                if (hasRadioStationToResume) {
                    IconButton(onClick = { playback.enterRadioMode() }) {
                        Icon(
                            Icons.Filled.Radio,
                            contentDescription = "Radio",
                            tint = onBackdrop.copy(alpha = 0.7f),
                        )
                    }
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .artZoomViewport(zoom)
            .background(
                Brush.verticalGradient(
                    listOf(dominant, MaterialTheme.colorScheme.surface),
                ),
            ),
    ) {
        if (landscape) {
            // Artwork fills the left half; text + controls sit centered on the
            // right — except while radio history is showing, where the right
            // column top-aligns instead so the list can fill the leftover space.
            val showingHistoryPane = isRadio && showHistory && supportsHistory
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                topBar()
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    artwork(Modifier.weight(1f).fillMaxHeight().padding(end = 16.dp))
                    if (showingHistoryPane) {
                        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            trackInfo()
                            seekBar()
                            transport()
                            secondary()
                            RadioHistoryList(
                                history,
                                loadingHistory,
                                onBackdrop,
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            trackInfo()
                            seekBar()
                            transport()
                            secondary()
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                topBar()
                artwork(Modifier.fillMaxWidth().weight(1f).padding(vertical = 24.dp))
                trackInfo()
                seekBar()
                transport()
                secondary()
            }
        }
        // Last child, so the open zoom view draws over (and takes touches from)
        // the whole screen. Follows the playing art if the track changes.
        ArtZoomOverlay(
            zoom,
            if (isRadio) currentRadioStation?.imageUrl?.let { Uri.parse(it) } else song?.artworkUri,
        )
    }
}

/**
 * Seek bar for a buffered station. The right end is live and the left end the oldest audio kept;
 * the value is time back from live, so the thumb and a drag hold still while the buffer slides.
 */
@Composable
private fun RadioSeekBar(rewind: RadioRewind, onBackdrop: Color, onSeek: (behindLiveMs: Long) -> Unit) {
    var scrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember { mutableFloatStateOf(0f) }
    // Always a non-empty range; it grows as the station plays.
    val oldest = -rewind.availableMs.coerceAtLeast(1_000L).toFloat()
    val value = (if (scrubbing) scrubValue else -rewind.behindLiveMs.toFloat()).coerceIn(oldest, 0f)
    val atLive = -value <= RadioRewind.LIVE_TOLERANCE_MS
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Slider(
            value = value,
            onValueChange = { scrubbing = true; scrubValue = it },
            onValueChangeFinished = {
                onSeek((-scrubValue).toLong())
                scrubbing = false
            },
            valueRange = oldest..0f,
            enabled = rewind.availableMs > RadioRewind.LIVE_TOLERANCE_MS,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (atLive) "${formatDuration(rewind.availableMs)} available" else "-${formatDuration((-value).toLong())}",
                style = MaterialTheme.typography.labelMedium,
                color = onBackdrop,
            )
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { onSeek(0) }, enabled = !atLive) {
                Text(
                    if (atLive) "\u25CF LIVE" else "GO LIVE",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = onBackdrop,
                )
            }
        }
    }
}

/** A station's recently-played history — shown in place of artwork when toggled. */
@Composable
private fun RadioHistoryList(history: List<RadioTrack>, loading: Boolean, onBackdrop: Color, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            history.isEmpty() && loading -> CircularProgressIndicator(color = onBackdrop)
            history.isEmpty() -> Text("No track history for this station.", color = onBackdrop.copy(alpha = 0.8f))
            else -> {
                // New tracks are prepended, which would otherwise push the current
                // one out of view — follow the head of the list.
                val listState = rememberLazyListState()
                LaunchedEffect(history.first()) { listState.animateScrollToItem(0) }
                LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    items(history, key = { "${it.dateSec}-${it.title}" }) { track ->
                        HistoryRow(track, isNowPlaying = track == history.first(), onBackdrop)
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(track: RadioTrack, isNowPlaying: Boolean, onBackdrop: Color) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (isNowPlaying) {
            Text("Now playing", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Text(
            track.title.ifBlank { "Unknown" },
            style = MaterialTheme.typography.bodyLarge,
            color = onBackdrop,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val subtitle = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" • ")
        if (subtitle.isNotBlank()) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = onBackdrop.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val HISTORY_REFRESH_MS = 20_000L
