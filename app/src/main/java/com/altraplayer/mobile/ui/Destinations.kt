package com.altraplayer.mobile.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radio
import androidx.compose.ui.graphics.vector.ImageVector

/** Route strings and argument helpers for the whole app. */
object Routes {
    const val SONGS = "songs"
    const val ALBUMS = "albums"
    const val ARTISTS = "artists"
    const val GENRES = "genres"
    const val PLAYLISTS = "playlists"
    const val RADIO = "radio"

    const val NOW_PLAYING = "now_playing"
    const val QUEUE = "queue"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val EQUALIZER = "equalizer"
    const val LICENSES = "licenses"

    /** Lyrics for a specific song, or (with the default id) whatever is playing. */
    const val LYRICS = "lyrics?songId={songId}"
    const val LYRICS_FOLLOW_PLAYBACK = -1L

    const val ALBUM_DETAIL = "album/{albumId}"
    const val ARTIST_DETAIL = "artist/{artistId}"
    const val GENRE_DETAIL = "genre/{genreId}"
    const val PLAYLIST_DETAIL = "playlist/{key}"

    fun lyrics(songId: Long = LYRICS_FOLLOW_PLAYBACK) = "lyrics?songId=$songId"

    fun album(id: Long) = "album/$id"
    fun artist(id: Long) = "artist/$id"
    fun genre(id: Long) = "genre/$id"
    /** [key] is a `Playlist.key`: "user:<id>" (Room) or "file:<id>" (library folder file). */
    fun playlist(key: String) = "playlist/$key"
    fun smartPlaylist(smart: SmartPlaylist) = "playlist/smart:${smart.key}"
}

/**
 * The five primary bottom-navigation destinations, in navigation order:
 * Artists → Albums → Songs → Genres → Playlists. Artists is the start
 * destination, so repeated Back lands on Artists before exiting.
 */
enum class TopDestination(
    val route: String,
    val label: String,
    val icon: ImageVector,
    /** Grouping in the navigation drawer: false = Local, true = Streaming. */
    val streaming: Boolean = false,
) {
    ARTISTS(Routes.ARTISTS, "Artists", Icons.Filled.Person),
    ALBUMS(Routes.ALBUMS, "Albums", Icons.Filled.Album),
    SONGS(Routes.SONGS, "Songs", Icons.Filled.MusicNote),
    GENRES(Routes.GENRES, "Genres", Icons.Filled.Category),
    PLAYLISTS(Routes.PLAYLISTS, "Playlists", Icons.AutoMirrored.Filled.QueueMusic),
    RADIO(Routes.RADIO, "Radio", Icons.Filled.Radio, streaming = true),
}
