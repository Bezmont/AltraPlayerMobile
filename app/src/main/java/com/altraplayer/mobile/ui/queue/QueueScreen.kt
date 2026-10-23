package com.altraplayer.mobile.ui.queue

import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.data.nameKey
import com.altraplayer.mobile.data.model.Song
import com.altraplayer.mobile.ui.MiniPlayerBarHeight
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.LocalOpenLyrics
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.components.Artwork
import com.altraplayer.mobile.ui.components.DraggableScrollbar
import com.altraplayer.mobile.ui.components.NamePlaylistDialog
import com.altraplayer.mobile.ui.lyrics.LyricsMenuItem
import kotlinx.coroutines.flow.drop
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private data class QueueEntry(val uid: Long, val song: Song)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun QueueScreen(
    library: LibraryViewModel,
    onBack: () -> Unit,
    onQueueCleared: () -> Unit,
    onGoToAlbum: (Long) -> Unit,
    onGoToArtist: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback = LocalPlayback.current
    val openLyrics = LocalOpenLyrics.current
    val queueIds by playback.queueMediaIds.collectAsStateWithLifecycle()
    val currentMediaId by playback.currentMediaId.collectAsStateWithLifecycle()
    val currentIndex by playback.currentIndex.collectAsStateWithLifecycle()
    val songsById by library.songsById.collectAsStateWithLifecycle()

    // Local reorderable copy, reconciled against the authoritative queue whenever
    // it changes. Each entry keeps a stable [uid] for its lifetime (minted from a
    // monotonic counter, never reused) so per-row UI state — crucially the
    // swipe-to-dismiss position — is never transplanted onto a different track
    // when the queue is reordered or a track is removed.
    var entries by remember { mutableStateOf<List<QueueEntry>>(emptyList()) }
    var nextUid by remember { mutableStateOf(0L) }
    androidx.compose.runtime.LaunchedEffect(queueIds, songsById) {
        // Greedily reuse an existing entry per matching song id (queues may hold
        // the same track more than once); mint a fresh uid only for new items.
        val pool = entries.groupBy { it.song.id }
            .mapValues { (_, v) -> v.toMutableList() }
        entries = queueIds.mapNotNull { id ->
            val song = songsById[id.toLongOrNull()] ?: return@mapNotNull null
            val reused = pool[song.id]?.let { if (it.isNotEmpty()) it.removeAt(0) else null }
            reused ?: QueueEntry(uid = nextUid++, song = song)
        }
    }

    // On a cold start the saved queue is put back on the player only after the
    // controller connects and the library scan finishes; until then (and for the
    // one frame before [entries] catches up with a populated queue) show a loading
    // screen rather than an empty queue. Placed before the list's own state so the
    // initial scroll-to-current runs once the real list is composed.
    val isRestored by playback.isRestored.collectAsStateWithLifecycle()
    val hydrating = !isRestored ||
        (entries.isEmpty() && queueIds.any { id -> id.toLongOrNull()?.let(songsById::containsKey) == true })
    if (hydrating) {
        Box(
            modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        return
    }

    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        entries = entries.toMutableList().apply { add(to.index, removeAt(from.index)) }
        playback.moveQueueItem(from.index, to.index)
    }

    // Jump to the current track once, when the queue first populates. Saved
    // across navigation so returning from a detail screen restores the user's
    // scroll position instead of snapping back to the current track.
    var didInitialScroll by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(entries.isNotEmpty()) {
        if (!didInitialScroll && entries.isNotEmpty()) {
            listState.scrollToItem(currentIndex.coerceIn(0, entries.lastIndex))
            didInitialScroll = true
        }
    }
    // Follow the playing track only when the song changes *while the queue is on
    // screen* (next/prev or gapless advance). Dropping the first emission means a
    // change is ignored if it merely reflects the value present when the screen
    // (re)entered composition — so returning from a detail screen keeps the
    // user's scroll position instead of snapping to the current track.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        snapshotFlow { currentMediaId }
            .drop(1)
            .collect {
                if (entries.isNotEmpty()) {
                    val target = currentIndex.coerceIn(0, entries.lastIndex)
                    // Only pull the list to the current track when it isn't already
                    // on screen — tapping (or advancing to) a track you can already
                    // see shouldn't yank it to the top. Jump straight to it when it
                    // is off screen; animating a long queue is sluggish.
                    val alreadyVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == target }
                    if (!alreadyVisible) listState.scrollToItem(target)
                }
            }
    }

    var saving by remember { mutableStateOf(false) }
    // Clearing the queue is not undoable, so it goes through a confirmation.
    var confirmingClear by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Play Queue") },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val currentArtwork = currentMediaId?.toLongOrNull()?.let { songsById[it] }?.artworkUri
        // In landscape the mini player overlays the right column (the list), so
        // the list reserves its height; portrait's outer inset already handles it.
        val miniReserve = if (landscape && currentMediaId != null) MiniPlayerBarHeight else 0.dp

        // The queue's own content (header row + reorderable list); reused as the
        // full width in portrait or the right pane in landscape.
        val queueBody: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${entries.size} tracks",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
                TextButton(onClick = { saving = true }, enabled = entries.isNotEmpty()) {
                    Icon(Icons.Filled.PlaylistAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  Save")
                }
                TextButton(onClick = {
                    if (entries.isNotEmpty()) {
                        // Jump instantly — animating through a large queue is slow.
                        listState.requestScrollToItem(currentIndex.coerceIn(0, entries.lastIndex))
                    }
                }) {
                    Text("Now playing")
                }
                IconButton(onClick = { confirmingClear = true }, enabled = entries.isNotEmpty()) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear queue")
                }
            }

            if (entries.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("The queue is empty.", style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                Box(Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(end = 28.dp, bottom = miniReserve),
                ) {
                    itemsIndexed(entries, key = { _, e -> e.uid }) { index, entry ->
                        ReorderableItem(reorderState, key = entry.uid) { isDragging ->
                            // Match by queue position, not song id: the same track can be
                            // queued more than once and only the playing copy should light up.
                            val isCurrent = index == currentIndex
                            // Swipe right (start -> end) to remove the track.
                            val dismissState = rememberSwipeToDismissBoxState(
                                confirmValueChange = { value ->
                                    if (value == SwipeToDismissBoxValue.StartToEnd) {
                                        val idx = entries.indexOf(entry)
                                        if (idx >= 0) playback.removeQueueItem(idx)
                                        true
                                    } else {
                                        false
                                    }
                                },
                            )
                            SwipeToDismissBox(
                                state = dismissState,
                                enableDismissFromEndToStart = false,
                                backgroundContent = {
                                    Box(
                                        Modifier
                                            .fillMaxSize()
                                            .background(MaterialTheme.colorScheme.errorContainer)
                                            .padding(horizontal = 24.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        Icon(
                                            Icons.Filled.Delete,
                                            contentDescription = "Remove",
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                    }
                                },
                            ) {
                                Surface(
                                    tonalElevation = if (isDragging) 6.dp else 0.dp,
                                ) {
                                  Box {
                                    var menuOpen by remember { mutableStateOf(false) }
                                    ListItem(
                                        headlineContent = {
                                            Text(
                                                entry.song.title,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                color = if (isCurrent) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.onSurface,
                                            )
                                        },
                                        supportingContent = {
                                            Text(entry.song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        },
                                        leadingContent = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    Icons.Filled.DragHandle,
                                                    contentDescription = "Drag to reorder",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.draggableHandle(),
                                                )
                                                Spacer(Modifier.size(8.dp))
                                                Artwork(entry.song.artworkUri, Modifier.size(44.dp))
                                            }
                                        },
                                        colors = if (isCurrent) {
                                            ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                        } else {
                                            ListItemDefaults.colors()
                                        },
                                        modifier = Modifier.combinedClickable(
                                            onClick = {
                                                val idx = entries.indexOf(entry)
                                                if (idx >= 0) playback.playIndex(idx)
                                            },
                                            onLongClick = { menuOpen = true },
                                        ),
                                    )
                                    DropdownMenu(
                                        expanded = menuOpen,
                                        onDismissRequest = { menuOpen = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Go To Album") },
                                            onClick = {
                                                menuOpen = false
                                                onGoToAlbum(entry.song.albumId)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Go To Artist") },
                                            onClick = {
                                                menuOpen = false
                                                onGoToArtist(entry.song.artist.nameKey().hashCode().toLong())
                                            },
                                        )
                                        LyricsMenuItem(entry.song) {
                                            menuOpen = false
                                            openLyrics(entry.song.id)
                                        }
                                    }
                                  }
                                }
                            }
                        }
                    }
                }
                DraggableScrollbar(
                    itemCount = entries.size,
                    firstVisibleIndex = listState.firstVisibleItemIndex,
                    // Synchronous, immediate reposition (no coroutine per pointer
                    // move) so fast scrubbing renders each row it flies past
                    // instead of thrashing the scroll mutex and going blank.
                    onScrollToIndex = { listState.requestScrollToItem(it) },
                )
                }
            }
        }

        if (landscape) {
            // Keep the now-playing artwork on the left; queue fills the right.
            Row(Modifier.padding(padding).fillMaxSize()) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Artwork(
                        uri = currentArtwork,
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                        shape = MaterialTheme.shapes.large,
                    )
                }
                Column(Modifier.weight(1f).fillMaxHeight()) { queueBody() }
            }
        } else {
            Column(Modifier.padding(padding).fillMaxSize()) { queueBody() }
        }
    }

    if (confirmingClear) {
        AlertDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text("Clear queue?") },
            text = { Text("This removes all ${entries.size} tracks from the play queue and stops playback.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmingClear = false
                    playback.clearQueue()
                    onQueueCleared()
                }) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClear = false }) { Text("Cancel") }
            },
        )
    }

    if (saving) {
        NamePlaylistDialog(
            title = "Save queue as playlist",
            onDismiss = { saving = false },
            onConfirm = { name ->
                library.createPlaylist(name, entries.map { it.song.id })
                saving = false
            },
        )
    }
}
