package com.primeott.app.presentation.watch

import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.RoomSyncResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

class WatchRoomSyncClient(
    private val httpClient: OkHttpClient,
    private val scope: CoroutineScope,
    private val wsBaseUrl: String,
    private val localUserId: String,
    private val localUserName: String,
    private val authToken: String,
    private val blockedUserIds: Set<String>,
    private val onChatMessageReceived: (ChatMessageModel) -> Unit,
    private val onEmojiReceived: (String) -> Unit,
    private val onSyncResultReceived: (RoomSyncResult) -> Unit,
    private val onRealtimePlaybackSync: (String, String, String, Boolean, Long, Long) -> Unit = { _, _, _, _, _, _ -> },
    private val onRemoteSpeakerChanged: (String, String, Boolean) -> Unit = { _, _, _ -> },
    private val onRemoteTypingChanged: (String, String, Boolean) -> Unit = { _, _, _ -> },
    private val onBinaryVoiceReceived: (String, ByteArray) -> Unit = { _, _ -> },
    private val onImmediateSyncRequested: () -> Unit = {},
    private val onPeerPresenceEvent: (String, String, Boolean) -> Unit = { _, _, _ -> },
    private val onForceMuteReceived: () -> Unit = {},
    private val onRoomClosedByHost: (String) -> Unit = {},
    private val onAdminBroadcastReceived: (String) -> Unit = {},
    private val onUserKickedReceived: (String) -> Unit = {},
    private val onConnectionStateChanged: (Boolean) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var webSocket: WebSocket? = null
    private var activeRoomCode: String = ""
    private val isManuallyDisconnected = AtomicBoolean(true)
    private val localIdBytes: ByteArray = localUserId.toByteArray(Charsets.UTF_8).let {
        if (it.size > 60) it.copyOf(60) else it
    }

    @Volatile
    var isWebSocketConnected: Boolean = false
        private set

    private var reconnectAttempt = 0

    private val pingRunnable = object : Runnable {
        override fun run() {
            if (isWebSocketConnected && !isManuallyDisconnected.get()) {
                try {
                    webSocket?.send("""{"type":"PING","ts":${System.currentTimeMillis()}}""")
                } catch (_: Exception) {}
                mainHandler.postDelayed(this, 15_000L)
            }
        }
    }

    private val reconnectRunnable = Runnable {
        if (!isManuallyDisconnected.get() && activeRoomCode.isNotEmpty()) {
            openWebSocketInternal(activeRoomCode)
        }
    }

    fun connectWebSocket(roomCode: String) {
        activeRoomCode = roomCode.uppercase()
        isManuallyDisconnected.set(false)
        reconnectAttempt = 0
        openWebSocketInternal(activeRoomCode)
    }

    private fun openWebSocketInternal(roomCode: String) {
        closeSocketOnly()
        val encodedName = Uri.encode(localUserName)
        val wsUrl = wsBaseUrl.trimEnd('/').replace("https://", "wss://").replace("http://", "ws://") +
            "/ws/room?roomId=$roomCode&userId=$localUserId&userName=$encodedName&token=$authToken"
        val req = Request.Builder().url(wsUrl).build()
        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isWebSocketConnected = true
                reconnectAttempt = 0
                mainHandler.removeCallbacks(reconnectRunnable)
                mainHandler.removeCallbacks(pingRunnable)
                mainHandler.postDelayed(pingRunnable, 15_000L)
                mainHandler.post { onConnectionStateChanged(true) }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                mainHandler.post { handleIncomingRealtimeEvent(text) }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                // Binary frame format: [1 byte senderIdLen][senderId UTF-8][u-law audio bytes]
                val arr = bytes.toByteArray()
                if (arr.size < 3) return
                val idLen = arr[0].toInt() and 0xFF
                if (idLen <= 0 || 1 + idLen >= arr.size) return
                val senderId = String(arr, 1, idLen, Charsets.UTF_8)
                if (senderId == localUserId || blockedUserIds.contains(senderId)) return
                val ulaw = arr.copyOfRange(1 + idLen, arr.size)
                // Direct background dispatch -> zero main-thread audio delay!
                onBinaryVoiceReceived(senderId, ulaw)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                handleSocketDisconnected()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                handleSocketDisconnected()
            }
        })
    }

    private fun handleSocketDisconnected() {
        val wasConnected = isWebSocketConnected
        isWebSocketConnected = false
        mainHandler.removeCallbacks(pingRunnable)
        if (wasConnected) {
            mainHandler.post { onConnectionStateChanged(false) }
        }
        if (!isManuallyDisconnected.get() && activeRoomCode.isNotEmpty()) {
            val delayMs = (1000L shl reconnectAttempt.coerceAtMost(3)).coerceAtMost(8000L)
            reconnectAttempt++
            mainHandler.removeCallbacks(reconnectRunnable)
            mainHandler.postDelayed(reconnectRunnable, delayMs)
        }
    }

    private fun closeSocketOnly() {
        mainHandler.removeCallbacks(pingRunnable)
        try {
            webSocket?.close(1000, "Reconnect")
            webSocket?.cancel()
        } catch (_: Exception) {}
        webSocket = null
        isWebSocketConnected = false
    }

    fun disconnectWebSocket() {
        isManuallyDisconnected.set(true)
        activeRoomCode = ""
        mainHandler.removeCallbacks(reconnectRunnable)
        closeSocketOnly()
        mainHandler.post { onConnectionStateChanged(false) }
    }

    fun sendBinaryVoiceFrame(ulawBytes: ByteArray): Boolean {
        if (!isWebSocketConnected) return false
        val ws = webSocket ?: return false
        val packet = ByteArray(1 + localIdBytes.size + ulawBytes.size)
        packet[0] = localIdBytes.size.toByte()
        System.arraycopy(localIdBytes, 0, packet, 1, localIdBytes.size)
        System.arraycopy(ulawBytes, 0, packet, 1 + localIdBytes.size, ulawBytes.size)
        return try {
            ws.send(packet.toByteString())
        } catch (_: Exception) {
            false
        }
    }

    fun broadcastRoomEvent(roomId: String, type: String, payload: JSONObject): Boolean {
        if (!isWebSocketConnected) return false
        val envelope = JSONObject().apply {
            put("type", type)
            put("roomId", roomId)
            put("senderId", localUserId)
            put("senderName", localUserName)
            put("sentAt", System.currentTimeMillis())
            put("data", payload)
        }
        return try {
            webSocket?.send(envelope.toString()) == true
        } catch (_: Exception) {
            false
        }
    }

    fun broadcastSpeakingState(roomCode: String, isSpeaking: Boolean) {
        val payload = JSONObject().apply {
            put("isSpeaking", isSpeaking)
        }
        broadcastRoomEvent(roomCode, "VOICE_SPEAKING", payload)
    }

    fun broadcastTypingState(roomCode: String, isTyping: Boolean) {
        val payload = JSONObject().apply {
            put("isTyping", isTyping)
        }
        broadcastRoomEvent(roomCode, "USER_TYPING", payload)
    }

    private fun handleIncomingRealtimeEvent(rawJson: String) {
        try {
            val env = JSONObject(rawJson)
            val type = env.optString("type")
            if (type == "PONG" || type == "PING") return

            val senderId = env.optString("senderId")
            val senderName = env.optString("senderName", "Viewer")
            val sentAt = env.optLong("sentAt", 0L)
            val data = env.optJSONObject("data") ?: JSONObject()

            if (senderId == localUserId || blockedUserIds.contains(senderId)) return

            when (type) {
                "CHAT_MSG" -> onChatMessageReceived(
                    ChatMessageModel(
                        data.optString("msgId", "WS_${System.nanoTime()}"),
                        senderId,
                        senderName,
                        data.optString("senderRole", "PARTICIPANT"),
                        data.optString("text")
                    )
                )
                "EMOJI" -> onEmojiReceived(data.optString("emoji", "🔥"))
                "PLAYBACK_SYNC" -> {
                    val packedUrl = data.optString("stream_url", "")
                    val streamId = data.optString("stream_id", "")
                    val title = data.optString("content_title", "")
                    val isPlaying = data.optBoolean("is_playing", true)
                    val posMs = data.optLong("playback_position_ms", data.optLong("position_ms", 0L))
                    onRealtimePlaybackSync(packedUrl, streamId, title, isPlaying, posMs, sentAt)
                }
                "VOICE_SPEAKING" -> {
                    val speaking = data.optBoolean("isSpeaking", true)
                    onRemoteSpeakerChanged(senderId, senderName, speaking)
                }
                "USER_TYPING" -> {
                    val typing = data.optBoolean("isTyping", true)
                    onRemoteTypingChanged(senderId, senderName, typing)
                }
                "USER_JOINED", "USER_LEFT" -> {
                    val peerId = data.optString("userId", senderId)
                    val peerName = data.optString("userName", senderName)
                    val isJoin = type == "USER_JOINED"
                    if (peerId.isNotBlank() && peerId != localUserId) {
                        onPeerPresenceEvent(peerId, peerName, isJoin)
                    }
                    // Only trigger immediate server sync on JOIN (to fetch avatar/profile).
                    // On LEAVE, avoid racing ahead of the departing user's HTTP LEAVE so stale snapshots never resurrect them.
                    if (isJoin) {
                        onImmediateSyncRequested()
                    }
                }
                "MUTE_ALL" -> {
                    onForceMuteReceived()
                }
                "ROOM_CLOSED" -> {
                    val reason = data.optString("reason", "").trim()
                    onRoomClosedByHost(reason)
                }
                "ADMIN_BROADCAST" -> {
                    val text = data.optString("text", "").trim()
                    if (text.isNotEmpty()) onAdminBroadcastReceived(text)
                }
                "USER_KICKED" -> {
                    val targetId = data.optString("targetUserId", "").trim()
                    if (targetId.isEmpty() || targetId == localUserId) {
                        val reason = data.optString("reason", "").trim()
                        onUserKickedReceived(reason)
                    }
                }
            }
        } catch (_: Exception) {}
    }

    fun broadcastPlaybackSync(
        room: WatchRoomModel,
        isPlaying: Boolean,
        currentPosMs: Long,
        lastSyncedMessageId: Long,
        isMicMuted: Boolean
    ) {
        val packedStream = WatchRoomStreamSniffer.packUrlAndReferer(room.streamUrl, room.streamReferer)
        val payload = JSONObject().apply {
            put("stream_id", room.streamId)
            put("stream_url", packedStream)
            put("content_title", room.streamTitle)
            if (room.posterUrl.isNotBlank()) put("content_poster", room.posterUrl)
            put("content_type", if (room.isMovie) "VOD" else "LIVE")
            put("is_private", room.isPrivate)
            put("is_playing", isPlaying)
            put("playback_position_ms", currentPosMs)
            put("position_ms", currentPosMs)
            put("sent_at", System.currentTimeMillis())
        }
        broadcastRoomEvent(room.roomCode, "PLAYBACK_SYNC", payload)

        scope.launch {
            OttRepository.syncWatchRoom(
                roomId = room.roomId,
                deviceId = localUserId,
                lastMessageId = lastSyncedMessageId,
                isMuted = isMicMuted,
                inVoice = true,
                playbackUpdate = payload
            )
        }
    }

    fun performCloudflareRoomSync(
        room: WatchRoomModel,
        isHost: Boolean,
        isPlaying: Boolean,
        currentPosMs: Long,
        lastSyncedMessageId: Long,
        isMicMuted: Boolean
    ) {
        scope.launch {
            val playbackObj = if (isHost) {
                JSONObject().apply {
                    if (room.streamUrl.isNotBlank() || room.streamId.isNotBlank()) {
                        put("stream_id", room.streamId)
                        put("stream_url", WatchRoomStreamSniffer.packUrlAndReferer(room.streamUrl, room.streamReferer))
                        put("content_title", room.streamTitle)
                        put("content_type", if (room.isMovie) "VOD" else "LIVE")
                        put("is_playing", isPlaying)
                        put("playback_position_ms", currentPosMs)
                        put("position_ms", currentPosMs)
                    }
                    put("is_private", room.isPrivate)
                    put("sent_at", System.currentTimeMillis())
                }
            } else null

            val res = OttRepository.syncWatchRoom(
                roomId = room.roomId,
                deviceId = localUserId,
                lastMessageId = lastSyncedMessageId,
                isMuted = isMicMuted,
                inVoice = true,
                playbackUpdate = playbackObj
            )
            if (res.status == "success") {
                onSyncResultReceived(res)
            }
        }
    }
}