package com.altraplayer.mobile.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListenCounterTest {
    private var clock = 0L
    private val counter = ListenCounter { clock }

    @Test fun countsAtHalfOfPlayingTime() {
        counter.onItemChanged("1", 200_000, isPlaying = true)
        clock = 99_000
        assertNull(counter.check())
        clock = 100_000
        assertEquals("1", counter.check())
        clock = 190_000
        assertNull(counter.check()) // once per item
    }

    @Test fun pausedTimeDoesNotCount() {
        counter.onItemChanged("1", 200_000, isPlaying = true)
        clock = 60_000
        assertNull(counter.onIsPlayingChanged(false))
        clock = 500_000 // long pause
        counter.onIsPlayingChanged(true)
        clock = 539_000
        assertNull(counter.check())
        clock = 540_000
        assertEquals("1", counter.check())
    }

    @Test fun skippedEarlyNeverCounts() {
        counter.onItemChanged("1", 200_000, isPlaying = true)
        clock = 10_000
        assertNull(counter.onItemChanged("2", 200_000, isPlaying = true))
        clock = 110_000
        assertEquals("2", counter.check())
    }

    @Test fun outgoingItemIsSettledOnTransition() {
        counter.onItemChanged("1", 200_000, isPlaying = true)
        clock = 150_000 // no tick ran in between (e.g. a delayed handler)
        assertEquals("1", counter.onItemChanged("2", 200_000, isPlaying = true))
    }

    @Test fun restoredQueueWithoutPlayingNeverCounts() {
        counter.onItemChanged("1", 200_000, isPlaying = false)
        clock = 1_000_000
        assertNull(counter.check())
        assertNull(counter.onItemChanged("2", 200_000, isPlaying = false))
    }

    @Test fun repeatOneCountsEachLoop() {
        counter.onItemChanged("1", 100_000, isPlaying = true)
        clock = 100_000
        assertEquals("1", counter.check())
        counter.onItemChanged("1", 100_000, isPlaying = true)
        clock = 150_000
        assertEquals("1", counter.check())
    }

    @Test fun unknownDurationWaitsForPlayer() {
        counter.onItemChanged("1", 0, isPlaying = true)
        clock = 300_000
        assertNull(counter.check())
        counter.onDurationKnown(200_000)
        assertEquals("1", counter.check())
    }
}
