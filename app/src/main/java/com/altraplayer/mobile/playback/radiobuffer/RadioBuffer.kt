package com.altraplayer.mobile.playback.radiobuffer

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.altraplayer.mobile.playback.RADIO_ID_PREFIX
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * The rewindable radio buffer. As the player's [MediaSource.Factory] it catches every radio item,
 * however it was started (app, Android Auto, remote), and plays it as a live HLS stream over a
 * [RadioRecording]; everything else, and radio with the buffer set to 0 minutes, goes to
 * the default factory. The media item itself is untouched, so the rest of the app still sees the
 * station's own url.
 *
 * Owned by `PlaybackService`; call on the main thread.
 */
class RadioBuffer(private val context: Context) : MediaSource.Factory {

    /** Minutes of audio kept, 0 = play stations directly. */
    @Volatile var minutes: Int = DEFAULT_MINUTES

    /** The recording behind the current radio item, if it is buffered. */
    var recording: RadioRecording? = null
        private set

    private val delegate = DefaultMediaSourceFactory(context)
    private val root = File(context.cacheDir, "radio_buffer")

    // Playing audio keeps the device awake by itself; recording through a pause doesn't.
    private val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AltraPlayer:radio")
        .apply { setReferenceCounted(false) }

    @Suppress("DEPRECATION")
    private val wifiLock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "AltraPlayer:radio")
        .apply { setReferenceCounted(false) }

    init {
        // Nothing survives a restart: a recording only means something to the player it fed.
        val stale = root.listFiles().orEmpty()
        if (stale.isNotEmpty()) Thread { stale.forEach { it.deleteRecursively() } }.start()
    }

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val url = mediaItem.localConfiguration?.uri
        if (url == null || !mediaItem.mediaId.startsWith(RADIO_ID_PREFIX)) {
            return delegate.createMediaSource(mediaItem)
        }
        release()
        if (minutes <= 0) return delegate.createMediaSource(mediaItem)
        val rec = RadioRecording(
            streamUrl = url.toString(),
            dir = File(root, System.nanoTime().toString()),
            retentionMinutes = { minutes },
            onRunningChanged = ::holdLocks,
        )
        recording = rec
        return HlsMediaSource.Factory(DataSource.Factory { RadioBufferDataSource(rec) })
            // By default a playlist that stops growing for a few seconds is a fatal error; here
            // it just means the recorder is reconnecting or suspended.
            .setPlaylistTrackerFactory { dataSources, errorPolicy, parsers ->
                DefaultHlsPlaylistTracker(dataSources, errorPolicy, parsers, 1e6)
            }
            .createMediaSource(mediaItem)
    }

    fun release() {
        recording?.release()
        recording = null
    }

    /** The title that was on air at the player's current position. */
    fun titleAtPosition(player: Player): String? {
        val rec = recording ?: return null
        val playlist = (player.currentManifest as? HlsManifest)?.mediaPlaylist ?: return null
        return rec.titleAt(playlist.mediaSequence, player.currentPosition * 1000)
    }

    override fun getSupportedTypes(): IntArray = delegate.supportedTypes

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory = apply {
        delegate.setDrmSessionManagerProvider(provider)
    }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory = apply {
        delegate.setLoadErrorHandlingPolicy(policy)
    }

    private var holders = 0

    /** Counted, so an old recording stopping can't drop the locks a new one holds. */
    private fun holdLocks(running: Boolean) = synchronized(this) {
        holders += if (running) 1 else -1
        if (holders > 0) {
            if (!wakeLock.isHeld) wakeLock.acquire()
            if (!wifiLock.isHeld) wifiLock.acquire()
        } else {
            if (wakeLock.isHeld) wakeLock.release()
            if (wifiLock.isHeld) wifiLock.release()
        }
    }

    companion object {
        const val DEFAULT_MINUTES = 30
        const val MAX_MINUTES = 60
    }
}

/** Serves a [RadioRecording]'s segments by uri; any other uri is its playlist. */
private class RadioBufferDataSource(private val recording: RadioRecording) : BaseDataSource(/* isNetwork = */ false) {
    private var uri: Uri? = null
    private var input: InputStream? = null

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val length: Long
        val stream: InputStream
        if (dataSpec.uri.toString().startsWith(RadioRecording.SEGMENT_URI_PREFIX)) {
            val file = recording.segmentFile(dataSpec.uri.lastPathSegment.orEmpty())
            length = file.length()
            stream = file.inputStream()
        } else {
            val playlist = recording.awaitPlaylist()
            length = playlist.size.toLong()
            stream = ByteArrayInputStream(playlist)
        }
        input = stream
        stream.skip(dataSpec.position)
        transferStarted(dataSpec)
        return length - dataSpec.position
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val n = input!!.read(buffer, offset, length)
        if (n < 0) return C.RESULT_END_OF_INPUT
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        input?.let {
            input = null
            it.close()
            transferEnded()
        }
    }
}
