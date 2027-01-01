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
import com.altraplayer.mobile.data.model.PlaylistSource
import com.altraplayer.mobile.data.playlist.LibraryPlaylist
import com.altraplayer.mobile.data.playlist.LibraryPlaylistsState
import com.altraplayer.mobile.data.playlist.PlaylistEntry
import android.widget.Toast
import kotlinx.coroutines.flow.Flow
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
    NEVER_PLAYED("never_played", "Never Played"),
    PLAYED_UNDER_5("played_under_5", "Played < 5 Times"),
    PLAYED_UNDER_20("played_under_20", "Played < 20 Times"),
}

/** A library (file) playlist as its detail screen shows it. */
data class LibraryPlaylistView(
    val playlist: LibraryPlaylist,
    /** The playable entries, in file order. */
    val songs: List<Song>,
    /** For each of [songs], its position among the file's entries (for "Remove"). */
    val songPositions: List<Int>,
    /** Entries whose file isn't in the library, with their positions (§4.3). */
    val missing: List<Pair<Int, PlaylistEntry>>,
    val editable: Boolean,
)

/**
 * Owns the in-memory music library and merges it with the Room-backed user
 * data (favorites, play stats, playlists). Hoisted once at the app root and
 * shared by every screen.
 */
class LibraryViewModel(app: Application) : AndroidViewModel(app) {

    private val container = app.appContainer
    private val repo = container.musicRepository
    private val settingsRepo = container.settingsRepository
    private val libraryPlaylists = container.libraryPlaylists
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

    /**
     * Songs played fewer than [limit] times (0 = never), in title order. Counts come from the
     * same Room table as Most Played, so a song played on another device doesn't count.
     */
    private fun playedFewerThan(limit: Int): StateFlow<List<Song>> =
        combine(snapshot, repo.playCounts) { snap, counts ->
            snap.songs.filter { (counts[it.id] ?: 0) < limit }.sortedBy { it.title.sortKey().lowercase() }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val neverPlayed: StateFlow<List<Song>> = playedFewerThan(1)
    val playedUnder5: StateFlow<List<Song>> = playedFewerThan(5)
    val playedUnder20: StateFlow<List<Song>> = playedFewerThan(20)

    /** The live song list behind an auto playlist. */
    fun smartSongs(smart: SmartPlaylist): StateFlow<List<Song>> = when (smart) {
        SmartPlaylist.FAVORITES -> favorites
        SmartPlaylist.RECENTLY_ADDED -> recentlyAdded
        SmartPlaylist.RECENTLY_PLAYED -> recentlyPlayed
        SmartPlaylist.MOST_PLAYED -> mostPlayed
        SmartPlaylist.NEVER_PLAYED -> neverPlayed
        SmartPlaylist.PLAYED_UNDER_5 -> playedUnder5
        SmartPlaylist.PLAYED_UNDER_20 -> playedUnder20
    }

    /** Library-folder playlist files (shared with desktop) plus their folder's access state. */
    val libraryPlaylistState: StateFlow<LibraryPlaylistsState> = libraryPlaylists.state

    /** Room-only playlists: made before library playlists existed, or while the folder was read-only. */
    private val phonePlaylists: Flow<List<Playlist>> =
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
                    source = PlaylistSource.PHONE,
                )
            }
        }

    val playlists: StateFlow<List<Playlist>> =
        combine(libraryPlaylists.state, phonePlaylists, songsById) { state, phone, map ->
            val library = state.playlists.map { pl ->
                Playlist(
                    id = pl.id,
                    name = pl.name,
                    createdAt = pl.lastModified,
                    songCount = pl.entries.size - pl.missingCount,
                    sampleAlbumId = pl.entries.firstNotNullOfOrNull { e -> e.songId?.let { map[it]?.albumId } },
                    source = PlaylistSource.LIBRARY,
                    missingCount = pl.missingCount,
                    editable = state.writable,
                )
            }
            (library + phone).sortedBy { it.name.sortKey().lowercase() }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val permissionGranted = MutableStateFlow(false)

    init {
        // Rescan whenever permission is available and the folder/scan settings
        // change. collectLatest cancels an in-flight scan if settings change again.
        viewModelScope.launch {
            combine(
                permissionGranted,
                settingsRepo.settings.map { it.scanConfig() }.distinctUntilChanged(),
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
        /** Part of the key so re-picking the same folder (to grant write access) re-syncs playlists. */
        val folderUri: String?,
    )

    private fun AppSettings.scanConfig() =
        ScanConfig(musicFolderRelativePath, musicFolderAbsolutePath, ignoreShortTracks, musicFolderUri)

    /** Called once the audio permission is granted. */
    fun start() {
        permissionGranted.value = true
        playback.connect()
    }

    /** Manual re-scan (e.g. the Settings "Rescan" button). */
    fun refresh() {
        val s = settings.value
        viewModelScope.launch { doScan(s.scanConfig()) }
    }

    private suspend fun doScan(config: ScanConfig) {
        _isLoading.value = true
        val snap = repo.scan(config.ignoreShortTracks, config.relativePath, config.absolutePath)
        snapshot.value = snap
        _isLoading.value = false
        // Rebuild any queue the user left behind on last run.
        playback.restoreQueueIfEmpty(snap.songs.associateBy { it.id })
        // Re-read <folder>/Playlists against the new scan (imports, deletions, edits from desktop).
        libraryPlaylists.sync(config.folderUri, config.absolutePath, snap.songs)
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

    fun smartPlaylistSongs(smart: SmartPlaylist): List<Song> = smartSongs(smart).value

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
        val map = songsById.value
        val phone = repo.playlists.first()
        val membersByPlaylist = repo.playlistMembers.first().groupBy { it.playlistId }
        val named: List<Pair<String, List<Song>>> =
            libraryPlaylists.state.value.playlists.map { pl ->
                pl.name to pl.entries.mapNotNull { e -> e.songId?.let { map[it] } }
            } + phone.map { pl ->
                pl.name to membersByPlaylist[pl.id].orEmpty().sortedBy { it.position }.mapNotNull { map[it.songId] }
            }
        playback.shufflePlay(named.sortedBy { it.first.sortKey().lowercase() }.flatMap { it.second })
    }

    fun toggleFavorite(songId: Long) = viewModelScope.launch { repo.toggleFavorite(songId) }

    /**
     * New playlists go to the library folder as `.m3u8` files when it's writable, so they sync
     * to desktop; otherwise (or if the write fails) they're kept on the phone in Room.
     */
    fun createPlaylist(name: String, songIds: List<Long> = emptyList()) = viewModelScope.launch {
        val state = libraryPlaylists.state.value
        if (state.available && state.writable) {
            val map = songsById.value
            val result = libraryPlaylists.create(name, songIds.mapNotNull { map[it] })
            if (result.isSuccess) return@launch
            toast("Couldn't save to the library folder, so it's kept on this phone")
        }
        repo.createPlaylist(name, songIds)
    }

    fun addToPlaylist(playlist: Playlist, songIds: List<Long>) = viewModelScope.launch {
        when (playlist.source) {
            PlaylistSource.PHONE -> repo.addToPlaylist(playlist.id, songIds)
            PlaylistSource.LIBRARY -> {
                val map = songsById.value
                libraryPlaylists.add(playlist.id, songIds.mapNotNull { map[it] })
                    .onFailure { toast("Couldn't update \"${playlist.name}\"") }
            }
        }
    }

    /** Remove one song from a phone (Room) playlist. */
    fun removeFromPlaylist(playlistId: Long, songId: Long) =
        viewModelScope.launch { repo.removeFromPlaylist(playlistId, songId) }

    /** Remove the entry at [position] of a library playlist (a duplicate elsewhere stays). */
    fun removeFromLibraryPlaylist(id: Long, position: Int, entry: PlaylistEntry) = viewModelScope.launch {
        libraryPlaylists.removeAt(id, position, entry.item.location)
            .onFailure { toast("Couldn't update the playlist file") }
    }

    fun removeMissingFromLibraryPlaylist(id: Long) = viewModelScope.launch {
        libraryPlaylists.removeMissing(id).onFailure { toast("Couldn't update the playlist file") }
    }

    /** [key] is a [Playlist.key]: "user:<id>" or "file:<id>". */
    fun renamePlaylist(key: String, name: String) = viewModelScope.launch {
        val (source, id) = parseKey(key) ?: return@launch
        when (source) {
            PlaylistSource.PHONE -> repo.renamePlaylist(id, name)
            PlaylistSource.LIBRARY -> libraryPlaylists.rename(id, name)
                .onFailure { toast("Couldn't rename the playlist file") }
        }
    }

    fun deletePlaylist(key: String) = viewModelScope.launch {
        val (source, id) = parseKey(key) ?: return@launch
        when (source) {
            PlaylistSource.PHONE -> repo.deletePlaylist(id)
            PlaylistSource.LIBRARY -> libraryPlaylists.delete(id)
                .onFailure { toast("Couldn't delete the playlist file") }
        }
    }

    /** Re-read the Playlists folder for changes synced from desktop (cheap when nothing changed). */
    fun refreshLibraryPlaylists() = viewModelScope.launch { libraryPlaylists.refresh() }

    /**
     * The one-time move of Room-only playlists into the library folder as `.m3u8` files
     * (PLAYLIST_SPEC §9.2). Each is removed from Room only once its file is written.
     */
    fun exportPhonePlaylists() = viewModelScope.launch {
        val map = songsById.value
        val members = repo.playlistMembers.first().groupBy { it.playlistId }
        var moved = 0
        var failed = 0
        for (pl in repo.playlists.first()) {
            val songs = members[pl.id].orEmpty().sortedBy { it.position }.mapNotNull { map[it.songId] }
            if (libraryPlaylists.create(pl.name, songs).isSuccess) {
                repo.deletePlaylist(pl.id)
                moved++
            } else {
                failed++
            }
        }
        toast(
            if (failed == 0) "Saved $moved playlist${if (moved == 1) "" else "s"} to the library folder"
            else "Saved $moved, couldn't save $failed (those stay on this phone)",
        )
    }

    fun dismissPhonePlaylistExport() = viewModelScope.launch { settingsRepo.setPhonePlaylistExportDismissed() }

    /** Reactive ordered song ids of a phone playlist (updates on add/remove). */
    fun playlistSongIdsFlow(playlistId: Long) = repo.playlistSongIds(playlistId)

    /** Reactive contents of a library playlist; null once it's gone (deleted here or on desktop). */
    fun libraryPlaylistFlow(id: Long): Flow<LibraryPlaylistView?> =
        combine(libraryPlaylists.state, songsById) { state, map ->
            val pl = state.playlists.firstOrNull { it.id == id } ?: return@combine null
            val songs = ArrayList<Song>()
            val positions = ArrayList<Int>()
            val missing = ArrayList<Pair<Int, PlaylistEntry>>()
            pl.entries.forEachIndexed { i, e ->
                val song = e.songId?.let { map[it] }
                if (song != null) {
                    songs += song
                    positions += i
                } else {
                    missing += i to e
                }
            }
            LibraryPlaylistView(pl, songs, positions, missing, state.writable)
        }

    fun playlistName(playlistId: Long): String? =
        playlists.value.firstOrNull { it.source == PlaylistSource.PHONE && it.id == playlistId }?.name

    private fun parseKey(key: String): Pair<PlaylistSource, Long>? {
        val id = key.substringAfter(':').toLongOrNull() ?: return null
        return when {
            key.startsWith("file:") -> PlaylistSource.LIBRARY to id
            key.startsWith("user:") -> PlaylistSource.PHONE to id
            else -> null
        }
    }

    private fun toast(message: String) =
        Toast.makeText(getApplication(), message, Toast.LENGTH_SHORT).show()

    // --- Settings passthrough ---

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { settingsRepo.setThemeMode(mode) }
    fun setDynamicColor(enabled: Boolean) = viewModelScope.launch { settingsRepo.setDynamicColor(enabled) }
    fun setGridView(enabled: Boolean) = viewModelScope.launch { settingsRepo.setGridView(enabled) }
    fun setSongSort(sort: SongSort) = viewModelScope.launch { settingsRepo.setSongSort(sort) }
    fun setArtistViewMode(mode: ArtistViewMode) = viewModelScope.launch { settingsRepo.setArtistViewMode(mode) }
    fun setResumeOnHeadset(enabled: Boolean) = viewModelScope.launch { settingsRepo.setResumeOnHeadsetConnect(enabled) }
    fun setQueuePickDisablesShuffle(enabled: Boolean) = viewModelScope.launch { settingsRepo.setQueuePickDisablesShuffle(enabled) }
    fun setQueueReorderDisablesShuffle(enabled: Boolean) = viewModelScope.launch { settingsRepo.setQueueReorderDisablesShuffle(enabled) }
    fun setArtworkZoomEnabled(enabled: Boolean) = viewModelScope.launch { settingsRepo.setArtworkZoomEnabled(enabled) }
    fun setRadioBufferMinutes(minutes: Int) = viewModelScope.launch { settingsRepo.setRadioBufferMinutes(minutes) }
    fun setKeepScreenOnMinutes(minutes: Int) = viewModelScope.launch { settingsRepo.setKeepScreenOnMinutes(minutes) }
    fun setKeepScreenOnOnlyPlaying(enabled: Boolean) = viewModelScope.launch { settingsRepo.setKeepScreenOnOnlyPlaying(enabled) }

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
