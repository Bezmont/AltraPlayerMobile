package com.altraplayer.mobile.playback.radiobuffer

/**
 * Splits a raw internet-radio byte stream into whole audio frames, so it can be cut into
 * segments that join without a click. Handles the two framings the stations use: ADTS (AAC)
 * and MPEG layer III (MP3). Pure Kotlin — no Android imports — so it is unit tested on the JVM.
 *
 * A stream can be joined mid-frame, and the sync pattern can occur inside audio data, so the
 * first frame is only trusted once a second matching header follows it.
 */
class AudioFrameParser {

    enum class Format(val extension: String) { AAC("aac"), MP3("mp3") }

    /** What a frame header says. [samples] / [sampleRate] is the frame's playing time. */
    data class Header(val format: Format, val length: Int, val samples: Int, val sampleRate: Int)

    /** The stream's framing, once known. */
    var format: Format? = null
        private set

    /** Bytes thrown away hunting for a frame since the last good one. */
    var skippedBytes = 0
        private set

    private var buf = ByteArray(16 * 1024)
    private var start = 0
    private var end = 0
    private var locked = false

    /** Drops any partial frame; call when the connection was re-made. */
    fun reset() {
        start = 0
        end = 0
        locked = false
        skippedBytes = 0
    }

    /** Adds stream bytes and calls [onFrame] (array, offset, header) for each completed frame. */
    fun feed(data: ByteArray, offset: Int, length: Int, onFrame: (ByteArray, Int, Header) -> Unit) {
        append(data, offset, length)
        while (end - start >= HEADER_BYTES) {
            val header = parseHeader(buf, start)?.takeIf { format == null || it.format == format }
            if (header == null) {
                skip()
                continue
            }
            if (!locked) {
                // Wait for the following header before trusting this one.
                if (end - start < header.length + HEADER_BYTES) return
                val next = parseHeader(buf, start + header.length)
                if (next == null || next.format != header.format || next.sampleRate != header.sampleRate) {
                    skip()
                    continue
                }
                locked = true
                format = header.format
            }
            if (end - start < header.length) return
            onFrame(buf, start, header)
            start += header.length
            skippedBytes = 0
        }
    }

    private fun skip() {
        start++
        skippedBytes++
        locked = false
    }

    private fun append(data: ByteArray, offset: Int, length: Int) {
        if (end + length > buf.size) {
            val live = end - start
            val target = if (live + length > buf.size) ByteArray(maxOf(buf.size * 2, live + length)) else buf
            System.arraycopy(buf, start, target, 0, live)
            buf = target
            start = 0
            end = live
        }
        System.arraycopy(data, offset, buf, end, length)
        end += length
    }

    companion object {
        const val HEADER_BYTES = 7

        private val AAC_RATES = intArrayOf(
            96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350,
        )
        private val MP3_RATES_V1 = intArrayOf(44100, 48000, 32000)
        private val MP3_KBPS_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320)
        private val MP3_KBPS_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160)

        /** The frame header at [i] (needs [HEADER_BYTES] readable bytes), or null if there isn't one. */
        fun parseHeader(b: ByteArray, i: Int): Header? {
            fun u(n: Int) = b[i + n].toInt() and 0xFF
            if (u(0) != 0xFF || (u(1) and 0xE0) != 0xE0) return null
            return if ((u(1) and 0xF6) == 0xF0) {
                // ADTS: 12 sync bits, then layer bits that are always 0.
                val rate = AAC_RATES.getOrNull((u(2) shr 2) and 0x0F) ?: return null
                val length = ((u(3) and 0x03) shl 11) or (u(4) shl 3) or (u(5) shr 5)
                if (length <= HEADER_BYTES) return null
                val blocks = (u(6) and 0x03) + 1
                Header(Format.AAC, length, 1024 * blocks, rate)
            } else {
                val version = (u(1) shr 3) and 0x03 // 3 = MPEG 1, 2 = MPEG 2, 0 = MPEG 2.5
                val layer = (u(1) shr 1) and 0x03 // 1 = layer III
                if (version == 1 || layer != 1) return null
                val rateIndex = (u(2) shr 2) and 0x03
                val kbpsIndex = u(2) shr 4
                if (rateIndex == 3 || kbpsIndex == 0 || kbpsIndex == 15) return null
                val v1 = version == 3
                val rate = MP3_RATES_V1[rateIndex] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
                val kbps = (if (v1) MP3_KBPS_V1 else MP3_KBPS_V2)[kbpsIndex]
                val padding = (u(2) shr 1) and 0x01
                val length = (if (v1) 144 else 72) * kbps * 1000 / rate + padding
                Header(Format.MP3, length, if (v1) 1152 else 576, rate)
            }
        }
    }
}
