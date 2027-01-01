package com.altraplayer.mobile.playback.radiobuffer

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioBufferTest {

    /** 44.1 kHz ADTS frame of [length] bytes, filled with [fill]. */
    private fun aac(length: Int, fill: Int = 0) = ByteArray(length) { fill.toByte() }.also {
        it[0] = 0xFF.toByte()
        it[1] = 0xF1.toByte()
        it[2] = 0x50
        it[3] = (0x80 or (length shr 11)).toByte()
        it[4] = (length shr 3).toByte()
        it[5] = ((length and 7) shl 5 or 0x1F).toByte()
        it[6] = 0xFC.toByte()
    }

    /** 128 kbps 44.1 kHz MPEG-1 layer III frame. */
    private fun mp3() = ByteArray(417).also {
        it[0] = 0xFF.toByte()
        it[1] = 0xFB.toByte()
        it[2] = 0x90.toByte()
    }

    private fun parse(stream: ByteArray, chunk: Int): List<ByteArray> {
        val parser = AudioFrameParser()
        val out = mutableListOf<ByteArray>()
        var i = 0
        while (i < stream.size) {
            val n = minOf(chunk, stream.size - i)
            parser.feed(stream, i, n) { b, off, h -> out += b.copyOfRange(off, off + h.length) }
            i += n
        }
        return out
    }

    @Test
    fun `reads frame headers`() {
        assertEquals(
            AudioFrameParser.Header(AudioFrameParser.Format.AAC, 300, 1024, 44100),
            AudioFrameParser.parseHeader(aac(300), 0),
        )
        assertEquals(
            AudioFrameParser.Header(AudioFrameParser.Format.MP3, 417, 1152, 44100),
            AudioFrameParser.parseHeader(mp3(), 0),
        )
        assertNull(AudioFrameParser.parseHeader(ByteArray(7), 0))
    }

    @Test
    fun `finds frames when joining mid-frame, however the bytes are split`() {
        // The tail of a frame, containing a decoy sync word.
        val junk = ByteArray(50) { 7 }.also { aac(20).copyInto(it, 10, 0, 7) }
        val frames = listOf(aac(300, 1), aac(250, 2), aac(411, 3), aac(300, 4))
        val stream = frames.fold(junk) { acc, f -> acc + f }
        for (chunk in listOf(1, 7, 100, 5000)) {
            val got = parse(stream, chunk)
            assertEquals("chunk $chunk", frames.size, got.size)
            frames.zip(got).forEach { (a, b) -> assertArrayEquals(a, b) }
        }
    }

    @Test
    fun `recovers after corruption`() {
        val stream = mp3() + mp3() + ByteArray(33) { 9 } + mp3() + mp3()
        assertEquals(4, parse(stream, 64).size)
    }

    @Test
    fun `separates icy metadata from audio`() {
        val text = "StreamTitle='Don't Stop - Björk';StreamUrl='';".toByteArray()
        val blocks = (text.size + 15) / 16
        val block = byteArrayOf(blocks.toByte()) + text.copyOf(blocks * 16)
        val stream = byteArrayOf(1, 2, 3, 4) + block + byteArrayOf(5, 6, 7, 8) + byteArrayOf(0) + byteArrayOf(9)
        for (chunk in listOf(1, 3, 500)) {
            val audio = ByteArrayOutputStream()
            val titles = mutableListOf<Pair<Int, String>>()
            val icy = IcyDemuxer(4)
            stream.toList().chunked(chunk).forEach { part ->
                icy.feed(part.toByteArray(), part.size, audio::write) { titles += audio.size() to it }
            }
            assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9), audio.toByteArray())
            assertEquals(listOf(4 to "Don't Stop - Björk"), titles)
        }
        assertNull(IcyDemuxer.parseTitle("StreamTitle='';".toByteArray()))
    }

    @Test
    fun `window slides, keeping the retention length and the title already playing`() {
        val w = SegmentWindow()
        w.addTitle(0, "one")
        val expired = mutableListOf<SegmentWindow.Segment>()
        repeat(100) {
            if (it == 50) w.addTitle(w.endUs, "two")
            expired += w.append(2_000_000, "aac", retentionUs = 60_000_000).second
        }
        assertEquals(60_000_000, w.durationUs)
        assertEquals(140_000_000, w.startUs)
        assertEquals("two", w.titleAt(w.startUs))
        // Segments 0..69 left the playlist; the last 15 of those are still readable.
        assertEquals((0L..54L).toList(), expired.map { it.sequence })
        assertEquals(110_000_000L, w.startOf(55))
        assertNull(w.startOf(54))
        val playlist = w.playlist("x://")
        assertTrue(playlist.contains("#EXT-X-MEDIA-SEQUENCE:70\n#EXTINF:2.000000,\nx://70.aac\n"))
        assertEquals(30, playlist.lines().count { it.startsWith("x://") })
    }

    @Test
    fun `shortening the retention trims at the next segment`() {
        val w = SegmentWindow()
        repeat(100) { w.append(2_000_000, "mp3", 600_000_000) }
        w.append(2_000_000, "mp3", 60_000_000)
        assertEquals(60_000_000, w.durationUs)
    }

    @Test
    fun `rewind is measured back from live`() {
        assertEquals(RadioRewind(60_000, 596_000), RadioRewind.of(540_000, 600_000, wasLive = true))
        assertTrue(RadioRewind.of(592_000, 600_000, wasLive = false).isLive)
        assertTrue(RadioRewind.of(603_000, 600_000, wasLive = false).isLive)
        // Fell off the start while paused.
        assertEquals(596_000, RadioRewind.of(-20_000, 600_000, wasLive = true).behindLiveMs)
        assertEquals(0, RadioRewind.of(0, 2_000, wasLive = true).availableMs)
    }

    @Test
    fun `rewind targets stay inside the buffer`() {
        assertEquals(540_000L, RadioRewind.positionFor(60_000, 600_000))
        assertEquals(4_000L, RadioRewind.positionFor(900_000, 600_000))
        assertNull(RadioRewind.positionFor(5_000, 600_000))
        assertNull(RadioRewind.positionFor(-30_000, 600_000))
        assertNull(RadioRewind.positionFor(30_000, 2_000))
    }

    @Test
    fun `a station that starts behind the opening burst stays live`() {
        // Live moves 2 s at a time, the position smoothly, ~9.5-11.5 s apart.
        var state: RadioRewind? = null
        var flips = 0
        for (t in 0L..60_000L step 500) {
            val live = 11_500 + t / 2000 * 2000
            if (!RadioRewind.of(t, live, wasLive = false).isLive) flips++
            state = RadioRewind.of(t, live, state?.isLive ?: true)
            assertTrue("at $t", state.isLive)
        }
        assertTrue("the scenario should straddle the plain cutoff", flips in 1..120)
    }

    @Test
    fun `a short deliberate step back is not live`() {
        val back = RadioRewind.of(585_000, 600_000, wasLive = false)
        assertEquals(15_000, back.behindLiveMs)
        assertEquals(15_000, RadioRewind.of(585_500, 600_500, back.isLive).behindLiveMs)
    }
}
