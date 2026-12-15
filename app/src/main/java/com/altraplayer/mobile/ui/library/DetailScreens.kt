package com.altraplayer.mobile.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material3.ListItem
import androidx.compose.ui.draw.alpha
import com.altraplayer.mobile.data.playlist.PlaylistEntry
import kotlinx.coroutines.flow.map
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.data.ArtistViewMode
import com.altraplayer.mobile.data.model.Song
import com.altraplayer.mobile.data.nameKey
import com.altraplayer.mobile.data.sortKey
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.SmartPlaylist
import com.altraplayer.mobile.ui.components.Artwork
import com.altraplayer.mobile.ui.components.ConfirmDialog
import com.altraplayer.mobile.ui.components.MediaGridCard
import com.altraplayer.mobile.ui.components.MediaRow
import com.altraplayer.mobile.ui.components.NamePlaylistDialog
import com.altraplayer.mobile.ui.components.SongList
import com.altraplayer.mobile.ui.formatDuration

@Composable
private fun DetailHeader(
    song0Artwork: android.net.Uri?,
    title: String,
    subtitle: String,
    meta: String,
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    onPlayNext: () -> Unit,
    onQueueAll: () -> Unit,
) {
    var playMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Artwork(song0Artwork, modifier = Modifier.size(120.dp))
            Column(Modifier.padding(start = 16.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            // The Play button opens a menu of queue actions for these tracks.
            Box(Modifier.weight(1f)) {
                Button(onClick = { playMenu = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Text("  Play")
                }
                DropdownMenu(expanded = playMenu, onDismissRequest = { playMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Play All (replace queue)") },
                        onClick = { playMenu = false; onPlay() },
                    )
                    DropdownMenuItem(
                        text = { Text("Play All Next") },
                        onClick = { playMenu = false; onPlayNext() },
                    )
                    DropdownMenuItem(
                        text = { Text("Add All to Queue") },
                        onClick = { playMenu = false; onQueueAll() },
                    )
                }
            }
            OutlinedButton(onClick = onShuffle, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Shuffle, contentDescription = null)
                Text("  Shuffle")
            }
        }
    }
}

private fun totalMeta(songs: List<Song>): String {
    val total = songs.sumOf { it.durationMs }
    return "${songs.size} songs • ${formatDuration(total)}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    albumId: Long,
    library: LibraryViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val allSongs by library.songs.collectAsStateWithLifecycle()
    val album = remember(albumId) { library.album(albumId) }
    val songs = remember(allSongs, albumId) {
        allSongs.filter { it.albumId == albumId }.sortedBy { it.trackNumber }
    }
    val playback = LocalPlayback.current

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(album?.title ?: "Album", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                windowInsets = WindowInsets(0),
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        SongList(
            songs = songs,
            library = library,
            modifier = Modifier.padding(padding),
            header = {
                item {
                    DetailHeader(
                        song0Artwork = album?.artworkUri,
                        title = album?.title ?: "",
                        subtitle = album?.artist ?: "",
                        meta = totalMeta(songs) + (album?.year?.takeIf { it > 0 }?.let { " • $it" } ?: ""),
                        onPlay = { playback.playSongs(songs, 0) },
                        onShuffle = { playback.shufflePlay(songs) },
                        onPlayNext = { playback.playNext(songs) },
                        onQueueAll = { playback.addToQueue(songs) },
                    )
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistDetailScreen(
    artistId: Long,
    library: LibraryViewModel,
    onBack: () -> Unit,
    onOpenAlbum: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val allSongs by library.songs.collectAsStateWithLifecycle()
    val albums by library.albums.collectAsStateWithLifecycle()
    val settings by library.settings.collectAsStateWithLifecycle()
    val artist = remember(artistId) { library.artist(artistId) }
    val songs = remember(allSongs, artistId) {
        allSongs.filter { it.artist.nameKey().hashCode().toLong() == artistId }
            .sortedWith(compareBy({ it.album.sortKey().lowercase() }, { it.trackNumber }))
    }
    val artistAlbums = remember(albums, artistId) {
        albums.filter { it.artist.nameKey().hashCode().toLong() == artistId }
    }
    val playback = LocalPlayback.current

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(artist?.name ?: "Artist", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                windowInsets = WindowInsets(0),
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        if (settings.artistViewMode == ArtistViewMode.ALBUMS) {
            // Albums-only: a list of the artist's albums; tap drills into songs.
            LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                item {
                    DetailHeader(
                        song0Artwork = artist?.artworkUri,
                        title = artist?.name ?: "",
                        subtitle = "${artistAlbums.size} albums",
                        meta = totalMeta(songs),
                        onPlay = { playback.playSongs(songs, 0) },
                        onShuffle = { playback.shufflePlay(songs) },
                        onPlayNext = { playback.playNext(songs) },
                        onQueueAll = { playback.addToQueue(songs) },
                    )
                }
                items(artistAlbums, key = { it.id }) { album ->
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        MediaRow(
                            artworkUri = album.artworkUri,
                            title = album.title,
                            subtitle = listOfNotNull(
                                album.year.takeIf { it > 0 }?.toString(),
                                "${album.songCount} songs",
                            ).joinToString(" • "),
                            onClick = { onOpenAlbum(album.id) },
                            onLongClick = { menuOpen = true },
                        )
                        EnqueueMenu(
                            expanded = menuOpen,
                            onDismiss = { menuOpen = false },
                            onPlayNext = { playback.playNext(library.songsForAlbum(album.id)) },
                            onAddToQueue = { playback.addToQueue(library.songsForAlbum(album.id)) },
                        )
                    }
                }
            }
        } else {
            SongList(
                songs = songs,
                library = library,
                modifier = Modifier.padding(padding),
                header = {
                    item {
                        DetailHeader(
                            song0Artwork = artist?.artworkUri,
                            title = artist?.name ?: "",
                            subtitle = "${artistAlbums.size} albums",
                            meta = totalMeta(songs),
                            onPlay = { playback.playSongs(songs, 0) },
                            onShuffle = { playback.shufflePlay(songs) },
                            onPlayNext = { playback.playNext(songs) },
                            onQueueAll = { playback.addToQueue(songs) },
                        )
                    }
                    if (artistAlbums.isNotEmpty()) {
                        item {
                            Text(
                                "Albums",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(start = 16.dp, top = 8.dp),
                            )
                        }
                        item {
                            LazyRow(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                items(artistAlbums, key = { it.id }) { album ->
                                    var menuOpen by remember { mutableStateOf(false) }
                                    Box {
                                        MediaGridCard(
                                            artworkUri = album.artworkUri,
                                            title = album.title,
                                            subtitle = album.year.takeIf { it > 0 }?.toString() ?: "",
                                            onClick = { onOpenAlbum(album.id) },
                                            onLongClick = { menuOpen = true },
                                            modifier = Modifier.size(width = 150.dp, height = 190.dp),
                                        )
                                        EnqueueMenu(
                                            expanded = menuOpen,
                                            onDismiss = { menuOpen = false },
                                            onPlayNext = { playback.playNext(library.songsForAlbum(album.id)) },
                                            onAddToQueue = { playback.addToQueue(library.songsForAlbum(album.id)) },
                                        )
                                    }
                                }
                            }
                        }
                        item {
                            Text(
                                "Songs",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(start = 16.dp, top = 8.dp),
                            )
                        }
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GenreDetailScreen(
    genreId: Long,
    library: LibraryViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val allSongs by library.songs.collectAsStateWithLifecycle()
    val genre = remember(genreId) { library.genre(genreId) }
    val songs = remember(allSongs, genreId) {
        allSongs.filter { (it.genre?.hashCode()?.toLong()) == genreId }
    }
    val playback = LocalPlayback.current

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(genre?.name ?: "Genre", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                windowInsets = WindowInsets(0),
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        SongList(
            songs = songs,
            library = library,
            modifier = Modifier.padding(padding),
            header = {
                item {
                    DetailHeader(
                        song0Artwork = genre?.artworkUri,
                        title = genre?.name ?: "",
                        subtitle = "Genre",
                        meta = totalMeta(songs),
                        onPlay = { playback.playSongs(songs, 0) },
                        onShuffle = { playback.shufflePlay(songs) },
                        onPlayNext = { playback.playNext(songs) },
                        onQueueAll = { playback.addToQueue(songs) },
                    )
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    key: String,
    library: LibraryViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playback = LocalPlayback.current
    val isUser = key.startsWith("user:")
    val isFile = key.startsWith("file:")
    val userId = if (isUser) key.removePrefix("user:").toLongOrNull() else null
    val fileId = if (isFile) key.removePrefix("file:").toLongOrNull() else null
    val smart = SmartPlaylist.entries.firstOrNull { it.key == key.removePrefix("smart:") }

    val songsById by library.songsById.collectAsStateWithLifecycle()
    val userIds by (
        if (userId != null) library.playlistSongIdsFlow(userId)
        else kotlinx.coroutines.flow.flowOf(emptyList())
        ).collectAsStateWithLifecycle(emptyList())
    // (view, loaded): "loaded" tells a deleted file apart from the first frame before the flow emits.
    val fileState by remember(fileId) {
        val flow = if (fileId != null) library.libraryPlaylistFlow(fileId) else kotlinx.coroutines.flow.flowOf(null)
        flow.map { it to true }
    }.collectAsStateWithLifecycle(null to false)
    val fileView = fileState.first

    // Smart lists react through their own StateFlows.
    val smartSongs by remember(smart) {
        smart?.let { library.smartSongs(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())

    val view = fileView
    val songs: List<Song> = when {
        isFile -> view?.songs.orEmpty()
        isUser -> userIds.mapNotNull { songsById[it] }
        smart != null -> smartSongs
        else -> emptyList()
    }
    val title = when {
        isFile -> view?.playlist?.name ?: "Playlist"
        userId != null -> library.playlistName(userId) ?: "Playlist"
        smart != null -> smart.title
        else -> "Playlist"
    }
    // A library playlist is editable only with a write grant on the folder.
    val editable = userId != null || (fileId != null && view?.editable == true)
    val missing = view?.missing.orEmpty()

    var menuOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                windowInsets = WindowInsets(0),
                navigationIcon = { BackButton(onBack) },
                actions = {
                    if (editable) {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "More")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                                onClick = { menuOpen = false; renaming = true },
                            )
                            if (fileId != null && missing.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Remove missing songs") },
                                    leadingIcon = { Icon(Icons.Filled.LinkOff, contentDescription = null) },
                                    onClick = { menuOpen = false; library.removeMissingFromLibraryPlaylist(fileId) },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Delete playlist") },
                                leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                                onClick = { menuOpen = false; deleting = true },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        SongList(
            songs = songs,
            library = library,
            modifier = Modifier.padding(padding),
            emptyText = "This playlist is empty.",
            onRemove = when {
                !editable -> null
                userId != null -> { _, song -> library.removeFromPlaylist(userId, song.id) }
                fileId != null && view != null -> { index, _ ->
                    val position = view.songPositions[index]
                    library.removeFromLibraryPlaylist(fileId, position, view.playlist.entries[position])
                }
                else -> null
            },
            header = {
                item {
                    DetailHeader(
                        song0Artwork = songs.firstOrNull()?.artworkUri,
                        title = title,
                        subtitle = when {
                            isFile -> if (editable) "Library playlist" else "Library playlist (read-only)"
                            isUser -> "Playlist on this phone"
                            else -> "Auto playlist"
                        },
                        meta = totalMeta(songs) + if (missing.isNotEmpty()) " • ${missing.size} missing" else "",
                        onPlay = { playback.playSongs(songs, 0) },
                        onShuffle = { playback.shufflePlay(songs) },
                        onPlayNext = { playback.playNext(songs) },
                        onQueueAll = { playback.addToQueue(songs) },
                    )
                }
                if (isFile && view == null && fileState.second) {
                    item {
                        Text(
                            "This playlist's file is no longer in the library folder.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            },
            footer = if (missing.isEmpty()) null else {
                {
                    item(key = "missing_header") {
                        Text(
                            "Missing (${missing.size})",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                        )
                    }
                    items(missing, key = { "missing_${it.first}" }) { (_, entry) -> MissingEntryRow(entry) }
                }
            },
        )
    }

    if (renaming && editable) {
        NamePlaylistDialog(
            title = "Rename playlist",
            initial = title,
            confirmLabel = "Rename",
            onDismiss = { renaming = false },
            onConfirm = { name -> library.renamePlaylist(key, name); renaming = false },
        )
    }
    if (deleting && editable) {
        ConfirmDialog(
            title = "Delete playlist",
            message = if (isFile) {
                "Delete \"$title\"? Its file is removed from the library's Playlists folder, so it " +
                    "also disappears from desktop once synced. The songs themselves are not deleted."
            } else {
                "Delete \"$title\"? This cannot be undone."
            },
            confirmLabel = "Delete",
            onDismiss = { deleting = false },
            onConfirm = { library.deletePlaylist(key); deleting = false; onBack() },
        )
    }
}

/**
 * A playlist entry whose file isn't in the library (not synced yet, storage not mounted, renamed
 * on the other device). Shown dimmed and not playable; kept in the file until removed (§4.3).
 */
@Composable
private fun MissingEntryRow(entry: PlaylistEntry) {
    val label = when {
        !entry.item.title.isNullOrBlank() && !entry.item.artist.isNullOrBlank() ->
            "${entry.item.artist} - ${entry.item.title}"
        !entry.item.title.isNullOrBlank() -> entry.item.title!!
        else -> entry.item.location.replace('\\', '/').substringAfterLast('/')
    }
    ListItem(
        headlineContent = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(entry.item.location, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = {
            Icon(Icons.Filled.LinkOff, contentDescription = "Missing", modifier = Modifier.size(48.dp).padding(12.dp))
        },
        modifier = Modifier.alpha(0.5f),
    )
}

@Composable
private fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
    }
}
