package com.altraplayer.mobile.data.radio

/**
 * A streaming radio provider. SomaFM is a full station directory; KEXP and
 * Classical KING FM are single fixed streams. The browser's service selector
 * and the `serviceId` carried on every [RadioStation] are here so more
 * providers can be added without reshaping navigation or playback.
 */
enum class RadioService(
    val id: String,
    val displayName: String,
    /** Whether [RadioRepository.history] returns anything for this provider. */
    val supportsHistory: Boolean = false,
    /** True for providers with exactly one fixed stream (no station list to pick from). */
    val singleStation: Boolean = false,
) {
    SOMA_FM("soma", "SomaFM", supportsHistory = true),
    KEXP("kexp", "KEXP", supportsHistory = true, singleStation = true),
    CLASSICAL_KING("king", "Classical KING FM", singleStation = true),
    ;

    companion object {
        fun fromId(id: String?): RadioService = entries.firstOrNull { it.id == id } ?: SOMA_FM
    }
}

/**
 * A single station within a [RadioService]. [streamUrl] is the resolved, directly
 * playable audio URL; it is null until the provider's playlist (`.pls`) has been
 * resolved — [com.altraplayer.mobile.data.radio.RadioRepository.resolveStream]
 * fills it in lazily when the user starts a station.
 */
data class RadioStation(
    val serviceId: String,
    val id: String,
    val title: String,
    val description: String,
    val imageUrl: String?,
    /** Provider playlist (`.pls`) to resolve into a [streamUrl]. */
    val playlistUrl: String?,
    val streamUrl: String? = null,
    val listeners: Int = 0,
    /** Provider-reported currently-playing text, if any (used before ICY arrives). */
    val lastPlaying: String? = null,
)

/** One track in a station's recently-played history (newest first). */
data class RadioTrack(
    val title: String,
    val artist: String,
    val album: String,
    val dateSec: Long,
)
