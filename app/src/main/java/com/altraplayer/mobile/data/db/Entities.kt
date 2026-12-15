package com.altraplayer.mobile.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** A song the user has marked as a favorite. Keyed by MediaStore song id. */
@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val songId: Long,
    val addedAt: Long,
)

/** Aggregate play statistics per song — powers Most Played / Recently Played. */
@Entity(tableName = "play_counts")
data class PlayCountEntity(
    @PrimaryKey val songId: Long,
    val count: Int,
    val lastPlayedAt: Long,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "playlist_songs",
    indices = [Index("playlistId"), Index(value = ["playlistId", "position"])],
)
data class PlaylistSongEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val songId: Long,
    val position: Int,
)

/** Persisted play queue, one row per queued track ordered by [position]. */
@Entity(tableName = "queue_items")
data class QueueItemEntity(
    @PrimaryKey val position: Int,
    val songId: Long,
)

/**
 * The file path last seen for each MediaStore song id. Lets a rescan recognise a song that
 * MediaStore re-indexed under a new id (same path, new id) and move its user data across.
 */
@Entity(tableName = "song_paths")
data class SongPathEntity(
    @PrimaryKey val songId: Long,
    val path: String,
)
