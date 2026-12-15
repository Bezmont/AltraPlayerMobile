package com.altraplayer.mobile.data.playlist

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.Locale

/** One parsed M3U entry: the path line exactly as written, plus its `#EXTINF` info, if any. */
data class M3uItem(
    val location: String,
    val artist: String? = null,
    val title: String? = null,
    val durationSeconds: Double? = null,
)

/**
 * The library-playlist file format shared with desktop AltraPlayer (`PLAYLIST_SPEC.md` in that
 * repo; reference implementation `Library/PlaylistM3u.cs`). Pure string/byte work with no Android
 * imports, so the path maths runs in a plain JVM unit test.
 *
 * Paths are Android absolute paths (`/storage/emulated/0/Music/...`). A ".." never climbs above
 * the storage volume ([volumeRoot]), the Android equivalent of desktop's drive/share root.
 */
object PlaylistM3u {
    const val FOLDER_NAME = "Playlists"
    const val EXTENSION = ".m3u8"
    const val TEMP_SUFFIX = ".tmp"

    fun isPlaylistFile(name: String): Boolean =
        name.endsWith(".m3u8", ignoreCase = true) || name.endsWith(".m3u", ignoreCase = true)

    fun isM3u8(name: String): Boolean = name.endsWith(".m3u8", ignoreCase = true)

    /** "Road Trip.m3u8" -> "Road Trip". The file name IS the playlist name. */
    fun nameOf(fileName: String): String = fileName.substringBeforeLast('.', fileName)

    /** ".m3u8" / ".m3u", spelled as in [fileName] so a rename keeps a foreign file's extension. */
    fun extensionOf(fileName: String): String =
        fileName.substring(fileName.lastIndexOf('.').coerceAtLeast(0))

    // ── Paths ─────────────────────────────────────────────────────────────────

    /**
     * Resolves a path line to an absolute path (§4.2). Relative lines resolve against
     * [playlistDir]; `/` and `\` are both separators; `file:` URIs are decoded; a line starting
     * with a separator is relative to the playlist's storage volume (desktop's drive-root form,
     * e.g. `/Music/A/x.mp3`). `.`/`..` are collapsed by hand, never canonicalised, so segments
     * like `Album...` keep their trailing dots. Returns null for a line that can only exist on
     * another OS (a Windows drive or UNC path) or is blank.
     */
    fun resolveLocation(playlistDir: String, location: String): String? {
        var loc = location.trim()
        if (loc.isEmpty()) return null
        if (loc.startsWith("file:", ignoreCase = true)) loc = fileUriToPath(loc) ?: return null
        loc = loc.replace('\\', '/')

        if (WINDOWS_DRIVE.containsMatchIn(loc) || loc.startsWith("//")) return null

        val combined = when {
            loc.startsWith("/") && isStorageAbsolute(loc) -> loc
            loc.startsWith("/") -> volumeRoot(playlistDir).trimEnd('/') + "/" + loc.trimStart('/')
            else -> playlistDir.trimEnd('/') + "/" + loc
        }
        return collapse(combined)
    }

    /**
     * The path line to write for [filePath] (§4.1): relative to [playlistDir], `/`-separated,
     * every segment spelled exactly as given. Falls back to the absolute path when the two are
     * on different storage volumes.
     */
    fun makeLocation(playlistDir: String, filePath: String): String {
        val dir = segments(collapse(playlistDir))
        val file = segments(collapse(filePath))
        val rootLen = rootSegmentCount(dir)
        if (file.isEmpty() || rootLen != rootSegmentCount(file) || dir.take(rootLen) != file.take(rootLen)) {
            return filePath
        }
        var common = rootLen
        while (common < dir.size && common < file.size - 1 && dir[common] == file[common]) common++
        val parts = ArrayList<String>()
        repeat(dir.size - common) { parts += ".." }
        for (i in common until file.size) parts += file[i]
        return parts.joinToString("/")
    }

    /**
     * The storage volume [path] lives on: `/storage/emulated/0`, `/storage/1234-ABCD`, ...
     * — the floor a ".." can't climb past, and what a leading-separator line is relative to.
     */
    fun volumeRoot(path: String): String {
        val parts = segments(path)
        return "/" + parts.take(rootSegmentCount(parts)).joinToString("/")
    }

    /** True when [path] is under [root] (both absolute, already collapsed). */
    fun isUnder(path: String, root: String): Boolean {
        val r = root.trimEnd('/')
        return path == r || path.startsWith("$r/")
    }

    private val WINDOWS_DRIVE = Regex("^/?[A-Za-z]:(/|$)")

    /** Top-level folders that mark a line as a full Android path rather than volume-relative. */
    private val STORAGE_TOP_LEVEL = setOf("storage", "sdcard", "mnt", "data")

    private fun isStorageAbsolute(loc: String): Boolean =
        segments(loc).firstOrNull() in STORAGE_TOP_LEVEL

    private fun rootSegmentCount(parts: List<String>): Int = when {
        parts.size >= 3 && parts[0] == "storage" && parts[1] == "emulated" -> 3
        parts.size >= 3 && parts[0] == "mnt" && parts[1] == "media_rw" -> 3
        parts.size >= 2 && parts[0] == "storage" -> 2
        parts.isNotEmpty() && parts[0] == "sdcard" -> 1
        else -> 0
    }

    private fun segments(path: String): List<String> =
        path.replace('\\', '/').split('/').filter { it.isNotEmpty() }

    /** Collapse `.`/`..`/empty segments by hand; ".." stops at the volume root. */
    fun collapse(path: String): String {
        val parts = segments(path)
        val rootLen = rootSegmentCount(parts)
        val stack = ArrayList<String>(parts.take(rootLen))
        for (i in rootLen until parts.size) {
            when (val p = parts[i]) {
                "." -> Unit
                ".." -> if (stack.size > rootLen) stack.removeAt(stack.size - 1)
                else -> stack += p
            }
        }
        return "/" + stack.joinToString("/")
    }

    /** `file:///storage/emulated/0/A%20B/x.mp3` -> `/storage/emulated/0/A B/x.mp3`. */
    private fun fileUriToPath(uri: String): String? {
        var rest = uri.substring("file:".length)
        if (rest.startsWith("//")) {
            rest = rest.substring(2)
            val slash = rest.indexOf('/')
            // Anything before the next slash is a host; only an empty one (or localhost) is local.
            val host = if (slash >= 0) rest.substring(0, slash) else rest
            if (host.isNotEmpty() && !host.equals("localhost", ignoreCase = true)) return null
            rest = if (slash >= 0) rest.substring(slash) else "/"
        }
        return percentDecode(rest)
    }

    /** Percent-decoding as UTF-8 bytes. Unlike URLDecoder, '+' stays a '+'. */
    private fun percentDecode(s: String): String {
        if ('%' !in s) return s
        val out = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    out.write(hex); i += 3; continue
                }
            }
            val cp = s.codePointAt(i)
            out.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
            i += Character.charCount(cp)
        }
        return out.toString("UTF-8")
    }

    // ── Names ─────────────────────────────────────────────────────────────────

    private const val INVALID_NAME_CHARS = "\\/:*?\"<>|"

    /** A name that is a valid file name on Windows and on FAT/exFAT/Android storage (§2). */
    fun sanitizeName(name: String): String {
        val replaced = buildString(name.length) {
            for (c in name) append(if (c in INVALID_NAME_CHARS || c.isISOControl()) '_' else c)
        }
        val s = replaced.trim().trimEnd('.')
        return s.ifEmpty { "Playlist" }
    }

    /**
     * `<base><ext>`, or `<base> (2)<ext>`, `(3)`, ... — the first that isn't in [taken]
     * (compared case-insensitively, as FAT/exFAT and Windows do).
     */
    fun uniqueFileName(base: String, ext: String, taken: Collection<String>): String {
        val lower = taken.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        var candidate = base + ext
        var n = 2
        while (candidate.lowercase(Locale.ROOT) in lower) candidate = "$base (${n++})$ext"
        return candidate
    }

    // ── Text ──────────────────────────────────────────────────────────────────

    /**
     * Decodes a playlist file's bytes (§3). Returns the text and whether it was read as UTF-8:
     * strict UTF-8 first; a `.m3u` that isn't valid UTF-8 is Latin-1. A BOM is stripped.
     */
    fun decode(bytes: ByteArray, fileName: String): Pair<String, Boolean> {
        var utf8 = true
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            if (isM3u8(fileName)) {
                String(bytes, Charsets.UTF_8)
            } else {
                utf8 = false
                String(bytes, Charsets.ISO_8859_1)
            }
        }
        return text.removePrefix("﻿") to utf8
    }

    /** UTF-8 without a BOM, or Latin-1 when asked for and every character fits. */
    fun encode(text: String, utf8: Boolean): ByteArray =
        if (!utf8 && text.all { it.code <= 0xFF }) text.toByteArray(Charsets.ISO_8859_1)
        else text.toByteArray(Charsets.UTF_8)

    fun parse(text: String): List<M3uItem> {
        val items = ArrayList<M3uItem>()
        var artist: String? = null
        var title: String? = null
        var duration: Double? = null

        for (raw in text.split('\n')) {
            val line = raw.trimEnd('\r').trim()
            if (line.isEmpty()) continue

            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val body = line.substring(8)
                val comma = body.indexOf(',')
                val durText = if (comma >= 0) body.substring(0, comma) else body
                // "#EXTINF:123 tvg-x=..." — the leading number only.
                val num = durText.takeWhile { it.isDigit() || it == '-' || it == '.' }
                duration = num.toDoubleOrNull()?.takeIf { it >= 0 }
                if (comma >= 0) {
                    val info = body.substring(comma + 1).trim()
                    val dash = info.indexOf(" - ")
                    if (dash >= 0) {
                        artist = info.substring(0, dash).trim()
                        title = info.substring(dash + 3).trim()
                    } else {
                        artist = null
                        title = info
                    }
                }
                continue
            }
            if (line.startsWith("#")) continue // #EXTM3U and any other directive

            items += M3uItem(line, artist, title, duration)
            artist = null; title = null; duration = null
        }
        return items
    }

    fun format(items: List<M3uItem>): String = buildString {
        append("#EXTM3U\n")
        for (it in items) {
            val dur = it.durationSeconds?.let { d -> Math.round(d).toString() } ?: "-1"
            val info = if (it.artist.isNullOrEmpty()) it.title.orEmpty() else "${it.artist} - ${it.title.orEmpty()}"
            append("#EXTINF:").append(dur).append(',').append(stripNewlines(info)).append('\n')
            append(stripNewlines(it.location)).append('\n')
        }
    }

    private fun stripNewlines(s: String) = s.replace('\r', ' ').replace('\n', ' ')
}

/**
 * Looks up a resolved absolute path among the scanned songs (§9.4): exact first, then after
 * Unicode NFC normalisation, then case-insensitively, then both. A loose match never changes
 * the path line written back — it only decides which song an entry plays.
 */
class SongPathIndex(pathsById: Map<Long, String>) {
    private val exact = HashMap<String, Long>()
    private val nfc = HashMap<String, Long>()
    private val lower = HashMap<String, Long>()
    private val nfcLower = HashMap<String, Long>()

    init {
        for ((id, path) in pathsById) {
            exact.putIfAbsent(path, id)
            val n = nfc(path)
            nfc.putIfAbsent(n, id)
            lower.putIfAbsent(path.lowercase(Locale.ROOT), id)
            nfcLower.putIfAbsent(n.lowercase(Locale.ROOT), id)
        }
    }

    fun find(path: String): Long? {
        exact[path]?.let { return it }
        val n = nfc(path)
        nfc[n]?.let { return it }
        lower[path.lowercase(Locale.ROOT)]?.let { return it }
        return nfcLower[n.lowercase(Locale.ROOT)]
    }

    private fun nfc(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC)
}
