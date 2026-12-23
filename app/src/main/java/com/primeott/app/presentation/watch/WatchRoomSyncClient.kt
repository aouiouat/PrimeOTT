package com.primeott.app.presentation.watch

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.RoomSyncResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

class WatchRoomSyncClient(
    private val httpClient: OkHttpClient,
    private val scope: CoroutineScope,
    private val workerBaseUrl: String,
    private val localUserId: String,
    private val localUserName: String,
    private val authToken: String,
    private val blockedUserIds: Set<String>,
    private val onChatMessageReceived: (ChatMessageModel) -> Unit,
    private val onEmojiReceived: (String) -> Unit,
    private val onSyncResultReceived: (RoomSyncResult) -> Unit,
    private val onRealtimePlaybackSync: (String, String, String, Boolean, Long, Long) -> Unit = { _, _, _, _, _, _ -> },
    private val onRemoteSpeakerChanged: (String, String, Boolean) -> Unit = { _, _, _ -> },
    private val onVoiceFrameReceived: (String, ByteArray) -> Unit = { _, _ -> },
    private val onImmediateSyncRequested: () -> Unit = {},
    private val onForceMuteReceived: () -> Unit = {},
    private val onRoomClosedByHost: () -> Unit = {},
    private val onConnectionStateChanged: (Boolean) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var webSocket: WebSocket? = null
    private var activeRoomCode: String = ""
    private val isManuallyDisconnected = AtomicBoolean(true)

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
        val wsUrl = workerBaseUrl.replace("https://", "wss://").replace("http://", "ws://") +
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

    fun broadcastVoiceFrame(roomCode: String, pcmBytes: ByteArray): Boolean {
        if (!isWebSocketConnected) return false
        val b64 = Base64.encodeToString(pcmBytes, Base64.NO_WRAP)
        val payload = JSONObject().apply {
            put("audio", b64)
            put("ts", System.currentTimeMillis())
        }
        return broadcastRoomEvent(roomCode, "VOICE_FRAME", payload)
    }

    fun broadcastSpeakingState(roomCode: String, isSpeaking: Boolean) {
        val payload = JSONObject().apply {
            put("isSpeaking", isSpeaking)
        }
        broadcastRoomEvent(roomCode, "VOICE_SPEAKING", payload)
    }

    private fun handleIncomingRealtimeEvent(rawJson: String) {
        try {
            val env = JSONObject(rawJson)
            val type = env.optString("type")
            if (type == "PONG" || type == "PING") return

            val senderId = env.optString("senderId")
            val senderName = env.optString("senderName", "مشاهد")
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
                "VOICE_FRAME" -> {
                    val b64 = data.optString("audio", "")
                    if (b64.isNotEmpty()) {
                        val pcm = Base64.decode(b64, Base64.NO_WRAP)
                        onVoiceFrameReceived(senderId, pcm)
                    }
                }
                "VOICE_SPEAKING" -> {
                    val speaking = data.optBoolean("isSpeaking", true)
                    onRemoteSpeakerChanged(senderId, senderName, speaking)
                }
                "USER_JOINED", "USER_LEFT" -> {
                    onImmediateSyncRequested()
                }
                "MUTE_ALL" -> {
                    onForceMuteReceived()
                }
                "ROOM_CLOSED" -> {
                    onRoomClosedByHost()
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
            put("is_playing", isPlaying)
            put("playback_position_ms", currentPosMs)
            put("position_ms", currentPosMs)
            put("sent_at", System.currentTimeMillis())
        }
        // إرسال لحظي عبر الـ WebSocket أولاً (0ms تأخير)
        broadcastRoomEvent(room.roomCode, "PLAYBACK_SYNC", payload)

        // ثم حفظ الحالة في قاعدة بيانات السيرفر للضيوف الجدد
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
            val playbackObj = if (isHost && (room.streamUrl.isNotBlank() || room.streamId.isNotBlank())) {
                JSONObject().apply {
                    put("stream_id", room.streamId)
                    put("stream_url", WatchRoomStreamSniffer.packUrlAndReferer(room.streamUrl, room.streamReferer))
                    put("content_title", room.streamTitle)
                    put("is_playing", isPlaying)
                    put("playback_position_ms", currentPosMs)
                    put("position_ms", currentPosMs)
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