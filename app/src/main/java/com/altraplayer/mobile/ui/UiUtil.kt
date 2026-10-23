package com.altraplayer.mobile.ui

import androidx.compose.runtime.compositionLocalOf
import com.altraplayer.mobile.playback.PlaybackConnection
import java.util.concurrent.TimeUnit

/** Provided at the app root so any screen can issue playback commands. */
val LocalPlayback = compositionLocalOf<PlaybackConnection> {
    error("PlaybackConnection not provided")
}

/**
 * Navigates to the lyrics screen for a song id. Provided at the app root like
 * [LocalPlayback] because the per-row context menu that uses it lives deep
 * inside `SongList`, which every browser/detail/search screen shares — threading
 * a callback through all of them for one menu entry isn't worth the churn.
 */
val LocalOpenLyrics = compositionLocalOf<(Long) -> Unit> {
    error("Lyrics navigation not provided")
}

/** Format milliseconds as m:ss (or h:mm:ss for long tracks). */
fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(ms)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}
