package com.altraplayer.mobile.data

import android.content.Context
import com.altraplayer.mobile.data.db.AltraDatabase
import com.altraplayer.mobile.data.db.PlaylistEntity
import com.altraplayer.mobile.data.db.PlaylistSongEntity
import kotlinx.coroutines.flow.Flow

/**
 * Single access point to music data: the on-device library (via
 * [MediaStoreScanner]) plus user data stored in Room (favorites, play counts,
 * playlists, and the persisted queue).
 */
class MusicRepository(context: Context) {

    private val scanner = MediaStoreScanner(context)
    private val db = AltraDatabase.get(context)

    val favoriteIds: Flow<List<Long>> = db.favoriteDao().observeFavoriteIds()
    val mostPlayedIds: Flow<List<Long>> = db.playCountDao().observeMostPlayed()
    val recentlyPlayedIds: Flow<List<Long>> = db.playCountDao().observeRecentlyPlayed()
    val playlists: Flow<List<PlaylistEntity>> = db.playlistDao().observePlaylists()
    val playlistMembers: Flow<List<PlaylistSongEntity>> = db.playlistDao().observeAllMembers()

    suspend fun scan(
        ignoreShortTracks: Boolean,
        relativePath: String?,
        absolutePath: String?,
    ): LibrarySnapshot = scanner.scan(ignoreShortTracks, relativePath, absolutePath)

    // --- Favorites ---
    fun observeIsFavorite(songId: Long): Flow<Boolean> =
        db.favoriteDao().observeIsFavorite(songId)

    suspend fun toggleFavorite(songId: Long) =
        db.favoriteDao().toggle(songId, System.currentTimeMillis())

    // --- Play stats ---
    suspend fun incrementPlayCount(songId: Long) =
        db.playCountDao().increment(songId, System.currentTimeMillis())

    // --- Playlists ---
    fun playlistSongIds(playlistId: Long): Flow<List<Long>> =
        db.playlistDao().observeSongIds(playlistId)

    suspend fun createPlaylist(name: String, songIds: List<Long> = emptyList()): Long =
        db.playlistDao().createWithSongs(name, System.currentTimeMillis(), songIds)

    suspend fun addToPlaylist(playlistId: Long, songIds: List<Long>) =
        db.playlistDao().addSongs(playlistId, songIds)

    suspend fun removeFromPlaylist(playlistId: Long, songId: Long) =
        db.playlistDao().removeMember(playlistId, songId)

    suspend fun renamePlaylist(playlistId: Long, name: String) =
        db.playlistDao().rename(playlistId, name)

    suspend fun deletePlaylist(playlistId: Long) {
        db.playlistDao().clearMembers(playlistId)
        db.playlistDao().deletePlaylist(playlistId)
    }

    // --- Queue persistence ---
    suspend fun saveQueue(songIds: List<Long>) =
        db.queueDao().replaceQueue(songIds)

    suspend fun loadQueue(): List<Long> =
        db.queueDao().getQueueSongIds()
}
