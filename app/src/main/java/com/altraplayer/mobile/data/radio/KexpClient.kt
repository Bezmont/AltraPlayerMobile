package com.altraplayer.mobile.data.radio

import android.util.Log
import com.altraplayer.mobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * KEXP 90.3 FM (Seattle) is a single always-on stream, not a directory like
 * SomaFM, so [stations] just returns one fixed [RadioStation] whose
 * [RadioStation.streamUrl] is already resolved (no `.pls` to fetch). History
 * comes from KEXP's public plays API.
 *
 * Endpoints (public, no key, HTTPS):
 *  - `https://api.kexp.org/v2/plays/?format=json&limit=<n>&ordering=-airdate` — recent plays
 */
class KexpClient {

    fun stations(): List<RadioStation> = listOf(
        RadioStation(
            serviceId = RadioService.KEXP.id,
            id = "kexp",
            title = "KEXP 90.3 FM",
            description = "Seattle's independent, listener-powered music discovery station",
            // Local drawable (KEXP has no station artwork API) — see res/drawable/kexp.png.
            imageUrl = "android.resource://${BuildConfig.APPLICATION_ID}/drawable/kexp",
            playlistUrl = null,
            streamUrl = STREAM_URL,
        ),
    )

    /** Fetch KEXP's recently-played history (newest first). */
    suspend fun history(): List<RadioTrack> = withContext(Dispatchers.IO) {
        val body = httpGet(PLAYS_URL) ?: return@withContext emptyList()
        try {
            val results = JSONObject(body).getJSONArray("results")
            buildList {
                for (i in 0 until results.length()) {
                    val p = results.getJSONObject(i)
                    if (p.optString("play_type") != "trackplay") continue
                    add(
                        RadioTrack(
                            title = p.optString("song"),
                            artist = p.optString("artist"),
                            album = p.optString("album"),
                            dateSec = parseAirdateSec(p.optString("airdate")),
                        ),
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "failed to parse plays: ${e.message}")
            emptyList()
        }
    }

    private fun parseAirdateSec(airdate: String): Long =
        try {
            java.time.OffsetDateTime.parse(airdate).toEpochSecond()
        } catch (e: Exception) {
            0L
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

    companion object {
        private const val TAG = "KexpClient"

        /** 160kbps AAC-LC — KEXP's higher-quality official stream (see kexp.org/streaming-urls). */
        private const val STREAM_URL = "https://kexp.streamguys1.com/kexp160.aac"
        private const val PLAYS_URL = "https://api.kexp.org/v2/plays/?format=json&limit=30&ordering=-airdate"
    }
}
