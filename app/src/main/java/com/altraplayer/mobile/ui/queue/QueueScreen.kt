package com.altraplayer.mobile.ui.queue

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Checkbox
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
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
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.data.nameKey
import com.altraplayer.mobile.data.model.Song
import com.altraplayer.mobile.playback.RADIO_ID_PREFIX
import com.altraplayer.mobile.playback.toMediaItem
import com.altraplayer.mobile.ui.MiniPlayerBarHeight
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.LocalOpenLyrics
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.components.Artwork
import com.altraplayer.mobile.ui.components.DraggableScrollbar
import com.altraplayer.mobile.ui.components.NamePlaylistDialog
import com.altraplayer.mobile.ui.lyrics.LyricsMenuItem
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * One row per player queue item, always 1:1 with [PlaybackConnection.queueMediaIds] so a row's
 * position IS the player's index (highlight, tap, swipe-remove and reorder all rely on that).
 * [song] is null for an item the current library scan doesn't know, e.g. a file deleted, moved,
 * or re-indexed under a new MediaStore id since it was queued. Dropping such rows instead used
 * to shift every later row, so the wrong track was highlighted, played or removed.
 */
private data class QueueEntry(val uid: Long, val mediaId: String, val song: Song?)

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
    // Bumped to force the reconcile below when the local order must be thrown away.
    var resync by remember { mutableStateOf(0) }

    // Multi-select mode (entered by long-pressing a row). Selection is by row uid, so it
    // follows the rows through reorders and survives the queue changing underneath.
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    fun exitSelection() {
        selecting = false
        selected = emptySet()
    }
    // A group drag in progress: the row being dragged and the order the player still has.
    // Only the dragged row moves while the finger is down; the rest of the selection joins
    // it on drop, and only then is the player told.
    var groupDragAnchor by remember { mutableStateOf<Long?>(null) }
    var groupDragOrigin by remember { mutableStateOf<List<QueueEntry>?>(null) }

    androidx.compose.runtime.LaunchedEffect(queueIds, songsById, resync) {
        // Greedily reuse an existing entry per matching media id (queues may hold
        // the same track more than once); mint a fresh uid only for new items.
        // Never skip an id: rows must stay aligned with player indices.
        val pool = entries.groupBy { it.mediaId }
            .mapValues { (_, v) -> v.toMutableList() }
        // A radio stream replaces the whole queue; it isn't a local-queue row.
        entries = if (queueIds.any { it.startsWith(RADIO_ID_PREFIX) }) emptyList() else queueIds.map { id ->
            val song = id.toLongOrNull()?.let { songsById[it] }
            val reused = pool[id]?.let { if (it.isNotEmpty()) it.removeAt(0) else null }
            reused?.copy(song = song) ?: QueueEntry(uid = nextUid++, mediaId = id, song = song)
        }
        val uids = entries.mapTo(HashSet()) { it.uid }
        selected = selected.filterTo(HashSet()) { it in uids }
        if (entries.isEmpty()) exitSelection()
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
        // A group drag only rearranges the screen until it is dropped.
        if (groupDragAnchor == null) playback.moveQueueItem(
            from.index,
            to.index,
            disableShuffle = library.settings.value.queueReorderDisablesShuffle,
        )
    }

    fun finishGroupDrag() {
        val anchor = groupDragAnchor ?: return
        val origin = groupDragOrigin
        groupDragAnchor = null
        groupDragOrigin = null
        if (origin == null || origin.map { it.mediaId } != queueIds) {
            // The queue changed under the drag; the moves would land on the wrong items.
            resync++
            return
        }
        val byUid = origin.associateBy { it.uid }
        val r = groupDropRearrangement(origin.map { it.uid }, entries.map { it.uid }, selected, anchor)
        entries = r.result.mapNotNull(byUid::get)
        playback.applyQueueMoves(r.moves, disableShuffle = library.settings.value.queueReorderDisablesShuffle)
    }

    fun playSelectedNext() {
        val byUid = entries.associateBy { it.uid }
        val r = playNextRearrangement(entries.map { it.uid }, selected, entries.getOrNull(currentIndex)?.uid)
        entries = r.result.mapNotNull(byUid::get)
        // Like the single-track Play Next: the shuffled order wouldn't play them next.
        playback.applyQueueMoves(r.moves, disableShuffle = true)
        exitSelection()
    }

    /** Removes the selected rows ([keepSelected] false) or everything else (true, "crop"). */
    fun removeRows(keepSelected: Boolean) {
        val doomed = entries.indices.filter { (entries[it].uid in selected) != keepSelected }
        exitSelection()
        if (doomed.isEmpty()) return
        if (doomed.size == entries.size) {
            playback.clearQueue()
            onQueueCleared()
        } else {
            playback.removeQueueRuns(removalRuns(doomed))
        }
    }

    BackHandler(enabled = selecting) { exitSelection() }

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

    // Swipe-remove offers a 3-second Undo snackbar. Material's shortest snackbar
    // duration is 4 s, so it is shown indefinitely and cut off by a timeout. A new
    // removal replaces the previous snackbar (only the latest removal is undoable).
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var undoJob by remember { mutableStateOf<Job?>(null) }
    fun removeWithUndo(index: Int, entry: QueueEntry) {
        val removed = playback.removeQueueItem(index) ?: return
        undoJob?.cancel()
        undoJob = scope.launch {
            val result = withTimeoutOrNull(3_000) {
                snackbarHost.showSnackbar(
                    message = "Removed ${entry.song?.title ?: "track"}",
                    actionLabel = "Undo",
                    duration = SnackbarDuration.Indefinite,
                )
            }
            if (result == SnackbarResult.ActionPerformed) {
                playback.restoreQueueItem(removed, entry.song?.toMediaItem() ?: removed.mediaItem)
            }
        }
    }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // In landscape the mini player overlays the right column (the list), so
    // the list and snackbar reserve its height; portrait's outer inset already handles it.
    val miniReserve = if (landscape && currentMediaId != null) MiniPlayerBarHeight else 0.dp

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
                actions = {
                    if (selecting) {
                        var actionsOpen by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { actionsOpen = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Selection actions")
                            }
                            DropdownMenu(expanded = actionsOpen, onDismissRequest = { actionsOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("Play Next") },
                                    enabled = selected.isNotEmpty(),
                                    onClick = { actionsOpen = false; playSelectedNext() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Crop") },
                                    enabled = selected.isNotEmpty(),
                                    onClick = { actionsOpen = false; removeRows(keepSelected = true) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Remove") },
                                    enabled = selected.isNotEmpty(),
                                    onClick = { actionsOpen = false; removeRows(keepSelected = false) },
                                )
                            }
                        }
                        IconButton(onClick = { exitSelection() }) {
                            Icon(Icons.Filled.Close, contentDescription = "Cancel selection")
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHost, Modifier.padding(bottom = miniReserve)) },
    ) { padding ->
        val currentArtwork = currentMediaId?.toLongOrNull()?.let { songsById[it] }?.artworkUri

        // The queue's own content (header row + reorderable list); reused as the
        // full width in portrait or the right pane in landscape.
        val queueBody: @Composable () -> Unit = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (selecting) "${selected.size} of ${entries.size} selected" else "${entries.size} tracks",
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
                                        if (idx >= 0) removeWithUndo(idx, entry)
                                        true
                                    } else {
                                        false
                                    }
                                },
                            )
                            SwipeToDismissBox(
                                state = dismissState,
                                enableDismissFromEndToStart = false,
                                // Swiping would fight with ticking rows in multi-select.
                                enableDismissFromStartToEnd = !selecting,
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
                                  val song = entry.song
                                  val isSelected = entry.uid in selected
                                  // The rest of a dragged selection is dimmed until it joins the drop.
                                  val carried = groupDragAnchor != null && isSelected && entry.uid != groupDragAnchor
                                  Box(
                                      when {
                                          carried -> Modifier.alpha(0.35f)
                                          song == null -> Modifier.alpha(0.5f)
                                          else -> Modifier
                                      },
                                  ) {
                                    var menuOpen by remember { mutableStateOf(false) }
                                    ListItem(
                                        headlineContent = {
                                            Text(
                                                song?.title ?: "Unavailable track",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                color = if (isCurrent) MaterialTheme.colorScheme.primary
                                                else MaterialTheme.colorScheme.onSurface,
                                            )
                                        },
                                        supportingContent = {
                                            Text(
                                                song?.artist ?: "No longer in the library",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        leadingContent = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    Icons.Filled.DragHandle,
                                                    contentDescription = "Drag to reorder",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.draggableHandle(
                                                        onDragStarted = {
                                                            if (selecting && entry.uid in selected && selected.size > 1) {
                                                                groupDragOrigin = entries
                                                                groupDragAnchor = entry.uid
                                                            }
                                                        },
                                                        onDragStopped = { finishGroupDrag() },
                                                    ),
                                                )
                                                Spacer(Modifier.size(8.dp))
                                                Artwork(song?.artworkUri, Modifier.size(44.dp))
                                            }
                                        },
                                        trailingContent = {
                                            if (selecting) {
                                                Checkbox(
                                                    checked = isSelected,
                                                    onCheckedChange = { on ->
                                                        selected = if (on) selected + entry.uid else selected - entry.uid
                                                    },
                                                )
                                            } else if (song != null) {
                                                // Long-press now starts multi-select, so the track menu lives here.
                                                IconButton(onClick = { menuOpen = true }) {
                                                    Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                                                }
                                            }
                                        },
                                        colors = if (isCurrent) {
                                            ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                        } else {
                                            ListItemDefaults.colors()
                                        },
                                        modifier = Modifier.combinedClickable(
                                            onClick = {
                                                if (selecting) {
                                                    selected = if (isSelected) selected - entry.uid else selected + entry.uid
                                                } else {
                                                    val idx = entries.indexOf(entry)
                                                    if (idx >= 0) playback.playIndex(
                                                        idx,
                                                        disableShuffle = library.settings.value.queuePickDisablesShuffle,
                                                    )
                                                }
                                            },
                                            onLongClick = {
                                                if (selecting) {
                                                    selected = if (isSelected) selected - entry.uid else selected + entry.uid
                                                } else {
                                                    selecting = true
                                                    selected = setOf(entry.uid)
                                                }
                                            },
                                        ),
                                    )
                                    if (song != null) DropdownMenu(
                                        expanded = menuOpen,
                                        onDismissRequest = { menuOpen = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Play Next") },
                                            enabled = !isCurrent,
                                            onClick = {
                                                menuOpen = false
                                                val idx = entries.indexOf(entry)
                                                if (idx >= 0) playback.moveToPlayNext(idx)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Go To Album") },
                                            onClick = {
                                                menuOpen = false
                                                onGoToAlbum(song.albumId)
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Go To Artist") },
                                            onClick = {
                                                menuOpen = false
                                                onGoToArtist(song.artist.nameKey().hashCode().toLong())
                                            },
                                        )
                                        LyricsMenuItem(song) {
                                            menuOpen = false
                                            openLyrics(song.id)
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
                library.createPlaylist(name, entries.mapNotNull { it.song?.id })
                saving = false
            },
        )
    }
}
