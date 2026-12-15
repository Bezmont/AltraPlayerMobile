package com.altraplayer.mobile.data.model

import android.content.ContentUris
import android.net.Uri

/** Base MediaStore album-art content location; per-album ids are appended. */
private val ALBUM_ART_BASE: Uri = Uri.parse("content://media/external/audio/albumart")

fun albumArtUri(albumId: Long): Uri = ContentUris.withAppendedId(ALBUM_ART_BASE, albumId)

/** A single audio track discovered on the device. */
data class Song(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val artistId: Long,
    val album: String,
    val albumId: Long,
    val genre: String?,
    val durationMs: Long,
    val trackNumber: Int,
    val year: Int,
    val dateAddedSec: Long,
    val mimeType: String,
    /**
     * Absolute file path ("/storage/emulated/0/Music/A/x.flac"), used to match library
     * playlist path lines. Null if MediaStore didn't report one.
     */
    val path: String? = null,
) {
    val artworkUri: Uri get() = albumArtUri(albumId)
}

data class Album(
    val id: Long,
    val title: String,
    val artist: String,
    val artistId: Long,
    val year: Int,
    val songCount: Int,
) {
    val artworkUri: Uri get() = albumArtUri(id)
}

data class Artist(
    val id: Long,
    val name: String,
    val albumCount: Int,
    val songCount: Int,
    /** Artwork borrowed from one of the artist's albums, if any. */
    val sampleAlbumId: Long?,
) {
    val artworkUri: Uri? get() = sampleAlbumId?.let { albumArtUri(it) }
}

data class Genre(
    val id: Long,
    val name: String,
    val songCount: Int,
    val sampleAlbumId: Long?,
) {
    val artworkUri: Uri? get() = sampleAlbumId?.let { albumArtUri(it) }
}

/** Where a playlist is stored. */
enum class PlaylistSource {
    /** A `.m3u8`/`.m3u` file in the music folder's `Playlists/` — shared with desktop. */
    LIBRARY,
    /** Room only — made before library playlists existed, or while the folder was read-only. */
    PHONE,
}

/** A user playlist with a resolved track count for list display. */
data class Playlist(
    val id: Long,
    val name: String,
    val createdAt: Long,
    val songCount: Int,
    val sampleAlbumId: Long?,
    val source: PlaylistSource = PlaylistSource.PHONE,
    /** Entries whose file isn't in the library (library playlists only). */
    val missingCount: Int = 0,
    /** False for a library playlist while the folder grant is read-only. */
    val editable: Boolean = true,
) {
    /** Route key: "file:<id>" or "user:<id>" — the two id spaces are separate. */
    val key: String
        get() = if (source == PlaylistSource.LIBRARY) "file:$id" else "user:$id"

    val artworkUri: Uri? get() = sampleAlbumId?.let { albumArtUri(it) }
}
