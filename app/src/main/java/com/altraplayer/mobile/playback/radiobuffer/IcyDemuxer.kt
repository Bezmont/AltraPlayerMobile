package com.altraplayer.mobile.playback.radiobuffer

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/**
 * Separates a Shoutcast/Icecast stream's audio from the metadata blocks interleaved every
 * [metaInterval] bytes (0 = none). Callbacks fire in stream order, so a title arrives exactly
 * where it applies in the audio.
 */
class IcyDemuxer(private val metaInterval: Int) {

    private var audioLeft = metaInterval
    private var metaLeft = 0
    private var meta = ByteArray(0)

    fun feed(data: ByteArray, length: Int, onAudio: (ByteArray, Int, Int) -> Unit, onTitle: (String) -> Unit) {
        if (metaInterval <= 0) {
            onAudio(data, 0, length)
            return
        }
        var i = 0
        while (i < length) {
            when {
                metaLeft > 0 -> {
                    val n = minOf(metaLeft, length - i)
                    System.arraycopy(data, i, meta, meta.size - metaLeft, n)
                    metaLeft -= n
                    i += n
                    if (metaLeft == 0) {
                        parseTitle(meta)?.let(onTitle)
                        audioLeft = metaInterval
                    }
                }
                audioLeft > 0 -> {
                    val n = minOf(audioLeft, length - i)
                    onAudio(data, i, n)
                    audioLeft -= n
                    i += n
                }
                else -> {
                    // One length byte, in units of 16; 0 means "nothing changed".
                    metaLeft = (data[i].toInt() and 0xFF) * 16
                    i++
                    if (metaLeft == 0) audioLeft = metaInterval else meta = ByteArray(metaLeft)
                }
            }
        }
    }

    companion object {
        private val TITLE = Regex("StreamTitle='(.*?)';", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        /** The non-blank stream title in a metadata block, or null. */
        fun parseTitle(block: ByteArray): String? {
            val text = try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(block)).toString()
            } catch (_: CharacterCodingException) {
                String(block, Charsets.ISO_8859_1)
            }
            return TITLE.find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
        }
    }
}
