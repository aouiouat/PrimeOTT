package com.primeott.app.presentation.friends

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.primeott.app.R
import com.primeott.app.presentation.auth.AvatarStorageHelper
import com.primeott.app.presentation.common.DeviceDisplayUtils
import com.primeott.app.presentation.common.LocaleHelper
import com.primeott.app.presentation.watch.WatchRoomActivity
import com.primeott.app.presentation.watch.WatchRoomUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * FriendsBottomSheet - نافذة الأصدقاء المنظّمة (الأصدقاء، الطلبات، ودعوات الغرف) بتناسق كامل ودعم RTL/LTR دقيق.
 */
object FriendsBottomSheet {

    fun show(
        context: Context,
        activeRoomCode: String? = null,
        activeRoomName: String = "",
        activeStreamTitle: String = "",
        onJoinRoomCode: ((String) -> Unit)? = null
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
        val fontRegular = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()
        val dir = LocaleHelper.layoutDirection(context)
        fun dp(v: Int) = WatchRoomUtils.dp(context, v)

        val sheet = BottomSheetDialog(context)
        val screenH = context.resources.displayMetrics.heightPixels

        val targetSheetHeight = (screenH * 0.84).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = dir
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(18), dp(12), dp(18), dp(20))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, targetSheetHeight)
        }

        // Drag handle
        root.addView(View(context).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        })

        // Header Row: Title on start + Tappable @handle chip on end
        val myHandle = FriendsManager.getCurrentUserKey(context)
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = dir
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        headerRow.addView(TextView(context).apply {
            text = if (activeRoomCode != null) context.getString(R.string.friends_invite_title, activeRoomCode) else context.getString(R.string.friends_title)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            layoutDirection = dir
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        })
        headerRow.addView(TextView(context).apply {
            text = "@$myHandle"
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener {
                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("ReyzoHandle", myHandle))
                Toast.makeText(context, "@$myHandle", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(headerRow)

        // Add Friend Input Bar
        val addRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = dir
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
                bottomMargin = dp(12)
            }
        }
        val etAddFriend = EditText(context).apply {
            hint = context.getString(R.string.friends_add_hint)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E7B91"))
            textSize = 13f
            typeface = fontRegular ?: Typeface.DEFAULT
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            layoutDirection = dir
            setSingleLine(true)
            setBackgroundResource(R.drawable.wt_bg_pill_input)
            setPadding(dp(14), 0, dp(14), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val btnSendReq = TextView(context).apply {
            text = context.getString(R.string.friends_add_btn)
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            setPadding(dp(18), 0, dp(18), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { marginStart = dp(8) }
        }
        addRow.addView(etAddFriend)
        addRow.addView(btnSendReq)
        root.addView(addRow)

        // Instant Live Search Results Dropdown (hidden until user types >= 2 chars)
        val searchResultsWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = dir
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#E6101726"))
                setStroke(dp(1), Color.parseColor("#3360A5FA"))
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val searchResultsScroll = ScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val searchResultsList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = dir
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        searchResultsScroll.addView(searchResultsList)
        searchResultsWrap.addView(searchResultsScroll)
        root.addView(searchResultsWrap)

        // Sleek Segmented 3-Tab Container (Friends / Requests / Room Invites)
        var currentTab = 0
        val tabBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = dir
            setBackgroundResource(R.drawable.wt_bg_lang_bar)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply {
                bottomMargin = dp(12)
            }
        }
        val makeTab = { label: String ->
            TextView(context).apply {
                text = label
                textSize = 12f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
        }
        val tabFriends = makeTab(context.getString(R.string.friends_tab_friends))
        val tabRequests = makeTab(context.getString(R.string.friends_tab_requests))
        val tabInvites = makeTab(context.getString(R.string.friends_tab_invites))
        tabBar.addView(tabFriends)
        tabBar.addView(tabRequests)
        tabBar.addView(tabInvites)
        root.addView(tabBar)

        // Loading spinner + scrollable list container
        val progressBar = ProgressBar(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(18)
                bottomMargin = dp(18)
            }
        }
        root.addView(progressBar)

        val scroll = ScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = dir
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        scroll.addView(listContainer)
        root.addView(scroll)

        var latestSnapshot = FriendsSnapshot()

        // Helper: Start-aligned TextView that never drifts left/right on Latin handles inside RTL
        fun makeStartText(
            content: String,
            colorHex: String,
            sizeSp: Float,
            bold: Boolean
        ): TextView = TextView(context).apply {
            text = content
            setTextColor(Color.parseColor(colorHex))
            textSize = sizeSp
            typeface = if (bold) (fontBold ?: Typeface.DEFAULT_BOLD) else (fontRegular ?: Typeface.DEFAULT)
            layoutDirection = dir
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Helper: Circular 44dp Avatar with optional online indicator dot
        fun createAvatarView(
            userKey: String,
            displayName: String,
            avatarBase64: String = "",
            showPresenceDot: Boolean = false,
            isOnline: Boolean = false,
            avatarUrl: String = ""
        ): FrameLayout {
            val wrap = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) }
            }
            val initial = displayName.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "R" }
            val tvInitial = TextView(context).apply {
                setBackgroundResource(R.drawable.wt_bg_avatar_circle)
                text = initial
                setTextColor(Color.WHITE)
                textSize = 15.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER)
            }
            val ivAvatar = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                visibility = View.GONE
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
                clipToOutline = true
                layoutParams = FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER)
            }
            wrap.addView(tvInitial)
            wrap.addView(ivAvatar)
            if (showPresenceDot) {
                wrap.addView(View(context).apply {
                    setBackgroundResource(if (isOnline) R.drawable.wt_bg_online_dot else R.drawable.wt_bg_offline_dot)
                    layoutParams = FrameLayout.LayoutParams(dp(12), dp(12), Gravity.BOTTOM or Gravity.END)
                })
            }
            if (avatarBase64.isNotBlank()) {
                AvatarStorageHelper.loadBase64OrRemoteAvatar(
                    context = context,
                    userKey = userKey,
                    avatarBase64 = avatarBase64,
                    ivPhoto = ivAvatar,
                    tvFallback = tvInitial,
                    fallbackText = initial
                )
            } else if (avatarUrl.startsWith("http://") || avatarUrl.startsWith("https://")) {
                tvInitial.visibility = View.GONE
                ivAvatar.visibility = View.VISIBLE
                runCatching {
                    Glide.with(context).load(avatarUrl).circleCrop().into(ivAvatar)
                }.onFailure {
                    ivAvatar.visibility = View.GONE
                    tvInitial.visibility = View.VISIBLE
                }
            } else {
                AvatarStorageHelper.loadAvatarInto(
                    context = context,
                    userKey = userKey,
                    ivPhoto = ivAvatar,
                    tvFallback = tvInitial,
                    fallbackText = initial
                )
            }
            return wrap
        }

        // Helper: Uniform compact action pill button
        fun makeActionPill(
            label: String,
            bgRes: Int,
            textColorHex: String = "#FFFFFF",
            minWidthDp: Int = 66,
            marginEndDp: Int = 0,
            onClick: (TextView) -> Unit
        ): TextView = TextView(context).apply {
            text = label
            setTextColor(Color.parseColor(textColorHex))
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = dp(minWidthDp)
            setBackgroundResource(bgRes)
            setPadding(dp(12), 0, dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply {
                if (marginEndDp > 0) marginEnd = dp(marginEndDp)
            }
            setOnClickListener { onClick(this) }
        }

        // Helper: Base row card
        fun createRowCard(): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = dir
            setBackgroundResource(R.drawable.wt_bg_glass_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        fun styleTabs() {
            val all = listOf(tabFriends, tabRequests, tabInvites)
            all.forEachIndexed { idx, tv ->
                val active = idx == currentTab
                tv.setBackgroundResource(if (active) R.drawable.wt_bg_lang_pill_active else 0)
                tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#94A3B8"))
            }
            val onlineCount = latestSnapshot.friends.count { it.isOnline }
            val fLbl = context.getString(R.string.friends_tab_friends)
            val rLbl = context.getString(R.string.friends_tab_requests)
            val iLbl = context.getString(R.string.friends_tab_invites)
            tabFriends.text = if (latestSnapshot.friends.isNotEmpty()) "$fLbl ($onlineCount/${latestSnapshot.friends.size})" else fLbl
            tabRequests.text = if (latestSnapshot.incomingRequests.isNotEmpty()) "$rLbl (${latestSnapshot.incomingRequests.size})" else rLbl
            tabInvites.text = if (latestSnapshot.roomInvites.isNotEmpty()) "$iLbl (${latestSnapshot.roomInvites.size})" else iLbl
        }

        fun addEmptyView(iconRes: Int, msg: String) {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_glass_card)
                setPadding(dp(20), dp(28), dp(20), dp(28))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(6) }
            }
            val iconCircle = FrameLayout(context).apply {
                setBackgroundResource(R.drawable.wt_bg_circle_glass)
                layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { bottomMargin = dp(10) }
            }
            iconCircle.addView(ImageView(context).apply {
                setImageResource(iconRes)
                setColorFilter(Color.parseColor("#93C5FD"))
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
            })
            box.addView(iconCircle)
            box.addView(TextView(context).apply {
                text = msg
                setTextColor(Color.parseColor("#8D99AE"))
                textSize = 13f
                typeface = fontRegular ?: Typeface.DEFAULT
                gravity = Gravity.CENTER
            })
            listContainer.addView(box)
        }

        lateinit var renderList: () -> Unit
        lateinit var reloadData: () -> Unit

        renderList = {
            styleTabs()
            listContainer.removeAllViews()

            when (currentTab) {
                0 -> {
                    if (latestSnapshot.friends.isEmpty()) {
                        addEmptyView(R.drawable.ic_wt_people, context.getString(R.string.friends_empty_list))
                    } else {
                        val sortedFriends = latestSnapshot.friends.sortedWith(
                            compareByDescending<FriendEntry> { it.isOnline }
                                .thenByDescending { it.activeRoomCode.isNotEmpty() }
                                .thenBy { it.displayName.lowercase(Locale.ROOT) }
                        )
                        for (f in sortedFriends) {
                            val card = createRowCard()
                            val avatarWrap = createAvatarView(
                                userKey = f.username,
                                displayName = f.displayName,
                                avatarBase64 = f.avatarBase64,
                                showPresenceDot = true,
                                isOnline = f.isOnline
                            )

                            val textCol = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutDirection = dir
                                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    marginEnd = dp(10)
                                }
                            }
                            textCol.addView(makeStartText(f.displayName, "#FFFFFF", 14f, bold = true))

                            val statusText = when {
                                f.isOnline && f.activeRoomCode.isNotEmpty() -> context.getString(R.string.friends_in_room, f.activeRoomCode)
                                f.isOnline -> context.getString(R.string.friends_online)
                                else -> context.getString(R.string.friends_offline)
                            }
                            val statusColor = when {
                                f.isOnline && f.activeRoomCode.isNotEmpty() -> "#FBBF24"
                                f.isOnline -> "#10B981"
                                else -> "#7C889B"
                            }
                            val subLine = if (!f.displayName.equals(f.username, ignoreCase = true) && f.username.isNotBlank()) {
                                "$statusText • @${f.username}"
                            } else {
                                statusText
                            }
                            textCol.addView(makeStartText(subLine, statusColor, 11.5f, bold = false).apply {
                                setPadding(0, dp(2), 0, 0)
                            })

                            card.addView(avatarWrap)
                            card.addView(textCol)

                            if (!activeRoomCode.isNullOrBlank()) {
                                card.addView(makeActionPill(
                                    label = context.getString(R.string.common_invite),
                                    bgRes = R.drawable.wt_bg_btn_crimson,
                                    minWidthDp = 70
                                ) { btn ->
                                    btn.isEnabled = false
                                    btn.text = context.getString(R.string.common_sent)
                                    scope.launch {
                                        val (ok, msg) = FriendsManager.sendRoomInvite(
                                            context = context,
                                            toUsername = f.username,
                                            roomCode = activeRoomCode,
                                            roomName = activeRoomName,
                                            streamTitle = activeStreamTitle
                                        )
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        if (!ok) {
                                            btn.isEnabled = true
                                            btn.text = context.getString(R.string.common_invite)
                                        }
                                    }
                                })
                            } else if (f.isOnline && f.activeRoomCode.isNotEmpty()) {
                                card.addView(makeActionPill(
                                    label = context.getString(R.string.common_join),
                                    bgRes = R.drawable.wt_bg_btn_crimson,
                                    minWidthDp = 70
                                ) {
                                    sheet.dismiss()
                                    if (onJoinRoomCode != null) {
                                        onJoinRoomCode(f.activeRoomCode)
                                    } else {
                                        context.startActivity(Intent(context, WatchRoomActivity::class.java).apply {
                                            putExtra(WatchRoomActivity.EXTRA_ROOM_CODE, f.activeRoomCode)
                                        })
                                    }
                                })
                            } else {
                                card.addView(makeActionPill(
                                    label = context.getString(R.string.common_delete),
                                    bgRes = R.drawable.wt_bg_btn_glass,
                                    textColorHex = "#FF8A80",
                                    minWidthDp = 64
                                ) {
                                    scope.launch {
                                        FriendsManager.removeFriend(context, f.username)
                                        reloadData()
                                    }
                                })
                            }

                            listContainer.addView(card)
                        }
                    }
                }
                1 -> {
                    if (latestSnapshot.incomingRequests.isEmpty()) {
                        addEmptyView(R.drawable.ic_auth_user, context.getString(R.string.friends_empty_requests))
                    } else {
                        for (req in latestSnapshot.incomingRequests) {
                            val card = createRowCard()
                            val avatarWrap = createAvatarView(
                                userKey = req.fromUsername,
                                displayName = req.fromDisplayName,
                                showPresenceDot = false
                            )
                            val textCol = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutDirection = dir
                                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    marginEnd = dp(10)
                                }
                            }
                            textCol.addView(makeStartText(req.fromDisplayName, "#FFFFFF", 14f, bold = true))
                            textCol.addView(makeStartText(
                                context.getString(R.string.friends_req_sub, req.fromUsername),
                                "#93C5FD",
                                11.5f,
                                bold = false
                            ).apply { setPadding(0, dp(2), 0, 0) })

                            val btnAccept = makeActionPill(
                                label = context.getString(R.string.friends_accept),
                                bgRes = R.drawable.wt_bg_btn_green,
                                textColorHex = "#FFFFFF",
                                minWidthDp = 58,
                                marginEndDp = 6
                            ) {
                                scope.launch {
                                    val (_, msg) = FriendsManager.respondToRequest(context, req.fromUsername, true)
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    reloadData()
                                }
                            }
                            val btnReject = makeActionPill(
                                label = context.getString(R.string.friends_reject),
                                bgRes = R.drawable.wt_bg_btn_glass,
                                textColorHex = "#FF8A80",
                                minWidthDp = 54
                            ) {
                                scope.launch {
                                    val (_, msg) = FriendsManager.respondToRequest(context, req.fromUsername, false)
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    reloadData()
                                }
                            }

                            card.addView(avatarWrap)
                            card.addView(textCol)
                            card.addView(btnAccept)
                            card.addView(btnReject)
                            listContainer.addView(card)
                        }
                    }
                }
                2 -> {
                    if (latestSnapshot.roomInvites.isEmpty()) {
                        addEmptyView(R.drawable.ic_wt_movie, context.getString(R.string.friends_empty_invites))
                    } else {
                        for (inv in latestSnapshot.roomInvites) {
                            val card = createRowCard()
                            val avatarWrap = createAvatarView(
                                userKey = inv.fromUsername.ifBlank { inv.fromDisplayName },
                                displayName = inv.fromDisplayName,
                                showPresenceDot = true,
                                isOnline = true
                            )
                            val textCol = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutDirection = dir
                                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    marginEnd = dp(10)
                                }
                            }
                            textCol.addView(makeStartText(
                                context.getString(R.string.friends_invited_you, inv.fromDisplayName),
                                "#FFFFFF",
                                13.5f,
                                bold = true
                            ))
                            val roomSub = buildString {
                                append(inv.roomName.ifBlank { "#${inv.roomCode}" })
                                if (inv.streamTitle.isNotBlank()) {
                                    append(" • ")
                                    append(inv.streamTitle)
                                } else {
                                    append(" • #")
                                    append(inv.roomCode)
                                }
                            }
                            textCol.addView(makeStartText(roomSub, "#93C5FD", 11.5f, bold = false).apply {
                                setPadding(0, dp(2), 0, 0)
                            })

                            val btnJoin = makeActionPill(
                                label = context.getString(R.string.common_join),
                                bgRes = R.drawable.wt_bg_btn_crimson,
                                minWidthDp = 64,
                                marginEndDp = 6
                            ) {
                                scope.launch { FriendsManager.dismissRoomInvite(context, inv.inviteId) }
                                sheet.dismiss()
                                if (onJoinRoomCode != null) {
                                    onJoinRoomCode(inv.roomCode)
                                } else {
                                    context.startActivity(Intent(context, WatchRoomActivity::class.java).apply {
                                        putExtra(WatchRoomActivity.EXTRA_ROOM_CODE, inv.roomCode)
                                    })
                                }
                            }
                            val btnDismiss = TextView(context).apply {
                                text = "✕"
                                setTextColor(Color.parseColor("#94A3B8"))
                                textSize = 12f
                                gravity = Gravity.CENTER
                                setBackgroundResource(R.drawable.wt_bg_btn_glass)
                                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                                setOnClickListener {
                                    scope.launch {
                                        FriendsManager.dismissRoomInvite(context, inv.inviteId)
                                        reloadData()
                                    }
                                }
                            }

                            card.addView(avatarWrap)
                            card.addView(textCol)
                            card.addView(btnJoin)
                            card.addView(btnDismiss)
                            listContainer.addView(card)
                        }
                    }
                }
            }
        }

        reloadData = {
            progressBar.visibility = View.VISIBLE
            scope.launch {
                latestSnapshot = FriendsManager.fetchFriendsData(context)
                progressBar.visibility = View.GONE
                renderList()
            }
        }

        tabFriends.setOnClickListener { currentTab = 0; renderList() }
        tabRequests.setOnClickListener { currentTab = 1; renderList() }
        tabInvites.setOnClickListener { currentTab = 2; renderList() }

        // Instant Live Search (300ms debounce, >= 2 chars)
        var searchJob: Job? = null

        fun makeStatusBadge(label: String, accentHex: String): TextView {
            val accent = Color.parseColor(accentHex)
            return TextView(context).apply {
                text = label
                setTextColor(accent)
                textSize = 11.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                minWidth = dp(72)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(999).toFloat()
                    setColor(Color.argb(34, Color.red(accent), Color.green(accent), Color.blue(accent)))
                    setStroke(dp(1), Color.argb(120, Color.red(accent), Color.green(accent), Color.blue(accent)))
                }
                setPadding(dp(12), dp(7), dp(12), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
        }

        fun renderLiveSearchResults(results: List<FriendsManager.UserSearchResult>) {
            searchResultsList.removeAllViews()
            val maxVisibleHeight = (screenH * 0.34).toInt().coerceAtLeast(dp(180))
            searchResultsScroll.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (results.size > 4) maxVisibleHeight else ViewGroup.LayoutParams.WRAP_CONTENT
            )

            if (results.isEmpty()) {
                searchResultsList.addView(TextView(context).apply {
                    text = context.getString(R.string.friends_search_no_results)
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 12.5f
                    typeface = fontRegular ?: Typeface.DEFAULT
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(12), dp(8), dp(12))
                })
                return
            }

            results.forEachIndexed { idx, user ->
                val rowCard = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutDirection = dir
                    setPadding(dp(6), dp(7), dp(6), dp(7))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx < results.lastIndex) bottomMargin = dp(4)
                    }
                }

                val avatarView = createAvatarView(
                    userKey = user.username,
                    displayName = user.name,
                    avatarBase64 = user.avatarBase64,
                    showPresenceDot = false,
                    avatarUrl = user.avatarUrl
                )

                val infoCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutDirection = dir
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(8)
                    }
                }
                infoCol.addView(makeStartText(user.name, "#FFFFFF", 13.5f, bold = true))
                infoCol.addView(makeStartText("@${user.username}", "#93C5FD", 11.5f, bold = false).apply {
                    textDirection = View.TEXT_DIRECTION_LTR
                    setPadding(0, dp(1), 0, 0)
                })

                val actionSlot = FrameLayout(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                fun bindActionForStatus(status: String) {
                    actionSlot.removeAllViews()
                    when (status) {
                        "friend" -> {
                            actionSlot.addView(
                                makeStatusBadge(context.getString(R.string.friends_status_friends), "#34D399")
                            )
                        }
                        "pending" -> {
                            actionSlot.addView(
                                makeStatusBadge(context.getString(R.string.friends_status_pending), "#FBBF24")
                            )
                        }
                        else -> {
                            val btnAdd = TextView(context).apply {
                                text = context.getString(R.string.friends_add_btn)
                                setTextColor(Color.WHITE)
                                textSize = 11.5f
                                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                                gravity = Gravity.CENTER
                                minWidth = dp(72)
                                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                                setPadding(dp(14), dp(7), dp(14), dp(7))
                                DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.05f, cornerRadiusDp = 12f, makeFocusable = true)
                                setOnClickListener { btn ->
                                    btn.isEnabled = false
                                    scope.launch {
                                        val (ok, msg) = FriendsManager.sendFriendRequest(context, user.username)
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        if (ok) {
                                            bindActionForStatus("pending")
                                            reloadData()
                                        } else {
                                            btn.isEnabled = true
                                        }
                                    }
                                }
                            }
                            actionSlot.addView(btnAdd)
                        }
                    }
                }

                bindActionForStatus(user.status)

                rowCard.addView(avatarView)
                rowCard.addView(infoCol)
                rowCard.addView(actionSlot)
                searchResultsList.addView(rowCard)
            }
        }

        etAddFriend.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val raw = s?.toString()?.trim().orEmpty()
                val cleanQuery = raw.removePrefix("@").trim()
                searchJob?.cancel()
                if (cleanQuery.length < 2) {
                    searchResultsWrap.visibility = View.GONE
                    searchResultsList.removeAllViews()
                    return
                }
                searchResultsWrap.visibility = View.VISIBLE
                searchResultsList.removeAllViews()
                searchResultsList.addView(TextView(context).apply {
                    text = context.getString(R.string.friends_search_searching)
                    setTextColor(Color.parseColor("#93C5FD"))
                    textSize = 12.5f
                    typeface = fontRegular ?: Typeface.DEFAULT
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(10), dp(8), dp(10))
                })
                searchJob = scope.launch {
                    delay(300L)
                    val results = FriendsManager.searchUsers(context, cleanQuery)
                    if (!sheet.isShowing) return@launch
                    renderLiveSearchResults(results)
                }
            }
        })

        btnSendReq.setOnClickListener {
            val target = etAddFriend.text.toString().trim()
            if (target.isEmpty()) {
                Toast.makeText(context, context.getString(R.string.friends_add_hint), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnSendReq.isEnabled = false
            scope.launch {
                val (ok, msg) = FriendsManager.sendFriendRequest(context, target)
                btnSendReq.isEnabled = true
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                if (ok) {
                    etAddFriend.setText("")
                    searchResultsWrap.visibility = View.GONE
                    searchResultsList.removeAllViews()
                    reloadData()
                }
            }
        }

        sheet.setContentView(root)
        com.primeott.app.presentation.common.KeyboardInsetsHelper.configureBottomSheetForKeyboard(sheet, root)
        sheet.behavior.apply {
            peekHeight = targetSheetHeight
            skipCollapsed = true
            isFitToContents = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        sheet.setOnShowListener {
            val bs = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            if (bs != null) {
                bs.setBackgroundColor(Color.TRANSPARENT)
                bs.layoutParams = bs.layoutParams.apply { height = targetSheetHeight }
                bs.requestLayout()
                BottomSheetBehavior.from(bs).apply {
                    peekHeight = targetSheetHeight
                    skipCollapsed = true
                    isFitToContents = true
                    state = BottomSheetBehavior.STATE_EXPANDED
                }
            }
        }
        sheet.setOnDismissListener { scope.cancel() }
        sheet.show()
        reloadData()

        // Real-time presence & invites live refresh every 3s while Friends sheet is open
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(3000L)
                if (!sheet.isShowing) break
                val freshSnap = FriendsManager.fetchFriendsData(context)
                if (freshSnap != latestSnapshot) {
                    latestSnapshot = freshSnap
                    progressBar.visibility = View.GONE
                    renderList()
                }
            }
        }
    }
}
