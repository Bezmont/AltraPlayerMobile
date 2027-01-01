package com.altraplayer.mobile.playback.radiobuffer

/**
 * Where playback sits in the radio buffer, measured back from live, which (unlike a position in
 * the window) stays put as the window slides.
 */
data class RadioRewind(val behindLiveMs: Long, val availableMs: Long) {
    val isLive get() = behindLiveMs == 0L

    companion object {
        /** Close enough to count as live; seeking this close goes to live proper. */
        const val LIVE_TOLERANCE_MS = 10_000L

        /**
         * How far playback that is already live may lag before it no longer counts. The live point
         * jumps a segment at a time while the position moves smoothly, and a station's opening
         * burst starts playback ~10 s back, so a single cutoff would flip every couple of seconds.
         */
        private const val LEAVE_LIVE_MS = 25_000L

        // The very oldest audio is about to be dropped; don't offer it.
        private const val OLDEST_MARGIN_MS = 4_000L

        /**
         * [livePositionMs] and [positionMs] are both positions in the player's current window;
         * [wasLive] is whether playback was live until now (true for a station just started).
         */
        fun of(positionMs: Long, livePositionMs: Long, wasLive: Boolean): RadioRewind {
            val available = (livePositionMs - OLDEST_MARGIN_MS).coerceAtLeast(0)
            val behind = livePositionMs - positionMs
            val isLive = behind <= if (wasLive) LEAVE_LIVE_MS else LIVE_TOLERANCE_MS
            return RadioRewind(if (isLive) 0 else behind.coerceAtMost(available), available)
        }

        /** The window position [behindLiveMs] back from live, or null for live itself. */
        fun positionFor(behindLiveMs: Long, livePositionMs: Long): Long? =
            if (behindLiveMs <= LIVE_TOLERANCE_MS || livePositionMs <= OLDEST_MARGIN_MS) {
                null
            } else {
                (livePositionMs - behindLiveMs).coerceAtLeast(OLDEST_MARGIN_MS)
            }
    }
}
