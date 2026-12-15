package com.altraplayer.mobile.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import com.altraplayer.mobile.BuildConfig
import com.altraplayer.mobile.data.model.albumArtUri
import java.io.FileNotFoundException

private const val AUTHORITY = "${BuildConfig.APPLICATION_ID}.albumart"

/**
 * Album-art location that other apps can open. MediaStore's own album-art uri needs the
 * audio-read permission, which Android Auto (and other media controllers that load artwork
 * themselves) don't hold, so their browse lists and Now Playing came up blank. This
 * provider is exported read-only and proxies one album's art through our own permission.
 */
fun albumArtShareUri(albumId: Long): Uri = Uri.parse("content://$AUTHORITY/album/$albumId")

/**
 * Serves `content://<app>.albumart/album/<albumId>` from MediaStore's album art. Exported:
 * any app can read album art by album id, nothing else (no song data, no writes).
 */
class AlbumArtProvider : ContentProvider() {

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("read-only")
        val segments = uri.pathSegments
        val albumId = segments.takeIf { it.size == 2 && it[0] == "album" }?.get(1)?.toLongOrNull()
            ?: throw FileNotFoundException("not an album art uri: $uri")
        val context = context ?: throw FileNotFoundException("no context")
        return try {
            context.contentResolver.openFileDescriptor(albumArtUri(albumId), "r")
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: Exception) {
            Log.w("AlbumArtProvider", "no art for album $albumId: ${e.message}")
            throw FileNotFoundException("no art for album $albumId")
        }
    }

    override fun getType(uri: Uri): String = "image/*"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
