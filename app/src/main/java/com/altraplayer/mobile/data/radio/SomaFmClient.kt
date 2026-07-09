package com.altraplayer.mobile.data.radio

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal SomaFM API client. Uses [HttpURLConnection] + the platform `org.json`
 * (no extra dependencies, in keeping with the rest of the app) and does all I/O
 * on [Dispatchers.IO]. Every call fails soft: on any network/parse error it logs
 * and returns an empty result / null so the UI can show a retry state instead of
 * crashing.
 *
 * Endpoints (public, no key, HTTPS):
 *  - `https://somafm.com/channels.json`            — station directory
 *  - `https://api.somafm.com/songs/<id>.json`      — recently-played history
 *  - each channel's `.pls` playlist                — resolved for the stream URL
 */
class SomaFmClient {

    /** Fetch the SomaFM station directory, choosing the highest-quality MP3 stream. */
    suspend fun stations(): List<RadioStation> = withContext(Dispatchers.IO) {
        val body = httpGet(CHANNELS_URL) ?: return@withContext emptyList()
        try {
            val channels = JSONObject(body).getJSONArray("channels")
            buildList {
                for (i in 0 until channels.length()) {
                    val c = channels.getJSONObject(i)
                    add(
                        RadioStation(
                            serviceId = RadioService.SOMA_FM.id,
                            id = c.getString("id"),
                            title = c.optString("title"),
                            description = c.optString("description"),
                            imageUrl = c.optString("largeimage").ifBlank { c.optString("image").ifBlank { null } },
                            playlistUrl = pickStreamPlaylist(c),
                            listeners = c.optString("listeners").toIntOrNull() ?: 0,
                            lastPlaying = c.optString("lastPlaying").ifBlank { null },
                        ),
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "failed to parse channels.json: ${e.message}")
            emptyList()
        }
    }

    /**
     * Resolve a `.pls` playlist to a directly-playable stream URL by reading its
     * first `FileN=` entry. ExoPlayer cannot parse `.pls`, so we do it here.
     */
    suspend fun resolveStreamUrl(playlistUrl: String): String? = withContext(Dispatchers.IO) {
        val body = httpGet(playlistUrl) ?: return@withContext null
        body.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("File", ignoreCase = true) && it.contains('=') }
            ?.substringAfter('=')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    /** Fetch a station's recently-played history (newest first). */
    suspend fun history(stationId: String): List<RadioTrack> = withContext(Dispatchers.IO) {
        val body = httpGet(songsUrl(stationId)) ?: return@withContext emptyList()
        try {
            val songs = JSONObject(body).getJSONArray("songs")
            buildList {
                for (i in 0 until songs.length()) {
                    val s = songs.getJSONObject(i)
                    add(
                        RadioTrack(
                            title = s.optString("title"),
                            artist = s.optString("artist"),
                            album = s.optString("album"),
                            dateSec = s.optString("date").toLongOrNull() ?: 0L,
                        ),
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "failed to parse songs for $stationId: ${e.message}")
            emptyList()
        }
    }

    /** Prefer the highest-quality MP3 playlist; fall back to any highest-quality one, then any. */
    private fun pickStreamPlaylist(channel: JSONObject): String? {
        val playlists = channel.optJSONArray("playlists") ?: return null
        val all = buildList {
            for (i in 0 until playlists.length()) add(playlists.getJSONObject(i))
        }
        val byMp3Highest = all.firstOrNull {
            it.optString("format") == "mp3" && it.optString("quality") == "highest"
        }
        val byHighest = all.firstOrNull { it.optString("quality") == "highest" }
        return (byMp3Highest ?: byHighest ?: all.firstOrNull())?.optString("url")?.ifBlank { null }
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "AltraPlayer/1.0")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                Log.w(TAG, "GET $urlStr -> HTTP ${conn.responseCode}")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "GET $urlStr failed: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun songsUrl(stationId: String) = "https://api.somafm.com/songs/$stationId.json"

    companion object {
        private const val TAG = "SomaFmClient"
        private const val CHANNELS_URL = "https://somafm.com/channels.json"
    }
}
