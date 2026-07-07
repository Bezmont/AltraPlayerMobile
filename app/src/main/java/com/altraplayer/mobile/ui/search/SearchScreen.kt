package com.altraplayer.mobile.ui.search

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.altraplayer.mobile.ui.LibraryViewModel
import com.altraplayer.mobile.ui.components.MediaRow
import com.altraplayer.mobile.ui.components.SongList

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    library: LibraryViewModel,
    onBack: () -> Unit,
    onOpenAlbum: (Long) -> Unit,
    onOpenArtist: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    val q = query.trim().lowercase()

    val songs by library.songs.collectAsStateWithLifecycle()
    val albums by library.albums.collectAsStateWithLifecycle()
    val artists by library.artists.collectAsStateWithLifecycle()

    val songMatches = remember(q, songs) {
        if (q.isEmpty()) emptyList() else songs.filter {
            it.title.lowercase().contains(q) ||
                it.artist.lowercase().contains(q) ||
                it.album.lowercase().contains(q)
        }.take(200)
    }
    val albumMatches = remember(q, albums) {
        if (q.isEmpty()) emptyList() else albums.filter { it.title.lowercase().contains(q) }.take(10)
    }
    val artistMatches = remember(q, artists) {
        if (q.isEmpty()) emptyList() else artists.filter { it.name.lowercase().contains(q) }.take(10)
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Search") },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                placeholder = { Text("Songs, albums, artists") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            )

            SongList(
                songs = songMatches,
                library = library,
                emptyText = if (q.isEmpty()) "Type to search your library." else "No matches.",
                header = {
                    if (artistMatches.isNotEmpty()) {
                        item {
                            Text(
                                "Artists",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(start = 16.dp, top = 8.dp),
                            )
                        }
                        items(artistMatches, key = { "artist_${it.id}" }) { artist ->
                            MediaRow(
                                artworkUri = artist.artworkUri,
                                title = artist.name,
                                subtitle = "${artist.songCount} songs",
                                circular = true,
                                onClick = { onOpenArtist(artist.id) },
                            )
                        }
                    }
                    if (albumMatches.isNotEmpty()) {
                        item {
                            Text(
                                "Albums",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(start = 16.dp, top = 8.dp),
                            )
                        }
                        items(albumMatches, key = { "album_${it.id}" }) { album ->
                            MediaRow(
                                artworkUri = album.artworkUri,
                                title = album.title,
                                subtitle = album.artist,
                                onClick = { onOpenAlbum(album.id) },
                            )
                        }
                    }
                    if (songMatches.isNotEmpty()) {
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
