package com.altraplayer.mobile.remote

import android.content.ContentResolver
import android.net.Uri
import android.os.Handler
import android.util.Base64
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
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
 *   {"type":"auth","token":"ABC123"}
 *   {"type":"command","action":"play|pause|toggle|stop|next|previous|playindex|
 *                                seek|volume|shuffle|repeat","value":<number?>}
 *   {"type":"status"} / {"type":"queue"}         request a fresh snapshot
 *   {"type":"art","id":"<artId>"}                 request album-art bytes
 * Server -> client: auth_ok, error, status, queue, art (see the build* helpers).
 *
 * Threading: Java-WebSocket invokes callbacks on its own worker threads, but the
 * [player] may only be touched on its application thread — every player read or
 * write is marshalled through [mainHandler]. Album-art IO does not touch the
 * player, so it runs inline on the socket thread.
 */
class RemoteControlServer(
    port: Int,
    private val player: Player,
    private val mainHandler: Handler,
    private val contentResolver: ContentResolver,
    private val tokenProvider: () -> String,
) : WebSocketServer(InetSocketAddress(port)) {

    private class Session {
        @Volatile var authenticated = false
        var invalidCount = 0
    }

    init {
        isReuseAddr = true
        connectionLostTimeout = 30 // seconds; sends pings to keep NAT/socket alive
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
            "status" -> if (session.authenticated) postMain { send(conn, buildStatus()) }
            "queue" -> if (session.authenticated) postMain { send(conn, buildQueue()) }
            "art" -> if (session.authenticated) handleArt(conn, msg.optString("id"))
            else -> bumpInvalid(conn, session)
        }
    }

    // --- Broadcast (called by the host service on player events) ---

    fun broadcastStatus() = postMain { sendToAuthed(buildStatus()) }
    fun broadcastQueue() = postMain { sendToAuthed(buildQueue()) }

    /** Close every connection (e.g. after the pairing token is rotated) without rebinding. */
    fun kickAll() {
        for (c in connections) {
            try { c.close() } catch (_: Exception) {}
        }
    }

    private fun sendToAuthed(json: String) {
        // getConnections() returns a copy, safe to iterate off-thread.
        for (c in connections) {
            if (c.getAttachment<Session>()?.authenticated == true) send(c, json)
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
        session.authenticated = true
        send(conn, JSONObject().put("type", "auth_ok").toString())
        // Push initial state + queue so the client has something to render.
        postMain {
            send(conn, buildStatus())
            send(conn, buildQueue())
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
                else -> return@postMain
            }
            // Acknowledge with resulting state so the remote UI updates promptly.
            sendToAuthed(buildStatus())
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
        val state = when {
            player.mediaItemCount == 0 -> "stopped"
            player.isPlaying -> "playing"
            else -> "paused"
        }
        val durationMs = player.duration
        val durationSec = if (durationMs == C.TIME_UNSET) 0.0 else durationMs.coerceAtLeast(0) / 1000.0
        return JSONObject().apply {
            put("type", "status")
            put("state", state)
            put("currentTrack", md?.title?.toString() ?: "")
            put("artist", md?.artist?.toString() ?: "")
            put("album", md?.albumTitle?.toString() ?: "")
            put("position", player.currentPosition.coerceAtLeast(0) / 1000.0)
            put("duration", durationSec)
            put("volume", player.volume.toDouble())
            put("shuffle", player.shuffleModeEnabled)
            put("repeat", repeatToProtocol(player.repeatMode))
        }.toString()
    }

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
            put("currentIndex", if (player.mediaItemCount == 0) -1 else player.currentMediaItemIndex)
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
