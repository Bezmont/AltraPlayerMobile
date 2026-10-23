package com.altraplayer.mobile.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * In-process band equalizer, run inside ExoPlayer's `DefaultAudioSink` chain
 * before audio reaches the platform. Replaces `android.media.audiofx.Equalizer`,
 * whose vendor implementation can silence an output outright (seen on One UI 8:
 * the NXP bundle EQ zeroed the A2DP stream to AirPods the moment it was enabled,
 * while speaker/USB/car were fine) — a bug no app-side code could work around.
 *
 * Bands are RBJ-cookbook biquads: a low shelf on the first band, a high shelf on
 * the last, peaking filters between. Handles 16-bit and float PCM (what the sink
 * hands user processors); any other encoding passes through untouched.
 *
 * [setParams] is called from the main thread while [queueInput] runs on the
 * playback thread, so parameters are published as one immutable snapshot and
 * picked up at the next buffer.
 */
class EqAudioProcessor(private val centerFreqsHz: List<Int>) : BaseAudioProcessor() {

    private class Params(val enabled: Boolean, val gainsMb: IntArray)

    @Volatile private var params = Params(enabled = false, gainsMb = IntArray(centerFreqsHz.size))
    private var appliedParams: Params? = null

    // Per band: b0, b1, b2, a1, a2 (normalized by a0).
    private val coeffs = Array(centerFreqsHz.size) { DoubleArray(5) }
    // Per channel, per band: transposed direct form II state (z1, z2).
    private var state = Array(0) { DoubleArray(0) }
    private var bypass = true

    fun setParams(enabled: Boolean, gainsMb: List<Int>) {
        params = Params(enabled, IntArray(centerFreqsHz.size) { gainsMb.getOrElse(it) { 0 } })
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> inputAudioFormat
            else -> AudioFormat.NOT_SET
        }

    override fun onFlush() {
        state = Array(inputAudioFormat.channelCount) { DoubleArray(centerFreqsHz.size * 2) }
        appliedParams = null
    }

    override fun onReset() {
        state = Array(0) { DoubleArray(0) }
        appliedParams = null
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val p = params
        if (p !== appliedParams) applyParams(p)

        val output = replaceOutputBuffer(remaining)
        if (bypass) {
            output.put(inputBuffer)
            output.flip()
            return
        }

        val channels = inputAudioFormat.channelCount
        val float = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        var channel = 0
        while (input.hasRemaining()) {
            val x = if (float) input.float.toDouble() else input.short / 32768.0
            val y = process(x, state[channel]).coerceIn(-1.0, 1.0)
            if (float) {
                output.putFloat(y.toFloat())
            } else {
                output.putShort((y * 32767.0).toInt().toShort())
            }
            channel = (channel + 1) % channels
        }
        output.flip()
    }

    private fun process(sample: Double, z: DoubleArray): Double {
        var x = sample
        for (band in coeffs.indices) {
            val c = coeffs[band]
            val i = band * 2
            val y = c[0] * x + z[i]
            z[i] = c[1] * x - c[3] * y + z[i + 1]
            z[i + 1] = c[2] * x - c[4] * y
            x = y
        }
        return x
    }

    private fun applyParams(p: Params) {
        val wasBypassed = bypass
        bypass = !p.enabled || p.gainsMb.all { it == 0 }
        // Leaving bypass with stale filter memory would pop; start from silence.
        if (wasBypassed && !bypass) state.forEach { it.fill(0.0) }
        val fs = inputAudioFormat.sampleRate.toDouble()
        centerFreqsHz.forEachIndexed { band, hz ->
            computeBand(coeffs[band], band, hz.toDouble(), p.gainsMb[band] / 100.0, fs)
        }
        appliedParams = p
    }

    private fun computeBand(c: DoubleArray, band: Int, f0: Double, gainDb: Double, fs: Double) {
        // A band at or above Nyquist (low sample rates) can't be realized: leave it flat.
        if (gainDb == 0.0 || f0 >= fs * 0.45) {
            c[0] = 1.0; c[1] = 0.0; c[2] = 0.0; c[3] = 0.0; c[4] = 0.0
            return
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * f0 / fs
        val cosW = cos(w0)
        val sinW = sin(w0)
        val b0: Double; val b1: Double; val b2: Double
        val a0: Double; val a1: Double; val a2: Double
        when (band) {
            0 -> { // Low shelf, slope 1.
                val k = 2.0 * sqrt(a) * (sinW / 2.0 * sqrt(2.0))
                b0 = a * ((a + 1) - (a - 1) * cosW + k)
                b1 = 2 * a * ((a - 1) - (a + 1) * cosW)
                b2 = a * ((a + 1) - (a - 1) * cosW - k)
                a0 = (a + 1) + (a - 1) * cosW + k
                a1 = -2 * ((a - 1) + (a + 1) * cosW)
                a2 = (a + 1) + (a - 1) * cosW - k
            }
            centerFreqsHz.lastIndex -> { // High shelf, slope 1.
                val k = 2.0 * sqrt(a) * (sinW / 2.0 * sqrt(2.0))
                b0 = a * ((a + 1) + (a - 1) * cosW + k)
                b1 = -2 * a * ((a - 1) + (a + 1) * cosW)
                b2 = a * ((a + 1) + (a - 1) * cosW - k)
                a0 = (a + 1) - (a - 1) * cosW + k
                a1 = 2 * ((a - 1) - (a + 1) * cosW)
                a2 = (a + 1) - (a - 1) * cosW - k
            }
            else -> { // Peaking; Q ~0.7 spans the ~2-octave gap between centers.
                val alpha = sinW / (2.0 * PEAK_Q)
                b0 = 1 + alpha * a
                b1 = -2 * cosW
                b2 = 1 - alpha * a
                a0 = 1 + alpha / a
                a1 = -2 * cosW
                a2 = 1 - alpha / a
            }
        }
        c[0] = b0 / a0; c[1] = b1 / a0; c[2] = b2 / a0; c[3] = a1 / a0; c[4] = a2 / a0
    }

    private companion object {
        const val PEAK_Q = 0.7
    }
}
