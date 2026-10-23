package com.altraplayer.mobile.ui.lyrics

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.altraplayer.mobile.data.lyrics.LyricsReader
import com.altraplayer.mobile.data.model.Song
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Result of looking for lyrics embedded in a song file. */
sealed interface LyricsState {
    data object Loading : LyricsState

    /** The track has no embedded lyrics (or there is no track). */
    data object None : LyricsState

    data class Found(val text: String) : LyricsState
}

/**
 * Loads [song]'s embedded lyrics off the main thread, restarting whenever the
 * track changes. Reads are memoised by [LyricsReader], so re-entering a track
 * already checked resolves immediately.
 */
@UnstableApi
@Composable
fun rememberLyrics(song: Song?): LyricsState {
    val context = LocalContext.current
    var state by remember(song?.id) {
        mutableStateOf(if (song == null) LyricsState.None else LyricsState.Loading)
    }
    LaunchedEffect(song?.id) {
        val target = song ?: return@LaunchedEffect
        val text = withContext(Dispatchers.IO) {
            LyricsReader.lyricsFor(context, target.id, target.uri)
        }
        state = if (text == null) LyricsState.None else LyricsState.Found(text)
    }
    return state
}

/**
 * Context-menu entry opening [song]'s lyrics, enabled only once the file has
 * been read and found to have some. The read starts when this composes — which,
 * for a `DropdownMenu`, is when the user opens the menu — so scrolling a list
 * never touches the files behind rows nobody asked about.
 */
@UnstableApi
@Composable
fun LyricsMenuItem(song: Song, onOpen: () -> Unit) {
    val hasLyrics = rememberLyrics(song) is LyricsState.Found
    DropdownMenuItem(
        text = { Text("Lyrics") },
        leadingIcon = { Icon(Icons.Filled.Lyrics, contentDescription = null) },
        enabled = hasLyrics,
        onClick = onOpen,
    )
}

/**
 * Full-screen lyrics for [songId] — or, at [Routes.LYRICS_FOLLOW_PLAYBACK],
 * for whatever is currently playing (how Now Playing opens it, so a gapless
 * advance moves the lyrics along too).
 *
 * Both entry points only enable their control once lyrics have been found, but
 * the track can still change underneath, so this screen handles the loading and
 * no-lyrics cases itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsScreen(
    library: LibraryViewModel,
    songId: Long,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback = LocalPlayback.current
    val currentMediaId by playback.currentMediaId.collectAsStateWithLifecycle()
    val songsById by library.songsById.collectAsStateWithLifecycle()
    val song = remember(songId, currentMediaId, songsById) {
        val id = if (songId == Routes.LYRICS_FOLLOW_PLAYBACK) currentMediaId?.toLongOrNull() else songId
        id?.let { songsById[it] }
    }
    val lyrics = rememberLyrics(song)

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            song?.title ?: "Lyrics",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        song?.artist?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Box(
            Modifier.padding(padding).fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            when (lyrics) {
                LyricsState.Loading -> CircularProgressIndicator()
                LyricsState.None -> Text(
                    "No lyrics in this file.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                is LyricsState.Found -> Text(
                    lyrics.text,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 16.dp)
                        .fillMaxWidth(),
                )
            }
        }
    }
}
