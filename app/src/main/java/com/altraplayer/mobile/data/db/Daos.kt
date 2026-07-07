package com.altraplayer.mobile.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface FavoriteDao {
    @Query("SELECT songId FROM favorites ORDER BY addedAt DESC")
    fun observeFavoriteIds(): Flow<List<Long>>

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE songId = :songId)")
    fun observeIsFavorite(songId: Long): Flow<Boolean>

    @Query("INSERT OR REPLACE INTO favorites(songId, addedAt) VALUES(:songId, :ts)")
    suspend fun add(songId: Long, ts: Long)

    @Query("DELETE FROM favorites WHERE songId = :songId")
    suspend fun remove(songId: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE songId = :songId)")
    suspend fun isFavorite(songId: Long): Boolean

    @Transaction
    suspend fun toggle(songId: Long, ts: Long) {
        if (isFavorite(songId)) remove(songId) else add(songId, ts)
    }
}

@Dao
interface PlayCountDao {
    @Query(
        """
        INSERT INTO play_counts(songId, count, lastPlayedAt) VALUES(:songId, 1, :ts)
        ON CONFLICT(songId) DO UPDATE SET count = count + 1, lastPlayedAt = :ts
        """,
    )
    suspend fun increment(songId: Long, ts: Long)

    @Query("SELECT songId FROM play_counts ORDER BY count DESC, lastPlayedAt DESC LIMIT :limit")
    fun observeMostPlayed(limit: Int = 200): Flow<List<Long>>

    @Query("SELECT songId FROM play_counts ORDER BY lastPlayedAt DESC LIMIT :limit")
    fun observeRecentlyPlayed(limit: Int = 200): Flow<List<Long>>
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY name COLLATE NOCASE ASC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlist_songs ORDER BY playlistId, position ASC")
    fun observeAllMembers(): Flow<List<PlaylistSongEntity>>

    @Query("SELECT songId FROM playlist_songs WHERE playlistId = :playlistId ORDER BY position ASC")
    fun observeSongIds(playlistId: Long): Flow<List<Long>>

    @Insert
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :playlistId")
    suspend fun rename(playlistId: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: Long)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun clearMembers(playlistId: Long)

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun maxPosition(playlistId: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMembers(members: List<PlaylistSongEntity>)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun removeMember(playlistId: Long, songId: Long)

    @Transaction
    suspend fun addSongs(playlistId: Long, songIds: List<Long>) {
        var pos = maxPosition(playlistId) + 1
        val members = songIds.map { PlaylistSongEntity(playlistId = playlistId, songId = it, position = pos++) }
        insertMembers(members)
    }

    @Transaction
    suspend fun createWithSongs(name: String, createdAt: Long, songIds: List<Long>): Long {
        val id = insertPlaylist(PlaylistEntity(name = name, createdAt = createdAt))
        if (songIds.isNotEmpty()) addSongs(id, songIds)
        return id
    }
}

@Dao
interface QueueDao {
    @Query("SELECT songId FROM queue_items ORDER BY position ASC")
    suspend fun getQueueSongIds(): List<Long>

    @Query("DELETE FROM queue_items")
    suspend fun clear()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<QueueItemEntity>)

    @Transaction
    suspend fun replaceQueue(songIds: List<Long>) {
        clear()
        insertAll(songIds.mapIndexed { index, id -> QueueItemEntity(position = index, songId = id) })
    }
}
