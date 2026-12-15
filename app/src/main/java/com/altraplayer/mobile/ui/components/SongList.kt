package com.altraplayer.mobile.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.data.model.Song
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.LocalOpenLyrics
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.formatDuration
import com.altraplayer.mobile.ui.lyrics.LyricsMenuItem

/**
 * A scrollable list of songs with tap-to-play and a per-row overflow menu
 * (Play next, Add to queue, Add to playlist, Favorite, Lyrics) — reachable from
 * the trailing button or a long-press on the row. Tapping a row plays the whole
 * [songs] list starting at that position.
 */
@Composable
fun SongList(
    songs: List<Song>,
    library: LibraryViewModel,
    modifier: Modifier = Modifier,
    emptyText: String = "Nothing here yet.",
    header: (LazyListScope.() -> Unit)? = null,
    /** Items after the songs (e.g. a playlist's missing entries). */
    footer: (LazyListScope.() -> Unit)? = null,
    /** "Remove" in the row menu; gets the row's position in [songs] (duplicates are allowed). */
    onRemove: ((index: Int, song: Song) -> Unit)? = null,
    /** When provided (and there's no header), shows an A–Z fast-scroll rail. */
    sections: List<ScrollSection>? = null,
) {
    val playback = LocalPlayback.current
    val currentMediaId by playback.currentMediaId.collectAsStateWithLifecycle()
    val favorites by library.favoriteIdSet.collectAsStateWithLifecycle()
    val playlists by library.playlists.collectAsStateWithLifecycle()

    var addTarget by remember { mutableStateOf<List<Long>?>(null) }
    var creatingNew by remember { mutableStateOf<List<Long>?>(null) }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // Playlists may hold the same song twice; LazyColumn keys must be unique.
    val hasDuplicates = remember(songs) { songs.distinctBy { it.id }.size != songs.size }

    if (songs.isEmpty() && header == null && footer == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(emptyText, style = MaterialTheme.typography.bodyLarge)
        }
        return
    }

    Box(modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            header?.invoke(this)
            itemsIndexed(
                songs,
                key = { index, song -> if (hasDuplicates) "$index:${song.id}" else song.id },
            ) { index, song ->
                SongRow(
                    song = song,
                    isCurrent = song.id.toString() == currentMediaId,
                    isFavorite = song.id in favorites,
                    onClick = { playback.playSongs(songs, index) },
                    onPlayNext = { playback.playNext(listOf(song)) },
                    onAddToQueue = { playback.addToQueue(listOf(song)) },
                    onAddToPlaylist = { addTarget = listOf(song.id) },
                    onToggleFavorite = { library.toggleFavorite(song.id) },
                    onRemove = onRemove?.let { remove -> { remove(index, song) } },
                )
            }
            footer?.invoke(this)
        }
        // Fast scroll only makes sense on a flat, sorted list (no header offset).
        if (sections != null && header == null && songs.isNotEmpty()) {
            AlphabetScrollbar(
                sections = sections,
                firstVisibleIndex = listState.firstVisibleItemIndex,
                onJumpTo = { scope.launch { listState.scrollToItem(it) } },
            )
        }
    }

    val target = addTarget
    if (target != null) {
        AddToPlaylistDialog(
            playlists = playlists,
            onDismiss = { addTarget = null },
            onSelect = { playlist ->
                library.addToPlaylist(playlist, target)
                addTarget = null
            },
            onCreateNew = {
                creatingNew = target
                addTarget = null
            },
        )
    }
    val newTarget = creatingNew
    if (newTarget != null) {
        NamePlaylistDialog(
            title = "New playlist",
            onDismiss = { creatingNew = null },
            onConfirm = { name ->
                library.createPlaylist(name, newTarget)
                creatingNew = null
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: Song,
    isCurrent: Boolean,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRemove: (() -> Unit)? = null,
) {
    val openLyrics = LocalOpenLyrics.current
    var menuOpen by remember { mutableStateOf(false) }
    val titleColor =
        if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface

    ListItem(
        headlineContent = {
            Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = titleColor)
        },
        supportingContent = {
            Text(
                "${song.artist} • ${formatDuration(song.durationMs)}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        leadingContent = {
            Box(contentAlignment = Alignment.Center) {
                Artwork(song.artworkUri, modifier = Modifier.size(48.dp))
                if (isCurrent) {
                    Icon(
                        Icons.Filled.Equalizer,
                        contentDescription = "Now playing",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isFavorite) {
                    Icon(
                        Icons.Filled.Favorite,
                        contentDescription = "Favorite",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "More")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Play next") },
                            onClick = { menuOpen = false; onPlayNext() },
                        )
                        DropdownMenuItem(
                            text = { Text("Add to queue") },
                            onClick = { menuOpen = false; onAddToQueue() },
                        )
                        DropdownMenuItem(
                            text = { Text("Add to playlist") },
                            onClick = { menuOpen = false; onAddToPlaylist() },
                        )
                        DropdownMenuItem(
                            text = { Text(if (isFavorite) "Remove favorite" else "Add favorite") },
                            leadingIcon = {
                                Icon(
                                    if (isFavorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                    contentDescription = null,
                                )
                            },
                            onClick = { menuOpen = false; onToggleFavorite() },
                        )
                        LyricsMenuItem(song) { menuOpen = false; openLyrics(song.id) }
                        if (onRemove != null) {
                            DropdownMenuItem(
                                text = { Text("Remove") },
                                onClick = { menuOpen = false; onRemove() },
                            )
                        }
                    }
                }
            }
        },
        colors = if (isCurrent) {
            ListItemDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        } else {
            ListItemDefaults.colors()
        },
        // Long-press opens the same overflow menu the trailing button does, so
        // the row's actions (Lyrics included) are reachable without aiming at it.
        modifier = Modifier.fillMaxWidth().combinedClickable(
            onClick = onClick,
            onLongClick = { menuOpen = true },
        ),
    )
}
