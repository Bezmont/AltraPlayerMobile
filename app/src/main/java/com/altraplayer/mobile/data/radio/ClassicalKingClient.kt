package com.altraplayer.mobile.data.radio

import com.altraplayer.mobile.BuildConfig

/**
 * Classical KING FM 98.1 (Seattle) is a single always-on stream, not a directory
 * like SomaFM, so [stations] just returns one fixed [RadioStation] whose
 * [RadioStation.streamUrl] is already resolved (no `.pls` to fetch). KING FM has
 * no public now-playing API, so history is always empty.
 */
class ClassicalKingClient {

    fun stations(): List<RadioStation> = listOf(
        RadioStation(
            serviceId = RadioService.CLASSICAL_KING.id,
            id = "king-fm",
            title = "Classical KING FM",
            description = "Classical music for the Pacific Northwest, 98.1 FM Seattle",
            // Local drawable (KING FM has no station artwork API) — see res/drawable/king.png.
            imageUrl = "android.resource://${BuildConfig.APPLICATION_ID}/drawable/king",
            playlistUrl = null,
            streamUrl = STREAM_URL,
        ),
    )

    companion object {
        /** 128kbps AAC — the station's main Icecast mount (classicalking.streamguys1.com). */
        private const val STREAM_URL = "https://classicalking.streamguys1.com/king-fm-aac-128k"
    }
}
