package com.primeott.app.presentation.watch

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.media3.common.PlaybackParameters
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.primeott.app.R
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.RoomSyncResult
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.presentation.player.PrimePlayerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.Locale
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class WatchTogetherController(
    private val hostContext: Context,
    private val rootView: View,
    private val hostActivity: Activity?,
    private val isStandaloneActivity: Boolean
) {
    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val httpClient = OttRepository.okHttpClient

    private var workerBaseUrl = com.primeott.app.core.AppConfig.REYZO_API_URL
    private lateinit var localUserId: String
    private lateinit var localUserName: String
    private lateinit var authToken: String

    var currentRoom: WatchRoomModel? = null
    private val participantsMap = ConcurrentHashMap<String, ParticipantModel>()
    private val chatHistory = mutableListOf<ChatMessageModel>()
    private val blockedUserIds = ConcurrentHashMap.newKeySet<String>()

    private val allChannelsList = mutableListOf<MediaStreamOption>()
    private val allMoviesList = mutableListOf<MediaStreamOption>()

    private var lastSyncedMessageId = 0L
    private var statPeakViewers = 1
    private var statTotalMessages = 0
    private var statSyncCount = 0
    private var isDestroyed = false

    private var voiceChatManager: VoiceChatManager? = null
    private lateinit var playerEngine: PrimePlayerEngine
    private lateinit var liveTvPlayerEngine: com.primeott.app.presentation.player.LiveTvPlayerEngine
    private var isUsingLiveVlcEngine: Boolean = false
    private val allChannelsFullMap = LinkedHashMap<String, com.primeott.app.domain.model.Channel>()
    private lateinit var streamSniffer: WatchRoomStreamSniffer
    private lateinit var subtitleManager: WatchRoomSubtitleManager
    private lateinit var playerUI: WatchRoomPlayerUI
    private lateinit var dialogsManager: WatchRoomDialogs
    private lateinit var syncClient: WatchRoomSyncClient
    private lateinit var lobbyManager: WatchLobbyManager

    // Active room views
    private lateinit var layoutActiveRoomContainer: LinearLayout
    private lateinit var playerFrameContainer: FrameLayout
    private lateinit var watchPlayerView: PlayerView
    private lateinit var watchVlcLayout: org.videolan.libvlc.util.VLCVideoLayout
    private lateinit var emojiFloatingOverlay: FrameLayout

    private lateinit var tvRoomHeaderTitle: TextView
    private lateinit var tvRoomStatusBadge: TextView
    private lateinit var tvRoomHostSubtitle: TextView
    private lateinit var tvRoomCodeBadge: TextView
    private lateinit var tvOnlineCountBadge: TextView

    private lateinit var btnToggleMic: ImageButton
    private lateinit var btnToggleSpeaker: ImageButton
    private lateinit var tvVoiceSpeakingIndicator: TextView
    private lateinit var btnHostControlsOpen: ImageButton

    private lateinit var rvChatMessages: RecyclerView
    private lateinit var emojiReactionStrip: View
    private lateinit var etChatMessageInput: EditText
    private lateinit var chatComposerBar: LinearLayout
    private var chatVoiceLiveBanner: View? = null
    private var tvChatVoiceLiveText: TextView? = null
    private var tvChatTypingIndicator: TextView? = null

    private lateinit var chatAdapter: ChatAdapter

    private val activeTypers = ConcurrentHashMap<String, String>()
    private val typerClearRunnables = ConcurrentHashMap<String, Runnable>()
    private var lastTypingBroadcastAt = 0L
    private var isLocalTypingSent = false
    private val localTypingStopRunnable = Runnable {
        val room = currentRoom
        if (room != null && isLocalTypingSent) {
            isLocalTypingSent = false
            syncClient.broadcastTypingState(room.roomCode, false)
        }
    }

    private val resetPlaybackSpeedRunnable = Runnable {
        playerEngine.player?.let { p ->
            if (p.playbackParameters.speed != 1.0f) {
                p.playbackParameters = PlaybackParameters(1.0f)
            }
        }
    }

    // مزامنة HTTP التكيفية: كل 5 ثوانٍ إذا كان WebSocket متصلاً، وكل ثانيتين إذا انقطع
    private val syncAndHeartbeatRunnable = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            val room = currentRoom
            if (room != null) {
                syncClient.performCloudflareRoomSync(
                    room = room,
                    isHost = room.hostId == localUserId && !streamSniffer.isExtractingNewMovie,
                    isPlaying = playerEngine.isPlaying(),
                    currentPosMs = playerEngine.player?.currentPosition ?: room.playbackPositionMs,
                    lastSyncedMessageId = lastSyncedMessageId,
                    isMicMuted = voiceChatManager?.isMuted() ?: true
                )
                controllerScope.launch {
                    com.primeott.app.presentation.friends.FriendsManager.sendHeartbeat(
                        context = hostContext,
                        activeRoomCode = room.roomCode,
                        activeRoomTitle = room.streamTitle
                    )
                }
            }
            val nextDelay = if (this@WatchTogetherController::syncClient.isInitialized && syncClient.isWebSocketConnected) {
                5000L
            } else {
                2000L
            }
            mainHandler.postDelayed(this, nextDelay)
        }
    }

    private var isGuestLocked = false
    private var hasLiveVlcFirstFrame = false
    private val knownFriendHandles = mutableSetOf<String>()
    private val sentFriendRequestHandles = mutableSetOf<String>()

    fun init() {
        rootView.layoutDirection = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(hostContext)
        initIdentityAndPreferences()
        bindViews()
        applyBottomSpacing()
        initSubModules()
        setupLobby()
        setupChatRecycler()
        setupRoomListeners()
        if (WatchRoomUtils.isGuestUser(hostContext)) {
            isGuestLocked = true
            lobbyManager.hideLobby()
            layoutActiveRoomContainer.visibility = View.GONE
            val lockView = rootView.findViewById<View>(R.id.layoutGuestWatchLock)
            lockView?.visibility = View.VISIBLE
            rootView.findViewById<View>(R.id.btnGuestLockBack)?.apply {
                visibility = if (isStandaloneActivity) View.VISIBLE else View.GONE
                setOnClickListener { hostActivity?.finish() }
            }
            rootView.findViewById<View>(R.id.btnGuestLockSignIn)?.setOnClickListener {
                WatchRoomUtils.openLoginFromGuestGate(hostContext)
            }
            return
        }
        loadRealAppCatalog()
        lobbyManager.startLobbyAutoRefresh(immediate = true)
        mainHandler.post(syncAndHeartbeatRunnable)
    }

    fun onLobbyVisibilityChanged(visible: Boolean) {
        if (isDestroyed || isGuestLocked || !this::lobbyManager.isInitialized) return
        if (visible && currentRoom == null) {
            lobbyManager.startLobbyAutoRefresh(immediate = true)
        } else {
            lobbyManager.stopLobbyAutoRefresh()
        }
    }

    private fun initIdentityAndPreferences() {
        localUserId = SessionManager.getDeviceId(hostContext)
        localUserName = com.primeott.app.presentation.friends.FriendsManager.getCurrentDisplayName(hostContext).let {
            if (it == "Prime User" || it.isBlank() || it == "زائر") {
                "${hostContext.getString(R.string.wt_default_viewer)}_${localUserId.takeLast(4)}"
            } else it
        }
        workerBaseUrl = com.primeott.app.core.AppConfig.REYZO_API_URL
        VoiceSyncHelper.baseUrl = workerBaseUrl
        authToken = WatchRoomUtils.sha256("$localUserId:$localUserName:PRIME_OTT_SECRET").take(32)

        val prefs = hostContext.getSharedPreferences("watch_together_prefs", Context.MODE_PRIVATE)
        blockedUserIds.addAll(prefs.getStringSet("blocked_users", emptySet()) ?: emptySet())
    }

    private fun bindViews() {
        layoutActiveRoomContainer = rootView.findViewById(R.id.layoutActiveRoomContainer)
        playerFrameContainer = rootView.findViewById(R.id.playerFrameContainer)
        watchPlayerView = rootView.findViewById(R.id.watchPlayerView)
        watchPlayerView.useController = false
        watchVlcLayout = rootView.findViewById(R.id.watchVlcLayout)
        emojiFloatingOverlay = rootView.findViewById(R.id.emojiFloatingOverlay)

        tvRoomHeaderTitle = rootView.findViewById(R.id.tvRoomHeaderTitle)
        tvRoomStatusBadge = rootView.findViewById(R.id.tvRoomStatusBadge)
        tvRoomHostSubtitle = rootView.findViewById(R.id.tvRoomHostSubtitle)
        tvRoomCodeBadge = rootView.findViewById(R.id.tvRoomCodeBadge)
        tvOnlineCountBadge = rootView.findViewById(R.id.tvOnlineCountBadge)

        btnToggleMic = rootView.findViewById(R.id.btnToggleMic)
        btnToggleSpeaker = rootView.findViewById(R.id.btnToggleSpeaker)
        tvVoiceSpeakingIndicator = rootView.findViewById(R.id.tvVoiceSpeakingIndicator)
        btnHostControlsOpen = rootView.findViewById(R.id.btnHostControlsOpen)

        rvChatMessages = rootView.findViewById(R.id.rvChatMessages)
        emojiReactionStrip = rootView.findViewById(R.id.emojiReactionStrip)
        etChatMessageInput = rootView.findViewById(R.id.etChatMessageInput)
        chatComposerBar = rootView.findViewById(R.id.chatComposerBar)
        chatVoiceLiveBanner = rootView.findViewById(R.id.chatVoiceLiveBanner)
        tvChatVoiceLiveText = rootView.findViewById(R.id.tvChatVoiceLiveText)
        tvChatTypingIndicator = rootView.findViewById(R.id.tvChatTypingIndicator)
    }

    private var isImeCompactApplied = false
    private var normalPlayerHeightPx: Int = 0

    private fun applyBottomSpacing() {
        // Bottom nav is hidden inside an active room, so keep flush with bottom edge (no empty gap)
        layoutActiveRoomContainer.setPadding(0, 0, 0, 0)
        normalPlayerHeightPx = WatchRoomUtils.dp(hostContext, 220)

        // Ensure Watch Together lobby code input also lifts cleanly above keyboard
        rootView.findViewById<View>(R.id.layoutLobbyContainer)?.let { lobbyContainer ->
            com.primeott.app.presentation.common.KeyboardInsetsHelper.attachRobustImeObserver(
                observeView = lobbyContainer,
                paddingTarget = lobbyContainer,
                applySafeBottomPadding = true
            )
        }

        // ROOT-CAUSE FIX: Observe IME on always-visible `rootView` (dual WindowInsets + GlobalLayout visible-frame)
        // instead of the initially-GONE `layoutActiveRoomContainer`, and dynamically clamp upper chrome in Portrait
        // so `chatComposerBar` (Write a message... + Send) can NEVER be pushed off-screen or squashed to 0dp!
        val roomTopBar = rootView.findViewById<View>(R.id.roomTopBar)
        val participantsRow = rootView.findViewById<View>(R.id.participantsScrollRow)
        val infoRow = rootView.findViewById<View>(R.id.roomInfoRow)
        val chatPanel = rootView.findViewById<View>(R.id.chatPanelContainer)

        com.primeott.app.presentation.common.KeyboardInsetsHelper.attachRobustImeObserver(
            observeView = rootView,
            paddingTarget = chatPanel ?: layoutActiveRoomContainer,
            applySafeBottomPadding = true
        ) { imeState ->
            if (isDestroyed) return@attachRobustImeObserver
            val isFullscreen = this::playerUI.isInitialized && playerUI.isFullscreenPlayer
            val isLandscape = hostContext.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val inRoom = currentRoom != null && layoutActiveRoomContainer.visibility == View.VISIBLE

            if (!inRoom || isFullscreen) {
                if (isImeCompactApplied) {
                    isImeCompactApplied = false
                    if (!isFullscreen) {
                        roomTopBar?.visibility = View.VISIBLE
                        participantsRow?.visibility = View.VISIBLE
                        infoRow?.visibility = View.VISIBLE
                        playerFrameContainer.layoutParams?.let { lp ->
                            if (lp.height != normalPlayerHeightPx) {
                                lp.height = normalPlayerHeightPx
                                playerFrameContainer.layoutParams = lp
                            }
                        }
                    }
                }
                return@attachRobustImeObserver
            }

            if (imeState.visible && !isLandscape) {
                isImeCompactApplied = true
                // 1. Temporarily hide participants circles, movie title/audio status, and emoji strip
                if (participantsRow?.visibility != View.GONE) participantsRow?.visibility = View.GONE
                if (infoRow?.visibility != View.GONE) infoRow?.visibility = View.GONE
                if (emojiReactionStrip.visibility == View.VISIBLE) emojiReactionStrip.visibility = View.GONE

                // 2. Mathematically guarantee at least 176dp for Chat RecyclerView + messageInputBar
                val topBarH = roomTopBar?.height?.takeIf { it > 0 } ?: WatchRoomUtils.dp(hostContext, 54)
                val minChatAreaPx = WatchRoomUtils.dp(hostContext, 176)
                val minPlayerPx = WatchRoomUtils.dp(hostContext, 108)
                val maxCompactPlayerPx = WatchRoomUtils.dp(hostContext, 150)

                val availableForPlayerAndHeader = (imeState.visibleHeightPx - minChatAreaPx).coerceAtLeast(minPlayerPx)
                val hideHeaderForUltraCompact = availableForPlayerAndHeader < (topBarH + minPlayerPx)
                if (hideHeaderForUltraCompact) {
                    if (roomTopBar?.visibility != View.GONE) roomTopBar?.visibility = View.GONE
                } else {
                    if (roomTopBar?.visibility != View.VISIBLE) roomTopBar?.visibility = View.VISIBLE
                }

                val effectiveTopBarH = if (hideHeaderForUltraCompact) 0 else topBarH
                val targetPlayerH = (imeState.visibleHeightPx - effectiveTopBarH - minChatAreaPx)
                    .coerceIn(minPlayerPx, maxCompactPlayerPx)

                playerFrameContainer.layoutParams?.let { lp ->
                    if (kotlin.math.abs(lp.height - targetPlayerH) > 4) {
                        lp.height = targetPlayerH
                        playerFrameContainer.layoutParams = lp
                    }
                }

                if (chatHistory.isNotEmpty()) {
                    rvChatMessages.post {
                        if (!isDestroyed && chatHistory.isNotEmpty()) {
                            rvChatMessages.scrollToPosition(chatHistory.lastIndex)
                        }
                    }
                }
            } else if (isImeCompactApplied) {
                isImeCompactApplied = false
                if (!isFullscreen) {
                    roomTopBar?.visibility = View.VISIBLE
                    participantsRow?.visibility = View.VISIBLE
                    infoRow?.visibility = View.VISIBLE
                    playerFrameContainer.layoutParams?.let { lp ->
                        if (lp.height != normalPlayerHeightPx) {
                            lp.height = normalPlayerHeightPx
                            playerFrameContainer.layoutParams = lp
                        }
                    }
                }
            }
        }

        // Immediately trigger inset evaluation whenever the user taps into the chat input box
        etChatMessageInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                rootView.post { androidx.core.view.ViewCompat.requestApplyInsets(rootView) }
            }
        }
    }

    private fun setupLobby() {
        lobbyManager = WatchLobbyManager(
            hostContext = hostContext,
            rootView = rootView,
            hostActivity = hostActivity,
            isStandaloneActivity = isStandaloneActivity,
            scope = controllerScope,
            localUserId = localUserId,
            localUserName = localUserName,
            dialogsManager = dialogsManager,
            isInActiveRoom = { currentRoom != null },
            onEnterRoom = { model, isHost, initialSync ->
                enterWatchRoom(model, isHost)
                if (initialSync != null) {
                    applyServerSyncResult(initialSync)
                }
            }
        )
        lobbyManager.bindAndSetup()
    }

    private fun setupChatRecycler() {
        chatAdapter = ChatAdapter(
            context = hostContext,
            localUserId = localUserId,
            items = chatHistory,
            participantLookup = { userId -> participantsMap[userId] },
            onMessageClick = { msg -> showUserInteractionDialog(msg.senderId, msg.senderName) }
        )
        val lm = LinearLayoutManager(hostContext).apply { stackFromEnd = true }
        rvChatMessages.layoutManager = lm
        rvChatMessages.adapter = chatAdapter
    }

    private fun initSubModules() {
        dialogsManager = WatchRoomDialogs(hostContext, controllerScope)
        subtitleManager = WatchRoomSubtitleManager(hostContext, httpClient, controllerScope)

        syncClient = WatchRoomSyncClient(
            httpClient = httpClient,
            scope = controllerScope,
            wsBaseUrl = com.primeott.app.core.AppConfig.SOCIAL_API_URL,
            localUserId = localUserId,
            localUserName = localUserName,
            authToken = authToken,
            blockedUserIds = blockedUserIds,
            onChatMessageReceived = { msg ->
                handleRemoteTypingIndicator(msg.senderId, msg.senderName, isTyping = false)
                appendChatMessage(msg)
            },
            onEmojiReceived = { emoji -> spawnFloatingEmoji(emoji) },
            onSyncResultReceived = { res -> applyServerSyncResult(res) },
            onRealtimePlaybackSync = { packedUrl, streamId, title, isPlaying, posMs, sentAt ->
                handleRealtimePlaybackFromHost(packedUrl, streamId, title, isPlaying, posMs, sentAt)
            },
            onRemoteSpeakerChanged = { speakerId, speakerName, isSpeaking ->
                handleRemoteSpeakerIndicator(speakerId, speakerName, isSpeaking)
            },
            onRemoteTypingChanged = { typerId, typerName, isTyping ->
                handleRemoteTypingIndicator(typerId, typerName, isTyping)
            },
            onBinaryVoiceReceived = { senderId, ulawBytes ->
                voiceChatManager?.playIncomingUlawVoice(senderId, ulawBytes)
            },
            onImmediateSyncRequested = {
                val room = currentRoom
                if (room != null) {
                    syncClient.performCloudflareRoomSync(
                        room = room,
                        isHost = room.hostId == localUserId && !streamSniffer.isExtractingNewMovie,
                        isPlaying = playerEngine.isPlaying(),
                        currentPosMs = playerEngine.player?.currentPosition ?: 0L,
                        lastSyncedMessageId = lastSyncedMessageId,
                        isMicMuted = voiceChatManager?.isMuted() ?: true
                    )
                }
            },
            onPeerPresenceEvent = { peerId, peerName, isJoined ->
                handleRealtimePeerPresence(peerId, peerName, isJoined)
            },
            onForceMuteReceived = {
                voiceChatManager?.setHostForceMuted(true)
                participantsMap[localUserId]?.isMuted = true
                updateMicButtonUI(isMuted = true)
                Toast.makeText(hostContext, hostContext.getString(R.string.wt_host_muted_all), Toast.LENGTH_SHORT).show()
            },
            onRoomClosedByHost = { reason ->
                if (currentRoom != null) {
                    val closeMsg = if (reason.isNotBlank()) {
                        "${hostContext.getString(R.string.wt_room_closed_by_admin)}: $reason"
                    } else {
                        hostContext.getString(R.string.wt_room_closed_by_host)
                    }
                    Toast.makeText(hostContext, closeMsg, Toast.LENGTH_LONG).show()
                    leaveCurrentRoom(closePermanently = false)
                }
            },
            onAdminBroadcastReceived = { text ->
                if (currentRoom != null && text.isNotBlank()) {
                    appendSystemChat("📢 REYZO Admin: $text")
                    Toast.makeText(hostContext, "📢 $text", Toast.LENGTH_LONG).show()
                }
            },
            onUserKickedReceived = { reason ->
                if (currentRoom != null) {
                    val kickMsg = if (reason.isNotBlank()) reason else hostContext.getString(R.string.wt_room_closed_by_admin)
                    Toast.makeText(hostContext, kickMsg, Toast.LENGTH_LONG).show()
                    leaveCurrentRoom(closePermanently = false)
                }
            }
        )

        streamSniffer = WatchRoomStreamSniffer(
            hostContext = hostContext,
            rootView = rootView,
            scope = controllerScope,
            onStatusUpdate = { statusText ->
                if (this::playerUI.isInitialized) {
                    playerUI.updateServerPillText(statusText)
                }
            },
            onBufferingChanged = { isBuffering ->
                if (this::playerUI.isInitialized) playerUI.setBuffering(isBuffering)
            },
            onStreamResolved = { source, title, isMovie ->
                applyResolvedStreamSourceToRoom(source, title, isMovie)
            }
        )

        val reconnectOverlay = com.primeott.app.presentation.player.PlayerReconnectOverlay(hostContext) {
            if (isUsingLiveVlcEngine) {
                liveTvPlayerEngine.retryCurrentSource()
            } else {
                playerEngine.retryCurrentSource()
            }
        }
        reconnectOverlay.attachTo(playerFrameContainer)

        liveTvPlayerEngine = com.primeott.app.presentation.player.LiveTvPlayerEngine(
            context = hostContext,
            scope = controllerScope,
            onSourceSwitched = { _, src ->
                mainHandler.post {
                    val srvLabel = src.label.ifBlank { "LIVE TV" }
                    currentRoom?.streamServerLabel = srvLabel
                    currentRoom?.streamUrl = src.url
                    currentRoom?.streamReferer = src.referer
                    currentRoom?.streamOrigin = src.origin
                    if (this::playerUI.isInitialized) {
                        playerUI.updateServerPillText("  $srvLabel")
                    }
                }
            },
            onTracksUpdated = { qualityBadge, _, _ ->
                mainHandler.post {
                    if (this::playerUI.isInitialized && qualityBadge.isNotBlank()) {
                        playerUI.updateQualityPillText("  $qualityBadge")
                    }
                }
            },
            onBufferingChanged = { isBuff ->
                mainHandler.post {
                    if (this::playerUI.isInitialized && isUsingLiveVlcEngine) {
                        playerUI.setBuffering(isBuff)
                    }
                }
            },
            onFirstFrameRendered = {
                mainHandler.post {
                    if (!isUsingLiveVlcEngine) return@post
                    hasLiveVlcFirstFrame = true
                    reconnectOverlay.hide()
                    val room = currentRoom
                    if (room != null) {
                        room.isPlaying = true
                        room.status = "LIVE"
                        updateRoomHeaderAndPermissionsUI()
                    }
                    if (this::playerUI.isInitialized) {
                        playerUI.setBuffering(false)
                        playerUI.syncActiveVideoSurface()
                        playerUI.updatePlayPauseIcon(true)
                        playerUI.scheduleAutoHideControls()
                    }
                    if (room != null && room.hostId == localUserId) {
                        triggerPlaybackSyncBroadcast()
                    }
                }
            },
            onPlaybackExhausted = {
                mainHandler.post {
                    if (this::playerUI.isInitialized && isUsingLiveVlcEngine) {
                        playerUI.setBuffering(false)
                    }
                }
            },
            onReconnectStateChanged = { attempt, maxAttempts, failed ->
                if (isUsingLiveVlcEngine) {
                    reconnectOverlay.updateState(attempt, maxAttempts, failed)
                }
            }
        )

        playerEngine = PrimePlayerEngine(
            context = hostContext,
            scope = controllerScope,
            onSourceSwitched = { _, src ->
                mainHandler.post {
                    val srvLabel = src.label.ifBlank { "REYZO ${streamSniffer.currentProviderIndex + 1}" }
                    currentRoom?.streamServerLabel = srvLabel
                    currentRoom?.streamUrl = src.url
                    currentRoom?.streamReferer = src.referer
                    currentRoom?.streamOrigin = src.origin
                    if (this::playerUI.isInitialized) {
                        playerUI.updateServerPillText("  $srvLabel")
                    }
                }
            },
            onRealQualityDetected = { qualityLabel, _ ->
                mainHandler.post {
                    if (this::playerUI.isInitialized && playerUI.selectedQualityHeight == null) {
                        playerUI.updateQualityPillText("  $qualityLabel")
                    }
                }
            },
            onFirstFrameRendered = {
                mainHandler.post {
                    reconnectOverlay.hide()
                    playerUI.setBuffering(false)
                    val room = currentRoom
                    val exo = playerEngine.player
                    if (room != null && exo != null) {
                        if (room.hostId != localUserId && room.playbackPositionMs > 1500L && abs(exo.currentPosition - room.playbackPositionMs) > 1800L) {
                            exo.seekTo(room.playbackPositionMs)
                        }
                        if (room.hostId != localUserId && exo.isPlaying != room.isPlaying) {
                            exo.playWhenReady = room.isPlaying
                        }
                        if (room.hostId == localUserId) {
                            triggerPlaybackSyncBroadcast()
                        }
                    }
                    playerUI.updatePlayPauseIcon(playerEngine.isPlaying())
                    playerUI.scheduleAutoHideControls()
                }
            },
            onPlaybackExhausted = {
                mainHandler.post {
                    val nextIdx = streamSniffer.currentProviderTargets.indices.firstOrNull { it !in streamSniffer.triedProviderIndices }
                    if (nextIdx != null) {
                        reconnectOverlay.hide()
                        streamSniffer.loadProviderInHeadlessSniffer(nextIdx, currentRoom?.streamTitle ?: "")
                    } else {
                        streamSniffer.isExtractingNewMovie = false
                        playerUI.setBuffering(false)
                    }
                }
            },
            onReconnectStateChanged = { attempt, maxAttempts, failed ->
                if (isUsingLiveVlcEngine) return@PrimePlayerEngine
                val hasMoreProviders = streamSniffer.currentProviderTargets.indices.any { it !in streamSniffer.triedProviderIndices }
                if (failed && hasMoreProviders) {
                    reconnectOverlay.hide()
                } else {
                    reconnectOverlay.updateState(attempt, maxAttempts, failed)
                }
            }
        )

        playerUI = WatchRoomPlayerUI(
            hostContext = hostContext,
            rootView = rootView,
            hostActivity = hostActivity,
            watchPlayerView = watchPlayerView,
            playerFrameContainer = playerFrameContainer,
            playerEngine = playerEngine,
            liveTvPlayerEngine = liveTvPlayerEngine,
            isUsingLiveVlc = { isUsingLiveVlcEngine },
            subtitleManager = subtitleManager,
            scope = controllerScope,
            onTogglePlayPause = { toggleSyncPlayPauseAction() },
            onSeekByDeltaMs = { deltaMs -> seekRoomPlayerByDeltaMs(deltaMs) },
            onSeekToExactMs = { targetPos ->
                val room = currentRoom
                val exo = playerEngine.player
                if (room != null && exo != null && !isUsingLiveVlcEngine) {
                    if (room.hostId == localUserId) {
                        exo.seekTo(targetPos)
                        room.playbackPositionMs = targetPos
                        triggerPlaybackSyncBroadcast()
                    } else {
                        Toast.makeText(hostContext, hostContext.getString(R.string.wt_host_only_seek), Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onServerSelected = { idx, srv -> switchServerInRoom(idx, srv) },
            getProviderTargets = { streamSniffer.currentProviderTargets },
            getCurrentProviderIndex = { if (isUsingLiveVlcEngine) liveTvPlayerEngine.getCurrentIndex() else streamSniffer.currentProviderIndex },
            getCurrentStreamId = { currentRoom?.streamId ?: "" },
            onPlayStateTextUpdate = { _ -> }
        )
        playerUI.buildOverlayUI()
    }

    private fun updateMicButtonUI(isMuted: Boolean) {
        if (isMuted) {
            btnToggleMic.setBackgroundResource(R.drawable.wt_bg_circle_glass)
            btnToggleMic.setImageResource(R.drawable.ic_wt_mic_off)
            ImageViewCompat.setImageTintList(btnToggleMic, ColorStateList.valueOf(Color.parseColor("#FF8A80")))
        } else {
            btnToggleMic.setBackgroundResource(R.drawable.wt_bg_circle_green)
            btnToggleMic.setImageResource(R.drawable.ic_wt_mic_on)
            ImageViewCompat.setImageTintList(btnToggleMic, ColorStateList.valueOf(Color.WHITE))
        }
    }

    private fun updateSpeakerButtonUI(isSpeakerMuted: Boolean) {
        if (isSpeakerMuted) {
            btnToggleSpeaker.setImageResource(R.drawable.ic_wt_speaker_off)
            ImageViewCompat.setImageTintList(btnToggleSpeaker, ColorStateList.valueOf(Color.parseColor("#FF8A80")))
        } else {
            btnToggleSpeaker.setImageResource(R.drawable.ic_wt_speaker_on)
            ImageViewCompat.setImageTintList(btnToggleSpeaker, ColorStateList.valueOf(Color.WHITE))
        }
    }

    private val speakerClearRunnables = ConcurrentHashMap<String, Runnable>()
    private val lastPeerPresenceEventAt = ConcurrentHashMap<String, Long>()
    private val recentlyLeftPeers = ConcurrentHashMap<String, Long>()
    private val lastLeftNoticeAt = ConcurrentHashMap<String, Long>()
    private val lastJoinedNoticeAt = ConcurrentHashMap<String, Long>()

    private fun handleRealtimePeerPresence(peerId: String, peerName: String, isJoined: Boolean) {
        val room = currentRoom ?: return
        if (peerId.isBlank() || peerId == localUserId || blockedUserIds.contains(peerId)) return
        val now = System.currentTimeMillis()
        val dedupeKey = "$peerId:$isJoined"
        val prevAt = lastPeerPresenceEventAt[dedupeKey] ?: 0L
        if (now - prevAt < 4000L) return
        lastPeerPresenceEventAt[dedupeKey] = now

        val displayName = participantsMap[peerId]?.userName?.takeIf { it.isNotBlank() }
            ?: peerName.ifBlank { hostContext.getString(R.string.wt_default_viewer) }

        if (isJoined) {
            // Peer is genuinely back in the room: clear departed marker
            recentlyLeftPeers.remove(peerId)
            val existed = participantsMap.containsKey(peerId)
            if (!existed) {
                participantsMap[peerId] = ParticipantModel(
                    userId = peerId,
                    userName = displayName,
                    role = if (peerId == room.hostId) "HOST" else "PARTICIPANT",
                    isMuted = true
                )
            }
            room.onlineCount = participantsMap.size.coerceAtLeast(1)
            statPeakViewers = statPeakViewers.coerceAtLeast(room.onlineCount)
            updateRoomHeaderAndPermissionsUI()
            val prevJoinNotice = lastJoinedNoticeAt[peerId] ?: 0L
            if (!existed && now - prevJoinNotice >= 15_000L) {
                lastJoinedNoticeAt[peerId] = now
                appendSystemChat(hostContext.getString(R.string.wt_user_joined_room, displayName))
            }
        } else {
            // Mark as departed immediately so stale server snapshots cannot re-insert them
            recentlyLeftPeers[peerId] = now
            val removed = participantsMap.remove(peerId)
            activeTypers.remove(peerId)
            typerClearRunnables.remove(peerId)?.let { mainHandler.removeCallbacks(it) }
            speakerClearRunnables.remove(peerId)?.let { mainHandler.removeCallbacks(it) }
            room.onlineCount = participantsMap.size.coerceAtLeast(1)
            updateTypingIndicatorUI()
            updateSpeakingBannerText()
            updateRoomHeaderAndPermissionsUI()

            // Strict 20s debounce + presence check: never repeat "... left the room" multiple times for one departure
            val prevLeftNotice = lastLeftNoticeAt[peerId] ?: 0L
            if (removed != null && now - prevLeftNotice >= 20_000L) {
                lastLeftNoticeAt[peerId] = now
                appendSystemChat(hostContext.getString(R.string.wt_user_left_room, removed.userName.ifBlank { displayName }))
            }
        }
    }

    private fun handleRemoteSpeakerIndicator(speakerId: String, speakerName: String, isSpeaking: Boolean) {
        if (isSpeaking && speakerId.isNotBlank()) {
            recentlyLeftPeers.remove(speakerId)
        }
        val existing = participantsMap[speakerId]
        if (existing != null) {
            existing.isSpeaking = isSpeaking
            if (isSpeaking) existing.isMuted = false
        } else if (isSpeaking && speakerId.isNotBlank()) {
            participantsMap[speakerId] = ParticipantModel(
                userId = speakerId,
                userName = speakerName.ifBlank { hostContext.getString(R.string.wt_default_viewer) },
                role = "PARTICIPANT",
                isMuted = false,
                isSpeaking = true
            )
        }

        speakerClearRunnables[speakerId]?.let { mainHandler.removeCallbacks(it) }
        if (isSpeaking) {
            val clearTask = Runnable {
                participantsMap[speakerId]?.isSpeaking = false
                updateSpeakingBannerText()
            }
            speakerClearRunnables[speakerId] = clearTask
            mainHandler.postDelayed(clearTask, 1400L)
        }
        updateSpeakingBannerText()
    }

    private fun handleRemoteTypingIndicator(typerId: String, typerName: String, isTyping: Boolean) {
        if (typerId.isBlank() || typerId == localUserId || blockedUserIds.contains(typerId)) return
        typerClearRunnables.remove(typerId)?.let { mainHandler.removeCallbacks(it) }
        if (isTyping) {
            val resolvedName = participantsMap[typerId]?.userName?.takeIf { it.isNotBlank() }
                ?: typerName.ifBlank { hostContext.getString(R.string.wt_default_viewer) }
            activeTypers[typerId] = resolvedName
            val clearTask = Runnable {
                activeTypers.remove(typerId)
                typerClearRunnables.remove(typerId)
                updateTypingIndicatorUI()
            }
            typerClearRunnables[typerId] = clearTask
            mainHandler.postDelayed(clearTask, 3800L)
        } else {
            activeTypers.remove(typerId)
        }
        updateTypingIndicatorUI()
    }

    private fun updateTypingIndicatorUI() {
        val tv = tvChatTypingIndicator ?: return
        val names = activeTypers.values.distinct()
        if (names.isEmpty()) {
            tv.visibility = View.GONE
            tv.text = ""
            return
        }
        tv.visibility = View.VISIBLE
        tv.text = if (names.size == 1) {
            "✍️ " + hostContext.getString(R.string.wt_typing_single, names.first())
        } else {
            "✍️ " + hostContext.getString(R.string.wt_typing_multi, names.take(3).joinToString(", "))
        }
    }

    private fun updateSpeakingBannerText() {
        val activeSpeakers = participantsMap.values.filter { it.isSpeaking }
        if (activeSpeakers.isNotEmpty()) {
            val label = when {
                activeSpeakers.size == 1 && activeSpeakers[0].userId == localUserId ->
                    hostContext.getString(R.string.wt_speaking_you)
                activeSpeakers.size == 1 ->
                    hostContext.getString(R.string.wt_speaking_single, activeSpeakers[0].userName)
                else -> {
                    val names = activeSpeakers.map {
                        if (it.userId == localUserId) hostContext.getString(R.string.wt_chat_you) else it.userName
                    }.distinct().take(3).joinToString(", ")
                    hostContext.getString(R.string.wt_speaking_multi, names)
                }
            }
            tvVoiceSpeakingIndicator.text = label
            tvVoiceSpeakingIndicator.setTextColor(Color.parseColor("#10B981"))
            chatVoiceLiveBanner?.visibility = View.VISIBLE
            tvChatVoiceLiveText?.text = label
        } else {
            tvVoiceSpeakingIndicator.text = hostContext.getString(R.string.wt_voice_ready)
            tvVoiceSpeakingIndicator.setTextColor(Color.parseColor("#9AA5B8"))
            chatVoiceLiveBanner?.visibility = View.GONE
            tvChatVoiceLiveText?.text = ""
        }
        if (currentRoom != null) {
            renderParticipantsCircles()
        }
    }

    private fun initVoiceEngineForRoom(roomCode: String) {
        voiceChatManager?.release()
        val roomIdForVoice = currentRoom?.roomCode?.ifBlank { roomCode } ?: roomCode
        val vm = VoiceChatManager(
            context = hostContext,
            roomId = roomIdForVoice,
            userId = localUserId,
            userName = localUserName,
            isWebSocketActive = { syncClient.isWebSocketConnected },
            onLocalSpeakingChanged = { isSpeaking, _ ->
                mainHandler.post {
                    val room = currentRoom ?: return@post
                    val prev = participantsMap[localUserId]?.isSpeaking ?: false
                    participantsMap[localUserId]?.isSpeaking = isSpeaking
                    if (prev != isSpeaking) {
                        syncClient.broadcastSpeakingState(room.roomCode, isSpeaking)
                    }
                    updateSpeakingBannerText()
                }
            }
        )
        vm.onOutgoingUlawFrame = { ulawBytes ->
            syncClient.sendBinaryVoiceFrame(ulawBytes)
        }
        voiceChatManager = vm
        updateMicButtonUI(isMuted = true)
        updateSpeakerButtonUI(isSpeakerMuted = false)
        if (ContextCompat.checkSelfPermission(hostContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            vm.startVoiceChat()
        }
    }

    private fun applySmartPlaybackDriftCorrection(targetPosMs: Long, isPlaying: Boolean) {
        if (isUsingLiveVlcEngine) {
            if (!hasLiveVlcFirstFrame) {
                // Never pause an IPTV live stream while it is still connecting/buffering its initial frame!
                if (isPlaying && liveTvPlayerEngine.isUserPaused()) {
                    liveTvPlayerEngine.resume()
                    playerUI.updatePlayPauseIcon(true)
                }
                return
            }
            if (!isPlaying && liveTvPlayerEngine.isPlaying()) {
                liveTvPlayerEngine.pause()
                playerUI.updatePlayPauseIcon(false)
            } else if (isPlaying && !liveTvPlayerEngine.isPlaying()) {
                liveTvPlayerEngine.resume()
                playerUI.updatePlayPauseIcon(true)
            }
            return
        }
        val player = playerEngine.player ?: return
        if (player.isPlaying != isPlaying) {
            player.playWhenReady = isPlaying
            playerUI.updatePlayPauseIcon(isPlaying)
        }
        if (targetPosMs <= 0L) return

        val drift = targetPosMs - player.currentPosition
        val absDrift = abs(drift)

        when {
            absDrift > 1800L -> {
                mainHandler.removeCallbacks(resetPlaybackSpeedRunnable)
                if (player.playbackParameters.speed != 1.0f) {
                    player.playbackParameters = PlaybackParameters(1.0f)
                }
                player.seekTo(targetPosMs)
                playerUI.updateSeekProgressUI(targetPosMs, player.duration)
            }
            absDrift in 450L..1800L && isPlaying && currentRoom?.isMovie == true -> {
                val targetSpeed = if (drift > 0) 1.06f else 0.94f
                if (player.playbackParameters.speed != targetSpeed) {
                    player.playbackParameters = PlaybackParameters(targetSpeed)
                }
                mainHandler.removeCallbacks(resetPlaybackSpeedRunnable)
                mainHandler.postDelayed(resetPlaybackSpeedRunnable, 1500L)
            }
            else -> {
                if (player.playbackParameters.speed != 1.0f) {
                    mainHandler.removeCallbacks(resetPlaybackSpeedRunnable)
                    player.playbackParameters = PlaybackParameters(1.0f)
                }
            }
        }
    }

    private fun handleRealtimePlaybackFromHost(
        packedUrl: String,
        streamId: String,
        title: String,
        isPlaying: Boolean,
        posMs: Long,
        sentAt: Long
    ) {
        val room = currentRoom ?: return
        if (room.hostId == localUserId || streamSniffer.isExtractingNewMovie) return

        val transitDelayMs = if (sentAt > 0L) (System.currentTimeMillis() - sentAt).coerceIn(0L, 4000L) else 0L
        val compensatedPosMs = if (isPlaying && posMs > 0L) posMs + transitDelayMs else posMs

        val (srvCleanUrl, srvRef) = WatchRoomStreamSniffer.unpackUrlAndReferer(packedUrl)
        if (title.isNotBlank()) room.streamTitle = title
        if (streamId.isNotBlank()) room.streamId = streamId
        room.isPlaying = isPlaying
        room.playbackPositionMs = compensatedPosMs
        room.status = if (isPlaying) "LIVE" else "PAUSED"

        if (srvCleanUrl.isNotEmpty() && srvCleanUrl != room.streamUrl) {
            room.streamUrl = srvCleanUrl
            room.streamReferer = srvRef
            val guestSource = StreamSource(
                label = room.streamServerLabel.ifBlank { "REYZO 1" },
                url = room.streamUrl,
                referer = room.streamReferer,
                isDirectStream = true
            )
            playStreamSourceInEngine(guestSource, room.streamTitle, compensatedPosMs)
            if (room.streamId.isNotBlank() && room.streamId != "0") {
                subtitleManager.loadSubtitlesForMovieAutomatically(room.streamId)
            }
        } else {
            applySmartPlaybackDriftCorrection(compensatedPosMs, isPlaying)
        }
        updateRoomHeaderAndPermissionsUI()
    }

    private fun triggerPlaybackSyncBroadcast() {
        val room = currentRoom ?: return
        if (streamSniffer.isExtractingNewMovie || room.streamUrl.isBlank()) return
        statSyncCount++
        val activePlaying = if (isUsingLiveVlcEngine) liveTvPlayerEngine.isPlaying() else (playerEngine.player?.isPlaying ?: room.isPlaying)
        val activePosMs = if (isUsingLiveVlcEngine) 0L else (playerEngine.player?.currentPosition ?: room.playbackPositionMs)
        syncClient.broadcastPlaybackSync(
            room = room,
            isPlaying = activePlaying,
            currentPosMs = activePosMs,
            lastSyncedMessageId = lastSyncedMessageId,
            isMicMuted = voiceChatManager?.isMuted() ?: true
        )
    }

    private fun switchServerInRoom(index: Int, target: StreamSource) {
        val room = currentRoom ?: return
        if (room.hostId != localUserId) {
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_host_only_server), Toast.LENGTH_SHORT).show()
            return
        }
        if (isUsingLiveVlcEngine) {
            playerUI.updateServerPillText("  ${target.label.ifBlank { "LIVE ${index + 1}" }}")
            playerUI.setBuffering(true)
            val liveSources = liveTvPlayerEngine.getSources()
            if (index in liveSources.indices) {
                liveTvPlayerEngine.switchSource(index)
            } else {
                playStreamSourceInEngine(target, room.streamTitle, seekMs = 0L)
            }
            triggerPlaybackSyncBroadcast()
            return
        }
        streamSniffer.currentProviderIndex = index
        playerUI.selectedQualityHeight = null
        playerUI.updateServerPillText("  ${target.label.ifBlank { "REYZO ${index + 1}" }}")
        playerUI.setBuffering(true)

        if (target.isDirectStream || streamSniffer.isLikelyDirectStreamUrl(target.url)) {
            playStreamSourceInEngine(target, room.streamTitle, seekMs = playerEngine.player?.currentPosition ?: 0L)
            triggerPlaybackSyncBroadcast()
        } else {
            streamSniffer.loadProviderInHeadlessSniffer(index, room.streamTitle)
        }
    }

    private fun seekRoomPlayerByDeltaMs(deltaMs: Long) {
        val room = currentRoom ?: return
        if (room.hostId != localUserId) {
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_host_only_seek), Toast.LENGTH_SHORT).show()
            return
        }
        val exo = playerEngine.player ?: return
        val dur = exo.duration
        val target = (exo.currentPosition + deltaMs).coerceAtLeast(0L)
        val newPos = if (dur > 0) min(target, dur) else target
        exo.seekTo(newPos)
        room.playbackPositionMs = newPos
        playerUI.updateSeekProgressUI(newPos, dur)
        triggerPlaybackSyncBroadcast()
        playerUI.resetAutoHideControls()
    }

    private fun openMediaPickerSheet(initialTab: String = "MOVIES") {
        val room = currentRoom ?: return
        val isHost = room.hostId == localUserId
        if (!isHost) {
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_host_only_media), Toast.LENGTH_SHORT).show()
            return
        }
        dialogsManager.showMediaPickerSheet(
            allMoviesList = allMoviesList,
            allChannelsList = allChannelsList,
            isHost = true,
            onMediaSelected = { chosen -> selectMediaForRoom(chosen) },
            onCustomStreamSelected = { title, url ->
                val customSrc = StreamSource(label = "CUSTOM", url = url, isDirectStream = true)
                applyResolvedStreamSourceToRoom(customSrc, title, isMovie = true)
            },
            initialTab = initialTab
        )
    }

    fun enterWatchRoom(room: WatchRoomModel, isHost: Boolean) {
        if (isGuestLocked || WatchRoomUtils.isGuestUser(hostContext)) return
        currentRoom = room
        lastSyncedMessageId = 0L
        lobbyManager.hideLobby()
        layoutActiveRoomContainer.visibility = View.VISIBLE

        chatHistory.clear()
        chatAdapter.notifyDataSetChanged()
        participantsMap.clear()
        lastPeerPresenceEventAt.clear()
        recentlyLeftPeers.clear()
        lastLeftNoticeAt.clear()
        lastJoinedNoticeAt.clear()

        val myHandle = com.primeott.app.presentation.friends.FriendsManager.getCurrentUserKey(hostContext)
        if (isHost) {
            room.hostId = localUserId
            room.hostName = localUserName
            room.hostHandle = myHandle
            participantsMap[localUserId] = ParticipantModel(localUserId, localUserName, "HOST", isMuted = true, userHandle = myHandle)
        } else {
            participantsMap[room.hostId] = ParticipantModel(room.hostId, room.hostName, "HOST", isMuted = true, userHandle = room.hostHandle, avatarBase64 = room.hostAvatarBase64)
            participantsMap[localUserId] = ParticipantModel(localUserId, localUserName, "PARTICIPANT", isMuted = true, userHandle = myHandle)
        }

        appendSystemChat(hostContext.getString(R.string.wt_welcome_msg, room.roomName, room.roomCode))
        updateRoomHeaderAndPermissionsUI()
        playerUI.updatePlayerTitleText(room.streamTitle)

        val hasValidDirectUrl = room.streamUrl.isNotBlank() &&
            (!room.isMovie || streamSniffer.isLikelyDirectStreamUrl(room.streamUrl))

        if (hasValidDirectUrl) {
            val initialSource = StreamSource(
                label = room.streamServerLabel.ifBlank { "REYZO 1" },
                url = room.streamUrl,
                referer = room.streamReferer,
                origin = room.streamOrigin.ifBlank { WatchRoomStreamSniffer.extractOriginFromUrl(room.streamReferer) },
                userAgent = room.streamUserAgent,
                isDirectStream = true
            )
            playStreamSourceInEngine(initialSource, room.streamTitle, room.playbackPositionMs)
            if (room.streamId.isNotBlank() && room.streamId != "0") {
                subtitleManager.loadSubtitlesForMovieAutomatically(room.streamId)
                streamSniffer.fetchBackupServersInBackground(room.streamId, room.streamTitle)
            }
        } else if (room.streamId.isNotBlank() && room.streamId != "0") {
            playerUI.setBuffering(true)
            playerUI.updateServerPillText(hostContext.getString(R.string.wt_fetching_stream))
            streamSniffer.extractAndPlayMovie(
                MediaStreamOption(
                    id = room.streamId,
                    title = room.streamTitle,
                    subtitle = hostContext.getString(R.string.wt_badge_movie),
                    streamUrl = "",
                    isMovie = true
                )
            ) { cleanTmdbId ->
                subtitleManager.loadSubtitlesForMovieAutomatically(cleanTmdbId)
            }
        } else {
            playerEngine.pauseAndReleaseSocket()
            liveTvPlayerEngine.pauseAndReleaseSocket()
            isUsingLiveVlcEngine = false
            watchVlcLayout.visibility = View.GONE
            watchPlayerView.visibility = View.VISIBLE
            playerUI.setBuffering(false)
            if (isHost) {
                openMediaPickerSheet(room.preferredPickerTab.ifBlank { "MOVIES" })
            }
        }

        (hostActivity as? com.primeott.app.MainActivity)?.setBottomNavVisible(false)
        syncClient.connectWebSocket(room.roomCode)
        initVoiceEngineForRoom(room.roomCode)
        controllerScope.launch {
            val snap = runCatching { com.primeott.app.presentation.friends.FriendsManager.fetchFriendsData(hostContext) }.getOrNull()
            if (snap != null) {
                knownFriendHandles.clear()
                snap.friends.forEach { f ->
                    if (f.username.isNotBlank()) knownFriendHandles.add(f.username.trim().lowercase(Locale.US))
                    if (f.displayName.isNotBlank()) knownFriendHandles.add(f.displayName.trim().lowercase(Locale.US))
                }
            }
        }

        val isLandscapeNow = hostContext.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val isPhoneLandscape = isLandscapeNow && hostContext.resources.configuration.smallestScreenWidthDp < 600
        if (isPhoneLandscape && this::playerUI.isInitialized && !playerUI.isFullscreenPlayer) {
            rootView.post {
                if (!isDestroyed && currentRoom != null) {
                    playerUI.applyFullscreenMode(enterFullscreen = true, changeOrientation = false)
                }
            }
        }
    }

    private fun updateRoomHeaderAndPermissionsUI() {
        val room = currentRoom ?: return
        val isHost = room.hostId == localUserId

        tvRoomHeaderTitle.text = room.roomName
        tvRoomHostSubtitle.text = "• ${room.hostName}"
        tvRoomCodeBadge.text = "#${room.roomCode}"
        tvOnlineCountBadge.text = "${participantsMap.size}"
        rootView.findViewById<TextView>(R.id.tvRoomStreamTitle)?.text =
            room.streamTitle.ifBlank { hostContext.getString(R.string.wt_choose_media_prompt) }

        tvRoomStatusBadge.text = when (room.status) {
            "PAUSED" -> hostContext.getString(R.string.wt_room_paused)
            "BUFFERING" -> hostContext.getString(R.string.wt_room_syncing)
            else -> hostContext.getString(R.string.wt_room_live)
        }
        tvRoomStatusBadge.setTextColor(
            Color.parseColor(if (room.status == "PAUSED") "#FFD54F" else "#FF4D57")
        )

        btnHostControlsOpen.visibility = if (isHost) View.VISIBLE else View.GONE
        renderParticipantsCircles()
    }

    private fun renderParticipantsCircles() {
        val row = rootView.findViewById<LinearLayout>(R.id.participantsCircleRow) ?: return
        row.clipChildren = false
        row.clipToPadding = false
        row.removeAllViews()
        fun dp(v: Int) = WatchRoomUtils.dp(hostContext, v)
        val room = currentRoom

        val participants = participantsMap.values.toList()
        for (p in participants) {
            val item = LinearLayout(hostContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(dp(58), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    if (p.userId != localUserId) {
                        openParticipantDialog(p)
                    } else {
                        rootView.findViewById<View>(R.id.btnParticipantsPill)?.performClick()
                    }
                }
            }

            // 48dp outer wrap so pulsing glow halo & corner voice badge never clip
            val circleWrap = FrameLayout(hostContext).apply {
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            }

            // 1. Animated Pulsing Emerald Halo behind/around avatar when speaking
            if (p.isSpeaking) {
                val vHalo = View(hostContext).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#3810B981"))
                        setStroke(dp(2), Color.parseColor("#34D399"))
                    }
                    layoutParams = FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER)
                }
                circleWrap.addView(vHalo)
                val pulseX = android.animation.ObjectAnimator.ofFloat(vHalo, View.SCALE_X, 0.96f, 1.18f).apply {
                    duration = 750L
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                }
                val pulseY = android.animation.ObjectAnimator.ofFloat(vHalo, View.SCALE_Y, 0.96f, 1.18f).apply {
                    duration = 750L
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                }
                val pulseA = android.animation.ObjectAnimator.ofFloat(vHalo, View.ALPHA, 0.92f, 0.22f).apply {
                    duration = 750L
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                }
                android.animation.AnimatorSet().apply {
                    playTogether(pulseX, pulseY, pulseA)
                    start()
                }
            }

            // 2. Crisp Ring Container wrapping BOTH initial fallback & profile photo
            val ringWrap = FrameLayout(hostContext).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#0B0E17"))
                    if (p.isSpeaking) {
                        setStroke(dp(2), Color.parseColor("#10B981"))
                    } else if (p.role == "HOST") {
                        setStroke(dp(1), Color.parseColor("#88FFD54F"))
                    } else {
                        setStroke(dp(1), Color.parseColor("#33FFFFFF"))
                    }
                }
                val pad = if (p.isSpeaking) dp(3) else dp(2)
                setPadding(pad, pad, pad, pad)
                layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER)
            }

            val tvInit = TextView(hostContext).apply {
                setBackgroundResource(if (p.isSpeaking) R.drawable.wt_bg_circle_green else R.drawable.wt_bg_avatar_circle)
                text = p.userName.trim().take(1).uppercase(java.util.Locale.getDefault()).ifEmpty { "R" }
                setTextColor(Color.WHITE)
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            val ivPhoto = android.widget.ImageView(hostContext).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                visibility = View.GONE
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
                clipToOutline = true
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            ringWrap.addView(tvInit)
            ringWrap.addView(ivPhoto)
            circleWrap.addView(ringWrap)

            // 3. Floating Live Speaking Mic Badge on top of avatar photo (clearly visible over any image!)
            if (p.isSpeaking) {
                val badge = android.widget.ImageView(hostContext).apply {
                    setImageResource(R.drawable.ic_wt_mic_on)
                    setColorFilter(Color.WHITE)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#10B981"))
                        setStroke(dp(2), Color.parseColor("#0B0E17"))
                    }
                    setPadding(dp(3), dp(3), dp(3), dp(3))
                    elevation = dp(5).toFloat()
                    layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END)
                }
                circleWrap.addView(badge)
            }

            com.primeott.app.presentation.auth.AvatarStorageHelper.loadBase64OrRemoteAvatar(
                context = hostContext,
                userKey = p.userHandle.ifBlank { p.userName.lowercase(java.util.Locale.US) },
                avatarBase64 = p.avatarBase64,
                ivPhoto = ivPhoto,
                tvFallback = tvInit,
                fallbackText = p.userName.trim().take(1).uppercase(java.util.Locale.getDefault()).ifEmpty { "R" }
            )
            item.addView(circleWrap)
            item.addView(TextView(hostContext).apply {
                text = p.userName
                setTextColor(Color.parseColor(if (p.isSpeaking) "#34D399" else "#CBD5E1"))
                textSize = 10f
                if (p.isSpeaking) setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, dp(2), 0, 0)
            })
            row.addView(item)
        }

        // "+ Invite" circle at the end
        val inviteItem = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                if (room != null) {
                    com.primeott.app.presentation.friends.FriendsBottomSheet.show(
                        context = hostContext,
                        activeRoomCode = room.roomCode,
                        activeRoomName = room.roomName,
                        activeStreamTitle = room.streamTitle
                    )
                }
            }
        }
        val plusWrap = FrameLayout(hostContext).apply {
            setBackgroundResource(R.drawable.wt_bg_circle_glass)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        }
        plusWrap.addView(android.widget.ImageView(hostContext).apply {
            setImageResource(R.drawable.ic_wt_plus)
            setColorFilter(Color.parseColor("#93C5FD"))
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
        })
        inviteItem.addView(plusWrap)
        inviteItem.addView(TextView(hostContext).apply {
            text = hostContext.getString(R.string.common_invite)
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 10f
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, 0)
        })
        row.addView(inviteItem)
    }

    private fun playStreamSourceInEngine(source: StreamSource, title: String, seekMs: Long = 0L) {
        val (cleanUrl, embeddedRef) = WatchRoomStreamSniffer.unpackUrlAndReferer(source.url.trim())
        if (cleanUrl.isEmpty()) return

        val finalRef = source.referer.ifBlank { embeddedRef.ifBlank { WatchRoomStreamSniffer.extractOriginFromUrl(cleanUrl) } }
        val finalOrigin = source.origin.ifBlank { WatchRoomStreamSniffer.extractOriginFromUrl(finalRef).ifBlank { WatchRoomStreamSniffer.extractOriginFromUrl(cleanUrl) } }

        val readySource = source.copy(
            url = cleanUrl,
            referer = finalRef,
            origin = finalOrigin,
            userAgent = source.userAgent.ifBlank { SessionManager.CUSTOM_USER_AGENT },
            isDirectStream = true
        )

        rootView.findViewById<TextView>(R.id.tvRoomStreamTitle)?.text = title
        playerUI.updatePlayerTitleText(title)
        playerUI.updateServerPillText("  ${readySource.label.ifBlank { "REYZO 1" }}")
        playerUI.setBuffering(true)
        playerUI.showControlsWithFade()

        val isLiveStream = currentRoom?.isMovie == false
        playerUI.applyMediaModeUI(isLiveStream)
        if (isLiveStream) {
            isUsingLiveVlcEngine = true
            hasLiveVlcFirstFrame = false
            playerEngine.pauseAndReleaseSocket()
            watchPlayerView.visibility = View.GONE
            watchVlcLayout.visibility = View.VISIBLE

            val liveSources = mutableListOf<StreamSource>()
            val matchedChannel = currentRoom?.streamId?.let { allChannelsFullMap[it] }
                ?: allChannelsFullMap.values.firstOrNull { ch ->
                    ch.streamUrls.any { it.trim() == cleanUrl } || ch.namedSources.any { it.url.trim() == cleanUrl }
                }
            if (matchedChannel != null) {
                matchedChannel.namedSources.forEach { ns ->
                    if (ns.url.isNotBlank() && liveSources.none { it.url == ns.url }) {
                        liveSources.add(ns)
                    }
                }
                matchedChannel.streamUrls.forEachIndexed { idx, raw ->
                    if (raw.isNotBlank() && liveSources.none { it.url == raw }) {
                        liveSources.add(StreamSource(label = "Server ${idx + 1}", url = raw, isDirectStream = true))
                    }
                }
            }
            if (liveSources.none { it.url == readySource.url }) {
                liveSources.add(0, readySource)
            }
            val startIdx = liveSources.indexOfFirst { it.url == readySource.url }.coerceAtLeast(0)
            liveTvPlayerEngine.playSources(
                videoLayout = watchVlcLayout,
                sources = liveSources,
                startIndex = startIdx
            )
            playerUI.syncActiveVideoSurface()
            return
        }

        isUsingLiveVlcEngine = false
        hasLiveVlcFirstFrame = false
        liveTvPlayerEngine.pauseAndReleaseSocket()
        watchVlcLayout.visibility = View.GONE
        watchPlayerView.visibility = View.VISIBLE

        val allToPlay = mutableListOf(readySource)
        streamSniffer.resolvedDirectStreams.forEach { s ->
            if (s.url != readySource.url) allToPlay.add(s)
        }

        playerEngine.playSources(
            playerView = watchPlayerView,
            sources = allToPlay,
            startIndex = 0,
            startPositionMs = seekMs
        )
    }

    private fun loadRealAppCatalog() {
        controllerScope.launch {
            val homeCatalog = withContext(Dispatchers.IO) { OttRepository.fetchHomeSections() }

            allMoviesList.clear()
            val releasedFirst = (
                homeCatalog.popularMovies +
                    homeCatalog.topRatedMovies +
                    homeCatalog.actionMovies
                ).filter { !it.isSeries }.distinctBy { it.id }

            val moviesCombined = (
                releasedFirst + homeCatalog.trendingToday.filter { !it.isSeries }
                ).distinctBy { it.id }

            val releasedQuickPicks = mutableListOf<MediaStreamOption>()
            val releasedIds = releasedFirst.map { it.id }.toSet()

            for (vod in moviesCombined) {
                val opt = MediaStreamOption(
                    id = vod.id,
                    title = vod.title,
                    subtitle = hostContext.getString(R.string.wt_media_movie_sub, vod.year, vod.rating),
                    streamUrl = "",
                    posterUrl = vod.posterUrl,
                    rating = vod.rating.ifBlank { "7.5" },
                    year = vod.year,
                    isMovie = true
                )
                allMoviesList.add(opt)
                val yr = vod.year.take(4).toIntOrNull() ?: 2025
                if (releasedIds.contains(vod.id) && yr <= 2025) {
                    releasedQuickPicks.add(opt)
                }
            }
            if (::lobbyManager.isInitialized) {
                lobbyManager.updateQuickPartyPicks(releasedQuickPicks.ifEmpty { allMoviesList })
            }

            val channels = withContext(Dispatchers.IO) { OttRepository.fetchChannelsByCategory("ALL") }
            allChannelsList.clear()
            allChannelsFullMap.clear()
            for (ch in channels) {
                allChannelsFullMap[ch.id] = ch
                val url = ch.streamUrls.firstOrNull() ?: ch.namedSources.firstOrNull()?.url ?: continue
                allChannelsList.add(
                    MediaStreamOption(
                        id = ch.id,
                        title = ch.name,
                        subtitle = hostContext.getString(R.string.wt_media_live_sub),
                        streamUrl = url,
                        isMovie = false
                    )
                )
            }
            if (::lobbyManager.isInitialized) {
                lobbyManager.updateQuickLiveChannels(allChannelsList)
            }
        }
    }

    private fun selectMediaForRoom(media: MediaStreamOption) {
        val room = currentRoom ?: return
        if (room.hostId != localUserId) {
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_host_only_media), Toast.LENGTH_SHORT).show()
            return
        }

        playerEngine.pauseAndReleaseSocket()
        liveTvPlayerEngine.pauseAndReleaseSocket()
        playerUI.resetProgressUI()

        room.streamTitle = media.title
        room.streamId = media.id
        room.posterUrl = media.posterUrl
        room.streamUrl = ""
        room.playbackPositionMs = 0L

        triggerPlaybackSyncBroadcast()

        if (media.isMovie && media.streamUrl.isEmpty()) {
            playerUI.updatePlayerTitleText(media.title)
            playerUI.showControlsWithFade()
            streamSniffer.extractAndPlayMovie(media) { cleanTmdbId ->
                subtitleManager.loadSubtitlesForMovieAutomatically(cleanTmdbId)
            }
        } else {
            streamSniffer.isExtractingNewMovie = false
            val firstNamed = allChannelsFullMap[media.id]?.namedSources?.firstOrNull()
            val chSource = firstNamed ?: StreamSource(
                label = "LIVE TV",
                url = media.streamUrl,
                referer = media.referer,
                isDirectStream = true
            )
            applyResolvedStreamSourceToRoom(chSource, media.title, isMovie = false)
        }
    }

    private fun applyResolvedStreamSourceToRoom(
        source: StreamSource,
        title: String,
        isMovie: Boolean
    ) {
        val room = currentRoom ?: return
        streamSniffer.isExtractingNewMovie = false
        room.streamUrl = source.url
        room.streamReferer = source.referer
        room.streamOrigin = source.origin
        room.streamServerLabel = source.label.ifBlank { "REYZO 1" }
        room.streamUserAgent = source.userAgent.ifBlank { SessionManager.CUSTOM_USER_AGENT }
        room.streamTitle = title
        room.isMovie = isMovie
        room.isPlaying = true

        if (room.hostId == localUserId || room.playbackPositionMs <= 0L) {
            room.playbackPositionMs = 0L
        }

        room.status = "LIVE"
        playStreamSourceInEngine(source, title, seekMs = room.playbackPositionMs)
        triggerPlaybackSyncBroadcast()
        appendSystemChat(hostContext.getString(R.string.wt_now_playing, title))
        updateRoomHeaderAndPermissionsUI()
    }

    private fun toggleSyncPlayPauseAction() {
        val room = currentRoom ?: return
        val isHost = room.hostId == localUserId
        if (isUsingLiveVlcEngine) {
            if (!isHost) {
                // Viewers can locally pause/resume or unfreeze their own Live TV stream without blocking!
                if (liveTvPlayerEngine.isPlaying()) {
                    liveTvPlayerEngine.pause()
                    playerUI.updatePlayPauseIcon(false)
                } else {
                    playerUI.setBuffering(true)
                    liveTvPlayerEngine.resume()
                    playerUI.updatePlayPauseIcon(true)
                }
                return
            }
            if (liveTvPlayerEngine.isPlaying()) {
                liveTvPlayerEngine.pause()
                room.isPlaying = false
                room.status = "PAUSED"
                playerUI.updatePlayPauseIcon(false)
            } else {
                playerUI.setBuffering(true)
                liveTvPlayerEngine.resume()
                room.isPlaying = true
                room.status = "LIVE"
                playerUI.updatePlayPauseIcon(true)
            }
            room.playbackPositionMs = 0L
            triggerPlaybackSyncBroadcast()
            updateRoomHeaderAndPermissionsUI()
            return
        }
        if (!isHost) {
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_host_only_playback), Toast.LENGTH_SHORT).show()
            return
        }
        val exo = playerEngine.player ?: return
        if (exo.isPlaying) {
            playerEngine.pause()
            room.isPlaying = false
            room.status = "PAUSED"
            playerUI.updatePlayPauseIcon(false)
        } else {
            playerEngine.resume()
            room.isPlaying = true
            room.status = "LIVE"
            playerUI.updatePlayPauseIcon(true)
        }
        room.playbackPositionMs = exo.currentPosition
        triggerPlaybackSyncBroadcast()
        updateRoomHeaderAndPermissionsUI()
    }

    private fun setupRoomListeners() {
        rootView.findViewById<View>(R.id.btnLeaveRoom).setOnClickListener { confirmLeaveRoom() }
        rootView.findViewById<View>(R.id.btnCopyCodePill).setOnClickListener { copyInviteCodeAndLink(shareSheet = false) }
        rootView.findViewById<View>(R.id.btnInviteShare).setOnClickListener { copyInviteCodeAndLink(shareSheet = true) }
        rootView.findViewById<View>(R.id.btnInviteFriends)?.setOnClickListener {
            val room = currentRoom ?: return@setOnClickListener
            com.primeott.app.presentation.friends.FriendsBottomSheet.show(
                context = hostContext,
                activeRoomCode = room.roomCode,
                activeRoomName = room.roomName,
                activeStreamTitle = room.streamTitle
            )
        }

        rootView.findViewById<View>(R.id.btnParticipantsPill).setOnClickListener {
            val room = currentRoom ?: return@setOnClickListener
            val sorted = participantsMap.values.sortedByDescending { it.role == "HOST" }
            dialogsManager.showParticipantsSheet(
                participants = sorted,
                isMeHost = room.hostId == localUserId,
                localUserId = localUserId,
                friendStatusProvider = { p -> getParticipantFriendStatus(p) },
                onAddFriendClick = { p -> sendInRoomFriendRequest(p) },
                onParticipantClick = { p -> openParticipantDialog(p) },
                onMuteAll = {
                    controllerScope.launch {
                        OttRepository.manageWatchRoom(room.roomId, localUserId, "MUTE_ALL")
                    }
                    syncClient.broadcastRoomEvent(room.roomCode, "MUTE_ALL", JSONObject())
                    appendSystemChat(hostContext.getString(R.string.wt_host_muted_all))
                }
            )
        }

        btnHostControlsOpen.setOnClickListener {
            val room = currentRoom ?: return@setOnClickListener
            if (room.hostId != localUserId) return@setOnClickListener
            val wsState = hostContext.getString(
                if (syncClient.isWebSocketConnected) R.string.wt_conn_realtime else R.string.wt_conn_fallback
            )
            val summary = hostContext.getString(
                R.string.wt_host_stats_summary,
                room.roomCode,
                participantsMap.size,
                statTotalMessages,
                wsState
            )
            dialogsManager.showHostControlsCenterDialog(
                room = room,
                statsSummary = summary,
                onRoomUpdated = { updateRoomHeaderAndPermissionsUI() },
                onChatLockChanged = { locked ->
                    controllerScope.launch {
                        OttRepository.manageWatchRoom(
                            roomId = room.roomId,
                            deviceId = localUserId,
                            action = "SET_CHAT_LOCK",
                            isLocked = locked
                        )
                    }
                },
                onPrivacyChanged = { isPriv, pass ->
                    val prevPriv = room.isPrivate
                    controllerScope.launch {
                        val ok = OttRepository.manageWatchRoom(
                            roomId = room.roomId,
                            deviceId = localUserId,
                            action = "SET_PRIVACY",
                            isPrivate = isPriv,
                            password = pass
                        )
                        if (ok) {
                            room.isPrivate = isPriv
                            updateRoomHeaderAndPermissionsUI()
                            syncClient.performCloudflareRoomSync(
                                room = room,
                                isHost = true,
                                isPlaying = playerEngine.isPlaying(),
                                currentPosMs = playerEngine.player?.currentPosition ?: 0L,
                                lastSyncedMessageId = lastSyncedMessageId,
                                isMicMuted = voiceChatManager?.isMuted() ?: true
                            )
                            Toast.makeText(
                                hostContext,
                                hostContext.getString(
                                    if (isPriv) R.string.wt_privacy_now_private else R.string.wt_privacy_now_public
                                ),
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            room.isPrivate = prevPriv
                            updateRoomHeaderAndPermissionsUI()
                            Toast.makeText(
                                hostContext,
                                hostContext.getString(R.string.wt_privacy_update_failed),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                },
                onExtendTime = {
                    room.expiresAt += 3600_000L
                    appendSystemChat(hostContext.getString(R.string.wt_room_extended))
                },
                onLeaveRoom = { confirmLeaveRoom() },
                onCloseRoom = { leaveCurrentRoom(closePermanently = true) }
            )
        }

        rootView.findViewById<View>(R.id.btnOpenMediaPicker).setOnClickListener { openMediaPickerSheet() }

        rootView.findViewById<View>(R.id.btnForceSyncNow).setOnClickListener {
            val room = currentRoom ?: return@setOnClickListener
            if (room.hostId == localUserId) {
                triggerPlaybackSyncBroadcast()
                Toast.makeText(hostContext, hostContext.getString(R.string.wt_synced_all), Toast.LENGTH_SHORT).show()
            } else {
                syncClient.performCloudflareRoomSync(
                    room = room,
                    isHost = false,
                    isPlaying = if (isUsingLiveVlcEngine) liveTvPlayerEngine.isPlaying() else playerEngine.isPlaying(),
                    currentPosMs = if (isUsingLiveVlcEngine) 0L else (playerEngine.player?.currentPosition ?: 0L),
                    lastSyncedMessageId = lastSyncedMessageId,
                    isMicMuted = voiceChatManager?.isMuted() ?: true
                )
                Toast.makeText(hostContext, hostContext.getString(R.string.wt_syncing_host), Toast.LENGTH_SHORT).show()
            }
        }

        btnToggleMic.setOnClickListener { toggleMicrophoneState() }
        btnToggleSpeaker.setOnClickListener {
            val vm = voiceChatManager ?: return@setOnClickListener
            val newMuted = !vm.isSpeakerMuted()
            vm.setSpeakerMuted(newMuted)
            updateSpeakerButtonUI(newMuted)
        }

        // Top-right Settings gear opens Room Settings directly (with Leave Room)
        rootView.findViewById<View>(R.id.btnRoomMoreMenu)?.setOnClickListener {
            val room = currentRoom ?: return@setOnClickListener
            if (room.hostId == localUserId) {
                btnHostControlsOpen.performClick()
            } else {
                val wsState = hostContext.getString(
                    if (syncClient.isWebSocketConnected) R.string.wt_conn_realtime else R.string.wt_conn_fallback
                )
                val summary = hostContext.getString(
                    R.string.wt_host_stats_summary,
                    room.roomCode,
                    participantsMap.size,
                    statTotalMessages,
                    wsState
                )
                dialogsManager.showGuestRoomSettingsSheet(
                    room = room,
                    statsSummary = summary,
                    onOpenParticipants = { rootView.findViewById<View>(R.id.btnParticipantsPill)?.performClick() },
                    onLeaveRoom = { confirmLeaveRoom() }
                )
            }
        }

        // Android TV D-Pad focus highlights on top Settings gear & 4 circular quick actions
        listOf(
            R.id.btnLeaveRoom,
            R.id.btnRoomMoreMenu,
            R.id.btnToggleSpeaker,
            R.id.btnForceSyncNow,
            R.id.btnOpenMediaPicker,
            R.id.btnInviteShare
        ).forEach { btnId ->
            rootView.findViewById<View>(btnId)?.let { v ->
                com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                    view = v,
                    scaleOnFocus = 1.12f,
                    cornerRadiusDp = 19f,
                    makeFocusable = true
                )
            }
        }

        rootView.findViewById<View>(R.id.btnToggleEmojiStrip).setOnClickListener {
            emojiReactionStrip.visibility = if (emojiReactionStrip.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        val emojiMap = mapOf(
            R.id.btnEmojiFire to "🔥",
            R.id.btnEmojiHeart to "❤️",
            R.id.btnEmojiLaugh to "😂",
            R.id.btnEmojiClap to "👏",
            R.id.btnEmojiPopcorn to "🍿",
            R.id.btnEmojiCinema to "🎬",
            R.id.btnEmojiShock to "😱",
            R.id.btnEmojiParty to "🎉"
        )
        for ((viewId, emojiStr) in emojiMap) {
            rootView.findViewById<View>(viewId).setOnClickListener { sendEmojiReaction(emojiStr) }
        }

        rootView.findViewById<View>(R.id.btnSendChatMessage).setOnClickListener { sendChatMessage() }
        etChatMessageInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendChatMessage()
                true
            } else false
        }
        etChatMessageInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val room = currentRoom ?: return
                val hasText = !s.isNullOrBlank()
                if (hasText) {
                    val now = System.currentTimeMillis()
                    if (!isLocalTypingSent || now - lastTypingBroadcastAt >= 2000L) {
                        isLocalTypingSent = true
                        lastTypingBroadcastAt = now
                        syncClient.broadcastTypingState(room.roomCode, true)
                    }
                    mainHandler.removeCallbacks(localTypingStopRunnable)
                    mainHandler.postDelayed(localTypingStopRunnable, 2800L)
                } else if (isLocalTypingSent) {
                    mainHandler.removeCallbacks(localTypingStopRunnable)
                    isLocalTypingSent = false
                    syncClient.broadcastTypingState(room.roomCode, false)
                }
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
    }

    private fun sendChatMessage() {
        val room = currentRoom ?: return
        if (room.isChatLocked && room.hostId != localUserId) {
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_chat_locked_msg), Toast.LENGTH_SHORT).show()
            return
        }
        val text = etChatMessageInput.text.toString().trim()
        if (text.isEmpty()) return
        mainHandler.removeCallbacks(localTypingStopRunnable)
        if (isLocalTypingSent) {
            isLocalTypingSent = false
            syncClient.broadcastTypingState(room.roomCode, false)
        }
        etChatMessageInput.setText("")

        val role = if (room.hostId == localUserId) "HOST" else "PARTICIPANT"
        val msg = ChatMessageModel("MSG-" + System.currentTimeMillis(), localUserId, localUserName, role, text)
        appendChatMessage(msg)

        controllerScope.launch {
            OttRepository.sendRoomMessage(room.roomId, localUserId, text, "TEXT")
        }

        val payload = JSONObject().apply {
            put("msgId", msg.msgId)
            put("senderId", msg.senderId)
            put("senderName", msg.senderName)
            put("senderRole", msg.senderRole)
            put("text", msg.text)
        }
        syncClient.broadcastRoomEvent(room.roomCode, "CHAT_MSG", payload)
    }

    private fun appendChatMessage(msg: ChatMessageModel) {
        if (blockedUserIds.contains(msg.senderId)) return
        if (chatHistory.any { it.msgId == msg.msgId }) return
        // Deduplicate WS message vs HTTP sync catch-up within 6 seconds
        if (!msg.isSystemEvent) {
            val dup = chatHistory.takeLast(8).any {
                !it.isSystemEvent &&
                    it.senderId == msg.senderId &&
                    it.text == msg.text &&
                    abs(it.timestamp - msg.timestamp) < 6000L
            }
            if (dup) return
        }
        chatHistory.add(msg)
        if (!msg.isSystemEvent) statTotalMessages++
        chatAdapter.notifyItemInserted(chatHistory.size - 1)
        rvChatMessages.scrollToPosition(chatHistory.size - 1)
        if (!msg.isSystemEvent && msg.senderId != localUserId && this::playerUI.isInitialized && playerUI.isFullscreenPlayer) {
            val resolvedName = participantsMap[msg.senderId]?.userName?.takeIf { it.isNotBlank() } ?: msg.senderName
            playerUI.showFullscreenChatNotification(resolvedName, msg.text)
        }
    }

    private fun appendSystemChat(text: String) {
        val sysMsg = ChatMessageModel("SYS-" + System.nanoTime(), "SYSTEM", hostContext.getString(R.string.wt_system_sender), "SYSTEM", text, isSystemEvent = true)
        chatHistory.add(sysMsg)
        chatAdapter.notifyItemInserted(chatHistory.size - 1)
        rvChatMessages.scrollToPosition(chatHistory.size - 1)
    }

    private fun sendEmojiReaction(emoji: String) {
        val room = currentRoom ?: return
        spawnFloatingEmoji(emoji)
        controllerScope.launch {
            OttRepository.sendRoomMessage(room.roomId, localUserId, emoji, "REACTION")
        }
        syncClient.broadcastRoomEvent(room.roomCode, "EMOJI", JSONObject().put("emoji", emoji))
    }

    private fun spawnFloatingEmoji(emoji: String) {
        val tv = TextView(hostContext).apply {
            text = emoji
            textSize = 24f
            setTextColor(Color.WHITE)
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            marginStart = Random.nextInt(30, (emojiFloatingOverlay.width.coerceAtLeast(260) - 60).coerceAtLeast(80))
            bottomMargin = 14
        }
        emojiFloatingOverlay.addView(tv, params)
        val animY = ObjectAnimator.ofFloat(tv, "translationY", 0f, -380f).apply { duration = 1900L }
        val animAlpha = ObjectAnimator.ofFloat(tv, "alpha", 1f, 0f).apply { duration = 1900L }
        animY.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { emojiFloatingOverlay.removeView(tv) }
        })
        animY.start()
        animAlpha.start()
    }

    fun onAudioPermissionGranted() {
        val vm = voiceChatManager ?: return
        vm.startVoiceChat()
        if (!vm.isForceMutedByHost()) {
            vm.setMuted(false)
            participantsMap[localUserId]?.isMuted = false
            updateMicButtonUI(false)
        }
    }

    private fun toggleMicrophoneState() {
        val vm = voiceChatManager ?: return
        if (ContextCompat.checkSelfPermission(hostContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            hostActivity?.let { ActivityCompat.requestPermissions(it, arrayOf(Manifest.permission.RECORD_AUDIO), 901) }
            return
        }
        vm.startVoiceChat()
        if (vm.isForceMutedByHost()) {
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_host_muted_you), Toast.LENGTH_SHORT).show()
            return
        }
        val newMuted = !vm.isMuted()
        vm.setMuted(newMuted)
        participantsMap[localUserId]?.isMuted = newMuted
        updateMicButtonUI(newMuted)
    }

    private fun applyServerSyncResult(res: RoomSyncResult) {
        val room = currentRoom ?: return
        val srvRoom = res.room ?: return

        if (room.hostId != localUserId) {
            val stateChanged = room.isPrivate != srvRoom.isPrivate || room.isChatLocked != srvRoom.isLocked
            room.isPrivate = srvRoom.isPrivate
            room.isChatLocked = srvRoom.isLocked
            if (stateChanged) updateRoomHeaderAndPermissionsUI()
        }

        if (res.participants.isNotEmpty()) {
            val nowMs = System.currentTimeMillis()
            val previousSpeaking = participantsMap.mapValues { it.value.isSpeaking }
            // Prune expired leave tombstones (> 190s, longer than server's 180s stale TTL)
            recentlyLeftPeers.entries.removeIf { (_, ts) -> (nowMs - ts) >= 190_000L }
            participantsMap.clear()
            for (p in res.participants) {
                val leftAt = recentlyLeftPeers[p.deviceId]
                if (p.deviceId != localUserId && leftAt != null && (nowMs - leftAt) < 190_000L) {
                    continue
                }
                val roleNorm = if (p.role == "HOST" || p.userName == room.hostName) "HOST" else "PARTICIPANT"
                if (roleNorm == "HOST" && room.hostId.startsWith("HOST_")) {
                    room.hostId = p.deviceId
                }
                participantsMap[p.deviceId] = ParticipantModel(
                    userId = p.deviceId,
                    userName = p.userName,
                    role = roleNorm,
                    isMuted = p.isMuted,
                    isSpeaking = previousSpeaking[p.deviceId] ?: false,
                    userHandle = p.userHandle,
                    avatarBase64 = p.avatarBase64
                )
            }
            room.onlineCount = participantsMap.size.coerceAtLeast(1)
            statPeakViewers = statPeakViewers.coerceAtLeast(room.onlineCount)
        }

        for (m in res.messages) {
            if (m.id > lastSyncedMessageId) lastSyncedMessageId = m.id
            if (m.senderId == localUserId) continue
            val leftAt = recentlyLeftPeers[m.senderId]
            if (leftAt != null && m.createdAt > leftAt) {
                recentlyLeftPeers.remove(m.senderId)
            }
            if (m.messageType == "REACTION") {
                spawnFloatingEmoji(m.content)
            } else {
                val resolvedSenderName = participantsMap[m.senderId]?.userName?.takeIf { it.isNotBlank() }
                    ?: m.senderName.ifBlank { hostContext.getString(R.string.wt_default_viewer) }
                val resolvedRole = when {
                    m.senderId == "SYSTEM" -> "SYSTEM"
                    m.senderId == room.hostId || participantsMap[m.senderId]?.role == "HOST" -> "HOST"
                    else -> "PARTICIPANT"
                }
                appendChatMessage(
                    ChatMessageModel(
                        msgId = "SRV_${m.id}",
                        senderId = m.senderId,
                        senderName = resolvedSenderName,
                        senderRole = resolvedRole,
                        text = m.content,
                        timestamp = if (m.createdAt > 0) m.createdAt else System.currentTimeMillis(),
                        isSystemEvent = m.senderId == "SYSTEM"
                    )
                )
            }
        }

        if (room.hostId != localUserId && !streamSniffer.isExtractingNewMovie) {
            if (srvRoom.contentType.isNotBlank()) {
                room.isMovie = !srvRoom.contentType.equals("LIVE", ignoreCase = true)
            }
            val (srvCleanUrl, srvRef) = WatchRoomStreamSniffer.unpackUrlAndReferer(srvRoom.streamUrl)
            room.isPlaying = srvRoom.isPlaying
            room.playbackPositionMs = srvRoom.playbackPositionMs
            room.status = if (srvRoom.isPlaying) "LIVE" else "PAUSED"
            if (srvRoom.streamId.isNotBlank() && srvRoom.streamId != "0") {
                room.streamId = srvRoom.streamId
            }

            if (srvCleanUrl.isNotEmpty() && srvCleanUrl != room.streamUrl) {
                room.streamUrl = srvCleanUrl
                room.streamReferer = srvRef
                room.streamTitle = srvRoom.contentTitle.ifEmpty { room.streamTitle }
                val guestSource = StreamSource(
                    label = room.streamServerLabel.ifBlank { "REYZO 1" },
                    url = room.streamUrl,
                    referer = room.streamReferer,
                    isDirectStream = true
                )
                playStreamSourceInEngine(guestSource, room.streamTitle, srvRoom.playbackPositionMs)
                if (room.streamId.isNotBlank() && room.streamId != "0") {
                    subtitleManager.loadSubtitlesForMovieAutomatically(room.streamId)
                }
            } else if (srvCleanUrl.isEmpty() && room.streamUrl.isEmpty() && srvRoom.streamId.isNotBlank() && srvRoom.streamId != "0") {
                room.streamTitle = srvRoom.contentTitle.ifEmpty { room.streamTitle }
                streamSniffer.extractAndPlayMovie(
                    MediaStreamOption(
                        id = srvRoom.streamId,
                        title = room.streamTitle,
                        subtitle = hostContext.getString(R.string.wt_badge_movie),
                        streamUrl = "",
                        isMovie = true
                    )
                ) { cleanTmdbId ->
                    subtitleManager.loadSubtitlesForMovieAutomatically(cleanTmdbId)
                }
            } else {
                applySmartPlaybackDriftCorrection(srvRoom.playbackPositionMs, srvRoom.isPlaying)
            }
        }
        updateRoomHeaderAndPermissionsUI()
    }

    private fun getParticipantFriendStatus(target: ParticipantModel): String {
        val handleKey = target.userHandle.trim().lowercase(Locale.US)
        val nameKey = target.userName.trim().lowercase(Locale.US)
        return when {
            (handleKey.isNotEmpty() && knownFriendHandles.contains(handleKey)) ||
                (nameKey.isNotEmpty() && knownFriendHandles.contains(nameKey)) -> "friend"
            (handleKey.isNotEmpty() && sentFriendRequestHandles.contains(handleKey)) ||
                (nameKey.isNotEmpty() && sentFriendRequestHandles.contains(nameKey)) -> "pending"
            else -> "none"
        }
    }

    private fun sendInRoomFriendRequest(target: ParticipantModel) {
        val handleKey = target.userHandle.trim().lowercase(Locale.US)
        val nameKey = target.userName.trim().lowercase(Locale.US)
        val targetIdentifier = handleKey.ifBlank { nameKey }
        if (targetIdentifier.isBlank()) return
        sentFriendRequestHandles.add(targetIdentifier)
        controllerScope.launch {
            val (ok, msg) = com.primeott.app.presentation.friends.FriendsManager.sendFriendRequest(
                hostContext,
                targetIdentifier
            )
            if (!ok) {
                sentFriendRequestHandles.remove(targetIdentifier)
            }
            Toast.makeText(hostContext, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun openParticipantDialog(target: ParticipantModel) {
        val room = currentRoom ?: return
        if (target.userId == localUserId) return
        val isMeHost = room.hostId == localUserId
        val isLocallyMuted = voiceChatManager?.isParticipantMutedLocally(target.userId) == true

        val handleKey = target.userHandle.trim().lowercase(Locale.US)
        val nameKey = target.userName.trim().lowercase(Locale.US)
        val targetIdentifier = handleKey.ifBlank { nameKey }
        val friendStatus = getParticipantFriendStatus(target)

        dialogsManager.showParticipantManagementDialog(
            target = target,
            isMeHost = isMeHost,
            isLocallyMuted = isLocallyMuted,
            friendStatus = friendStatus,
            onAddFriend = if (targetIdentifier.isNotBlank()) {
                { sendInRoomFriendRequest(target) }
            } else null,
            onToggleLocalMute = {
                voiceChatManager?.setParticipantMutedLocally(target.userId, !isLocallyMuted)
            },
            onKickParticipant = {
                controllerScope.launch {
                    OttRepository.manageWatchRoom(room.roomId, localUserId, "KICK", target.userId)
                }
                syncClient.broadcastRoomEvent(
                    room.roomCode,
                    "USER_KICKED",
                    JSONObject().apply {
                        put("targetUserId", target.userId)
                        put("banned", false)
                        put("reason", hostContext.getString(R.string.wt_kicked_reason))
                    }
                )
                participantsMap.remove(target.userId)
                appendSystemChat(hostContext.getString(R.string.wt_system_user_kicked, target.userName))
                updateRoomHeaderAndPermissionsUI()
            },
            onBanParticipant = {
                blockedUserIds.add(target.userId)
                controllerScope.launch {
                    OttRepository.manageWatchRoom(room.roomId, localUserId, "BAN", target.userId)
                }
                syncClient.broadcastRoomEvent(
                    room.roomCode,
                    "USER_KICKED",
                    JSONObject().apply {
                        put("targetUserId", target.userId)
                        put("banned", true)
                        put("reason", hostContext.getString(R.string.wt_room_banned_msg))
                    }
                )
                participantsMap.remove(target.userId)
                appendSystemChat(hostContext.getString(R.string.wt_system_user_banned, target.userName))
                updateRoomHeaderAndPermissionsUI()
            }
        )
    }

    private fun showUserInteractionDialog(targetId: String, targetName: String) {
        if (targetId == "SYSTEM" || targetId == localUserId) return
        val existing = participantsMap[targetId] ?: ParticipantModel(targetId, targetName)
        openParticipantDialog(existing)
    }

    private fun copyInviteCodeAndLink(shareSheet: Boolean) {
        val room = currentRoom ?: return
        if (::lobbyManager.isInitialized) {
            lobbyManager.markCodeAsOwnOrDismissed(room.roomCode)
        }
        val inviteLink = "${com.primeott.app.core.AppConfig.SOCIAL_API_URL.trimEnd('/')}/join/${room.roomCode}"
        val inviteText = hostContext.getString(
            R.string.wt_share_invite_text,
            room.roomName,
            room.streamTitle.ifBlank { hostContext.getString(R.string.wt_choose_media_prompt) },
            inviteLink,
            room.roomCode
        )
        val clipboard = hostContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("WatchTogetherInvite", inviteLink))
        Toast.makeText(hostContext, "✓ #${room.roomCode}", Toast.LENGTH_SHORT).show()
        if (shareSheet) {
            runCatching {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, inviteText)
                }
                hostContext.startActivity(Intent.createChooser(shareIntent, hostContext.getString(R.string.wt_menu_share)))
            }
        }
    }

    fun confirmLeaveRoom() {
        if (playerUI.isFullscreenPlayer) {
            playerUI.toggleFullscreen(false)
            return
        }
        val room = currentRoom ?: return
        val isHost = room.hostId == localUserId
        dialogsManager.confirmLeaveRoom(room.roomName, isHost) { closePerm ->
            leaveCurrentRoom(closePermanently = closePerm)
        }
    }

    fun leaveCurrentRoom(closePermanently: Boolean) {
        if (playerUI.isFullscreenPlayer) playerUI.toggleFullscreen(false)
        val room = currentRoom
        if (room != null) {
            if (::lobbyManager.isInitialized) {
                lobbyManager.markCodeAsOwnOrDismissed(room.roomCode)
            }
            val isClosing = closePermanently
            if (isClosing) {
                syncClient.broadcastRoomEvent(room.roomCode, "ROOM_CLOSED", JSONObject())
            }
            val action = if (isClosing) "CLOSE_ROOM" else "LEAVE"
            controllerScope.launch {
                OttRepository.manageWatchRoom(room.roomId, localUserId, action)
                lobbyManager.fetchActiveRoomsDirectory(cleanOldSelfRooms = false)
            }
        }
        mainHandler.removeCallbacks(resetPlaybackSpeedRunnable)
        mainHandler.removeCallbacks(localTypingStopRunnable)
        isLocalTypingSent = false
        typerClearRunnables.values.forEach { mainHandler.removeCallbacks(it) }
        typerClearRunnables.clear()
        activeTypers.clear()
        tvChatTypingIndicator?.visibility = View.GONE
        chatVoiceLiveBanner?.visibility = View.GONE
        streamSniffer.cleanupHeadlessSniffer()
        playerEngine.pauseAndReleaseSocket()
        liveTvPlayerEngine.pauseAndReleaseSocket()
        isUsingLiveVlcEngine = false
        watchVlcLayout.visibility = View.GONE
        watchPlayerView.visibility = View.VISIBLE
        voiceChatManager?.stopVoiceChat()
        syncClient.disconnectWebSocket()
        currentRoom = null
        layoutActiveRoomContainer.visibility = View.GONE
        (hostActivity as? com.primeott.app.MainActivity)?.setBottomNavVisible(true)
        lobbyManager.showLobby()
        mainHandler.post {
            if (!isDestroyed && currentRoom == null) {
                (hostActivity as? com.primeott.app.MainActivity)?.setBottomNavVisible(true)
            }
        }
    }

    fun handleIntent(intent: Intent?) {
        if (intent == null || isGuestLocked || WatchRoomUtils.isGuestUser(hostContext)) return
        val data = intent.data
        if (data != null) {
            val pathCode = if (data.path?.startsWith("/join/") == true) {
                data.path?.substringAfter("/join/")?.substringBefore("/")?.trim()
            } else null
            val code = data.getQueryParameter("code") ?: data.getQueryParameter("room") ?: pathCode
            if (!code.isNullOrEmpty()) {
                lobbyManager.joinRoomByCodeOrLink(code)
                return
            }
        }

        val passedUrl = intent.getStringExtra(WatchRoomActivity.EXTRA_STREAM_URL)
            ?: intent.getStringExtra("movie_url")
            ?: ""
        val passedStreamId = intent.getStringExtra("stream_id")
            ?: intent.getStringExtra("tmdb_id")
            ?: intent.getStringExtra("movie_id")
            ?: intent.getStringExtra("id")
            ?: ""
        val passedReferer = intent.getStringExtra("stream_referer") ?: ""
        val passedUa = intent.getStringExtra("stream_ua") ?: SessionManager.CUSTOM_USER_AGENT
        val passedTitle = intent.getStringExtra(WatchRoomActivity.EXTRA_STREAM_TITLE)
            ?: intent.getStringExtra(WatchRoomActivity.EXTRA_CHANNEL_NAME)
            ?: intent.getStringExtra("title")
            ?: intent.getStringExtra("movie_title")
            ?: ""
        val passedRoomName = intent.getStringExtra(WatchRoomActivity.EXTRA_ROOM_NAME) ?: ""
        val passedCode = intent.getStringExtra(WatchRoomActivity.EXTRA_ROOM_CODE)
            ?: intent.getStringExtra(WatchRoomActivity.EXTRA_ROOM_ID)
            ?: ""
        val isDirectMovie = intent.getBooleanExtra("direct_movie_launch", false)
        val isLiveChannel = !isDirectMovie && (
            !intent.getStringExtra(WatchRoomActivity.EXTRA_CHANNEL_NAME).isNullOrBlank() ||
                intent.getBooleanExtra("is_live_channel", false)
            )
        val isHostFlag = intent.getBooleanExtra(WatchRoomActivity.EXTRA_IS_HOST, true)

        if (isDirectMovie || passedUrl.isNotEmpty() || passedStreamId.isNotEmpty()) {
            val titleToUse = passedTitle.ifEmpty { hostContext.getString(R.string.wt_choose_media_prompt) }
            val rName = passedRoomName.ifEmpty { hostContext.getString(R.string.wt_default_room_name, localUserName) }
            val isDirectValid = passedUrl.isNotEmpty() && streamSniffer.isLikelyDirectStreamUrl(passedUrl)
            val myHandle = com.primeott.app.presentation.friends.FriendsManager.getCurrentUserKey(hostContext)
            val resolvedContentType = if (isLiveChannel) "LIVE" else "VOD"

            controllerScope.launch {
                val finalCode = if (passedCode.isNotEmpty()) {
                    passedCode
                } else {
                    val (ok, srvCode) = OttRepository.createWatchRoom(
                        deviceId = localUserId,
                        userName = localUserName,
                        roomName = rName,
                        roomIcon = if (isLiveChannel) "📺" else "🎬",
                        isPrivate = false,
                        password = "",
                        allowGuestsControl = true,
                        contentType = resolvedContentType,
                        streamId = passedStreamId.ifEmpty { "0" },
                        contentTitle = titleToUse,
                        contentPoster = "",
                        streamUrl = if (isDirectValid) passedUrl else "",
                        userHandle = myHandle
                    )
                    if (ok && srvCode.isNotEmpty()) srvCode else lobbyManager.generateRoomCode()
                }

                val directRoom = WatchRoomModel(
                    roomId = finalCode,
                    roomCode = finalCode,
                    roomName = rName,
                    hostId = localUserId,
                    hostName = localUserName,
                    isPrivate = false,
                    onlineCount = 1,
                    status = "LIVE",
                    streamId = passedStreamId,
                    streamUrl = if (isDirectValid) passedUrl else "",
                    streamReferer = passedReferer,
                    streamUserAgent = passedUa,
                    streamTitle = titleToUse,
                    category = if (isLiveChannel) "LIVE" else "VOD",
                    isMovie = !isLiveChannel,
                    isPlaying = isDirectValid
                )

                enterWatchRoom(directRoom, isHost = isHostFlag)

                if (isDirectValid) {
                    triggerPlaybackSyncBroadcast()
                } else if (passedStreamId.isEmpty() && passedUrl.isNotEmpty()) {
                    streamSniffer.currentProviderTargets.clear()
                    streamSniffer.currentProviderTargets.add(
                        StreamSource(
                            label = "REYZO 1",
                            url = passedUrl,
                            referer = passedReferer,
                            userAgent = passedUa,
                            isDirectStream = false
                        )
                    )
                    streamSniffer.loadProviderInHeadlessSniffer(0, titleToUse)
                }
            }
        } else if (passedCode.isNotEmpty()) {
            lobbyManager.joinRoomByCodeOrLink(passedCode)
        }
    }

    fun handleRemoteKeyMediaPlayPause() {
        if (currentRoom != null) toggleSyncPlayPauseAction()
    }

    fun handleRemoteKeySeek(deltaMs: Long) {
        if (currentRoom != null) seekRoomPlayerByDeltaMs(deltaMs)
    }

    fun onOrientationChanged(isLandscape: Boolean) {
        if (currentRoom == null || !this::playerUI.isInitialized) return
        val isPhone = hostContext.resources.configuration.smallestScreenWidthDp < 600
        if (!isPhone) return
        if (playerUI.isFullscreenPlayer != isLandscape) {
            playerUI.applyFullscreenMode(enterFullscreen = isLandscape, changeOrientation = false)
        } else {
            playerUI.syncActiveVideoSurface()
        }
    }

    fun onPictureInPictureModeChanged(inPip: Boolean) {
        if (this::playerUI.isInitialized && currentRoom != null) {
            playerUI.onPictureInPictureModeChanged(inPip)
        }
    }

    fun release() {
        isDestroyed = true
        if (this::lobbyManager.isInitialized) {
            lobbyManager.stopLobbyAutoRefresh()
        }
        val room = currentRoom
        if (room != null) {
            if (room.hostId == localUserId) {
                syncClient.broadcastRoomEvent(room.roomCode, "ROOM_CLOSED", JSONObject())
                CoroutineScope(Dispatchers.IO).launch {
                    OttRepository.manageWatchRoom(room.roomId, localUserId, "CLOSE_ROOM")
                }
            } else {
                CoroutineScope(Dispatchers.IO).launch {
                    OttRepository.manageWatchRoom(room.roomId, localUserId, "LEAVE")
                }
            }
        }
        playerUI.release()
        streamSniffer.release()
        syncClient.disconnectWebSocket()
        controllerScope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        voiceChatManager?.release()
        playerEngine.release()
        if (this::liveTvPlayerEngine.isInitialized) {
            liveTvPlayerEngine.release()
        }
    }
}

class WatchRoomActivity : AppCompatActivity() {

    private var controller: WatchTogetherController? = null
    private var maintenanceOverlay: com.primeott.app.presentation.common.SectionMaintenanceOverlay? = null

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.primeott.app.presentation.common.LocaleHelper.applyLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sm = com.primeott.app.data.remote.SessionManager
        if (!sm.WATCH_TOGETHER_ENABLED && !sm.isCurrentUserAdmin(this)) {
            Toast.makeText(this, getString(R.string.flag_watch_together_disabled), Toast.LENGTH_LONG).show()
            finish()
            return
        }
        setContentView(R.layout.activity_watch_room)
        val root = findViewById<View>(R.id.rootWatchTogether)
        controller = WatchTogetherController(this, root, this, isStandaloneActivity = true).also {
            it.init()
            it.handleIntent(intent)
        }
        val contentHost = findViewById<ViewGroup>(android.R.id.content)
        if (contentHost != null) {
            maintenanceOverlay = com.primeott.app.presentation.common.SectionMaintenanceOverlay(
                context = this,
                sectionKey = SessionManager.SECTION_WATCH_TOGETHER,
                bottomClearanceDp = 24,
                showBackButton = true,
                onBackClicked = { finish() }
            ).also { it.attachTo(contentHost) }
        }
    }

    override fun onResume() {
        super.onResume()
        maintenanceOverlay?.refresh()
        controller?.onLobbyVisibilityChanged(true)
    }

    override fun onPause() {
        controller?.onLobbyVisibilityChanged(false)
        super.onPause()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.onOrientationChanged(newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
    }

    @Deprecated("Deprecated in Java")
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        controller?.onPictureInPictureModeChanged(isInPictureInPictureMode)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        controller?.handleIntent(intent)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (SessionManager.isSectionInMaintenance(SessionManager.SECTION_WATCH_TOGETHER)) {
            finish()
            return
        }
        if (controller?.currentRoom != null) {
            controller?.confirmLeaveRoom()
        } else {
            super.onBackPressed()
        }
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        val c = controller
        if (c != null && c.currentRoom != null) {
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    c.handleRemoteKeyMediaPlayPause()
                    return true
                }
                android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    c.handleRemoteKeySeek(-15_000L)
                    return true
                }
                android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    c.handleRemoteKeySeek(15_000L)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 901 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            controller?.onAudioPermissionGranted()
        }
    }

    override fun onDestroy() {
        maintenanceOverlay?.detach()
        maintenanceOverlay = null
        controller?.release()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ROOM_CODE = "room_code"
        const val EXTRA_ROOM_ID = "room_id"
        const val EXTRA_ROOM_NAME = "room_name"
        const val EXTRA_ROOM_PASS = "room_pass"
        const val EXTRA_ROOM_PASSWORD = "room_password"
        const val EXTRA_PASSWORD = "password"
        const val EXTRA_STREAM_URL = "stream_url"
        const val EXTRA_STREAM_TITLE = "stream_title"
        const val EXTRA_CHANNEL_NAME = "channel_name"
        const val EXTRA_IS_HOST = "is_host"
        const val EXTRA_IS_PRIVATE = "is_private"
    }
}