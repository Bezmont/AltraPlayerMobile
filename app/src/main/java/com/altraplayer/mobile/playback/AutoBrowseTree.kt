package com.altraplayer.mobile.playback

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.altraplayer.mobile.appContainer
import com.altraplayer.mobile.data.LibrarySnapshot
import com.altraplayer.mobile.data.model.Song
import com.altraplayer.mobile.data.nameKey
import com.altraplayer.mobile.data.radio.RadioService
import com.altraplayer.mobile.data.radio.RadioStation
import com.altraplayer.mobile.data.sortKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The library as Android Auto (or any media browser) sees it: four tabs —
 * Playlists, Artists, Albums, Radio — and the queue to build when an item is played.
 *
 * Browse ids are not player media ids. A song in a list is `play|<listId>|<index>`
 * so playing it queues the whole list from that point; `shuffle|<listId>` shuffles a
 * list; [RESUME] rebuilds the saved queue. [resolve] turns any of them into the real
 * items (song id / `radio:` media ids) the player and the rest of the app expect.
 */
class AutoBrowseTree(private val context: Context) {

    private val container get() = context.appContainer
    private val scanLock = Mutex()
    private var syncedPlaylists = false

    /** What playing a browse id should do to the player. */
    class Resolved(
        val items: List<MediaItem>,
        val startIndex: Int,
        val startPositionMs: Long = 0L,
        /** Non-null: set shuffle to this before playing. */
        val shuffle: Boolean? = null,
        val isRadio: Boolean = false,
    )

    fun root(): MediaItem = folder(ROOT, "Altra Player")

    /** Root offered for "recent" (resume suggestions): just the last queue. */
    fun recentRoot(): MediaItem = folder(RECENT_ROOT, "Recent")

    suspend fun children(parentId: String): List<MediaItem>? = when {
        parentId == ROOT -> listOf(
            folder(PLAYLISTS, "Playlists"),
            folder(ARTISTS, "Artists"),
            folder(ALBUMS, "Albums"),
            folder(RADIO, "Radio"),
        )
        parentId == RECENT_ROOT -> recentChildren()
        parentId == PLAYLISTS -> playlistsChildren()
        parentId == ARTISTS -> library().artists
            .sortedBy { it.name.sortKey().lowercase() }
            .map {
                folder(
                    "artist:${it.id}", it.name,
                    subtitle = "${it.albumCount} albums",
                    art = it.sampleAlbumId?.let(::albumArtShareUri),
                    type = MediaMetadata.MEDIA_TYPE_ARTIST,
                )
            }
        parentId == ALBUMS -> library().albums
            .sortedBy { it.title.sortKey().lowercase() }
            .map(::albumFolder)
        parentId == RADIO -> radioChildren()
        parentId.startsWith("radiosvc:") -> stations(RadioService.fromId(parentId.removePrefix("radiosvc:")))
            .map(::stationItem)
        parentId.startsWith("artist:") -> {
            val id = parentId.removePrefix("artist:").toLongOrNull()
            val albums = library().albums.filter { it.artist.nameKey().hashCode().toLong() == id }
                .sortedWith(compareByDescending<com.altraplayer.mobile.data.model.Album> { it.year }.thenBy { it.title })
            listOf(shuffleItem(parentId)) + albums.map(::albumFolder)
        }
        else -> songsFor(parentId)?.let { songs ->
            listOf(shuffleItem(parentId)) + songs.mapIndexed { i, s -> songItem(parentId, i, s) }
        }
    }

    /** One browse item by id, for controllers that look items up directly. */
    suspend fun item(id: String): MediaItem? = when {
        id == ROOT -> root()
        id.startsWith("play|") -> {
            val (list, index) = parsePlay(id) ?: return null
            songsFor(list)?.getOrNull(index)?.let { songItem(list, index, it) }
        }
        id.startsWith(RADIO_ID_PREFIX) -> findStation(id)?.let(::stationItem)
        else -> id.toLongOrNull()?.let { songId -> library().songs.firstOrNull { it.id == songId } }
            ?.toMediaItem()
    }

    /**
     * What to play for a controller's request naming [id], or null when [id] isn't one of
     * ours (then the request is left to the default handling).
     */
    suspend fun resolve(id: String): Resolved? = when {
        id.startsWith("play|") -> parsePlay(id)?.let { (list, index) ->
            songsFor(list)?.takeIf { it.isNotEmpty() }?.let { songs ->
                Resolved(songs.map { it.toMediaItem() }, index.coerceIn(0, songs.lastIndex))
            }
        }
        id.startsWith("shuffle|") -> {
            val list = id.removePrefix("shuffle|")
            val songs = if (list.startsWith("artist:")) artistSongs(list) else songsFor(list)
            songs?.takeIf { it.isNotEmpty() }?.let {
                Resolved(it.map { s -> s.toMediaItem() }, it.indices.random(), shuffle = true)
            }
        }
        id.startsWith(RADIO_ID_PREFIX) -> findStation(id)?.let { station ->
            val url = station.streamUrl ?: container.radioRepository.resolveStream(station)
            if (url == null) {
                null
            } else {
                container.settingsRepository.setLastRadioStation(station.serviceId, station.id)
                Resolved(listOf(radioMediaItem(station, url)), 0, shuffle = false, isRadio = true)
            }
        }
        else -> id.toLongOrNull()?.let { songId ->
            library().songs.firstOrNull { it.id == songId }?.let { Resolved(listOf(it.toMediaItem()), 0) }
        }
    }

    /** A single song for a controller's add-to-queue request, or null if [id] isn't one. */
    suspend fun songItemFor(id: String): MediaItem? = when {
        id.startsWith("play|") -> parsePlay(id)?.let { (list, i) -> songsFor(list)?.getOrNull(i)?.toMediaItem() }
        else -> id.toLongOrNull()?.let { songId -> library().songs.firstOrNull { it.id == songId }?.toMediaItem() }
    }

    // --- Library ---

    /** The latest scan (shared with the UI through the repository), scanning once if none ran yet. */
    private suspend fun library(): LibrarySnapshot {
        container.musicRepository.lastSnapshot?.let { return it }
        return scanLock.withLock {
            container.musicRepository.lastSnapshot ?: run {
                val s = container.settingsRepository.settings.first()
                container.musicRepository.scan(
                    ignoreShortTracks = s.ignoreShortTracks,
                    relativePath = s.musicFolderRelativePath,
                    absolutePath = s.musicFolderAbsolutePath,
                )
            }
        }
    }

    /** Library playlists are only loaded by the UI's scan; load them here if it hasn't run. */
    private suspend fun ensurePlaylistsLoaded(songs: List<Song>) {
        val store = container.libraryPlaylists
        if (syncedPlaylists || store.state.value.playlists.isNotEmpty()) return
        syncedPlaylists = true
        val s = container.settingsRepository.settings.first()
        try {
            store.sync(s.musicFolderUri, s.musicFolderAbsolutePath, songs)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "playlist sync for Auto failed: ${e.message}")
        }
    }

    private suspend fun songsFor(listId: String): List<Song>? {
        val lib = library()
        val byId by lazy { lib.songs.associateBy { it.id } }
        val repo = container.musicRepository
        return when {
            listId == FAVORITES -> repo.favoriteIds.first().mapNotNull(byId::get)
            listId == RECENTLY_PLAYED -> repo.recentlyPlayedIds.first().mapNotNull(byId::get)
            listId == MOST_PLAYED -> repo.mostPlayedIds.first().mapNotNull(byId::get)
            listId == RECENTLY_ADDED -> lib.songs.sortedByDescending { it.dateAddedSec }.take(RECENTLY_ADDED_COUNT)
            listId == QUEUE -> repo.loadQueue().mapNotNull(byId::get)
            listId.startsWith("album:") -> {
                val id = listId.removePrefix("album:").toLongOrNull()
                lib.songs.filter { it.albumId == id }.sortedBy { it.trackNumber }
            }
            listId.startsWith("file:") -> {
                ensurePlaylistsLoaded(lib.songs)
                val id = listId.removePrefix("file:").toLongOrNull()
                container.libraryPlaylists.state.value.playlists.firstOrNull { it.id == id }
                    ?.entries?.mapNotNull { e -> e.songId?.let(byId::get) }
            }
            listId.startsWith("user:") -> listId.removePrefix("user:").toLongOrNull()
                ?.let { repo.playlistSongIds(it).first().mapNotNull(byId::get) }
            else -> null
        }
    }

    private suspend fun artistSongs(listId: String): List<Song> {
        val id = listId.removePrefix("artist:").toLongOrNull()
        return library().songs.filter { it.artist.nameKey().hashCode().toLong() == id }
    }

    private suspend fun playlistsChildren(): List<MediaItem> {
        val lib = library()
        ensurePlaylistsLoaded(lib.songs)
        val smart = listOf(
            folder(FAVORITES, "Favorites"),
            folder(RECENTLY_PLAYED, "Recently Played"),
            folder(MOST_PLAYED, "Most Played"),
            folder(RECENTLY_ADDED, "Recently Added"),
        )
        val files = container.libraryPlaylists.state.value.playlists
            .sortedBy { it.name.lowercase() }
            .map { p -> folder("file:${p.id}", p.name, type = MediaMetadata.MEDIA_TYPE_PLAYLIST) }
        val phone = container.musicRepository.playlists.first()
            .sortedBy { it.name.lowercase() }
            .map { p -> folder("user:${p.id}", p.name, type = MediaMetadata.MEDIA_TYPE_PLAYLIST) }
        return smart + files + phone
    }

    /** The saved queue's current song, which [RESUME] puts back exactly as it was left. */
    private suspend fun recentChildren(): List<MediaItem> {
        val ids = container.musicRepository.loadQueue()
        if (ids.isEmpty()) return emptyList()
        val index = container.settingsRepository.loadPlaybackState()?.index ?: 0
        val song = ids.getOrNull(index)?.let { id -> library().songs.firstOrNull { it.id == id } }
            ?: return emptyList()
        return listOf(playable(RESUME, song.title, song.artist, albumArtShareUri(song.albumId)))
    }

    // --- Radio ---

    private suspend fun radioChildren(): List<MediaItem> {
        val favorites = container.settingsRepository.radioFavorites.first()
        val favoriteStations = favorites
            .mapNotNull { it.split(":", limit = 2).takeIf { p -> p.size == 2 } }
            .groupBy({ it[0] }, { it[1] })
            .flatMap { (serviceId, ids) -> stations(RadioService.fromId(serviceId)).filter { it.id in ids } }
            .sortedBy { it.title.lowercase() }
        val services = RadioService.entries.flatMap { svc ->
            if (svc.singleStation) {
                stations(svc).map(::stationItem)
            } else {
                listOf(folder("radiosvc:${svc.id}", svc.displayName))
            }
        }
        return favoriteStations.map(::stationItem) + services
    }

    private suspend fun stations(service: RadioService): List<RadioStation> = try {
        container.radioRepository.stations(service)
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        Log.w(TAG, "stations for ${service.id} failed: ${e.message}")
        emptyList()
    }

    private suspend fun findStation(mediaId: String): RadioStation? {
        val parts = mediaId.removePrefix(RADIO_ID_PREFIX).split(":", limit = 2)
        if (parts.size != 2) return null
        return stations(RadioService.fromId(parts[0])).firstOrNull { it.id == parts[1] }
    }

    private fun stationItem(station: RadioStation): MediaItem = MediaItem.Builder()
        .setMediaId(radioMediaId(station))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(station.title)
                .setArtist(RadioService.fromId(station.serviceId).displayName)
                .setArtworkUri(station.imageUrl?.let(Uri::parse))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                .build(),
        )
        .build()

    // --- Item builders ---

    private fun albumFolder(album: com.altraplayer.mobile.data.model.Album): MediaItem = folder(
        "album:${album.id}", album.title,
        subtitle = album.artist,
        art = albumArtShareUri(album.id),
        type = MediaMetadata.MEDIA_TYPE_ALBUM,
    )

    private fun songItem(listId: String, index: Int, song: Song): MediaItem =
        playable("play|$listId|$index", song.title, song.artist, albumArtShareUri(song.albumId))

    private fun shuffleItem(listId: String): MediaItem = playable("shuffle|$listId", "Shuffle", null, null)

    private fun playable(id: String, title: String, subtitle: String?, art: Uri?): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(subtitle)
                .setArtworkUri(art)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .build(),
        )
        .build()

    private fun folder(
        id: String,
        title: String,
        subtitle: String? = null,
        art: Uri? = null,
        type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
    ): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setArtist(subtitle)
                .setArtworkUri(art)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(type)
                .build(),
        )
        .build()

    private fun parsePlay(id: String): Pair<String, Int>? {
        val body = id.removePrefix("play|")
        val cut = body.lastIndexOf('|')
        if (cut <= 0) return null
        val index = body.substring(cut + 1).toIntOrNull() ?: return null
        return body.substring(0, cut) to index
    }

    companion object {
        private const val TAG = "AutoBrowseTree"
        const val ROOT = "root"
        const val RECENT_ROOT = "recent"
        /** Rebuild the saved queue, as playback resumption does. */
        const val RESUME = "resume"
        private const val PLAYLISTS = "playlists"
        private const val ARTISTS = "artists"
        private const val ALBUMS = "albums"
        private const val RADIO = "radio"
        private const val FAVORITES = "smart:favorites"
        private const val RECENTLY_PLAYED = "smart:recent"
        private const val MOST_PLAYED = "smart:most"
        private const val RECENTLY_ADDED = "smart:added"
        private const val QUEUE = "queue"
        private const val RECENTLY_ADDED_COUNT = 100
    }
}
