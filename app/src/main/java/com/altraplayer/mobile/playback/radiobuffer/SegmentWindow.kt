package com.altraplayer.mobile.playback.radiobuffer

import java.util.Locale

/**
 * The sliding window of recorded segments, the HLS playlist that describes it, and the track
 * titles heard during it. Times are microseconds of *recorded audio* since the recording began
 * (not wall-clock), so dropouts and pauses in recording don't open holes in the timeline.
 *
 * Not thread-safe; [RadioRecording] guards it.
 */
class SegmentWindow {

    data class Segment(val sequence: Long, val startUs: Long, val durationUs: Long, val extension: String)

    private val segments = ArrayDeque<Segment>()

    // Out of the playlist but still readable: the player may be about to load one it saw in the
    // previous playlist, and needs their start times to place its position.
    private val retired = ArrayDeque<Segment>()
    private val titles = ArrayDeque<Pair<Long, String>>()
    private var nextSequence = 0L

    var endUs = 0L
        private set
    val count get() = segments.size
    val startUs get() = segments.firstOrNull()?.startUs ?: endUs
    val durationUs get() = endUs - startUs

    /**
     * Adds a finished segment, keeping at least [retentionUs] of audio. Returns the new segment
     * and the ones whose files can now be deleted.
     */
    fun append(durationUs: Long, extension: String, retentionUs: Long): Pair<Segment, List<Segment>> {
        val added = Segment(nextSequence++, endUs, durationUs, extension)
        segments.addLast(added)
        endUs += durationUs
        while (segments.size > MIN_SEGMENTS && this.durationUs - segments.first().durationUs >= retentionUs) {
            retired.addLast(segments.removeFirst())
        }
        val expired = buildList { while (retired.size > RETIRED_SEGMENTS) add(retired.removeFirst()) }
        // Keep the title already playing when the window starts.
        while (titles.size > 1 && titles[1].first <= startUs) titles.removeFirst()
        return added to expired
    }

    fun addTitle(atUs: Long, title: String) {
        if (titles.lastOrNull()?.second != title) titles.addLast(atUs to title)
    }

    fun titleAt(timeUs: Long): String? = titles.lastOrNull { it.first <= timeUs }?.second

    /** Where segment [sequence] starts, if it is still known. */
    fun startOf(sequence: Long): Long? =
        (segments.firstOrNull { it.sequence == sequence } ?: retired.firstOrNull { it.sequence == sequence })?.startUs

    /** A live HLS media playlist whose segment uris are [uriPrefix] + "<sequence>.<ext>". */
    fun playlist(uriPrefix: String): String = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:").append(TARGET_SECONDS).append('\n')
        append("#EXT-X-MEDIA-SEQUENCE:").append(segments.firstOrNull()?.sequence ?: 0).append('\n')
        for (s in segments) {
            append("#EXTINF:").append(String.format(Locale.US, "%.6f", s.durationUs / 1e6)).append(",\n")
            append(uriPrefix).append(s.sequence).append('.').append(s.extension).append('\n')
        }
    }

    companion object {
        /** Segments are cut at the first frame boundary past this; playback sits ~3 behind live. */
        const val TARGET_SECONDS = 2
        private const val MIN_SEGMENTS = 5
        private const val RETIRED_SEGMENTS = 15
    }
}
