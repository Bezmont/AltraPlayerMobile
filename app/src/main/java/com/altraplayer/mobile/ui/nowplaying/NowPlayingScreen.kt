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
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.RadioViewModel
import com.altraplayer.mobile.ui.components.Artwork
import com.altraplayer.mobile.ui.formatDuration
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
    onGoToAlbum: (Long) -> Unit,
    onGoToArtist: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback = LocalPlayback.current
    val songsById by library.songsById.collectAsStateWithLifecycle()
    val favorites by library.favoriteIdSet.collectAsStateWithLifecycle()
    val equalizerUiState by playback.equalizerUiState.collectAsStateWithLifecycle()

    // Radio state: while a station streams, it drives artwork/track-info/
    // transport instead of `song` (which stays null for a radio media id).
    val currentRadioStation by playback.currentRadioStation.collectAsStateWithLifecycle()
    val radioTrackTitle by playback.radioTrackTitle.collectAsStateWithLifecycle()
    val isRadio = currentRadioStation != null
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

    val song = remember(currentMediaId, songsById) {
        currentMediaId?.toLongOrNull()?.let { songsById[it] }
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

    // Committing a swipe (settling on a new page) plays that track. Drop the
    // initial settled value (the page we opened on) so only real swipes — not
    // the first layout — can drive playback.
    LaunchedEffect(pagerState, playbackOrder) {
        snapshotFlow { pagerState.settledPage }.drop(1).collect { page ->
            val timelineIndex = playbackOrder.getOrNull(page)
            if (timelineIndex != null && timelineIndex != currentIndex) {
                playback.playIndex(timelineIndex)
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
                } else {
                    Artwork(
                        uri = currentRadioStation?.imageUrl?.let { Uri.parse(it) },
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f)
                            .pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = { playback.togglePlayPause() })
                            },
                        shape = MaterialTheme.shapes.large,
                    )
                }
            } else {
                var dragY by remember { mutableFloatStateOf(0f) }
                val artGestures = Modifier
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { playback.togglePlayPause() })
                    }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (dragY < -100) onOpenQueue()
                                dragY = 0f
                            },
                        ) { _, dragAmount -> dragY += dragAmount }
                    }
                if (orderedSongs.isEmpty()) {
                    Artwork(
                        uri = song?.artworkUri,
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f).then(artGestures),
                        shape = MaterialTheme.shapes.large,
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
                            shape = MaterialTheme.shapes.large,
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
                    text = if (isRadio) currentRadioStation?.title ?: "" else song?.title ?: "Nothing playing",
                    style = if (landscape) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = onBackdrop,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().basicMarquee(),
                )
                Text(
                    text = if (isRadio) {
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
        // Radio is a live stream with no meaningful position/duration to show.
        if (!isRadio) {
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
            horizontalArrangement = if (isRadio) Arrangement.Center else Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // A live stream has no previous/next track — only play/pause applies.
            if (!isRadio) {
                IconButton(onClick = { playback.previous() }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous", tint = onBackdrop, modifier = Modifier.size(40.dp))
                }
            }
            IconButton(onClick = { playback.togglePlayPause() }, modifier = Modifier.size(76.dp)) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = onBackdrop,
                    modifier = Modifier.size(64.dp),
                )
            }
            if (!isRadio) {
                IconButton(onClick = { playback.next() }, modifier = Modifier.size(56.dp)) {
                    Icon(Icons.Filled.SkipNext, contentDescription = "Next", tint = onBackdrop, modifier = Modifier.size(40.dp))
                }
            }
        }
    }

    val secondary: @Composable () -> Unit = {
        if (isRadio) {
            if (supportsHistory) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    TextButton(onClick = { showHistory = !showHistory }) {
                        Icon(Icons.Filled.History, contentDescription = null, tint = onBackdrop)
                        Spacer(Modifier.size(8.dp))
                        Text(if (showHistory) "Now Playing" else "Play History", color = onBackdrop)
                    }
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                val activeTint = MaterialTheme.colorScheme.primary
                IconButton(onClick = { playback.toggleShuffle() }) {
                    Icon(
                        Icons.Filled.Shuffle,
                        contentDescription = "Shuffle",
                        tint = if (shuffleEnabled) activeTint else onBackdrop.copy(alpha = 0.7f),
                    )
                }
                IconButton(onClick = { song?.let { library.toggleFavorite(it.id) } }) {
                    Icon(
                        if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        contentDescription = "Favorite",
                        tint = if (isFavorite) activeTint else onBackdrop.copy(alpha = 0.7f),
                    )
                }
                IconButton(onClick = { /* Lyrics: planned */ }) {
                    Icon(Icons.Filled.Lyrics, contentDescription = "Lyrics", tint = onBackdrop.copy(alpha = 0.7f))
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
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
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
    }
}

/** A station's recently-played history — shown in place of artwork when toggled. */
@Composable
private fun RadioHistoryList(history: List<RadioTrack>, loading: Boolean, onBackdrop: Color, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            history.isEmpty() && loading -> CircularProgressIndicator(color = onBackdrop)
            history.isEmpty() -> Text("No track history for this station.", color = onBackdrop.copy(alpha = 0.8f))
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(history, key = { "${it.dateSec}-${it.title}" }) { track ->
                    HistoryRow(track, isNowPlaying = track == history.first(), onBackdrop)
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
