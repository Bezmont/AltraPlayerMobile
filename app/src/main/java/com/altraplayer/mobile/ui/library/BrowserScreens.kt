package com.altraplayer.mobile.ui.library

import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.altraplayer.mobile.data.model.Playlist
import com.altraplayer.mobile.data.model.PlaylistSource
import com.altraplayer.mobile.data.playlist.PlaylistM3u
import com.altraplayer.mobile.data.resolveFolderSelection
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.R
import com.altraplayer.mobile.ui.MiniPlayerBarHeight
import com.altraplayer.mobile.data.SongSort
import com.altraplayer.mobile.data.sortKey
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.LocalPlayback
import com.altraplayer.mobile.ui.SmartPlaylist
import com.altraplayer.mobile.ui.components.AlphabetScrollbar
import com.altraplayer.mobile.ui.components.Artwork
import com.altraplayer.mobile.ui.components.MediaGridCard
import com.altraplayer.mobile.ui.components.MediaRow
import com.altraplayer.mobile.ui.components.SongList
import com.altraplayer.mobile.ui.components.buildAlphabetSections
import kotlinx.coroutines.launch

@Composable
fun SongsScreen(library: LibraryViewModel, modifier: Modifier = Modifier) {
    val songs by library.songs.collectAsStateWithLifecycle()
    val settings by library.settings.collectAsStateWithLifecycle()
    val isLoading by library.isLoading.collectAsStateWithLifecycle()
    val playback = LocalPlayback.current
    var sortMenu by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize()) {
        BrowseHeader(
            countText = "${songs.size} songs",
            onShuffleAll = { library.shuffleAllSongs() },
        ) {
            Box {
                IconButton(onClick = { sortMenu = true }) {
                    Icon(Icons.Filled.Sort, contentDescription = "Sort")
                }
                DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                    SongSort.entries.forEach { sort ->
                        DropdownMenuItem(
                            text = { Text(sort.label) },
                            onClick = { library.setSongSort(sort); sortMenu = false },
                        )
                    }
                }
            }
        }
        val emptyText = if (!settings.hasMusicFolder) {
            "No music folder selected.\nOpen Settings ▸ Music folder to choose one."
        } else {
            "No songs found in the selected folder."
        }
        // Alphabet fast-scroll only applies when the list is sorted alphabetically.
        val sections = remember(songs, settings.songSort) {
            val labeler: ((Int) -> String)? = when (settings.songSort) {
                SongSort.TITLE -> { i -> songs[i].title.sortKey() }
                SongSort.ARTIST -> { i -> songs[i].artist.sortKey() }
                SongSort.ALBUM -> { i -> songs[i].album.sortKey() }
                else -> null
            }
            labeler?.let { buildAlphabetSections(songs.size, it) }
        }
        if (songs.isEmpty() && isLoading) {
            LoadingPane()
        } else {
            SongList(songs = songs, library = library, emptyText = emptyText, sections = sections)
        }
    }
}

/** Centered spinner shown while the library is scanning. */
@Composable
private fun LoadingPane() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

/** Top-of-list toolbar with an item count and a prominent Shuffle All button. */
@Composable
private fun BrowseHeader(
    countText: String,
    onShuffleAll: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            countText,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        FilledTonalButton(onClick = onShuffleAll) {
            Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("  Shuffle All")
        }
        trailing()
    }
}

@Composable
fun AlbumsScreen(
    library: LibraryViewModel,
    onOpenAlbum: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val albums by library.albums.collectAsStateWithLifecycle()
    val isLoading by library.isLoading.collectAsStateWithLifecycle()
    val playback = LocalPlayback.current
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val sections = remember(albums) { buildAlphabetSections(albums.size) { albums[it].title.sortKey() } }

    if (albums.isEmpty() && isLoading) {
        LoadingPane()
        return
    }

    Column(modifier.fillMaxSize()) {
        BrowseHeader(
            countText = "${albums.size} albums",
            onShuffleAll = { library.shuffleAllAlbums() },
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 4.dp, top = 4.dp, bottom = 4.dp, end = 28.dp),
            ) {
                items(albums, key = { it.id }) { album ->
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        MediaGridCard(
                            artworkUri = album.artworkUri,
                            title = album.title,
                            subtitle = album.artist,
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
            AlphabetScrollbar(
                sections = sections,
                firstVisibleIndex = gridState.firstVisibleItemIndex,
                onJumpTo = { scope.launch { gridState.scrollToItem(it) } },
            )
        }
    }
}

@Composable
fun ArtistsScreen(
    library: LibraryViewModel,
    onOpenArtist: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val artists by library.artists.collectAsStateWithLifecycle()
    val isLoading by library.isLoading.collectAsStateWithLifecycle()
    val playback = LocalPlayback.current
    val currentMediaId by playback.currentMediaId.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val sections = remember(artists) { buildAlphabetSections(artists.size) { artists[it].name.sortKey() } }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // In the landscape two-pane layout the mini player overlays the *right* column
    // (the artist detail), so that pane reserves its height while the artist list
    // runs the full height of the left column.
    val miniReserve = if (landscape && currentMediaId != null) MiniPlayerBarHeight else 0.dp

    if (artists.isEmpty() && isLoading) {
        LoadingPane()
        return
    }

    // The scrolling artist list — reused as the whole screen (portrait) or the
    // left pane (landscape). [selectedId] highlights the open artist.
    val artistList: @Composable (Modifier, Long?, (Long) -> Unit) -> Unit = { listModifier, selectedId, onClick ->
        Box(listModifier) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(end = 24.dp),
            ) {
                items(artists, key = { it.id }) { artist ->
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        MediaRow(
                            artworkUri = artist.artworkUri,
                            title = artist.name,
                            subtitle = "${artist.albumCount} albums • ${artist.songCount} songs",
                            circular = true,
                            selected = artist.id == selectedId,
                            onClick = { onClick(artist.id) },
                            onLongClick = { menuOpen = true },
                        )
                        EnqueueMenu(
                            expanded = menuOpen,
                            onDismiss = { menuOpen = false },
                            onPlayNext = { playback.playNext(library.songsForArtist(artist.id)) },
                            onAddToQueue = { playback.addToQueue(library.songsForArtist(artist.id)) },
                        )
                    }
                }
            }
            AlphabetScrollbar(
                sections = sections,
                firstVisibleIndex = listState.firstVisibleItemIndex,
                onJumpTo = { scope.launch { listState.scrollToItem(it) } },
            )
        }
    }

    if (!landscape) {
        Column(modifier.fillMaxSize()) {
            BrowseHeader(countText = "${artists.size} artists", onShuffleAll = { library.shuffleAllArtists() })
            artistList(Modifier.weight(1f).fillMaxWidth(), null, onOpenArtist)
        }
    } else {
        // Two-pane list-detail: artists on the left; on the right, the selected
        // artist's albums, drilling into an album's songs (with its own back
        // button) — all without leaving the browser.
        var selectedArtistId by rememberSaveable { mutableStateOf<Long?>(null) }
        var selectedAlbumId by rememberSaveable { mutableStateOf<Long?>(null) }
        // System back walks the right-pane drill-down: album songs -> album grid
        // -> empty (app-icon) state, and only then falls through to exit.
        BackHandler(enabled = selectedAlbumId != null || selectedArtistId != null) {
            if (selectedAlbumId != null) selectedAlbumId = null else selectedArtistId = null
        }
        Row(modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                BrowseHeader(countText = "${artists.size} artists", onShuffleAll = { library.shuffleAllArtists() })
                artistList(Modifier.weight(1f).fillMaxWidth(), selectedArtistId) {
                    selectedArtistId = it
                    selectedAlbumId = null
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().padding(bottom = miniReserve)) {
                val artistId = selectedArtistId
                val albumId = selectedAlbumId
                when {
                    albumId != null ->
                        AlbumSongsPane(library, albumId, onBack = { selectedAlbumId = null })
                    artistId != null ->
                        ArtistAlbumsPane(library, artistId, onOpenAlbum = { selectedAlbumId = it })
                    else -> ArtistDetailPlaceholder()
                }
            }
        }
    }
}

/** Empty right pane: a dark backdrop with the app icon, shown until an artist is picked. */
@Composable
private fun ArtistDetailPlaceholder() {
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFF0F0F14)),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.mipmap.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.size(220.dp),
        )
    }
}

/**
 * Right pane: a selected album's songs, with a back button and a compact album
 * header (small art on the left; title + play/shuffle actions on the right).
 */
@Composable
private fun AlbumSongsPane(
    library: LibraryViewModel,
    albumId: Long,
    onBack: () -> Unit,
) {
    val playback = LocalPlayback.current
    val album = remember(albumId) { library.album(albumId) }
    val songs = remember(albumId) { library.songsForAlbum(albumId) }
    var playMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to albums")
            }
            Artwork(album?.artworkUri, Modifier.size(72.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    album?.title ?: "",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull("${songs.size} songs", album?.year?.takeIf { it > 0 }?.toString())
                        .joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box {
                        FilledTonalButton(onClick = { playMenu = true }) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  Play")
                        }
                        DropdownMenu(expanded = playMenu, onDismissRequest = { playMenu = false }) {
                            DropdownMenuItem(
                                text = { Text("Play All") },
                                onClick = { playMenu = false; playback.playSongs(songs, 0) },
                            )
                            DropdownMenuItem(
                                text = { Text("Play All Next") },
                                onClick = { playMenu = false; playback.playNext(songs) },
                            )
                            DropdownMenuItem(
                                text = { Text("Add All to Queue") },
                                onClick = { playMenu = false; playback.addToQueue(songs) },
                            )
                        }
                    }
                    OutlinedButton(onClick = { playback.shufflePlay(songs) }) {
                        Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  Shuffle")
                    }
                }
            }
        }
        SongList(songs = songs, library = library, modifier = Modifier.weight(1f).fillMaxWidth())
    }
}

/** Right pane: the selected artist's albums (tap opens the album; long-press enqueues). */
@Composable
private fun ArtistAlbumsPane(
    library: LibraryViewModel,
    artistId: Long,
    onOpenAlbum: (Long) -> Unit,
) {
    val playback = LocalPlayback.current
    val albums = remember(artistId) { library.albumsForArtist(artistId) }
    val songs = remember(artistId) { library.songsForArtist(artistId) }
    val name = remember(artistId) { library.artist(artistId)?.name ?: "" }
    var playMenu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                name,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box {
                FilledTonalButton(onClick = { playMenu = true }) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  Play")
                }
                DropdownMenu(expanded = playMenu, onDismissRequest = { playMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Play All") },
                        onClick = { playMenu = false; playback.playSongs(songs, 0) },
                    )
                    DropdownMenuItem(
                        text = { Text("Play All Next") },
                        onClick = { playMenu = false; playback.playNext(songs) },
                    )
                    DropdownMenuItem(
                        text = { Text("Add All to Queue") },
                        onClick = { playMenu = false; playback.addToQueue(songs) },
                    )
                }
            }
            OutlinedButton(onClick = { playback.shufflePlay(songs) }) {
                Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  Shuffle")
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 150.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, bottom = 4.dp),
        ) {
            items(albums, key = { it.id }) { album ->
                var menuOpen by remember { mutableStateOf(false) }
                Box {
                    MediaGridCard(
                        artworkUri = album.artworkUri,
                        title = album.title,
                        subtitle = album.year.takeIf { it > 0 }?.toString() ?: "",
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
    }
}

@Composable
fun GenresScreen(
    library: LibraryViewModel,
    onOpenGenre: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val genres by library.genres.collectAsStateWithLifecycle()
    Column(modifier.fillMaxSize()) {
        BrowseHeader(
            countText = "${genres.size} genres",
            onShuffleAll = { library.shuffleAllGenres() },
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(genres, key = { it.id }) { genre ->
                MediaRow(
                    artworkUri = genre.artworkUri,
                    title = genre.name,
                    subtitle = "${genre.songCount} songs",
                    onClick = { onOpenGenre(genre.id) },
                )
            }
        }
    }
}

@Composable
fun PlaylistsScreen(
    library: LibraryViewModel,
    onOpenSmart: (SmartPlaylist) -> Unit,
    onOpenPlaylist: (key: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playlists by library.playlists.collectAsStateWithLifecycle()
    val fileState by library.libraryPlaylistState.collectAsStateWithLifecycle()
    val settings by library.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // Coming back from a sync app (or the desktop pushing a change) shows up without a rescan.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { library.refreshLibraryPlaylists() }

    // Re-picking the same folder is how an existing (read-only) grant is upgraded to read/write.
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) resolveFolderSelection(context, uri)?.let { library.setMusicFolder(it) }
    }

    val fromFolder = playlists.filter { it.source == PlaylistSource.LIBRARY }
    val onPhone = playlists.filter { it.source == PlaylistSource.PHONE }
    val folderName = settings.musicFolderName ?: "music folder"

    Column(modifier.fillMaxSize()) {
        BrowseHeader(
            countText = "${playlists.size} playlists",
            onShuffleAll = { library.shuffleAllPlaylists() },
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
        if (fileState.available) {
            item {
                SectionTitle("Library playlists", top = 12)
                Text(
                    "Files in $folderName/${PlaylistM3u.FOLDER_NAME}, shared with AltraPlayer on desktop",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            if (!fileState.writable) {
                item {
                    Notice(
                        "Read-only. Allow Altra Player to edit the music folder (pick the same folder " +
                            "again) and changes here will be saved to the playlist files.",
                        action = "Allow editing" to {
                            folderPicker.launch(settings.musicFolderUri?.let(Uri::parse))
                        },
                    )
                }
            }
            if (fileState.entriesOutsideFolder) {
                item {
                    Notice(
                        "Some songs in these playlists are outside \"$folderName\", so they show as " +
                            "missing. Choose the library's top folder (the one that holds " +
                            "${PlaylistM3u.FOLDER_NAME}) to include them.",
                    )
                }
            }
            if (fromFolder.isEmpty()) {
                item { EmptyNote("No playlist files yet. New playlists are saved here.") }
            }
            items(fromFolder, key = { it.key }) { pl ->
                MediaRow(
                    artworkUri = pl.artworkUri,
                    title = pl.name,
                    subtitle = playlistSubtitle(pl),
                    onClick = { onOpenPlaylist(pl.key) },
                )
            }
        }

        if (onPhone.isNotEmpty() || !fileState.available) {
            item {
                SectionTitle(if (fileState.available) "On this phone" else "Your playlists", top = if (fileState.available) 16 else 12)
            }
        }
        if (onPhone.isNotEmpty() && fileState.available && fileState.writable && !settings.phonePlaylistExportDismissed) {
            item {
                Notice(
                    "These playlists are only on this phone. Save them to $folderName/" +
                        "${PlaylistM3u.FOLDER_NAME} so they sync with desktop?",
                    action = "Save to folder" to { library.exportPhonePlaylists() },
                    secondary = "Not now" to { library.dismissPhonePlaylistExport() },
                )
            }
        }
        if (onPhone.isEmpty() && !fileState.available) {
            item {
                EmptyNote(
                    if (settings.hasMusicFolder) "No playlists yet."
                    else "No playlists yet. Choose a music folder in Settings to see its Playlists folder.",
                )
            }
        }
        items(onPhone, key = { it.key }) { pl ->
            MediaRow(
                artworkUri = pl.artworkUri,
                title = pl.name,
                subtitle = playlistSubtitle(pl),
                onClick = { onOpenPlaylist(pl.key) },
            )
        }

        item {
            SectionTitle("Auto playlists", top = 16)
        }
        items(SmartPlaylist.entries, key = { "smart_${it.key}" }) { smart ->
            MediaRow(
                artworkUri = null,
                title = smart.title,
                subtitle = "Auto",
                onClick = { onOpenSmart(smart) },
            )
        }
        }
    }
}

private fun playlistSubtitle(pl: Playlist): String = buildString {
    append("${pl.songCount} songs")
    if (pl.missingCount > 0) append(" • ${pl.missingCount} missing")
}

@Composable
private fun SectionTitle(text: String, top: Int) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(start = 16.dp, top = top.dp, bottom = 4.dp),
    )
}

@Composable
private fun EmptyNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}

/** An inline explanation card with up to two actions. */
@Composable
private fun Notice(
    text: String,
    action: Pair<String, () -> Unit>? = null,
    secondary: Pair<String, () -> Unit>? = null,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = if (action == null) 12.dp else 4.dp)) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(end = 8.dp),
            )
            if (action != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (secondary != null) TextButton(onClick = secondary.second) { Text(secondary.first) }
                    TextButton(onClick = action.second) { Text(action.first) }
                }
            }
        }
    }
}

/** Long-press context menu for a collection (artist/album): enqueue actions. */
@Composable
internal fun EnqueueMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text("Play Next") },
            onClick = { onDismiss(); onPlayNext() },
        )
        DropdownMenuItem(
            text = { Text("Add to Queue") },
            onClick = { onDismiss(); onAddToQueue() },
        )
    }
}
