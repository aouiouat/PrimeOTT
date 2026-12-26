package com.primeott.app.presentation.watch

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.net.Uri
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.primeott.app.R
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.RoomSyncResult
import com.primeott.app.presentation.auth.AvatarStorageHelper
import com.primeott.app.presentation.common.DeviceDisplayUtils
import com.primeott.app.presentation.friends.FriendEntry
import com.primeott.app.presentation.friends.FriendsBottomSheet
import com.primeott.app.presentation.friends.FriendsManager
import com.primeott.app.presentation.friends.FriendsSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.random.Random

/**
 * WatchLobbyManager - Luxury OLED Watch Together Lobby:
 * - Online Friends Stories Strip (1-tap join friend's room or open Friends hub)
 * - Live Social Pulse Header (online friends + active rooms + pending requests badge)
 * - Smart Clipboard 6-Char Room Code Auto-Detector
 * - 6-Box OTP Join-By-Code Sheet
 * - VIP Cinema Hero Card (dual Film / Live TV quick launch)
 * - Tonight's Picks Horizontal Movie Carousel (1-tap Watch Party launch)
 * - Cinematic Active Rooms Cards with poster backdrop
 */
class WatchLobbyManager(
    private val hostContext: Context,
    private val rootView: View,
    private val hostActivity: Activity?,
    private val isStandaloneActivity: Boolean,
    private val scope: CoroutineScope,
    private val localUserId: String,
    private val localUserName: String,
    private val dialogsManager: WatchRoomDialogs,
    private val isInActiveRoom: () -> Boolean,
    private val onEnterRoom: (WatchRoomModel, Boolean, RoomSyncResult?) -> Unit
) {
    lateinit var layoutLobbyContainer: LinearLayout
        private set

    private lateinit var etRoomSearch: EditText
    private var btnClearRoomSearch: View? = null
    private var lobbyPulseDot: View? = null
    private lateinit var tvLobbyStatsSummary: TextView
    private var tvFriendsBadge: TextView? = null

    private var cardClipboardBanner: View? = null
    private var tvClipboardDetectedCode: TextView? = null
    private var friendsStripRow: LinearLayout? = null

    private var layoutActiveRoomsHeader: View? = null
    private var tvActiveRoomsCount: TextView? = null
    private lateinit var rvActiveRooms: RecyclerView
    private lateinit var tvEmptyRoomsHint: View

    private var layoutQuickPicksSection: View? = null
    private var rvQuickPartyPicks: RecyclerView? = null

    private lateinit var chipFilterAll: TextView
    private lateinit var chipFilterPublic: TextView
    private lateinit var chipFilterPrivate: TextView
    private lateinit var chipFilterMovies: TextView
    private lateinit var chipFilterChannels: TextView

    private val activeRoomsList = mutableListOf<WatchRoomModel>()
    private val adapterItems = mutableListOf<WatchRoomModel>()
    private lateinit var activeRoomsAdapter: ActiveRoomsAdapter

    private val quickPicksItems = mutableListOf<MediaStreamOption>()
    private var quickPicksAdapter: QuickPartyPicksAdapter? = null

    private var currentLobbyFilter = "ALL"
    private var latestFriendsSnapshot = FriendsSnapshot()
    private var lastFriendsFetchAt = 0L
    private var detectedClipboardCode: String = ""
    private var dismissedClipboardCode: String = ""
    private var isLaunchingQuickParty = false

    private val fontBold by lazy { runCatching { ResourcesCompat.getFont(hostContext, R.font.product_sans_bold) }.getOrNull() }
    private val fontRegular by lazy { runCatching { ResourcesCompat.getFont(hostContext, R.font.product_sans_egular) }.getOrNull() }
    private fun dp(v: Int) = WatchRoomUtils.dp(hostContext, v)

    fun bindAndSetup() {
        layoutLobbyContainer = rootView.findViewById(R.id.layoutLobbyContainer)

        val btnLobbyBack = rootView.findViewById<View>(R.id.btnLobbyBack)
        btnLobbyBack.visibility = if (isStandaloneActivity) View.VISIBLE else View.GONE
        btnLobbyBack.setOnClickListener { hostActivity?.finish() }

        etRoomSearch = rootView.findViewById(R.id.etRoomSearch)
        btnClearRoomSearch = rootView.findViewById(R.id.btnClearRoomSearch)
        lobbyPulseDot = rootView.findViewById(R.id.lobbyPulseDot)
        tvLobbyStatsSummary = rootView.findViewById(R.id.tvLobbyStatsSummary)
        tvFriendsBadge = rootView.findViewById(R.id.tvFriendsBadge)

        cardClipboardBanner = rootView.findViewById(R.id.cardClipboardBanner)
        tvClipboardDetectedCode = rootView.findViewById(R.id.tvClipboardDetectedCode)
        friendsStripRow = rootView.findViewById(R.id.friendsStripRow)

        layoutActiveRoomsHeader = rootView.findViewById(R.id.layoutActiveRoomsHeader)
        tvActiveRoomsCount = rootView.findViewById(R.id.tvActiveRoomsCount)
        rvActiveRooms = rootView.findViewById(R.id.rvActiveRooms)
        tvEmptyRoomsHint = rootView.findViewById(R.id.tvEmptyRoomsHint)

        layoutQuickPicksSection = rootView.findViewById(R.id.layoutQuickPicksSection)
        rvQuickPartyPicks = rootView.findViewById(R.id.rvQuickPartyPicks)

        chipFilterAll = rootView.findViewById(R.id.chipFilterAll)
        chipFilterPublic = rootView.findViewById(R.id.chipFilterPublic)
        chipFilterPrivate = rootView.findViewById(R.id.chipFilterPrivate)
        chipFilterMovies = rootView.findViewById(R.id.chipFilterMovies)
        chipFilterChannels = rootView.findViewById(R.id.chipFilterChannels)

        // 1. Active Rooms RecyclerView
        activeRoomsAdapter = ActiveRoomsAdapter(hostContext, adapterItems) { room ->
            joinRoomByCodeOrLink(room.roomCode)
        }
        rvActiveRooms.layoutManager = LinearLayoutManager(hostContext)
        rvActiveRooms.adapter = activeRoomsAdapter

        // 2. Tonight's Picks Horizontal Carousel
        rvQuickPartyPicks?.let { rv ->
            quickPicksAdapter = QuickPartyPicksAdapter(hostContext, quickPicksItems) { movie ->
                createQuickMoviePartyRoom(movie)
            }
            rv.layoutManager = LinearLayoutManager(hostContext, LinearLayoutManager.HORIZONTAL, false)
            rv.adapter = quickPicksAdapter
        }

        // 3. Create Room Triggers (Header + Hero Dual Quick-Launch)
        fun openCreateSheet(preferredTab: String) {
            dialogsManager.showCreateRoomDialog(localUserName) { title, isPriv, rawPass ->
                createNewRoomOnServer(title, isPriv, rawPass, preferredTab = preferredTab)
            }
        }
        rootView.findViewById<View>(R.id.btnCreateRoomOpen)?.apply {
            setOnClickListener { openCreateSheet("MOVIES") }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.05f, cornerRadiusDp = 14f, makeFocusable = true)
        }
        rootView.findViewById<View>(R.id.btnHeroStartMovie)?.apply {
            setOnClickListener { openCreateSheet("MOVIES") }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.04f, cornerRadiusDp = 14f, makeFocusable = true)
        }
        rootView.findViewById<View>(R.id.btnHeroStartLive)?.apply {
            setOnClickListener { openCreateSheet("CHANNELS") }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.04f, cornerRadiusDp = 14f, makeFocusable = true)
        }

        // 4. Join by 6-Box OTP Code Triggers (Header Key + Hero Pill)
        val openJoinCodeSheet = View.OnClickListener {
            dialogsManager.showJoinByCodeSheet(initialCode = detectedClipboardCode) { code ->
                joinRoomByCodeOrLink(code)
            }
        }
        rootView.findViewById<View>(R.id.btnOpenJoinCode)?.apply {
            setOnClickListener(openJoinCodeSheet)
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.08f, cornerRadiusDp = 999f, makeFocusable = true)
        }
        rootView.findViewById<View>(R.id.btnHeroJoinCode)?.apply {
            setOnClickListener(openJoinCodeSheet)
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.03f, cornerRadiusDp = 14f, makeFocusable = true)
        }

        // 5. Smart Clipboard Banner Actions
        rootView.findViewById<View>(R.id.btnClipboardJoinNow)?.setOnClickListener {
            val code = detectedClipboardCode
            if (code.isNotBlank()) {
                dismissedClipboardCode = code
                cardClipboardBanner?.visibility = View.GONE
                joinRoomByCodeOrLink(code)
            }
        }
        rootView.findViewById<View>(R.id.btnClipboardDismiss)?.setOnClickListener {
            dismissedClipboardCode = detectedClipboardCode
            cardClipboardBanner?.visibility = View.GONE
        }

        // 6. Friends Button
        rootView.findViewById<View>(R.id.btnLobbyFriends)?.apply {
            setOnClickListener { openFriendsHub() }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.08f, cornerRadiusDp = 999f, makeFocusable = true)
        }

        // 7. Subtle Search-Bar Refresh + Clear
        rootView.findViewById<View>(R.id.btnRefreshRooms)?.setOnClickListener { v ->
            v.animate().rotationBy(360f).setDuration(420L).start()
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_refreshing_rooms), Toast.LENGTH_SHORT).show()
            fetchActiveRoomsDirectory(cleanOldSelfRooms = false)
            fetchFriendsStrip(force = true)
        }

        btnClearRoomSearch?.setOnClickListener {
            etRoomSearch.setText("")
        }

        etRoomSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                btnClearRoomSearch?.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                applyRoomSearchAndFilters()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // 8. Filter Chips
        val filterClick = View.OnClickListener { v ->
            currentLobbyFilter = when (v.id) {
                R.id.chipFilterPublic -> "PUBLIC"
                R.id.chipFilterPrivate -> "PRIVATE"
                R.id.chipFilterMovies -> "MOVIES"
                R.id.chipFilterChannels -> "CHANNELS"
                else -> "ALL"
            }
            updateFilterChipsUI()
            applyRoomSearchAndFilters()
        }
        chipFilterPrivate.visibility = View.GONE
        listOf(chipFilterAll, chipFilterPublic, chipFilterMovies, chipFilterChannels).forEach { chip ->
            chip.setOnClickListener(filterClick)
            DeviceDisplayUtils.attachTvFocusEffect(chip, scaleOnFocus = 1.06f, cornerRadiusDp = 999f, makeFocusable = true)
        }

        // Render initial friends placeholder immediately so layout height never jumps
        renderFriendsStrip(latestFriendsSnapshot)
    }

    private fun openFriendsHub() {
        FriendsBottomSheet.show(
            context = hostContext,
            onJoinRoomCode = { code -> joinRoomByCodeOrLink(code) }
        )
        // Refresh strip shortly after interaction
        lobbyHandler.postDelayed({ fetchFriendsStrip(force = true) }, 1800L)
    }

    /**
     * Populates the horizontal "Tonight's Picks" movie carousel from WatchRoomActivity's real TMDB catalog.
     */
    fun updateQuickPartyPicks(movies: List<MediaStreamOption>) {
        val picked = movies.filter { it.isMovie && it.posterUrl.isNotBlank() }.take(14)
        if (picked.isEmpty()) return
        quickPicksAdapter?.submitList(picked)
        layoutQuickPicksSection?.visibility = View.VISIBLE
    }

    private val lobbyHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var isLobbyAutoRefreshing = false
    private val lobbyRefreshRunnable = object : Runnable {
        override fun run() {
            if (!isLobbyAutoRefreshing) return
            if (!isInActiveRoom() && this@WatchLobbyManager::layoutLobbyContainer.isInitialized && layoutLobbyContainer.visibility == View.VISIBLE) {
                fetchActiveRoomsDirectory(cleanOldSelfRooms = false)
                fetchFriendsStrip(force = false)
            }
            lobbyHandler.postDelayed(this, 4500L)
        }
    }

    fun startLobbyAutoRefresh(immediate: Boolean = true) {
        isLobbyAutoRefreshing = true
        lobbyHandler.removeCallbacks(lobbyRefreshRunnable)
        if (immediate) {
            fetchActiveRoomsDirectory(cleanOldSelfRooms = false)
            fetchFriendsStrip(force = true)
            checkClipboardForRoomCode()
            lobbyHandler.postDelayed(lobbyRefreshRunnable, 4500L)
        } else {
            lobbyHandler.postDelayed(lobbyRefreshRunnable, 4500L)
        }
    }

    fun stopLobbyAutoRefresh() {
        isLobbyAutoRefreshing = false
        lobbyHandler.removeCallbacks(lobbyRefreshRunnable)
    }

    fun showLobby() {
        layoutLobbyContainer.visibility = View.VISIBLE
        (hostActivity as? com.primeott.app.MainActivity)?.setBottomNavVisible(true)
        startLobbyAutoRefresh(immediate = true)
    }

    fun hideLobby() {
        stopLobbyAutoRefresh()
        layoutLobbyContainer.visibility = View.GONE
    }

    /**
     * Checks clipboard for a REYZO room invite link or #XXXXXX code without being intrusive.
     */
    private fun checkClipboardForRoomCode() {
        val banner = cardClipboardBanner ?: return
        try {
            val cm = hostContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            if (!cm.hasPrimaryClip()) {
                banner.visibility = View.GONE
                return
            }
            val raw = cm.primaryClip?.getItemAt(0)?.coerceToText(hostContext)?.toString()?.trim().orEmpty()
            val extracted = extractSmartClipboardRoomCode(raw)
            if (extracted.isNotEmpty() && extracted != dismissedClipboardCode) {
                detectedClipboardCode = extracted
                tvClipboardDetectedCode?.text = hostContext.getString(R.string.wt_clipboard_detected, "#$extracted")
                banner.visibility = View.VISIBLE
            } else {
                detectedClipboardCode = ""
                banner.visibility = View.GONE
            }
        } catch (_: Exception) {
            banner.visibility = View.GONE
        }
    }

    private fun extractSmartClipboardRoomCode(raw: String): String {
        if (raw.isBlank() || raw.length > 180) return ""
        if (raw.contains("/join/")) {
            val c = raw.substringAfterLast("/join/").substringBefore("?").substringBefore("/")
                .uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")
            if (c.length in 5..8) return c.take(6)
        }
        if (raw.contains("code=") || raw.contains("room=")) {
            val uri = runCatching { Uri.parse(raw) }.getOrNull()
            val c = (uri?.getQueryParameter("code") ?: uri?.getQueryParameter("room") ?: "")
                .uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")
            if (c.length in 5..8) return c.take(6)
        }
        // Explicit #CODE format
        if (raw.startsWith("#")) {
            val c = raw.substring(1).trim().uppercase(Locale.US)
            if (Regex("^[A-Z0-9]{6}$").matches(c)) return c
        }
        // Pure 6-char uppercase alphanumeric code containing at least 1 digit (avoids ordinary English words)
        if (Regex("^[A-Z0-9]{6}$").matches(raw) && raw.any { it.isDigit() }) {
            return raw
        }
        return ""
    }

    /**
     * Fetches friends & pending requests/invites (throttled to every 15s unless forced).
     */
    private fun fetchFriendsStrip(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastFriendsFetchAt) < 15_000L) return
        lastFriendsFetchAt = now
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                runCatching { FriendsManager.fetchFriendsData(hostContext) }.getOrNull()
            } ?: return@launch
            latestFriendsSnapshot = snapshot
            renderFriendsStrip(snapshot)
            updateLivePulseSummary()
        }
    }

    private fun renderFriendsStrip(snapshot: FriendsSnapshot) {
        val row = friendsStripRow ?: return
        row.removeAllViews()

        val pendingCount = snapshot.incomingRequests.size + snapshot.roomInvites.size
        tvFriendsBadge?.let { badge ->
            if (pendingCount > 0) {
                badge.text = if (pendingCount > 9) "9+" else pendingCount.toString()
                badge.visibility = View.VISIBLE
            } else {
                badge.visibility = View.GONE
            }
        }

        // Circle 0: "+ Friends" hub trigger (shows live badge if pending invites/requests exist)
        row.addView(buildAddFriendsCircle(pendingCount))

        // Sort friends: In-Room first -> Online -> Offline (up to 12)
        val sortedFriends = snapshot.friends
            .sortedWith(
                compareByDescending<FriendEntry> { it.activeRoomCode.isNotBlank() }
                    .thenByDescending { it.isOnline }
                    .thenBy { it.displayName.lowercase(Locale.getDefault()) }
            )
            .take(12)

        if (sortedFriends.isEmpty()) {
            // Sleek inline prompt pill encouraging user to add friends
            val promptPill = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.wt_bg_pill_input)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(4)
                    gravity = Gravity.CENTER_VERTICAL
                }
                setOnClickListener { openFriendsHub() }
                DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.03f, cornerRadiusDp = 16f, makeFocusable = true)
            }
            promptPill.addView(TextView(hostContext).apply {
                text = hostContext.getString(R.string.wt_friends_strip_empty_cta)
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 12f
                typeface = fontRegular ?: Typeface.DEFAULT
                maxLines = 2
            })
            row.addView(promptPill)
            return
        }

        for (friend in sortedFriends) {
            row.addView(buildFriendStoryItem(friend))
        }
    }

    private fun buildAddFriendsCircle(pendingCount: Int): View {
        val col = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10)
            }
            setOnClickListener { openFriendsHub() }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.07f, cornerRadiusDp = 14f, makeFocusable = true)
        }

        val ringFrame = FrameLayout(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
        }
        val circle = FrameLayout(hostContext).apply {
            setBackgroundResource(R.drawable.wt_bg_friend_ring_add)
            layoutParams = FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER)
        }
        circle.addView(ImageView(hostContext).apply {
            setImageResource(R.drawable.ic_wt_plus)
            setColorFilter(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
        })
        ringFrame.addView(circle)

        if (pendingCount > 0) {
            ringFrame.addView(TextView(hostContext).apply {
                text = if (pendingCount > 9) "9+" else pendingCount.toString()
                setTextColor(Color.WHITE)
                textSize = 9.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_circle_crimson)
                minWidth = dp(18)
                setPadding(dp(4), 0, dp(4), 0)
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(18), Gravity.TOP or Gravity.END)
            })
        }

        val label = TextView(hostContext).apply {
            text = hostContext.getString(R.string.wt_friends_strip_add)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
        }

        col.addView(ringFrame)
        col.addView(label)
        return col
    }

    private fun buildFriendStoryItem(friend: FriendEntry): View {
        val inRoom = friend.activeRoomCode.isNotBlank()
        val isOnline = friend.isOnline || inRoom

        val col = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10)
            }
            setOnClickListener {
                if (inRoom) {
                    joinRoomByCodeOrLink(friend.activeRoomCode)
                } else {
                    openFriendsHub()
                }
            }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.07f, cornerRadiusDp = 14f, makeFocusable = true)
        }

        val ringFrame = FrameLayout(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
        }

        val ringBg = View(hostContext).apply {
            setBackgroundResource(
                when {
                    inRoom -> R.drawable.wt_bg_friend_ring_inroom
                    isOnline -> R.drawable.wt_bg_friend_ring_online
                    else -> R.drawable.wt_bg_friend_ring_add
                }
            )
            alpha = if (isOnline) 1f else 0.55f
            layoutParams = FrameLayout.LayoutParams(dp(54), dp(54))
        }

        val avatarSize = dp(44)
        val tvFallback = TextView(hostContext).apply {
            setBackgroundResource(R.drawable.wt_bg_avatar_circle)
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            alpha = if (isOnline) 1f else 0.65f
            layoutParams = FrameLayout.LayoutParams(avatarSize, avatarSize, Gravity.CENTER)
        }
        val ivPhoto = ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            alpha = if (isOnline) 1f else 0.65f
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(avatarSize, avatarSize, Gravity.CENTER)
        }

        val displayName = friend.displayName.ifBlank { friend.username }
        val initChar = displayName.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "R" }
        AvatarStorageHelper.loadBase64OrRemoteAvatar(
            context = hostContext,
            userKey = friend.username.lowercase(Locale.US),
            avatarBase64 = friend.avatarBase64,
            ivPhoto = ivPhoto,
            tvFallback = tvFallback,
            fallbackText = initChar
        )

        ringFrame.addView(ringBg)
        ringFrame.addView(tvFallback)
        ringFrame.addView(ivPhoto)

        if (inRoom) {
            // Crimson LIVE play pill at bottom of circle -> signals 1-tap join!
            ringFrame.addView(TextView(hostContext).apply {
                text = "▶"
                setTextColor(Color.WHITE)
                textSize = 8.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_circle_crimson)
                layoutParams = FrameLayout.LayoutParams(dp(19), dp(19), Gravity.BOTTOM or Gravity.END)
            })
        } else if (isOnline) {
            ringFrame.addView(View(hostContext).apply {
                setBackgroundResource(R.drawable.wt_bg_online_dot)
                layoutParams = FrameLayout.LayoutParams(dp(12), dp(12), Gravity.BOTTOM or Gravity.END).apply {
                    bottomMargin = dp(2)
                    marginEnd = dp(2)
                }
            })
        }

        val label = TextView(hostContext).apply {
            text = displayName.substringBefore(" ")
            setTextColor(
                when {
                    inRoom -> Color.parseColor("#FF858D")
                    isOnline -> Color.WHITE
                    else -> Color.parseColor("#7D8799")
                }
            )
            textSize = 11f
            typeface = if (isOnline) (fontBold ?: Typeface.DEFAULT_BOLD) else (fontRegular ?: Typeface.DEFAULT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
        }

        col.addView(ringFrame)
        col.addView(label)
        return col
    }

    fun fetchActiveRoomsDirectory(@Suppress("UNUSED_PARAMETER") cleanOldSelfRooms: Boolean = false) {
        scope.launch {
            val rooms = OttRepository.fetchActiveWatchRooms()
            activeRoomsList.clear()

            for (r in rooms) {
                if (r.isPrivate) continue
                val rId = r.roomId.ifEmpty { r.roomCode }
                if (rId.isBlank()) continue

                val isMovieRoom = !r.contentType.equals("LIVE", ignoreCase = true)
                activeRoomsList.add(
                    WatchRoomModel(
                        roomId = rId,
                        roomCode = r.roomCode,
                        roomName = r.roomName,
                        hostId = "",
                        hostName = r.hostName,
                        isPrivate = r.isPrivate,
                        onlineCount = r.participantCount.coerceAtLeast(1),
                        status = "LIVE",
                        streamUrl = "",
                        streamTitle = r.contentTitle.ifEmpty { hostContext.getString(R.string.wt_choose_media_prompt) },
                        isMovie = isMovieRoom,
                        hostHandle = r.hostHandle,
                        hostAvatarBase64 = r.hostAvatarBase64,
                        posterUrl = r.contentPoster
                    )
                )
            }
            applyRoomSearchAndFilters()
        }
    }

    private fun createNewRoomOnServer(
        title: String,
        isPriv: Boolean,
        rawPass: String,
        preferredTab: String = "MOVIES"
    ) {
        scope.launch {
            val myHandle = FriendsManager.getCurrentUserKey(hostContext)
            val myDisplay = FriendsManager.getCurrentDisplayName(hostContext).ifBlank { localUserName }
            val contentType = if (preferredTab.equals("CHANNELS", ignoreCase = true)) "LIVE" else "VOD"
            val (ok, serverCode) = OttRepository.createWatchRoom(
                deviceId = localUserId,
                userName = myDisplay,
                roomName = title,
                roomIcon = if (contentType == "LIVE") "📺" else "🎬",
                isPrivate = isPriv,
                password = rawPass,
                allowGuestsControl = true,
                contentType = contentType,
                streamId = "0",
                contentTitle = hostContext.getString(R.string.wt_choose_media_prompt),
                contentPoster = "",
                streamUrl = "",
                userHandle = myHandle
            )

            val finalCode = if (ok && serverCode.isNotEmpty()) serverCode else generateRoomCode()
            val newRoom = WatchRoomModel(
                roomId = finalCode,
                roomCode = finalCode,
                roomName = title,
                hostId = localUserId,
                hostName = myDisplay,
                isPrivate = isPriv,
                passwordHash = if (isPriv && rawPass.isNotEmpty()) WatchRoomUtils.sha256(rawPass) else "",
                onlineCount = 1,
                status = "LIVE",
                streamUrl = "",
                streamTitle = hostContext.getString(R.string.wt_choose_media_prompt),
                isMovie = contentType != "LIVE",
                isPlaying = false,
                hostHandle = myHandle,
                preferredPickerTab = preferredTab
            )
            onEnterRoom(newRoom, true, null)
        }
    }

    /**
     * 1-Tap Watch Party launch directly from a "Tonight's Picks" movie poster!
     */
    private fun createQuickMoviePartyRoom(movie: MediaStreamOption) {
        if (isLaunchingQuickParty) return
        isLaunchingQuickParty = true
        Toast.makeText(
            hostContext,
            hostContext.getString(R.string.wt_launching_party_toast, movie.title),
            Toast.LENGTH_SHORT
        ).show()

        scope.launch {
            try {
                val myHandle = FriendsManager.getCurrentUserKey(hostContext)
                val myDisplay = FriendsManager.getCurrentDisplayName(hostContext).ifBlank { localUserName }
                val roomTitle = movie.title.take(36)
                val (ok, serverCode) = OttRepository.createWatchRoom(
                    deviceId = localUserId,
                    userName = myDisplay,
                    roomName = roomTitle,
                    roomIcon = "🎬",
                    isPrivate = false,
                    password = "",
                    allowGuestsControl = true,
                    contentType = "VOD",
                    streamId = movie.id,
                    contentTitle = movie.title,
                    contentPoster = movie.posterUrl,
                    streamUrl = "",
                    userHandle = myHandle
                )

                val finalCode = if (ok && serverCode.isNotEmpty()) serverCode else generateRoomCode()
                val newRoom = WatchRoomModel(
                    roomId = finalCode,
                    roomCode = finalCode,
                    roomName = roomTitle,
                    hostId = localUserId,
                    hostName = myDisplay,
                    isPrivate = false,
                    onlineCount = 1,
                    status = "LIVE",
                    streamId = movie.id,
                    streamUrl = "",
                    streamTitle = movie.title,
                    isMovie = true,
                    isPlaying = true,
                    hostHandle = myHandle,
                    posterUrl = movie.posterUrl
                )
                onEnterRoom(newRoom, true, null)
            } finally {
                isLaunchingQuickParty = false
            }
        }
    }

    fun joinRoomByCodeOrLink(input: String, password: String = "") {
        var extractedCode = input.uppercase(Locale.US)
        if (input.contains("/join/")) {
            extractedCode = input.substringAfterLast("/join/").substringBefore("?").substringBefore("/").uppercase(Locale.US)
        } else if (input.contains("code=")) {
            extractedCode = Uri.parse(input).getQueryParameter("code")?.uppercase(Locale.US) ?: extractedCode
        } else if (input.contains("room=")) {
            extractedCode = Uri.parse(input).getQueryParameter("room")?.uppercase(Locale.US) ?: extractedCode
        }
        extractedCode = extractedCode.replace("#", "").trim()

        Toast.makeText(hostContext, "#$extractedCode...", Toast.LENGTH_SHORT).show()

        scope.launch {
            val myHandle = FriendsManager.getCurrentUserKey(hostContext)
            val myDisplay = FriendsManager.getCurrentDisplayName(hostContext).ifBlank { localUserName }
            val res = OttRepository.joinWatchRoom(
                codeOrId = extractedCode,
                deviceId = localUserId,
                userName = myDisplay,
                password = password,
                userHandle = myHandle
            )
            if (res.status == "success" && res.room != null) {
                val r = res.room
                val (parsedUrl, parsedRef) = WatchRoomStreamSniffer.unpackUrlAndReferer(r.streamUrl)
                val model = WatchRoomModel(
                    roomId = r.roomId.ifEmpty { r.roomCode },
                    roomCode = r.roomCode.ifEmpty { extractedCode },
                    roomName = r.roomName,
                    hostId = if (r.isHost) localUserId else "HOST_${r.roomCode}",
                    hostName = r.hostName,
                    isPrivate = r.isPrivate,
                    onlineCount = res.participants.size.coerceAtLeast(1),
                    status = if (r.isPlaying) "LIVE" else "PAUSED",
                    streamId = r.streamId,
                    streamUrl = parsedUrl,
                    streamReferer = parsedRef,
                    streamTitle = r.contentTitle.ifEmpty { hostContext.getString(R.string.wt_choose_media_prompt) },
                    isMovie = !r.contentType.equals("LIVE", ignoreCase = true),
                    isPlaying = r.isPlaying,
                    playbackPositionMs = r.playbackPositionMs,
                    posterUrl = r.contentPoster
                )
                onEnterRoom(model, r.isHost, res)
            } else if (res.requirePassword) {
                dialogsManager.promptServerRoomPassword(extractedCode) { code, pass ->
                    joinRoomByCodeOrLink(code, pass)
                }
            } else {
                Toast.makeText(hostContext, hostContext.getString(R.string.wt_room_not_found), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateFilterChipsUI() {
        val chips = listOf(
            chipFilterAll to "ALL",
            chipFilterPublic to "PUBLIC",
            chipFilterPrivate to "PRIVATE",
            chipFilterMovies to "MOVIES",
            chipFilterChannels to "CHANNELS"
        )
        for ((chip, key) in chips) {
            if (currentLobbyFilter == key) {
                chip.setBackgroundResource(R.drawable.wt_bg_chip_active)
                chip.setTextColor(Color.WHITE)
            } else {
                chip.setBackgroundResource(R.drawable.wt_bg_chip_inactive)
                chip.setTextColor(Color.parseColor("#C2CCDC"))
            }
        }
    }

    private fun applyRoomSearchAndFilters() {
        val query = etRoomSearch.text.toString().trim().lowercase(Locale.getDefault())
        val newFiltered = mutableListOf<WatchRoomModel>()

        for (room in activeRoomsList) {
            val matchesFilter = when (currentLobbyFilter) {
                "PUBLIC" -> !room.isPrivate
                "PRIVATE" -> room.isPrivate
                "MOVIES" -> room.isMovie
                "CHANNELS" -> !room.isMovie
                else -> true
            }
            if (!matchesFilter) continue

            val matchesQuery = query.isEmpty() ||
                room.roomName.lowercase(Locale.getDefault()).contains(query) ||
                room.hostName.lowercase(Locale.getDefault()).contains(query) ||
                room.streamTitle.lowercase(Locale.getDefault()).contains(query) ||
                room.roomCode.lowercase(Locale.getDefault()).contains(query)

            if (matchesQuery) newFiltered.add(room)
        }
        activeRoomsAdapter.submitList(newFiltered)
        val isEmpty = newFiltered.isEmpty()
        tvEmptyRoomsHint.visibility = if (isEmpty) View.VISIBLE else View.GONE
        layoutActiveRoomsHeader?.visibility = if (isEmpty) View.GONE else View.VISIBLE
        tvActiveRoomsCount?.text = newFiltered.size.toString()
        rootView.findViewById<View>(R.id.btnCreateRoomOpen)?.visibility = if (isEmpty) View.GONE else View.VISIBLE
        updateLivePulseSummary()
    }

    private fun updateLivePulseSummary() {
        val activeCount = activeRoomsList.size
        val onlineFriends = latestFriendsSnapshot.friends.count { it.isOnline || it.activeRoomCode.isNotBlank() }
        val totalViewers = activeRoomsList.sumOf { it.onlineCount }

        when {
            onlineFriends > 0 && activeCount > 0 -> {
                lobbyPulseDot?.visibility = View.VISIBLE
                tvLobbyStatsSummary.setTextColor(Color.parseColor("#A7F3D0"))
                tvLobbyStatsSummary.text = hostContext.getString(R.string.wt_pulse_friends_and_rooms, onlineFriends, activeCount)
            }
            activeCount > 0 -> {
                lobbyPulseDot?.visibility = View.VISIBLE
                tvLobbyStatsSummary.setTextColor(Color.parseColor("#A7F3D0"))
                tvLobbyStatsSummary.text = hostContext.getString(R.string.wt_stats_summary, activeCount, totalViewers)
            }
            onlineFriends > 0 -> {
                lobbyPulseDot?.visibility = View.VISIBLE
                tvLobbyStatsSummary.setTextColor(Color.parseColor("#A7F3D0"))
                tvLobbyStatsSummary.text = hostContext.getString(R.string.wt_pulse_friends_online, onlineFriends)
            }
            else -> {
                lobbyPulseDot?.visibility = View.GONE
                tvLobbyStatsSummary.setTextColor(Color.parseColor("#9AA4B5"))
                tvLobbyStatsSummary.text = hostContext.getString(R.string.wt_subtitle)
            }
        }
    }

    fun generateRoomCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..6).map { chars[Random.nextInt(chars.length)] }.joinToString("")
    }
}
