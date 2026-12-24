package com.primeott.app.presentation.watch

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.primeott.app.R
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.RoomSyncResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.random.Random

/**
 * WatchLobbyManager - إدارة شاشة اللوبي الجديدة (قائمة الغرف، البحث والفلترة، إنشاء غرفة، والانضمام بالكود).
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

    private lateinit var etJoinByCodeInput: EditText
    private lateinit var etRoomSearch: EditText
    private lateinit var tvLobbyStatsSummary: TextView
    private lateinit var rvActiveRooms: RecyclerView
    private lateinit var tvEmptyRoomsHint: View
    private lateinit var chipFilterAll: TextView
    private lateinit var chipFilterPublic: TextView
    private lateinit var chipFilterPrivate: TextView
    private lateinit var chipFilterMovies: TextView
    private lateinit var chipFilterChannels: TextView

    private val activeRoomsList = mutableListOf<WatchRoomModel>()
    private val adapterItems = mutableListOf<WatchRoomModel>()
    private lateinit var activeRoomsAdapter: ActiveRoomsAdapter
    private var currentLobbyFilter = "ALL"

    fun bindAndSetup() {
        layoutLobbyContainer = rootView.findViewById(R.id.layoutLobbyContainer)

        val btnLobbyBack = rootView.findViewById<View>(R.id.btnLobbyBack)
        btnLobbyBack.visibility = if (isStandaloneActivity) View.VISIBLE else View.GONE
        btnLobbyBack.setOnClickListener { hostActivity?.finish() }

        etJoinByCodeInput = rootView.findViewById(R.id.etJoinByCodeInput)
        etRoomSearch = rootView.findViewById(R.id.etRoomSearch)
        tvLobbyStatsSummary = rootView.findViewById(R.id.tvLobbyStatsSummary)
        rvActiveRooms = rootView.findViewById(R.id.rvActiveRooms)
        tvEmptyRoomsHint = rootView.findViewById(R.id.tvEmptyRoomsHint)
        chipFilterAll = rootView.findViewById(R.id.chipFilterAll)
        chipFilterPublic = rootView.findViewById(R.id.chipFilterPublic)
        chipFilterPrivate = rootView.findViewById(R.id.chipFilterPrivate)
        chipFilterMovies = rootView.findViewById(R.id.chipFilterMovies)
        chipFilterChannels = rootView.findViewById(R.id.chipFilterChannels)

        activeRoomsAdapter = ActiveRoomsAdapter(hostContext, adapterItems) { room ->
            joinRoomByCodeOrLink(room.roomCode)
        }
        rvActiveRooms.layoutManager = LinearLayoutManager(hostContext)
        rvActiveRooms.adapter = activeRoomsAdapter

        val openCreateSheet = View.OnClickListener {
            dialogsManager.showCreateRoomDialog(localUserName) { title, isPriv, rawPass ->
                createNewRoomOnServer(title, isPriv, rawPass)
            }
        }
        rootView.findViewById<View>(R.id.btnCreateRoomOpen).setOnClickListener(openCreateSheet)
        rootView.findViewById<View>(R.id.btnEmptyCreateRoom).setOnClickListener(openCreateSheet)

        rootView.findViewById<View>(R.id.btnLobbyFriends)?.setOnClickListener {
            com.primeott.app.presentation.friends.FriendsBottomSheet.show(
                context = hostContext,
                onJoinRoomCode = { code -> joinRoomByCodeOrLink(code) }
            )
        }

        rootView.findViewById<View>(R.id.btnRefreshRooms).setOnClickListener {
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_refreshing_rooms), Toast.LENGTH_SHORT).show()
            fetchActiveRoomsDirectory(cleanOldSelfRooms = false)
        }

        rootView.findViewById<View>(R.id.btnJoinByCodeSubmit).setOnClickListener {
            val raw = etJoinByCodeInput.text.toString().trim()
            if (raw.isEmpty()) {
                Toast.makeText(hostContext, hostContext.getString(R.string.wt_enter_code_first), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            joinRoomByCodeOrLink(raw)
        }

        etRoomSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { applyRoomSearchAndFilters() }
            override fun afterTextChanged(s: Editable?) {}
        })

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
        chipFilterAll.setOnClickListener(filterClick)
        chipFilterPublic.setOnClickListener(filterClick)
        chipFilterMovies.setOnClickListener(filterClick)
        chipFilterChannels.setOnClickListener(filterClick)
    }

    private val lobbyHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var isLobbyAutoRefreshing = false
    private val lobbyRefreshRunnable = object : Runnable {
        override fun run() {
            if (!isLobbyAutoRefreshing) return
            if (!isInActiveRoom() && this@WatchLobbyManager::layoutLobbyContainer.isInitialized && layoutLobbyContainer.visibility == View.VISIBLE) {
                fetchActiveRoomsDirectory(cleanOldSelfRooms = false)
            }
            lobbyHandler.postDelayed(this, 4000L)
        }
    }

    fun startLobbyAutoRefresh(immediate: Boolean = true) {
        isLobbyAutoRefreshing = true
        lobbyHandler.removeCallbacks(lobbyRefreshRunnable)
        if (immediate) {
            fetchActiveRoomsDirectory(cleanOldSelfRooms = false)
            lobbyHandler.postDelayed(lobbyRefreshRunnable, 4000L)
        } else {
            lobbyHandler.postDelayed(lobbyRefreshRunnable, 4000L)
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
                        hostAvatarBase64 = r.hostAvatarBase64
                    )
                )
            }
            applyRoomSearchAndFilters()
        }
    }

    private fun createNewRoomOnServer(title: String, isPriv: Boolean, rawPass: String) {
        scope.launch {
            val myHandle = com.primeott.app.presentation.friends.FriendsManager.getCurrentUserKey(hostContext)
            val myDisplay = com.primeott.app.presentation.friends.FriendsManager.getCurrentDisplayName(hostContext).ifBlank { localUserName }
            val (ok, serverCode) = OttRepository.createWatchRoom(
                deviceId = localUserId,
                userName = myDisplay,
                roomName = title,
                roomIcon = "🎬",
                isPrivate = isPriv,
                password = rawPass,
                allowGuestsControl = true,
                contentType = "VOD",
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
                isPlaying = false,
                hostHandle = myHandle
            )
            onEnterRoom(newRoom, true, null)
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
            val myHandle = com.primeott.app.presentation.friends.FriendsManager.getCurrentUserKey(hostContext)
            val myDisplay = com.primeott.app.presentation.friends.FriendsManager.getCurrentDisplayName(hostContext).ifBlank { localUserName }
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
                    playbackPositionMs = r.playbackPositionMs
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
        rootView.findViewById<View>(R.id.btnCreateRoomOpen)?.visibility = if (isEmpty) View.GONE else View.VISIBLE
        val totalViewers = newFiltered.sumOf { it.onlineCount }
        tvLobbyStatsSummary.text = if (isEmpty) {
            hostContext.getString(R.string.wt_subtitle)
        } else {
            hostContext.getString(R.string.wt_stats_summary, newFiltered.size, totalViewers)
        }
    }

    fun generateRoomCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..6).map { chars[Random.nextInt(chars.length)] }.joinToString("")
    }
}
