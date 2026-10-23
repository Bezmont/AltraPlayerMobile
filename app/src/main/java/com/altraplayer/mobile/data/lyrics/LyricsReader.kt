package com.altraplayer.mobile.data.lyrics

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MetadataRetriever
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.nio.charset.Charset
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * Reads the plain (unsynchronised) lyrics embedded in an audio file's tags.
 *
 * Media3's own extractors do the container/tag parsing — that covers ID3v2 in
 * MP3 and Vorbis comments in FLAC/Ogg with no extra dependency — and this object
 * only picks the lyric-bearing entries out of the resulting metadata. Synced
 * lyrics (ID3 "SYLT", LRC timestamps) are deliberately not handled; the app
 * shows a static text view.
 *
 * Results are memoised per song id (including "no lyrics", cached as null) so
 * Now Playing can cheaply ask whether the current track has lyrics on every
 * track change.
 */
@UnstableApi
object LyricsReader {
    private const val TAG = "LyricsReader"
    private const val CACHE_SIZE = 128

    /** Tag string terminator, sometimes left on the end of a decoded value. */
    private const val NUL = '\u0000'

    /** Tag keys various taggers use for unsynchronised lyrics, upper-cased. */
    private val LYRIC_KEYS = setOf("LYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS")

    // Access-ordered LRU; holds null values, so membership is tested with
    // containsKey rather than a null check.
    private val cache = object : LinkedHashMap<Long, String?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String?>) = size > CACHE_SIZE
    }

    /** Lyrics embedded in [uri], or null if the file has none (or can't be read). */
    suspend fun lyricsFor(context: Context, songId: Long, uri: Uri): String? {
        synchronized(cache) {
            if (cache.containsKey(songId)) return cache[songId]
        }
        val lyrics = try {
            extract(retrieveMetadata(context, uri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Fail soft: an unreadable/odd file simply reports no lyrics.
            Log.w(TAG, "Could not read lyrics from $uri", e)
            null
        }
        synchronized(cache) { cache[songId] = lyrics }
        return lyrics
    }

    private suspend fun retrieveMetadata(context: Context, uri: Uri): TrackGroupArray? =
        suspendCancellableCoroutine { cont ->
            val future = MetadataRetriever.retrieveMetadata(
                context.applicationContext,
                MediaItem.fromUri(uri),
            )
            future.addListener(
                { if (cont.isActive) cont.resume(runCatching { future.get() }.getOrNull()) },
                Executor { it.run() },
            )
            cont.invokeOnCancellation { future.cancel(true) }
        }

    private fun extract(tracks: TrackGroupArray?): String? {
        if (tracks == null) return null
        for (g in 0 until tracks.length) {
            val group = tracks.get(g)
            for (f in 0 until group.length) {
                val metadata = group.getFormat(f).metadata ?: continue
                lyricsIn(metadata)?.let { return it }
            }
        }
        return null
    }

    private fun lyricsIn(metadata: Metadata): String? {
        for (i in 0 until metadata.length()) {
            val text = when (val entry = metadata.get(i)) {
                // ID3v2 "USLT". Media3 has no dedicated frame class for it, so it
                // arrives as an undecoded BinaryFrame carrying the raw payload.
                is BinaryFrame -> if (entry.id == "USLT") decodeUslt(entry.data) else null
                // Vorbis comments — what FLAC and Ogg files carry their tags in.
                is VorbisComment -> entry.value.takeIf { entry.key.uppercase() in LYRIC_KEYS }
                // Some taggers park lyrics in a user-defined ID3 "TXXX" frame.
                is TextInformationFrame ->
                    if (entry.id == "TXXX" && entry.description?.uppercase() in LYRIC_KEYS) {
                        entry.values.joinToString("\n")
                    } else {
                        null
                    }
                else -> null
            }
            text?.clean()?.let { return it }
        }
        return null
    }

    /**
     * Decodes an ID3v2 USLT payload: a text-encoding byte, a 3-byte language
     * code, a null-terminated content descriptor, then the lyrics themselves.
     * Only the lyrics after the descriptor are returned.
     */
    private fun decodeUslt(data: ByteArray): String? {
        if (data.size < 5) return null
        val charset: Charset = when (data[0].toInt()) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16 // each string carries its own BOM
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> return null
        }
        // UTF-16 strings are terminated by two (aligned) zero bytes, not one.
        val wide = charset == Charsets.UTF_16 || charset == Charsets.UTF_16BE
        var i = 4 // past the encoding byte and language code
        while (i < data.size) {
            if (wide) {
                if (i + 1 >= data.size) return null
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) { i += 2; break }
                i += 2
            } else {
                if (data[i].toInt() == 0) { i++; break }
                i++
            }
        }
        if (i >= data.size) return null
        return String(data, i, data.size - i, charset)
    }

    /** Trims surrounding whitespace and any trailing tag terminator; blank -> null. */
    private fun String.clean(): String? =
        trim { it.isWhitespace() || it == NUL }.takeIf { it.isNotEmpty() }
}
