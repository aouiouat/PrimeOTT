package com.primeott.app.presentation.watch

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.random.Random

/**
 * WatchLobbyManager - Luxury OLED Watch Together Lobby (v3.3.6 10/10 Polish):
 * - Online Friends Stories Strip with deterministic luxury gradient avatars, cutout online dot,
 *   and 1-tap Friend Quick-Action Sheet (instant Create Room + Auto-Invite!)
 * - Live Social Pulse Header with breathing green dot & accurate singular/plural AR/FR/EN grammar
 * - Smart Clipboard 6-Char Room Code Auto-Detector (never suggests user's own closed room)
 * - 6-Box OTP Join-By-Code Sheet
 * - Universal Smart Search (Rooms + Movies + Live TV Channels with 1-tap Party launch)
 * - Compact Above-the-Fold VIP Cinema Hero Card + Auto-Hiding Filter Chips
 * - Tonight's Picks Movie Carousel + Popular Live TV Match Carousel (1-tap launch)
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
    lateinit var layoutLobbyContainer: View
        private set

    private lateinit var etRoomSearch: EditText
    private var btnClearRoomSearch: View? = null
    private var lobbyPulseDot: View? = null
    private var pulseAnimator: ObjectAnimator? = null
    private lateinit var tvLobbyStatsSummary: TextView

    private var cardClipboardBanner: View? = null
    private var tvClipboardDetectedCode: TextView? = null
    private var friendsStripRow: LinearLayout? = null
    private var layoutFilterChipsRow: View? = null

    private var layoutLobbyMediaSearch: View? = null
    private var rvLobbyMediaSearch: RecyclerView? = null

    private var layoutActiveRoomsHeader: View? = null
    private var tvActiveRoomsCount: TextView? = null
    private lateinit var rvActiveRooms: RecyclerView
    private lateinit var tvEmptyRoomsHint: View

    private var layoutQuickPicksSection: View? = null
    private var rvQuickPartyPicks: RecyclerView? = null

    private var layoutQuickLiveSection: View? = null
    private var rvQuickLiveChannels: RecyclerView? = null

    private lateinit var chipFilterAll: TextView
    private lateinit var chipFilterPublic: TextView
    private lateinit var chipFilterPrivate: TextView
    private lateinit var chipFilterMovies: TextView
    private lateinit var chipFilterChannels: TextView

    private val activeRoomsList = mutableListOf<WatchRoomModel>()
    private val adapterItems = mutableListOf<WatchRoomModel>()
    private lateinit var activeRoomsAdapter: ActiveRoomsAdapter

    private val allCatalogMovies = mutableListOf<MediaStreamOption>()
    private val allCatalogChannels = mutableListOf<MediaStreamOption>()

    private val quickPicksItems = mutableListOf<MediaStreamOption>()
    private var quickPicksAdapter: QuickPartyPicksAdapter? = null

    private val quickLiveItems = mutableListOf<MediaStreamOption>()
    private var quickLiveAdapter: QuickLiveChannelsAdapter? = null

    private val mediaSearchItems = mutableListOf<MediaStreamOption>()
    private var mediaSearchAdapter: LobbyInstantSearchAdapter? = null
    private var mediaSearchJob: Job? = null

    private var currentLobbyFilter = "ALL"
    private var latestFriendsSnapshot = FriendsSnapshot()
    private var lastFriendsFetchAt = 0L
    private var detectedClipboardCode: String = ""
    private val ignoredClipboardCodes = mutableSetOf<String>()
    private var isLaunchingQuickParty = false

    private val fontBold by lazy { runCatching { ResourcesCompat.getFont(hostContext, R.font.product_sans_bold) }.getOrNull() }
    private val fontRegular by lazy { runCatching { ResourcesCompat.getFont(hostContext, R.font.product_sans_egular) }.getOrNull() }
    private fun dp(v: Int) = WatchRoomUtils.dp(hostContext, v)

    companion object {
        // Curated OLED-friendly luxury gradient palettes for friend avatars without photos
        private val AVATAR_GRADIENTS = arrayOf(
            intArrayOf(Color.parseColor("#E50914"), Color.parseColor("#881337")), // Royal Crimson
            intArrayOf(Color.parseColor("#7C3AED"), Color.parseColor("#3B0764")), // Deep Violet
            intArrayOf(Color.parseColor("#0284C7"), Color.parseColor("#0C4A6E")), // Ocean Cyan
            intArrayOf(Color.parseColor("#059669"), Color.parseColor("#064E3B")), // Emerald Mint
            intArrayOf(Color.parseColor("#D97706"), Color.parseColor("#78350F")), // Warm Amber Gold
            intArrayOf(Color.parseColor("#DB2777"), Color.parseColor("#831843"))  // Magenta Rose
        )

        private val FEATURED_CHANNEL_KEYWORDS = listOf(
            "BEIN", "SSC", "CANAL", "RMC", "DAZN", "KASS", "MBC", "SKY", "OSN", "SHAHID", "ESPN", "BT SPORT", "TNT"
        )
    }

    private fun buildFriendAvatarGradient(seed: String): GradientDrawable {
        val idx = abs(seed.lowercase(Locale.US).hashCode()) % AVATAR_GRADIENTS.size
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, AVATAR_GRADIENTS[idx]).apply {
            shape = GradientDrawable.OVAL
        }
    }

    fun bindAndSetup() {
        layoutLobbyContainer = rootView.findViewById(R.id.layoutLobbyContainer)

        val btnLobbyBack = rootView.findViewById<View>(R.id.btnLobbyBack)
        btnLobbyBack.visibility = if (isStandaloneActivity) View.VISIBLE else View.GONE
        btnLobbyBack.setOnClickListener { hostActivity?.finish() }

        etRoomSearch = rootView.findViewById(R.id.etRoomSearch)
        btnClearRoomSearch = rootView.findViewById(R.id.btnClearRoomSearch)
        lobbyPulseDot = rootView.findViewById(R.id.lobbyPulseDot)
        tvLobbyStatsSummary = rootView.findViewById(R.id.tvLobbyStatsSummary)

        cardClipboardBanner = rootView.findViewById(R.id.cardClipboardBanner)
        tvClipboardDetectedCode = rootView.findViewById(R.id.tvClipboardDetectedCode)
        friendsStripRow = rootView.findViewById(R.id.friendsStripRow)
        layoutFilterChipsRow = rootView.findViewById(R.id.layoutFilterChipsRow)

        layoutLobbyMediaSearch = rootView.findViewById(R.id.layoutLobbyMediaSearch)
        rvLobbyMediaSearch = rootView.findViewById(R.id.rvLobbyMediaSearch)

        layoutActiveRoomsHeader = rootView.findViewById(R.id.layoutActiveRoomsHeader)
        tvActiveRoomsCount = rootView.findViewById(R.id.tvActiveRoomsCount)
        rvActiveRooms = rootView.findViewById(R.id.rvActiveRooms)
        tvEmptyRoomsHint = rootView.findViewById(R.id.tvEmptyRoomsHint)

        layoutQuickPicksSection = rootView.findViewById(R.id.layoutQuickPicksSection)
        rvQuickPartyPicks = rootView.findViewById(R.id.rvQuickPartyPicks)

        layoutQuickLiveSection = rootView.findViewById(R.id.layoutQuickLiveSection)
        rvQuickLiveChannels = rootView.findViewById(R.id.rvQuickLiveChannels)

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

        // 2. Universal Search Instant Launch RecyclerView
        rvLobbyMediaSearch?.let { rv ->
            mediaSearchAdapter = LobbyInstantSearchAdapter(hostContext, mediaSearchItems) { media ->
                if (media.isMovie) createQuickMoviePartyRoom(media)
                else createQuickLivePartyRoom(media)
            }
            rv.layoutManager = LinearLayoutManager(hostContext)
            rv.adapter = mediaSearchAdapter
        }

        // 3. Tonight's Picks Horizontal Movie Carousel
        rvQuickPartyPicks?.let { rv ->
            quickPicksAdapter = QuickPartyPicksAdapter(hostContext, quickPicksItems) { movie ->
                createQuickMoviePartyRoom(movie)
            }
            rv.layoutManager = LinearLayoutManager(hostContext, LinearLayoutManager.HORIZONTAL, false)
            rv.adapter = quickPicksAdapter
        }

        // 4. Popular Live TV Horizontal Carousel
        rvQuickLiveChannels?.let { rv ->
            quickLiveAdapter = QuickLiveChannelsAdapter(hostContext, quickLiveItems) { channel ->
                createQuickLivePartyRoom(channel)
            }
            rv.layoutManager = LinearLayoutManager(hostContext, LinearLayoutManager.HORIZONTAL, false)
            rv.adapter = quickLiveAdapter
        }

        // 5. Create Room Triggers (Header Always-Ready + Hero Dual Quick-Launch)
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

        // 6. Join by 6-Box OTP Code Triggers (Header Key + Compact Hero Link)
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
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.05f, cornerRadiusDp = 10f, makeFocusable = true)
        }

        // 7. Smart Clipboard Banner Actions
        rootView.findViewById<View>(R.id.btnClipboardJoinNow)?.setOnClickListener {
            val code = detectedClipboardCode
            if (code.isNotBlank()) {
                markCodeAsOwnOrDismissed(code)
                cardClipboardBanner?.visibility = View.GONE
                joinRoomByCodeOrLink(code)
            }
        }
        rootView.findViewById<View>(R.id.btnClipboardDismiss)?.setOnClickListener {
            markCodeAsOwnOrDismissed(detectedClipboardCode)
            cardClipboardBanner?.visibility = View.GONE
        }

        // 8. Subtle Search-Bar Refresh + Clear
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
                triggerUniversalMediaSearch(s?.toString()?.trim().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // 9. Filter Chips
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

    /**
     * Marks a room code as belonging to the local user (just created/copied/left) or explicitly
     * dismissed so the Smart Clipboard Banner never nags them to rejoin a dead room.
     */
    fun markCodeAsOwnOrDismissed(code: String) {
        val clean = code.replace("#", "").trim().uppercase(Locale.US)
        if (clean.isNotEmpty()) {
            ignoredClipboardCodes.add(clean)
            if (detectedClipboardCode == clean) {
                detectedClipboardCode = ""
                cardClipboardBanner?.visibility = View.GONE
            }
        }
    }

    private fun openFriendsHub() {
        FriendsBottomSheet.show(
            context = hostContext,
            onJoinRoomCode = { code -> joinRoomByCodeOrLink(code) }
        )
        lobbyHandler.postDelayed({ fetchFriendsStrip(force = true) }, 1800L)
    }

    /**
     * Populates the horizontal "Tonight's Picks" movie carousel & powers Universal Lobby Search.
     */
    fun updateQuickPartyPicks(movies: List<MediaStreamOption>) {
        allCatalogMovies.clear()
        allCatalogMovies.addAll(movies)
        val picked = movies.filter { it.isMovie && it.posterUrl.isNotBlank() }.take(14)
        if (picked.isEmpty()) return
        quickPicksAdapter?.submitList(picked)
        layoutQuickPicksSection?.visibility = View.VISIBLE
    }

    /**
     * Populates the horizontal "Popular Live TV" carousel & powers Universal Lobby Search.
     */
    fun updateQuickLiveChannels(channels: List<MediaStreamOption>) {
        allCatalogChannels.clear()
        allCatalogChannels.addAll(channels)
        if (channels.isEmpty()) return

        // Prioritize flagship sports & entertainment channels first, then fill up to 14
        val prioritized = channels.sortedByDescending { ch ->
            val upper = ch.title.uppercase(Locale.US)
            val idx = FEATURED_CHANNEL_KEYWORDS.indexOfFirst { upper.contains(it) }
            if (idx >= 0) 100 - idx else 0
        }.take(14)

        quickLiveAdapter?.submitList(prioritized)
        layoutQuickLiveSection?.visibility = View.VISIBLE
    }

    /**
     * Universal Smart Search: typing 2+ characters searches BOTH local Movies + Live TV Channels
     * AND live TMDB catalog so users can launch a Watch Party straight from the lobby search bar.
     */
    private fun triggerUniversalMediaSearch(query: String) {
        mediaSearchJob?.cancel()
        if (query.length < 2) {
            mediaSearchItems.clear()
            mediaSearchAdapter?.notifyDataSetChanged()
            layoutLobbyMediaSearch?.visibility = View.GONE
            return
        }

        val qLower = query.lowercase(Locale.getDefault())
        val localMovies = allCatalogMovies
            .filter { it.title.lowercase(Locale.getDefault()).contains(qLower) }
            .take(4)
        val localChannels = allCatalogChannels
            .filter { it.title.lowercase(Locale.getDefault()).contains(qLower) }
            .take(4)

        val combined = mutableListOf<MediaStreamOption>().apply {
            addAll(localMovies)
            addAll(localChannels)
        }
        mediaSearchAdapter?.submitList(combined)
        layoutLobbyMediaSearch?.visibility = if (combined.isNotEmpty()) View.VISIBLE else View.GONE

        // Enhance with live TMDB movie search after 260ms debounce
        mediaSearchJob = scope.launch {
            delay(260)
            val tmdbRes = withContext(Dispatchers.IO) {
                runCatching { OttRepository.searchTmdbCatalog(query, "MOVIES") }.getOrDefault(emptyList())
            }
            if (etRoomSearch.text.toString().trim() != query) return@launch
            if (tmdbRes.isNotEmpty()) {
                val merged = mutableListOf<MediaStreamOption>()
                val seenIds = mutableSetOf<String>()
                for (vod in tmdbRes.take(5)) {
                    if (seenIds.add(vod.id)) {
                        merged.add(
                            MediaStreamOption(
                                id = vod.id,
                                title = vod.title,
                                subtitle = hostContext.getString(R.string.wt_media_movie_sub, vod.year, vod.rating),
                                streamUrl = "",
                                posterUrl = vod.posterUrl,
                                rating = vod.rating.ifBlank { "7.5" },
                                year = vod.year,
                                isMovie = true
                            )
                        )
                    }
                }
                merged.addAll(localChannels)
                mediaSearchAdapter?.submitList(merged)
                layoutLobbyMediaSearch?.visibility = if (merged.isNotEmpty()) View.VISIBLE else View.GONE
            }
        }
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
        pulseAnimator?.cancel()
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

    private fun startPulseDotAnimation(visible: Boolean) {
        val dot = lobbyPulseDot ?: return
        if (visible) {
            dot.visibility = View.VISIBLE
            if (pulseAnimator == null) {
                pulseAnimator = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.35f, 1f).apply {
                    duration = 1600L
                    repeatCount = ValueAnimator.INFINITE
                }
            }
            if (pulseAnimator?.isRunning != true) pulseAnimator?.start()
        } else {
            pulseAnimator?.cancel()
            dot.alpha = 1f
            dot.visibility = View.GONE
        }
    }

    /**
     * Checks clipboard for a REYZO room invite link or #XXXXXX code without nagging
     * for rooms the user already created, copied, left, or dismissed.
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
            if (extracted.isNotEmpty() && !ignoredClipboardCodes.contains(extracted)) {
                detectedClipboardCode = extracted
                tvClipboardDetectedCode?.text = hostContext.getString(R.string.wt_clipboard_detected, "#$extracted")
                if (banner.visibility != View.VISIBLE) {
                    banner.alpha = 0f
                    banner.visibility = View.VISIBLE
                    banner.animate().alpha(1f).setDuration(220L).start()
                }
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
        if (raw.startsWith("#")) {
            val c = raw.substring(1).trim().uppercase(Locale.US)
            if (Regex("^[A-Z0-9]{6}$").matches(c)) return c
        }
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

        // Circle 0: "+ Friends" hub trigger (with live red pending requests/invites badge)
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
            layoutParams = LinearLayout.LayoutParams(dp(62), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(9)
            }
            setOnClickListener { openFriendsHub() }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.07f, cornerRadiusDp = 14f, makeFocusable = true)
        }

        val ringFrame = FrameLayout(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        }
        val circle = FrameLayout(hostContext).apply {
            setBackgroundResource(R.drawable.wt_bg_friend_ring_add)
            layoutParams = FrameLayout.LayoutParams(dp(50), dp(50), Gravity.CENTER)
        }
        circle.addView(ImageView(hostContext).apply {
            setImageResource(R.drawable.ic_wt_plus)
            setColorFilter(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER)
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
            setPadding(0, dp(4), 0, 0)
        }

        col.addView(ringFrame)
        col.addView(label)
        return col
    }

    private fun buildFriendStoryItem(friend: FriendEntry): View {
        val inRoom = friend.activeRoomCode.isNotBlank()
        val isOnline = friend.isOnline || inRoom
        val displayName = friend.displayName.ifBlank { friend.username }
        val seedKey = friend.username.ifBlank { displayName }

        val col = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(dp(62), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(9)
            }
            setOnClickListener {
                if (inRoom) {
                    joinRoomByCodeOrLink(friend.activeRoomCode)
                } else {
                    dialogsManager.showFriendQuickActionSheet(
                        friend = friend,
                        avatarDrawable = buildFriendAvatarGradient(seedKey),
                        onInviteToNewRoom = { createRoomAndInviteFriend(friend) },
                        onOpenFriendsHub = { openFriendsHub() }
                    )
                }
            }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.07f, cornerRadiusDp = 14f, makeFocusable = true)
        }

        val ringFrame = FrameLayout(hostContext).apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
        }

        val ringBg = View(hostContext).apply {
            setBackgroundResource(
                when {
                    inRoom -> R.drawable.wt_bg_friend_ring_inroom
                    isOnline -> R.drawable.wt_bg_friend_ring_online
                    else -> R.drawable.wt_bg_friend_ring_add
                }
            )
            alpha = if (isOnline) 1f else 0.50f
            layoutParams = FrameLayout.LayoutParams(dp(52), dp(52))
        }

        val avatarSize = dp(42)
        val tvFallback = TextView(hostContext).apply {
            background = buildFriendAvatarGradient(seedKey)
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            alpha = if (isOnline) 1f else 0.62f
            layoutParams = FrameLayout.LayoutParams(avatarSize, avatarSize, Gravity.CENTER)
        }
        val ivPhoto = ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            alpha = if (isOnline) 1f else 0.62f
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(avatarSize, avatarSize, Gravity.CENTER)
        }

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
            ringFrame.addView(TextView(hostContext).apply {
                text = "▶"
                setTextColor(Color.WHITE)
                textSize = 8.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_circle_crimson)
                layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END)
            })
        } else if (isOnline) {
            // Crisp green dot with 2dp pure-black cutout border (Discord/Instagram style)
            ringFrame.addView(View(hostContext).apply {
                setBackgroundResource(R.drawable.wt_bg_online_dot_cutout)
                layoutParams = FrameLayout.LayoutParams(dp(14), dp(14), Gravity.BOTTOM or Gravity.END).apply {
                    bottomMargin = dp(1)
                    marginEnd = dp(1)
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
            setPadding(0, dp(4), 0, 0)
        }

        col.addView(ringFrame)
        col.addView(label)
        return col
    }

    /**
     * 1-Tap Magic: Creates a new room & immediately sends a room invite to the chosen friend!
     */
    private fun createRoomAndInviteFriend(friend: FriendEntry) {
        if (isLaunchingQuickParty) return
        isLaunchingQuickParty = true
        val friendName = friend.displayName.ifBlank { friend.username }.substringBefore(" ")
        Toast.makeText(
            hostContext,
            hostContext.getString(R.string.wt_creating_and_inviting_toast, friendName),
            Toast.LENGTH_SHORT
        ).show()

        scope.launch {
            try {
                val myHandle = FriendsManager.getCurrentUserKey(hostContext)
                val myDisplay = FriendsManager.getCurrentDisplayName(hostContext).ifBlank { localUserName }
                val roomTitle = hostContext.getString(R.string.wt_default_room_name, myDisplay)
                val (ok, serverCode) = OttRepository.createWatchRoom(
                    deviceId = localUserId,
                    userName = myDisplay,
                    roomName = roomTitle,
                    roomIcon = "🎬",
                    isPrivate = false,
                    password = "",
                    allowGuestsControl = true,
                    contentType = "VOD",
                    streamId = "0",
                    contentTitle = hostContext.getString(R.string.wt_choose_media_prompt),
                    contentPoster = "",
                    streamUrl = "",
                    userHandle = myHandle
                )

                val finalCode = if (ok && serverCode.isNotEmpty()) serverCode else generateRoomCode()
                markCodeAsOwnOrDismissed(finalCode)

                // Dispatch room invite to friend immediately in background
                scope.launch {
                    val (invOk, msg) = FriendsManager.sendRoomInvite(
                        context = hostContext,
                        toUsername = friend.username,
                        roomCode = finalCode,
                        roomName = roomTitle,
                        streamTitle = hostContext.getString(R.string.wt_choose_media_prompt)
                    )
                    if (invOk) {
                        Toast.makeText(hostContext, hostContext.getString(R.string.wt_invite_sent_to_friend, friendName), Toast.LENGTH_SHORT).show()
                    } else if (msg.isNotBlank()) {
                        Toast.makeText(hostContext, msg, Toast.LENGTH_SHORT).show()
                    }
                }

                val newRoom = WatchRoomModel(
                    roomId = finalCode,
                    roomCode = finalCode,
                    roomName = roomTitle,
                    hostId = localUserId,
                    hostName = myDisplay,
                    isPrivate = false,
                    onlineCount = 1,
                    status = "LIVE",
                    streamUrl = "",
                    streamTitle = hostContext.getString(R.string.wt_choose_media_prompt),
                    isMovie = true,
                    isPlaying = false,
                    hostHandle = myHandle,
                    preferredPickerTab = "MOVIES"
                )
                onEnterRoom(newRoom, true, null)
            } finally {
                isLaunchingQuickParty = false
            }
        }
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
            markCodeAsOwnOrDismissed(finalCode)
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
     * 1-Tap Watch Party launch directly from a "Tonight's Picks" movie poster or search result!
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
                markCodeAsOwnOrDismissed(finalCode)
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

    /**
     * 1-Tap Watch Party launch directly from a "Popular Live TV" card or search result!
     */
    private fun createQuickLivePartyRoom(channel: MediaStreamOption) {
        if (isLaunchingQuickParty) return
        isLaunchingQuickParty = true
        Toast.makeText(
            hostContext,
            hostContext.getString(R.string.wt_launching_party_toast, channel.title),
            Toast.LENGTH_SHORT
        ).show()

        scope.launch {
            try {
                val myHandle = FriendsManager.getCurrentUserKey(hostContext)
                val myDisplay = FriendsManager.getCurrentDisplayName(hostContext).ifBlank { localUserName }
                val roomTitle = channel.title.take(36)
                val (ok, serverCode) = OttRepository.createWatchRoom(
                    deviceId = localUserId,
                    userName = myDisplay,
                    roomName = roomTitle,
                    roomIcon = "📺",
                    isPrivate = false,
                    password = "",
                    allowGuestsControl = true,
                    contentType = "LIVE",
                    streamId = channel.id,
                    contentTitle = channel.title,
                    contentPoster = channel.posterUrl,
                    streamUrl = channel.streamUrl,
                    userHandle = myHandle
                )

                val finalCode = if (ok && serverCode.isNotEmpty()) serverCode else generateRoomCode()
                markCodeAsOwnOrDismissed(finalCode)
                val newRoom = WatchRoomModel(
                    roomId = finalCode,
                    roomCode = finalCode,
                    roomName = roomTitle,
                    hostId = localUserId,
                    hostName = myDisplay,
                    isPrivate = false,
                    onlineCount = 1,
                    status = "LIVE",
                    streamId = channel.id,
                    streamUrl = channel.streamUrl,
                    streamReferer = channel.referer,
                    streamServerLabel = "LIVE TV",
                    streamTitle = channel.title,
                    isMovie = false,
                    isPlaying = true,
                    hostHandle = myHandle,
                    posterUrl = channel.posterUrl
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
        val hasAnyActiveRooms = activeRoomsList.isNotEmpty()
        // Auto-hide Filter Chips when 0 active rooms exist so Tonight's Picks breathe above the fold!
        layoutFilterChipsRow?.visibility = if (hasAnyActiveRooms) View.VISIBLE else View.GONE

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
        val isSearchingMedia = query.length >= 2
        // Hide hero card while user is actively viewing instant search results
        tvEmptyRoomsHint.visibility = if (isEmpty && !isSearchingMedia) View.VISIBLE else View.GONE
        layoutActiveRoomsHeader?.visibility = if (isEmpty) View.GONE else View.VISIBLE
        tvActiveRoomsCount?.text = newFiltered.size.toString()
        updateLivePulseSummary()
    }

    private fun updateLivePulseSummary() {
        val activeCount = activeRoomsList.size
        val onlineFriends = latestFriendsSnapshot.friends.count { it.isOnline || it.activeRoomCode.isNotBlank() }
        val totalViewers = activeRoomsList.sumOf { it.onlineCount }

        when {
            onlineFriends > 0 && activeCount > 0 -> {
                startPulseDotAnimation(true)
                tvLobbyStatsSummary.setTextColor(Color.parseColor("#A7F3D0"))
                val roomPart = if (activeCount == 1) {
                    hostContext.getString(R.string.wt_pulse_room_one)
                } else {
                    hostContext.getString(R.string.wt_pulse_rooms_many, activeCount)
                }
                val friendPart = if (onlineFriends == 1) {
                    hostContext.getString(R.string.wt_pulse_friend_short_one)
                } else {
                    hostContext.getString(R.string.wt_pulse_friends_short_many, onlineFriends)
                }
                tvLobbyStatsSummary.text = "$friendPart • $roomPart"
            }
            activeCount > 0 -> {
                startPulseDotAnimation(true)
                tvLobbyStatsSummary.setTextColor(Color.parseColor("#A7F3D0"))
                tvLobbyStatsSummary.text = hostContext.getString(R.string.wt_stats_summary, activeCount, totalViewers)
            }
            onlineFriends > 0 -> {
                startPulseDotAnimation(true)
                tvLobbyStatsSummary.setTextColor(Color.parseColor("#A7F3D0"))
                tvLobbyStatsSummary.text = if (onlineFriends == 1) {
                    hostContext.getString(R.string.wt_pulse_friend_online_one)
                } else {
                    hostContext.getString(R.string.wt_pulse_friends_online, onlineFriends)
                }
            }
            else -> {
                startPulseDotAnimation(false)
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
