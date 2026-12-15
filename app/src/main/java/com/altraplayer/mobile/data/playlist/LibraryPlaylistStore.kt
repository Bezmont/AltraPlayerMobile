package com.altraplayer.mobile.data.playlist

import android.content.Context
import android.net.Uri
import android.util.Log
import com.altraplayer.mobile.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

/** One playlist line pair, plus the library song it resolved to (null = missing, §4.3). */
data class PlaylistEntry(
    val item: M3uItem,
    val songId: Long?,
)

/** A playlist file in `<music folder>/Playlists/`. The file is the master copy. */
data class LibraryPlaylist(
    /** Stable for the process lifetime (kept across renames); derived from the file name on load. */
    val id: Long,
    val fileName: String,
    val documentId: String,
    /** Modified time last read or written — how a change on the other device is noticed (§6). */
    val lastModified: Long,
    /** Encoding it was read with; a Latin-1 `.m3u` is written back as Latin-1 when possible. */
    val utf8: Boolean,
    val entries: List<PlaylistEntry>,
) {
    val name: String get() = PlaylistM3u.nameOf(fileName)
    val missingCount: Int get() = entries.count { it.songId == null }
}

data class LibraryPlaylistsState(
    /** A music folder with a usable SAF grant and filesystem path is chosen. */
    val available: Boolean = false,
    /** The folder grant includes write access; without it, playlists are read-only (§9.3). */
    val writable: Boolean = false,
    val playlists: List<LibraryPlaylist> = emptyList(),
    /**
     * Some missing entries point outside the chosen folder — it's probably a subfolder of the
     * synced library, so those songs were never scanned (§9.1).
     */
    val entriesOutsideFolder: Boolean = false,
)

/**
 * Library playlists shared with desktop AltraPlayer (PLAYLIST_SPEC.md): every `.m3u8`/`.m3u`
 * directly in `<music folder>/Playlists/`. Held in memory and re-read on each [sync] for files
 * whose modified time changed; every edit is written straight back to its file. Nothing here is
 * stored in Room.
 */
class LibraryPlaylistStore(context: Context) {

    private val resolver = context.contentResolver
    private val mutex = Mutex()

    private val _state = MutableStateFlow(LibraryPlaylistsState())
    val state: StateFlow<LibraryPlaylistsState> = _state.asStateFlow()

    private var treeUri: String? = null
    private var libraryPath: String? = null
    private var songsById: Map<Long, Song> = emptyMap()
    private var index = SongPathIndex(emptyMap())

    /**
     * Re-reads the Playlists folder against a fresh library scan: imports new files, re-reads
     * changed ones, drops ones deleted on the other side, and re-resolves every entry.
     */
    suspend fun sync(treeUri: String?, libraryPath: String?, songs: List<Song>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            this@LibraryPlaylistStore.treeUri = treeUri
            this@LibraryPlaylistStore.libraryPath = libraryPath
            songsById = songs.associateBy { it.id }
            index = SongPathIndex(songs.mapNotNull { s -> s.path?.let { s.id to it } }.toMap())
            reloadLocked()
        }
    }

    /** Picks up changes made on the other device since the last [sync] (cheap if none). */
    suspend fun refresh() = withContext(Dispatchers.IO) { mutex.withLock { reloadLocked() } }

    /** Creates `<name>.m3u8` (uniquely named) holding [songs]. Returns its id. */
    suspend fun create(name: String, songs: List<Song>): Result<Long> = edit { ctx ->
        val dir = ctx.playlistsDir ?: ctx.folder.createDirectory(ctx.folder.rootDocumentId, PlaylistM3u.FOLDER_NAME)
        val taken = ctx.folder.children(dir.documentId).map { it.name }
        val fileName = PlaylistM3u.uniqueFileName(PlaylistM3u.sanitizeName(name), PlaylistM3u.EXTENSION, taken)
        val dirPath = ctx.dirPath(dir)
        val items = songs.mapNotNull { it.toItem(dirPath) }
        val doc = ctx.folder.writeAtomically(dir.documentId, fileName, PlaylistM3u.encode(PlaylistM3u.format(items), true), null)
        val playlist = LibraryPlaylist(idFor(doc.name), doc.name, doc.documentId, doc.lastModified, true, resolve(items, dirPath))
        publish(dir) { it + playlist }
        playlist.id
    }

    suspend fun add(id: Long, songs: List<Song>): Result<Unit> =
        rewrite(id) { items, dirPath -> items + songs.mapNotNull { it.toItem(dirPath) } }

    /**
     * Removes the entry at [position], provided it still holds [location]; if the file changed
     * underneath, the first entry with that path line goes instead.
     */
    suspend fun removeAt(id: Long, position: Int, location: String): Result<Unit> =
        rewrite(id) { items, _ ->
            val at = if (items.getOrNull(position)?.location == location) position
            else items.indexOfFirst { it.location == location }
            if (at < 0) null else items.toMutableList().apply { removeAt(at) }
        }

    /** "Remove missing songs": drops every entry that doesn't resolve to a library song. */
    suspend fun removeMissing(id: Long): Result<Unit> =
        rewrite(id) { items, dirPath ->
            items.filter { resolveSong(it, dirPath) != null }.takeIf { it.size != items.size }
        }

    suspend fun rename(id: Long, newName: String): Result<Unit> = edit { ctx ->
        val dir = ctx.playlistsDir ?: return@edit
        val pl = find(id) ?: return@edit
        val ext = PlaylistM3u.extensionOf(pl.fileName)
        val base = PlaylistM3u.sanitizeName(newName)
        if (base + ext == pl.fileName) return@edit
        val taken = ctx.folder.children(dir.documentId).filter { it.documentId != pl.documentId }.map { it.name }
        val doc = ctx.folder.rename(pl.documentId, PlaylistM3u.uniqueFileName(base, ext, taken))
        publish(dir) { list ->
            list.map { if (it.id == id) it.copy(fileName = doc.name, documentId = doc.documentId, lastModified = doc.lastModified) else it }
        }
    }

    /** Deletes the playlist's file. The songs are never touched. */
    suspend fun delete(id: Long): Result<Unit> = edit { ctx ->
        val pl = find(id) ?: return@edit
        if (!ctx.folder.delete(pl.documentId) && ctx.folder.stat(pl.documentId) != null) {
            error("Couldn't delete ${pl.fileName}")
        }
        publish(ctx.playlistsDir) { list -> list.filterNot { it.id == id } }
    }

    // ── internals ─────────────────────────────────────────────────────────────

    private class Ctx(val folder: SafFolder, val libraryPath: String, val playlistsDir: SafDoc?) {
        fun dirPath(dir: SafDoc) = "${libraryPath.trimEnd('/')}/${dir.name}"
    }

    private var playlistsDirCache: SafDoc? = null

    private fun context(): Ctx? {
        val tree = treeUri ?: return null
        val path = libraryPath ?: return null
        val folder = runCatching { SafFolder(resolver, Uri.parse(tree)) }.getOrNull() ?: return null
        return Ctx(folder, path, playlistsDirCache)
    }

    /** Runs a write under the lock, after checking for a write grant; errors become a failed Result. */
    private suspend fun <T> edit(block: (Ctx) -> T): Result<T> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val ctx = context() ?: error("No music folder is chosen")
                if (!ctx.folder.canWrite()) error("No write access to the music folder")
                block(ctx)
            }.onFailure { Log.w(TAG, "playlist edit failed", it) }
        }
    }

    /**
     * Applies [transform] to a playlist's path lines and writes the result. If the file changed
     * on the other device since it was read, the fresh contents are the base (§6), so a sync
     * that landed in between isn't overwritten. A null transform result means "nothing to do".
     * Every save also writes resolved entries in canonical form ([canonicalize]).
     */
    private suspend fun rewrite(id: Long, transform: (List<M3uItem>, String) -> List<M3uItem>?): Result<Unit> =
        edit { ctx ->
            val dir = ctx.playlistsDir ?: error("No Playlists folder")
            val pl = find(id) ?: error("Playlist not found")
            val dirPath = ctx.dirPath(dir)
            val onDisk = ctx.folder.stat(pl.documentId)
            var utf8 = pl.utf8
            val base = if (onDisk != null && onDisk.lastModified != pl.lastModified) {
                val (text, readUtf8) = PlaylistM3u.decode(ctx.folder.read(pl.documentId), pl.fileName)
                utf8 = readUtf8
                PlaylistM3u.parse(text)
            } else {
                pl.entries.map { it.item }
            }
            val items = canonicalize(transform(base, dirPath) ?: return@edit, dirPath)
            // Deleted on the other side mid-edit: this edit is newer, so it writes the file back.
            val doc = ctx.folder.writeAtomically(
                dir.documentId, pl.fileName, PlaylistM3u.encode(PlaylistM3u.format(items), utf8), onDisk,
            )
            val updated = pl.copy(
                fileName = doc.name, documentId = doc.documentId, lastModified = doc.lastModified,
                utf8 = utf8, entries = resolve(items, dirPath),
            )
            publish(dir) { list -> list.map { if (it.id == id) updated else it } }
        }

    private fun reloadLocked() {
        val ctx = context()
        if (ctx == null) {
            playlistsDirCache = null
            _state.value = LibraryPlaylistsState()
            return
        }
        try {
            val writable = ctx.folder.canWrite()
            val rootChildren = ctx.folder.children(ctx.folder.rootDocumentId).filter { it.isDirectory }
            val dir = rootChildren.firstOrNull { it.name == PlaylistM3u.FOLDER_NAME }
                ?: rootChildren.firstOrNull { it.name.equals(PlaylistM3u.FOLDER_NAME, ignoreCase = true) }
            playlistsDirCache = dir
            if (dir == null) {
                _state.value = LibraryPlaylistsState(available = true, writable = writable)
                return
            }
            val dirPath = ctx.dirPath(dir)
            val previous = _state.value.playlists.associateBy { it.fileName.lowercase(Locale.ROOT) }
            val files = ctx.folder.children(dir.documentId).filterNot { it.isDirectory }

            // Leftovers from an interrupted write (§9.6). Fresh ones may be another writer's.
            if (writable) {
                val cutoff = System.currentTimeMillis() - 60_000
                files.filter { it.name.endsWith(PlaylistM3u.TEMP_SUFFIX, ignoreCase = true) && it.lastModified in 1 until cutoff }
                    .forEach { ctx.folder.delete(it.documentId) }
            }

            val loaded = files.filter { PlaylistM3u.isPlaylistFile(it.name) }.mapNotNull { doc ->
                val known = previous[doc.name.lowercase(Locale.ROOT)]
                if (known != null && known.documentId == doc.documentId && known.lastModified == doc.lastModified) {
                    // Unchanged on disk: keep the parsed lines, but re-match them to the new scan.
                    known.copy(fileName = doc.name, entries = resolve(known.entries.map { it.item }, dirPath))
                } else {
                    runCatching {
                        val (text, utf8) = PlaylistM3u.decode(ctx.folder.read(doc.documentId), doc.name)
                        LibraryPlaylist(
                            id = known?.id ?: idFor(doc.name),
                            fileName = doc.name,
                            documentId = doc.documentId,
                            lastModified = doc.lastModified,
                            utf8 = utf8,
                            entries = resolve(PlaylistM3u.parse(text), dirPath),
                        )
                    }.onFailure { Log.w(TAG, "can't read playlist ${doc.name}", it) }.getOrNull()
                }
            }
            _state.value = LibraryPlaylistsState(
                available = true,
                writable = writable,
                playlists = loaded.sortedBy { it.name.lowercase(Locale.ROOT) },
                entriesOutsideFolder = outsideFolder(loaded, dirPath),
            )
        } catch (e: Exception) {
            // Grant revoked, folder gone, provider error: show no library playlists, don't crash.
            Log.w(TAG, "can't read the Playlists folder", e)
            playlistsDirCache = null
            _state.value = LibraryPlaylistsState()
        }
    }

    private fun publish(dir: SafDoc?, change: (List<LibraryPlaylist>) -> List<LibraryPlaylist>) {
        playlistsDirCache = dir
        _state.update { s ->
            val list = change(s.playlists).sortedBy { it.name.lowercase(Locale.ROOT) }
            s.copy(
                playlists = list,
                entriesOutsideFolder = dir != null && libraryPath != null &&
                    outsideFolder(list, "${libraryPath!!.trimEnd('/')}/${dir.name}"),
            )
        }
    }

    private fun find(id: Long) = _state.value.playlists.firstOrNull { it.id == id }

    private fun resolveSong(item: M3uItem, dirPath: String): Long? =
        PlaylistM3u.resolveLocation(dirPath, item.location)?.let(index::find)

    private fun resolve(items: List<M3uItem>, dirPath: String): List<PlaylistEntry> =
        items.map { PlaylistEntry(it, resolveSong(it, dirPath)) }

    private fun outsideFolder(playlists: List<LibraryPlaylist>, dirPath: String): Boolean {
        val root = libraryPath ?: return false
        return playlists.any { pl ->
            pl.entries.any { e ->
                e.songId == null &&
                    PlaylistM3u.resolveLocation(dirPath, e.item.location)?.let { !PlaylistM3u.isUnder(it, root) } == true
            }
        }
    }

    /**
     * Save-time normalisation (§4.3, desktop `PlaylistService.EnqueueWrite`). An entry that matches
     * a library song gets its path line recomputed from the song's real on-disk spelling, relative
     * and `/`-separated, and its `#EXTINF` refreshed from the song. That converts absolute lines,
     * `..\` lines and case mismatches from other tools on the first save. A **missing** entry keeps
     * its line and `#EXTINF` byte-for-byte: the line is the only record of where the file was.
     * Only called when the user changed the playlist; reading or showing one never rewrites it.
     */
    private fun canonicalize(items: List<M3uItem>, dirPath: String): List<M3uItem> {
        val root = libraryPath
        return items.map { item ->
            val song = resolveSong(item, dirPath)?.let { songsById[it] }
            val file = song?.path
            if (song != null && file != null && (root == null || PlaylistM3u.isUnder(file, root))) {
                song.toItem(dirPath) ?: item
            } else {
                item
            }
        }
    }

    /** The entry to write for a song (§4.1): built from its real file location and its tags. */
    private fun Song.toItem(dirPath: String): M3uItem? {
        val file = path ?: return null
        return M3uItem(
            location = PlaylistM3u.makeLocation(dirPath, file),
            artist = artist.takeUnless { it.isBlank() || it == UNKNOWN_ARTIST },
            title = title,
            durationSeconds = if (durationMs > 0) durationMs / 1000.0 else null,
        )
    }

    private companion object {
        const val TAG = "LibraryPlaylists"
        const val UNKNOWN_ARTIST = "<unknown>"

        /** 64-bit FNV-1a of the lower-cased file name: a stable id without a database. */
        fun idFor(fileName: String): Long {
            var h = -0x340d631b7bdddcdbL
            for (c in fileName.lowercase(Locale.ROOT)) {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
            return h
        }
    }
}
