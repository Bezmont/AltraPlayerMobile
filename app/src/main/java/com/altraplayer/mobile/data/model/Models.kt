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

/** A user playlist with a resolved track count for list display. */
data class Playlist(
    val id: Long,
    val name: String,
    val createdAt: Long,
    val songCount: Int,
    val sampleAlbumId: Long?,
) {
    val artworkUri: Uri? get() = sampleAlbumId?.let { albumArtUri(it) }
}
