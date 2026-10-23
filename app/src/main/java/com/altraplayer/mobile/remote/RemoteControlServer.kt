package com.altraplayer.mobile.remote

import android.content.ContentResolver
import android.net.Uri
import android.os.Handler
import android.util.Base64
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.extractor.metadata.icy.IcyInfo
import com.altraplayer.mobile.playback.PlaybackConnection
import com.altraplayer.mobile.playback.RADIO_ID_PREFIX
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress

/**
 * WebSocket server that exposes playback for remote control, speaking the exact
 * JSON protocol of the desktop AltraPlayer (see its `Services/Remote/`), so the
 * same remote clients work against either app.
 *
 * Wire format (client -> server):
 *   {"type":"auth","token":"ABC123","subscribe":["status","art"]}
 *   {"type":"subscribe","channels":[...]}         change channels mid-session
 *   {"type":"command","action":"play|pause|toggle|stop|next|previous|playindex|
 *                                seek|volume|shuffle|repeat|playtype","value":<number?>}
 *   {"type":"status"} / {"type":"queue"}         request a fresh snapshot
 *   {"type":"art","id":"<artId>"}                 request album-art bytes
 * Server -> client: auth_ok, error, status, queue, queueindex, art (see the build* helpers).
 *
 * Traffic discipline, mirroring the desktop app so thin clients (the Wear app) stay responsive:
 *   - `subscribe` names the push channels a client wants. Absent means everything, so clients
 *     written before subscriptions keep working unchanged. A snapshot is not even built when no
 *     connected client subscribes to its channel.
 *   - A moving now-playing index sends the tiny `queueindex` frame, NEVER the whole queue.
 *     Re-sending every item to convey one integer on each track change was the single largest
 *     source of remote traffic.
 *   - An explicit {"type":"queue"} pull is always answered, subscription or not — that is how a
 *     thin client fetches the queue on demand instead of receiving standing pushes.
 *
 * `playtype` (value 0=library/1=radio sets, omitted toggles) is two-way but
 * pick-nothing, mirroring the desktop app: switching to radio always resumes
 * the last-played station ([PlaybackConnection.enterRadioMode]) with no remote
 * station browsing/selection. If there's no last station (or it fails to
 * resolve), Now Playing instead shows a "No station loaded" placeholder.
 *
 * Threading: Java-WebSocket invokes callbacks on its own worker threads, but the
 * [player] may only be touched on its application thread — every player read or
 * write is marshalled through [mainHandler]. Album-art IO does not touch the
 * player, so it runs inline on the socket thread. [playback] (used only by the
 * `playtype` command, which drives the same underlying player through its own
 * [androidx.media3.session.MediaController]) must likewise only be touched from
 * [postMain].
 */
class RemoteControlServer(
    port: Int,
    private val player: Player,
    private val playback: PlaybackConnection,
    private val mainHandler: Handler,
    private val contentResolver: ContentResolver,
    private val tokenProvider: () -> String,
) : WebSocketServer(InetSocketAddress(port)) {

    private class Session {
        @Volatile var authenticated = false

        /** Channels this client wants pushed; defaults to everything (pre-subscription behaviour). */
        @Volatile var channels: Set<Channel> = Channel.ALL
        var invalidCount = 0
    }

    /**
     * A server push channel a client can subscribe to. The queue snapshot dwarfs every other
     * frame, so a client that renders no queue asks for [Status] (+[Art]) only.
     */
    enum class Channel(val wireName: String) {
        Status("status"),
        Queue("queue"),
        Art("art");

        companion object {
            val ALL: Set<Channel> = entries.toSet()

            /**
             * Wire names to channels. A null array means the field was absent, which means
             * "everything"; an explicitly empty array legitimately means "push me nothing".
             * Unknown names are ignored.
             */
            fun parse(names: JSONArray?): Set<Channel> {
                if (names == null) return ALL
                val result = mutableSetOf<Channel>()
                for (i in 0 until names.length()) {
                    val wire = names.optString(i).lowercase()
                    entries.firstOrNull { it.wireName == wire }?.let(result::add)
                }
                return result
            }
        }
    }

    // Live "Artist - Title" parsed from the current radio stream's ICY metadata,
    // mirroring PlaybackConnection's own ICY listener (this server wraps the same
    // ExoPlayer instance directly, so it needs its own listener rather than
    // reusing that one). Cleared on every media item change so a stale title from
    // a previous station/song never leaks into a fresh one.
    @Volatile private var radioIcyTitle: String? = null

    private val metadataListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            radioIcyTitle = null
        }

        override fun onMetadata(metadata: Metadata) {
            if (player.currentMediaItem?.mediaId?.startsWith(RADIO_ID_PREFIX) != true) return
            for (i in 0 until metadata.length()) {
                (metadata.get(i) as? IcyInfo)?.title?.takeIf { it.isNotBlank() }?.let {
                    radioIcyTitle = it
                }
            }
        }
    }

    init {
        isReuseAddr = true
        connectionLostTimeout = 30 // seconds; sends pings to keep NAT/socket alive
        // Constructed off the player's application thread (see PlaybackService's
        // restart thread), so marshal the listener registration like every other
        // player touch in this class.
        postMain { player.addListener(metadataListener) }
    }

    /** Detach from [player] before this server is discarded, so restarts don't stack listeners. */
    override fun stop(timeout: Int) {
        postMain { player.removeListener(metadataListener) }
        super.stop(timeout)
    }

    override fun onStart() {
        Log.i(TAG, "Remote server listening on 0.0.0.0:$port")
    }

    override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
        conn.setAttachment(Session())
        Log.i(TAG, "client connected: ${conn.remoteSocketAddress}")
    }

    override fun onClose(conn: WebSocket, code: Int, reason: String?, remote: Boolean) {
        Log.i(TAG, "client disconnected: ${conn.remoteSocketAddress} ($code)")
    }

    override fun onError(conn: WebSocket?, ex: Exception) {
        Log.w(TAG, "socket error: ${ex.message}")
    }

    override fun onMessage(conn: WebSocket, message: String) {
        val session = conn.getAttachment<Session>() ?: return
        val msg = try {
            JSONObject(message)
        } catch (_: Exception) {
            bumpInvalid(conn, session)
            return
        }
        when (msg.optString("type").lowercase()) {
            "auth" -> handleAuth(conn, session, msg)
            "command" -> {
                if (!session.authenticated) {
                    send(conn, error("not authenticated"))
                    conn.close()
                    return
                }
                handleCommand(msg)
            }
            "subscribe" -> if (session.authenticated) handleSubscribe(conn, session, msg)
            "status" -> if (session.authenticated) postMain { send(conn, buildStatus()) }
            // An explicit pull is answered even without the queue subscription.
            "queue" -> if (session.authenticated) postMain { send(conn, buildQueue()) }
            "art" -> if (session.authenticated) handleArt(conn, msg.optString("id"))
            else -> bumpInvalid(conn, session)
        }
    }

    // --- Broadcast (called by the host service on player events) ---

    fun broadcastStatus() {
        if (!anySubscriber(Channel.Status)) return
        postMain { sendToAuthed(buildStatus(), Channel.Status) }
    }

    /**
     * Full queue snapshot. Only for a real change to the item list — a track advance must use
     * [broadcastQueueIndex] instead. Skipped entirely when nothing subscribes to the queue, so
     * the (potentially large) JSON is never built for a status-only client.
     */
    fun broadcastQueue() {
        if (!anySubscriber(Channel.Queue)) return
        postMain { sendToAuthed(buildQueue(), Channel.Queue) }
    }

    /** The now-playing index moved, items unchanged — a few dozen bytes instead of the queue. */
    fun broadcastQueueIndex() {
        if (!anySubscriber(Channel.Queue)) return
        postMain { sendToAuthed(buildQueueIndex(), Channel.Queue) }
    }

    /** True when some authenticated client wants [channel]; guards building a snapshot for nobody. */
    private fun anySubscriber(channel: Channel): Boolean = connections.any { c ->
        c.getAttachment<Session>()?.let { it.authenticated && channel in it.channels } == true
    }

    /** Close every connection (e.g. after the pairing token is rotated) without rebinding. */
    fun kickAll() {
        for (c in connections) {
            try { c.close() } catch (_: Exception) {}
        }
    }

    private fun sendToAuthed(json: String, channel: Channel) {
        // getConnections() returns a copy, safe to iterate off-thread.
        for (c in connections) {
            val session = c.getAttachment<Session>() ?: continue
            if (session.authenticated && channel in session.channels) send(c, json)
        }
    }

    // --- Handlers ---

    private fun handleAuth(conn: WebSocket, session: Session, msg: JSONObject) {
        val expected = tokenProvider()
        val supplied = msg.optString("token")
        if (expected.isEmpty() || supplied != expected) {
            Log.w(TAG, "auth failed from ${conn.remoteSocketAddress}")
            send(conn, error("auth failed"))
            conn.close()
            return
        }
        // An absent "subscribe" field means everything, so pre-subscription clients are unchanged.
        session.channels = Channel.parse(msg.optJSONArray("subscribe"))
        session.authenticated = true
        send(conn, JSONObject().put("type", "auth_ok").toString())
        // Push initial state so the client has something to render — but only what it asked for.
        postMain {
            if (Channel.Status in session.channels) send(conn, buildStatus())
            if (Channel.Queue in session.channels) send(conn, buildQueue())
        }
    }

    /**
     * Runtime subscription change: {"type":"subscribe","channels":[...]}. Replaces the set
     * wholesale. Newly adding the queue channel gets an immediate snapshot, so the client is not
     * left blank until the next queue mutation.
     */
    private fun handleSubscribe(conn: WebSocket, session: Session, msg: JSONObject) {
        // Unlike auth, an absent list here is meaningless — ignore rather than silently widening.
        val names = msg.optJSONArray("channels") ?: run {
            bumpInvalid(conn, session)
            return
        }
        val previous = session.channels
        session.channels = Channel.parse(names)
        if (Channel.Queue in session.channels && Channel.Queue !in previous) {
            postMain { send(conn, buildQueue()) }
        }
    }

    private fun handleCommand(msg: JSONObject) {
        val action = msg.optString("action").lowercase()
        val value = if (msg.has("value")) msg.optDouble("value") else null
        postMain {
            when (action) {
                "play" -> player.play()
                "pause" -> player.pause()
                "toggle" -> if (player.isPlaying) player.pause() else player.play()
                "stop" -> { player.pause(); player.seekTo(0) }
                "next" -> player.seekToNextMediaItem()
                "previous", "prev" -> player.seekToPreviousMediaItem()
                "playindex" -> value?.let {
                    if (it.toInt() in 0 until player.mediaItemCount) {
                        player.seekToDefaultPosition(it.toInt())
                        player.play()
                    }
                }
                "seek" -> value?.let { player.seekTo((it * 1000).toLong().coerceAtLeast(0)) }
                "volume" -> value?.let { player.volume = it.toFloat().coerceIn(0f, 1f) }
                "shuffle" -> player.shuffleModeEnabled =
                    value?.let { it != 0.0 } ?: !player.shuffleModeEnabled
                "repeat" -> player.repeatMode =
                    if (value != null) protocolToRepeat(value.toInt()) else cycleRepeat(player.repeatMode)
                "playtype" -> {
                    val isRadioNow = player.currentMediaItem?.mediaId?.startsWith(RADIO_ID_PREFIX) == true ||
                        playback.radioNoStationLoaded.value
                    val goRadio = value?.let { it != 0.0 } ?: !isRadioNow
                    if (goRadio) {
                        // Async (resolves the last station over the network) — send
                        // one more status once it settles, on top of the immediate
                        // one below, so clients see the final playType promptly.
                        playback.enterRadioMode { postMain { sendToAuthed(buildStatus(), Channel.Status) } }
                    } else {
                        playback.exitRadioMode()
                    }
                }
                else -> return@postMain
            }
            // Acknowledge with resulting state so the remote UI updates promptly.
            sendToAuthed(buildStatus(), Channel.Status)
        }
    }

    private fun handleArt(conn: WebSocket, id: String) {
        if (id.isEmpty()) return
        val bytes = try {
            contentResolver.openInputStream(Uri.parse(id))?.use { it.readBytes() }
        } catch (_: Exception) {
            null
        }
        val reply = JSONObject().apply {
            put("type", "art")
            put("id", id)
            put("format", if (bytes != null) "image/jpeg" else JSONObject.NULL)
            put("data", if (bytes != null) Base64.encodeToString(bytes, Base64.NO_WRAP) else JSONObject.NULL)
        }
        send(conn, reply.toString())
    }

    // --- Snapshot builders (must run on the player thread) ---

    private fun buildStatus(): String {
        val md = player.currentMediaItem?.mediaMetadata
        // Radio mode can be active with no media item loaded at all — see
        // [PlaybackConnection.enterRadioMode]'s "No station loaded" placeholder.
        val noStationLoaded = playback.radioNoStationLoaded.value
        val isRadio = player.currentMediaItem?.mediaId?.startsWith(RADIO_ID_PREFIX) == true || noStationLoaded
        val state = when {
            player.mediaItemCount == 0 -> "stopped"
            player.isPlaying -> "playing"
            else -> "paused"
        }
        val durationMs = player.duration
        val durationSec = if (durationMs == C.TIME_UNSET) 0.0 else durationMs.coerceAtLeast(0) / 1000.0
        // Radio media items carry the station name (title) and provider (artist) as
        // metadata; prefer the live "Artist - Title" ICY tag when the stream reports
        // one, and fall back to just the station name when it doesn't (e.g. Classical
        // KING FM, which has no now-playing metadata at all).
        val (track, artist) = if (noStationLoaded) {
            "No station loaded" to ""
        } else if (isRadio) {
            val icy = radioIcyTitle
            val separatorIndex = icy?.indexOf(" - ") ?: -1
            when {
                separatorIndex > 0 -> icy!!.substring(0, separatorIndex).trim() to icy.substring(separatorIndex + 3).trim()
                !icy.isNullOrBlank() -> icy to ""
                else -> (md?.title?.toString() ?: "") to ""
            }
        } else {
            (md?.title?.toString() ?: "") to (md?.artist?.toString() ?: "")
        }
        return JSONObject().apply {
            put("type", "status")
            put("state", state)
            put("playType", if (isRadio) "radio" else "library")
            put("currentTrack", track)
            put("artist", artist)
            put("album", md?.albumTitle?.toString() ?: "")
            put("position", player.currentPosition.coerceAtLeast(0) / 1000.0)
            put("duration", durationSec)
            put("volume", player.volume.toDouble())
            put("shuffle", player.shuffleModeEnabled)
            put("repeat", repeatToProtocol(player.repeatMode))
        }.toString()
    }

    /** Just the now-playing index — the lightweight alternative to a whole [buildQueue]. */
    private fun buildQueueIndex(): String = JSONObject().apply {
        put("type", "queueindex")
        put("currentIndex", currentIndexOrNone())
    }.toString()

    private fun currentIndexOrNone(): Int =
        if (player.mediaItemCount == 0) -1 else player.currentMediaItemIndex

    private fun buildQueue(): String {
        val items = JSONArray()
        for (i in 0 until player.mediaItemCount) {
            val md = player.getMediaItemAt(i).mediaMetadata
            val durMs = md.extras?.getLong("durationMs", 0L) ?: 0L
            items.put(
                JSONObject().apply {
                    put("index", i)
                    put("title", md.title?.toString() ?: "")
                    put("artist", md.artist?.toString() ?: "")
                    put("duration", durMs / 1000.0)
                    put("artId", md.artworkUri?.toString() ?: JSONObject.NULL)
                },
            )
        }
        return JSONObject().apply {
            put("type", "queue")
            put("currentIndex", currentIndexOrNone())
            put("items", items)
        }.toString()
    }

    // --- Helpers ---

    private fun bumpInvalid(conn: WebSocket, session: Session) {
        session.invalidCount++
        if (session.invalidCount >= MAX_INVALID) conn.close()
    }

    private fun send(conn: WebSocket, json: String) {
        try {
            if (conn.isOpen) conn.send(json)
        } catch (_: Exception) {
            // Session went away mid-send; ignore.
        }
    }

    private fun postMain(block: () -> Unit) {
        mainHandler.post(block)
    }

    private fun error(message: String) =
        JSONObject().put("type", "error").put("error", message).toString()

    private fun repeatToProtocol(mode: Int): String = when (mode) {
        Player.REPEAT_MODE_ONE -> "one"
        Player.REPEAT_MODE_ALL -> "all"
        else -> "off"
    }

    private fun protocolToRepeat(value: Int): Int = when (value) {
        1 -> Player.REPEAT_MODE_ALL
        2 -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
    }

    /** OFF -> ALL -> ONE -> OFF, matching the app's own cycle. */
    private fun cycleRepeat(mode: Int): Int = when (mode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
    }

    companion object {
        private const val TAG = "RemoteServer"
        private const val MAX_INVALID = 5
    }
}
