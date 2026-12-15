package com.altraplayer.mobile.data

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import com.altraplayer.mobile.data.model.Album
import com.altraplayer.mobile.data.model.Artist
import com.altraplayer.mobile.data.model.Genre
import com.altraplayer.mobile.data.model.Song
// nameKey/sortKey are top-level functions in this same package.
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Everything the scanner produces in a single pass over the audio library. */
data class LibrarySnapshot(
    val songs: List<Song> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val genres: List<Genre> = emptyList(),
)

/**
 * Reads and indexes the device's audio library via [MediaStore]. Albums,
 * artists, and genres are derived from the song rows so browsing works without
 * a separate database.
 */
class MediaStoreScanner(private val context: Context) {

    /**
     * @param ignoreShortTracks drop tracks under 5 seconds (ringtones, blips).
     * @param relativePath restrict to this MediaStore RELATIVE_PATH prefix (Android 10+).
     * @param absolutePath legacy DATA-column fallback prefix (pre-Android 10).
     *
     * The library is scoped to a single chosen folder — when neither path is
     * provided, nothing is indexed (an empty library).
     */
    suspend fun scan(
        ignoreShortTracks: Boolean = true,
        relativePath: String? = null,
        absolutePath: String? = null,
    ): LibrarySnapshot = withContext(Dispatchers.IO) {
        if (relativePath == null && absolutePath == null) {
            return@withContext LibrarySnapshot()
        }
        val genreBySongId = loadGenreMap()
        val songs = loadSongs(ignoreShortTracks, relativePath, absolutePath, genreBySongId)
        LibrarySnapshot(
            songs = songs,
            albums = deriveAlbums(songs),
            artists = deriveArtists(songs),
            genres = deriveGenres(songs),
        )
    }

    private fun loadSongs(
        ignoreShortTracks: Boolean,
        relativePath: String?,
        absolutePath: String?,
        genreBySongId: Map<Long, String>,
    ): List<Song> {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ARTIST_ID,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.MIME_TYPE,
            @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA,
        )
        val minDuration = if (ignoreShortTracks) 5000 else 0
        val selectionBuilder = StringBuilder(
            "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= $minDuration",
        )
        val args = mutableListOf<String>()
        // Scope the query to the chosen folder (and its subfolders).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && relativePath != null) {
            selectionBuilder.append(" AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?")
            args.add("$relativePath%")
        } else if (absolutePath != null) {
            @Suppress("DEPRECATION")
            selectionBuilder.append(" AND ${MediaStore.Audio.Media.DATA} LIKE ?")
            args.add("$absolutePath/%")
        } else if (relativePath != null) {
            // Pre-Q device but only a relative path is known — match on DATA tail.
            @Suppress("DEPRECATION")
            selectionBuilder.append(" AND ${MediaStore.Audio.Media.DATA} LIKE ?")
            args.add("%/$relativePath%")
        }
        val selection = selectionBuilder.toString()
        val selectionArgs = args.toTypedArray()
        val sortOrder =
            "${MediaStore.Audio.Media.ARTIST} COLLATE NOCASE ASC, " +
                "${MediaStore.Audio.Media.ALBUM} COLLATE NOCASE ASC, " +
                "${MediaStore.Audio.Media.TRACK} ASC"

        val songs = mutableListOf<Song>()
        context.contentResolver.query(collection, projection, selection, selectionArgs, sortOrder)
            ?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val artistIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST_ID)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val trackCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                val yearCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
                val dateAddedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                @Suppress("DEPRECATION")
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val rawTrack = cursor.getInt(trackCol)
                    songs += Song(
                        id = id,
                        uri = ContentUris.withAppendedId(collection, id),
                        title = cursor.getString(titleCol) ?: "Unknown title",
                        artist = cursor.getString(artistCol) ?: "Unknown artist",
                        artistId = cursor.getLong(artistIdCol),
                        album = cursor.getString(albumCol) ?: "Unknown album",
                        albumId = cursor.getLong(albumIdCol),
                        genre = genreBySongId[id],
                        durationMs = cursor.getLong(durationCol),
                        // MediaStore encodes disc*1000 + track; keep just the track.
                        trackNumber = if (rawTrack > 1000) rawTrack % 1000 else rawTrack,
                        year = cursor.getInt(yearCol),
                        dateAddedSec = cursor.getLong(dateAddedCol),
                        mimeType = cursor.getString(mimeCol) ?: "audio/*",
                        // DATA is deprecated for opening files but still reports the real
                        // path on every API level — exactly what playlist matching needs.
                        path = cursor.getString(dataCol)?.takeIf { it.startsWith("/") },
                    )
                }
            }
        return songs
    }

    /** Build a songId -> genreName map by walking every genre's member list. */
    private fun loadGenreMap(): Map<Long, String> {
        val map = HashMap<Long, String>()
        val genresUri = MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI
        context.contentResolver.query(
            genresUri,
            arrayOf(MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME),
            null, null, null,
        )?.use { genreCursor ->
            val gIdCol = genreCursor.getColumnIndexOrThrow(MediaStore.Audio.Genres._ID)
            val gNameCol = genreCursor.getColumnIndexOrThrow(MediaStore.Audio.Genres.NAME)
            while (genreCursor.moveToNext()) {
                val genreId = genreCursor.getLong(gIdCol)
                val genreName = genreCursor.getString(gNameCol) ?: continue
                if (genreName.isBlank()) continue
                val membersUri = MediaStore.Audio.Genres.Members.getContentUri("external", genreId)
                context.contentResolver.query(
                    membersUri,
                    arrayOf(MediaStore.Audio.Genres.Members.AUDIO_ID),
                    null, null, null,
                )?.use { members ->
                    val audioIdCol =
                        members.getColumnIndexOrThrow(MediaStore.Audio.Genres.Members.AUDIO_ID)
                    while (members.moveToNext()) {
                        map[members.getLong(audioIdCol)] = genreName
                    }
                }
            }
        }
        return map
    }

    private fun deriveAlbums(songs: List<Song>): List<Album> =
        songs.groupBy { it.albumId }
            .map { (albumId, group) ->
                val first = group.first()
                Album(
                    id = albumId,
                    title = first.album,
                    artist = first.artist,
                    artistId = first.artistId,
                    year = group.maxOf { it.year },
                    songCount = group.size,
                )
            }
            .sortedBy { it.title.sortKey().lowercase() }

    // Group by normalized name rather than MediaStore's ARTIST_ID: MediaStore can
    // assign several IDs to the same artist, which otherwise shows up as duplicate
    // artists with their albums split between them.
    private fun deriveArtists(songs: List<Song>): List<Artist> =
        songs.groupBy { it.artist.nameKey() }
            .map { (key, group) ->
                Artist(
                    id = key.hashCode().toLong(),
                    name = group.first().artist,
                    albumCount = group.map { it.albumId }.distinct().size,
                    songCount = group.size,
                    sampleAlbumId = group.firstOrNull()?.albumId,
                )
            }
            .sortedBy { it.name.sortKey().lowercase() }

    private fun deriveGenres(songs: List<Song>): List<Genre> =
        songs.mapNotNull { song -> song.genre?.let { it to song } }
            .groupBy({ it.first }, { it.second })
            .map { (name, group) ->
                Genre(
                    id = name.hashCode().toLong(),
                    name = name,
                    songCount = group.size,
                    sampleAlbumId = group.firstOrNull()?.albumId,
                )
            }
            .sortedBy { it.name.lowercase() }
}
