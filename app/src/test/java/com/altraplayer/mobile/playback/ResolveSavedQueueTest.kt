package com.altraplayer.mobile.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class ResolveSavedQueueTest {
    private val library = mapOf(1L to "a", 3L to "c", 4L to "d", 6L to "f")
    private val saved = listOf(1L, 2L, 3L, 4L, 5L, 6L) // 2 and 5 are no longer in the library

    @Test fun keepsTheSavedTrackWhenEarlierOnesAreGone() =
        assertEquals(listOf("a", "c", "d", "f") to 2, resolveSavedQueue(saved, 3, library)) // id 4

    @Test fun movesToTheNextSurvivorWhenTheSavedTrackIsGone() =
        assertEquals(1, resolveSavedQueue(saved, 1, library).second) // id 2 gone -> id 3

    @Test fun clampsWhenEverythingAfterIsGone() =
        assertEquals(1, resolveSavedQueue(listOf(1L, 3L, 9L), 2, library).second)

    @Test fun emptyWhenNothingSurvives() =
        assertEquals(emptyList<String>() to 0, resolveSavedQueue(listOf(8L, 9L), 1, library))
}
