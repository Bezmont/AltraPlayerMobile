package com.altraplayer.mobile.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SongIdRemapTest {
    private val a = "/storage/emulated/0/Music/A/a.flac"
    private val b = "/storage/emulated/0/Music/A/b.flac"

    @Test fun reindexedFileMovesToNewId() =
        assertEquals(mapOf(1L to 11L), songIdRemap(mapOf(1L to a, 2L to b), mapOf(11L to a, 2L to b)))

    @Test fun idStillPresentIsNeverMoved() =
        // id 1's file moved and a new file took its old path: MediaStore kept id 1, so leave it.
        assertEquals(emptyMap<Long, Long>(), songIdRemap(mapOf(1L to a), mapOf(1L to b, 7L to a)))

    @Test fun deletedFileHasNoTarget() =
        assertEquals(emptyMap<Long, Long>(), songIdRemap(mapOf(1L to a), mapOf(2L to b)))
}
