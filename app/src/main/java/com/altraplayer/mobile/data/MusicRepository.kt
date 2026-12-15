package com.altraplayer.mobile.data

import android.content.Context
import android.util.Log
import com.altraplayer.mobile.data.db.AltraDatabase
import com.altraplayer.mobile.data.db.PlaylistEntity
import com.altraplayer.mobile.data.db.PlaylistSongEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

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
    /** songId -> play count, for songs played at least once. */
    val playCounts: Flow<Map<Long, Int>> =
        db.playCountDao().observeAll().map { rows -> rows.associate { it.songId to it.count } }
    val playlists: Flow<List<PlaylistEntity>> = db.playlistDao().observePlaylists()
    val playlistMembers: Flow<List<PlaylistSongEntity>> = db.playlistDao().observeAllMembers()

    suspend fun scan(
        ignoreShortTracks: Boolean,
        relativePath: String?,
        absolutePath: String?,
    ): LibrarySnapshot = scanner.scan(ignoreShortTracks, relativePath, absolutePath).also {
        reconcileSongIds(it)
        lastSnapshot = it
    }

    /**
     * The most recent scan result, from whoever ran it (the UI or [com.altraplayer.mobile.PlaybackService]),
     * so the Android Auto browse tree can reuse it instead of rescanning. Null until a scan finishes.
     */
    @Volatile
    var lastSnapshot: LibrarySnapshot? = null
        private set

    /**
     * MediaStore can give a file a new id (e.g. a synced file replaced in place), which would
     * orphan everything keyed by the old id. Songs are matched across scans by file path and
     * their play counts, favorites, phone-playlist entries and saved queue moved to the new id.
     * A failure here must never fail the scan, so it is logged and skipped.
     */
    private suspend fun reconcileSongIds(snapshot: LibrarySnapshot) {
        try {
            val current = snapshot.songs.mapNotNull { s -> s.path?.let { s.id to it } }.toMap()
            if (current.isEmpty()) return
            val dao = db.songIdentityDao()
            val remap = songIdRemap(dao.allPaths().associate { it.songId to it.path }, current)
            dao.apply(remap, current)
            if (remap.isNotEmpty()) Log.i(TAG, "Moved user data for ${remap.size} re-indexed song(s)")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Song id reconcile failed", e)
        }
    }

    private companion object {
        const val TAG = "MusicRepository"
    }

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
