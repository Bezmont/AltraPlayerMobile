package com.altraplayer.mobile.playback

/**
 * Decides when a track counts as played: once it has actually been *playing* for half its length.
 * Only playing time adds up, so a track skipped early, time spent paused, or a seek towards the end
 * adds nothing, and a restored queue (which loads a track without playing it) never counts.
 * Every time an item becomes current (a repeat-one loop included) it can count once.
 *
 * Pure logic on an injected clock so it can be unit-tested; [com.altraplayer.mobile.PlaybackService]
 * drives it from the real player, so plays count however playback was started (Bluetooth too).
 * Each method returns the media id that has just qualified, or null.
 */
internal class ListenCounter(private val now: () -> Long) {
    private var mediaId: String? = null
    private var durationMs = 0L
    private var listenedMs = 0L
    private var playingSince: Long? = null
    private var counted = false

    /** A new item became current (or the same one restarted). Settles the outgoing item first. */
    fun onItemChanged(id: String?, durationMs: Long, isPlaying: Boolean): String? {
        val finished = check()
        mediaId = id
        this.durationMs = durationMs
        listenedMs = 0
        counted = false
        playingSince = if (isPlaying) now() else null
        return finished
    }

    fun onIsPlayingChanged(isPlaying: Boolean): String? {
        val since = playingSince
        if (isPlaying) {
            if (since == null) playingSince = now()
            return null
        }
        if (since != null) {
            listenedMs += now() - since
            playingSince = null
        }
        return check()
    }

    /** The player learned the real length (when the item carried no duration hint). */
    fun onDurationKnown(ms: Long) {
        if (durationMs <= 0 && ms > 0) durationMs = ms
    }

    /** Polled while playing; returns the current item's id the first time it qualifies. */
    fun check(): String? {
        val id = mediaId ?: return null
        if (counted || durationMs <= 0) return null
        val total = listenedMs + (playingSince?.let { now() - it } ?: 0L)
        if (total * 2 < durationMs) return null
        counted = true
        return id
    }
}
