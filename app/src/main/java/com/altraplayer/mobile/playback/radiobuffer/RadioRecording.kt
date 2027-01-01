package com.altraplayer.mobile.playback.radiobuffer

import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Records one radio stream to a sliding window of segment files. This makes the only connection
 * to the station; the player reads the files back through [RadioBufferDataSource].
 *
 * [start] and [suspend] can alternate (recording stops during a long pause and picks up after
 * it); [release] is final and deletes the audio.
 */
class RadioRecording(
    val streamUrl: String,
    private val dir: File,
    private val retentionMinutes: () -> Int,
    private val onRunningChanged: (Boolean) -> Unit,
) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val window = SegmentWindow()
    private var session: Session? = null
    private var failure: IOException? = null
    private var released = false

    val isRunning: Boolean get() = lock.withLock { session != null }
    val hasFailed: Boolean get() = lock.withLock { failure != null }
    val isEmpty: Boolean get() = lock.withLock { window.count == 0 }

    /** The window has reached its full length, so each new segment pushes an old one out. */
    val isFull: Boolean get() = lock.withLock { window.durationUs >= retentionUs() }

    /** Starts (or restarts, after [suspend] or a failure) recording. No-op while running. */
    fun start() {
        lock.withLock {
            if (released || session != null) return
            failure = null
            val s = Session()
            session = s
            onRunningChanged(true)
            thread(name = "radio-recorder", block = s::run)
        }
    }

    /** Stops the connection but keeps what was recorded. */
    fun suspend() = stop(release = false)

    fun release() = stop(release = true)

    private fun stop(release: Boolean) {
        val s = lock.withLock {
            if (release) released = true
            val current = session
            session = null
            if (current != null) onRunningChanged(false)
            changed.signalAll()
            current
        }
        if (s == null && !release) return
        // Closing a TLS socket counts as network IO, so not on the caller's (main) thread.
        thread(name = "radio-recorder-stop") {
            s?.cancel()
            if (release) dir.deleteRecursively()
        }
    }

    // --- Reading (player's loader threads) ---

    /** The current playlist, waiting for the first segments if recording has only just begun. */
    fun awaitPlaylist(): ByteArray = lock.withLock {
        var left = TimeUnit.SECONDS.toNanos(PLAYLIST_WAIT_S)
        while (window.count < START_SEGMENTS) {
            checkUsable()
            if (left <= 0) throw IOException("no audio from station yet")
            left = try {
                changed.awaitNanos(left)
            } catch (_: InterruptedException) {
                throw InterruptedIOException()
            }
        }
        checkUsable()
        window.playlist(SEGMENT_URI_PREFIX).toByteArray()
    }

    private fun checkUsable() {
        if (released) throw IOException("recording released")
        failure?.let { throw IOException(it.message, it) }
    }

    fun segmentFile(name: String): File =
        File(dir, name).takeIf { it.isFile } ?: throw FileNotFoundException("segment $name is gone")

    /** Title playing [positionUs] into a playlist that starts at segment [firstSequence]. */
    fun titleAt(firstSequence: Long, positionUs: Long): String? = lock.withLock {
        window.titleAt((window.startOf(firstSequence) ?: window.startUs) + positionUs)
    }

    // --- Recording (own thread) ---

    // The setting may drop to 0 (off) mid-stream; that takes effect with the next station.
    private fun retentionUs() = TimeUnit.MINUTES.toMicros(retentionMinutes().coerceAtLeast(1).toLong())

    private inner class Session {
        @Volatile private var cancelled = false
        @Volatile private var connection: HttpURLConnection? = null
        private val parser = AudioFrameParser()
        private val pending = ByteArrayOutputStream(64 * 1024)
        private var pendingUs = 0.0
        private var lastAudioAt = SystemClock.elapsedRealtime()

        fun cancel() {
            cancelled = true
            connection?.disconnect()
        }

        fun run() {
            var attempt = 0
            while (!cancelled) {
                val before = lastAudioAt
                try {
                    record()
                } catch (e: PermanentException) {
                    fail(e)
                    return
                } catch (e: Exception) {
                    if (cancelled) return
                    Log.w(TAG, "stream interrupted: $e")
                }
                if (cancelled) return
                attempt = if (lastAudioAt > before) 0 else attempt + 1
                val outage = SystemClock.elapsedRealtime() - lastAudioAt
                if ((isEmpty && attempt >= FIRST_CONNECT_ATTEMPTS) || outage > GIVE_UP_MS) {
                    fail(IOException("station unreachable"))
                    return
                }
                Thread.sleep((1000L shl attempt.coerceAtMost(4)))
            }
        }

        private fun fail(e: IOException) {
            Log.e(TAG, "recording failed: ${e.message}")
            lock.withLock {
                if (session !== this) return
                session = null
                failure = e
                onRunningChanged(false)
                changed.signalAll()
            }
        }

        private fun record() {
            val conn = URL(streamUrl).openConnection() as HttpURLConnection
            connection = conn
            try {
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.setRequestProperty("Icy-MetaData", "1")
                // Compression would break the metadata interval.
                conn.setRequestProperty("Accept-Encoding", "identity")
                val code = conn.responseCode
                if (code in 400..499) throw PermanentException("station returned HTTP $code")
                if (code != 200) throw IOException("station returned HTTP $code")
                val icy = IcyDemuxer(conn.getHeaderField("icy-metaint")?.trim()?.toIntOrNull() ?: 0)
                parser.reset()
                val chunk = ByteArray(8 * 1024)
                conn.inputStream.use { input ->
                    while (!cancelled) {
                        val n = input.read(chunk)
                        if (n < 0) throw IOException("stream ended")
                        icy.feed(
                            chunk,
                            n,
                            onAudio = { b, off, len -> parser.feed(b, off, len, ::onFrame) },
                            onTitle = ::onTitle,
                        )
                        if (parser.skippedBytes > MAX_SKIP_BYTES) {
                            throw PermanentException("unsupported stream format (${conn.contentType})")
                        }
                    }
                }
            } finally {
                connection = null
                conn.disconnect()
            }
        }

        private fun onTitle(title: String) = lock.withLock {
            if (session === this) window.addTitle(window.endUs + pendingUs.toLong(), title)
        }

        private fun onFrame(b: ByteArray, offset: Int, header: AudioFrameParser.Header) {
            lastAudioAt = SystemClock.elapsedRealtime()
            pending.write(b, offset, header.length)
            pendingUs += header.samples * 1e6 / header.sampleRate
            if (pendingUs >= SegmentWindow.TARGET_SECONDS * 1e6) publish(header.format.extension)
        }

        private fun publish(extension: String) {
            lock.withLock {
                // A cancelled session must not write alongside its successor.
                if (session !== this) return
                val (added, expired) = window.append(pendingUs.toLong(), extension, retentionUs())
                dir.mkdirs()
                File(dir, "${added.sequence}.$extension").outputStream().use { pending.writeTo(it) }
                expired.forEach { File(dir, "${it.sequence}.${it.extension}").delete() }
                changed.signalAll()
            }
            pending.reset()
            pendingUs = 0.0
        }
    }

    private class PermanentException(message: String) : IOException(message)

    companion object {
        private const val TAG = "RadioRecording"
        const val SEGMENT_URI_PREFIX = "altraradio://segment/"
        private const val START_SEGMENTS = 2
        private const val PLAYLIST_WAIT_S = 30L
        private const val FIRST_CONNECT_ATTEMPTS = 3
        private const val GIVE_UP_MS = 5 * 60_000L
        private const val MAX_SKIP_BYTES = 256 * 1024
    }
}
