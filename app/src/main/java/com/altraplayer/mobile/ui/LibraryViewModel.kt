package com.altraplayer.mobile.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.altraplayer.mobile.appContainer
import com.altraplayer.mobile.data.AppSettings
import com.altraplayer.mobile.data.ArtistViewMode
import com.altraplayer.mobile.data.LibrarySnapshot
import com.altraplayer.mobile.data.SongSort
import com.altraplayer.mobile.data.ThemeMode
import com.altraplayer.mobile.data.nameKey
import com.altraplayer.mobile.data.sortKey
import com.altraplayer.mobile.data.model.Album
import com.altraplayer.mobile.data.model.Artist
import com.altraplayer.mobile.data.model.Genre
import com.altraplayer.mobile.data.model.Playlist
import com.altraplayer.mobile.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.altraplayer.mobile.data.FolderSelection
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Identifiers for the built-in "smart" playlists. */
enum class SmartPlaylist(val key: String, val title: String) {
    FAVORITES("favorites", "Favorites"),
    RECENTLY_ADDED("recently_added", "Recently Added"),
    RECENTLY_PLAYED("recently_played", "Recently Played"),
    MOST_PLAYED("most_played", "Most Played"),
}

/**
 * Owns the in-memory music library and merges it with the Room-backed user
 * data (favorites, play stats, playlists). Hoisted once at the app root and
 * shared by every screen.
 */
class LibraryViewModel(app: Application) : AndroidViewModel(app) {

    private val container = app.appContainer
    private val repo = container.musicRepository
    private val settingsRepo = container.settingsRepository
    val playback = container.playbackConnection

    private val snapshot = MutableStateFlow(LibrarySnapshot())

    // Starts true so screens show a loading state until the first scan finishes,
    // instead of briefly flashing an "empty library" message on launch.
    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    val settings: StateFlow<AppSettings> =
        settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val songsById: StateFlow<Map<Long, Song>> =
        snapshot.map { snap -> snap.songs.associateBy { it.id } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val songs: StateFlow<List<Song>> =
        combine(snapshot, settings) { snap, s -> sortSongs(snap.songs, s.songSort) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val albums: StateFlow<List<Album>> =
        snapshot.map { it.albums }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val artists: StateFlow<List<Artist>> =
        snapshot.map { it.artists }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val genres: StateFlow<List<Genre>> =
        snapshot.map { it.genres }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val favorites: StateFlow<List<Song>> =
        combine(repo.favoriteIds, songsById) { ids, map -> ids.mapNotNull { map[it] } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val favoriteIdSet: StateFlow<Set<Long>> =
        repo.favoriteIds.map { it.toSet() }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val mostPlayed: StateFlow<List<Song>> =
        combine(repo.mostPlayedIds, songsById) { ids, map -> ids.mapNotNull { map[it] } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val recentlyPlayed: StateFlow<List<Song>> =
        combine(repo.recentlyPlayedIds, songsById) { ids, map -> ids.mapNotNull { map[it] } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val recentlyAdded: StateFlow<List<Song>> =
        snapshot.map { snap -> snap.songs.sortedByDescending { it.dateAddedSec }.take(200) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val playlists: StateFlow<List<Playlist>> =
        combine(repo.playlists, repo.playlistMembers, songsById) { entities, members, map ->
            val byPlaylist = members.groupBy { it.playlistId }
            entities.map { pl ->
                val songIds = byPlaylist[pl.id].orEmpty().sortedBy { it.position }.map { it.songId }
                Playlist(
                    id = pl.id,
                    name = pl.name,
                    createdAt = pl.createdAt,
                    songCount = songIds.size,
                    sampleAlbumId = songIds.firstNotNullOfOrNull { map[it]?.albumId },
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val permissionGranted = MutableStateFlow(false)

    init {
        // Rescan whenever permission is available and the folder/scan settings
        // change. collectLatest cancels an in-flight scan if settings change again.
        viewModelScope.launch {
            combine(
                permissionGranted,
                settingsRepo.settings.map {
                    ScanConfig(it.musicFolderRelativePath, it.musicFolderAbsolutePath, it.ignoreShortTracks)
                }.distinctUntilChanged(),
            ) { granted, config -> granted to config }
                .collectLatest { (granted, config) ->
                    if (granted) doScan(config)
                }
        }
    }

    private data class ScanConfig(
        val relativePath: String?,
        val absolutePath: String?,
        val ignoreShortTracks: Boolean,
    )

    /** Called once the audio permission is granted. */
    fun start() {
        permissionGranted.value = true
        playback.connect()
    }

    /** Manual re-scan (e.g. the Settings "Rescan" button). */
    fun refresh() {
        val s = settings.value
        viewModelScope.launch {
            doScan(ScanConfig(s.musicFolderRelativePath, s.musicFolderAbsolutePath, s.ignoreShortTracks))
        }
    }

    private suspend fun doScan(config: ScanConfig) {
        _isLoading.value = true
        val snap = repo.scan(config.ignoreShortTracks, config.relativePath, config.absolutePath)
        snapshot.value = snap
        _isLoading.value = false
        // Rebuild any queue the user left behind on last run.
        playback.restoreQueueIfEmpty(snap.songs.associateBy { it.id })
    }

    // --- Library slices for detail screens ---

    fun songsForAlbum(albumId: Long): List<Song> =
        snapshot.value.songs.filter { it.albumId == albumId }
            .sortedBy { it.trackNumber }

    fun songsForArtist(artistId: Long): List<Song> =
        snapshot.value.songs.filter { it.artist.nameKey().hashCode().toLong() == artistId }

    fun albumsForArtist(artistId: Long): List<Album> =
        snapshot.value.albums.filter { it.artist.nameKey().hashCode().toLong() == artistId }

    fun songsForGenre(genreId: Long): List<Song> =
        snapshot.value.songs.filter { (it.genre?.hashCode()?.toLong()) == genreId }

    fun album(albumId: Long): Album? = snapshot.value.albums.firstOrNull { it.id == albumId }
    fun artist(artistId: Long): Artist? = snapshot.value.artists.firstOrNull { it.id == artistId }
    fun genre(genreId: Long): Genre? = snapshot.value.genres.firstOrNull { it.id == genreId }

    fun smartPlaylistSongs(smart: SmartPlaylist): List<Song> = when (smart) {
        SmartPlaylist.FAVORITES -> favorites.value
        SmartPlaylist.RECENTLY_ADDED -> recentlyAdded.value
        SmartPlaylist.RECENTLY_PLAYED -> recentlyPlayed.value
        SmartPlaylist.MOST_PLAYED -> mostPlayed.value
    }

    // --- User actions ---

    // --- "Shuffle All" for the browse screens ---
    // Each builds the queue in a defined order, then shufflePlay enables shuffle
    // and starts from a random track.

    fun shuffleAllSongs() = playback.shufflePlay(
        snapshot.value.songs.sortedBy { it.title.sortKey().lowercase() },
    )

    fun shuffleAllArtists() = playback.shufflePlay(
        snapshot.value.songs.sortedWith(
            compareBy(
                { it.artist.sortKey().lowercase() },
                { it.album.sortKey().lowercase() },
                { it.trackNumber },
            ),
        ),
    )

    fun shuffleAllAlbums() = playback.shufflePlay(
        snapshot.value.songs.sortedWith(
            compareBy({ it.album.sortKey().lowercase() }, { it.trackNumber }),
        ),
    )

    fun shuffleAllGenres() = playback.shufflePlay(
        snapshot.value.songs.sortedWith(
            compareBy({ it.genre?.sortKey()?.lowercase() ?: "￿" }, { it.title.sortKey().lowercase() }),
        ),
    )

    fun shuffleAllPlaylists() = viewModelScope.launch {
        val orderedPlaylists = repo.playlists.first().sortedBy { it.name.sortKey().lowercase() }
        val membersByPlaylist = repo.playlistMembers.first().groupBy { it.playlistId }
        val map = songsById.value
        val ordered = orderedPlaylists.flatMap { pl ->
            membersByPlaylist[pl.id].orEmpty().sortedBy { it.position }.mapNotNull { map[it.songId] }
        }
        playback.shufflePlay(ordered)
    }

    fun toggleFavorite(songId: Long) = viewModelScope.launch { repo.toggleFavorite(songId) }

    fun createPlaylist(name: String, songIds: List<Long> = emptyList()) =
        viewModelScope.launch { repo.createPlaylist(name, songIds) }

    fun addToPlaylist(playlistId: Long, songIds: List<Long>) =
        viewModelScope.launch { repo.addToPlaylist(playlistId, songIds) }

    fun removeFromPlaylist(playlistId: Long, songId: Long) =
        viewModelScope.launch { repo.removeFromPlaylist(playlistId, songId) }

    fun renamePlaylist(playlistId: Long, name: String) =
        viewModelScope.launch { repo.renamePlaylist(playlistId, name) }

    fun deletePlaylist(playlistId: Long) =
        viewModelScope.launch { repo.deletePlaylist(playlistId) }

    /** Reactive ordered song ids of a user playlist (updates on add/remove). */
    fun playlistSongIdsFlow(playlistId: Long) = repo.playlistSongIds(playlistId)

    fun playlistName(playlistId: Long): String? =
        playlists.value.firstOrNull { it.id == playlistId }?.name

    // --- Settings passthrough ---

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { settingsRepo.setThemeMode(mode) }
    fun setDynamicColor(enabled: Boolean) = viewModelScope.launch { settingsRepo.setDynamicColor(enabled) }
    fun setGridView(enabled: Boolean) = viewModelScope.launch { settingsRepo.setGridView(enabled) }
    fun setSongSort(sort: SongSort) = viewModelScope.launch { settingsRepo.setSongSort(sort) }
    fun setArtistViewMode(mode: ArtistViewMode) = viewModelScope.launch { settingsRepo.setArtistViewMode(mode) }
    fun setResumeOnHeadset(enabled: Boolean) = viewModelScope.launch { settingsRepo.setResumeOnHeadsetConnect(enabled) }

    fun setRemoteEnabled(enabled: Boolean) = viewModelScope.launch { settingsRepo.setRemoteEnabled(enabled) }
    fun regenerateRemoteToken() = viewModelScope.launch { settingsRepo.regenerateRemoteToken() }
    fun setRemoteToken(token: String) = viewModelScope.launch { settingsRepo.setRemoteToken(token) }

    // Changing these re-triggers the settings-driven scan automatically.
    fun setIgnoreShortTracks(enabled: Boolean) = viewModelScope.launch { settingsRepo.setIgnoreShortTracks(enabled) }
    fun setMusicFolder(selection: FolderSelection) = viewModelScope.launch { settingsRepo.setMusicFolder(selection) }
    fun clearMusicFolder() = viewModelScope.launch { settingsRepo.clearMusicFolder() }

    private fun sortSongs(list: List<Song>, sort: SongSort): List<Song> = when (sort) {
        SongSort.TITLE -> list.sortedBy { it.title.sortKey().lowercase() }
        SongSort.ARTIST -> list.sortedWith(
            compareBy({ it.artist.sortKey().lowercase() }, { it.album.sortKey().lowercase() }, { it.trackNumber }),
        )
        SongSort.ALBUM -> list.sortedWith(compareBy({ it.album.sortKey().lowercase() }, { it.trackNumber }))
        SongSort.RECENTLY_ADDED -> list.sortedByDescending { it.dateAddedSec }
        SongSort.YEAR -> list.sortedByDescending { it.year }
        SongSort.DURATION -> list.sortedBy { it.durationMs }
    }
}
