package com.primeott.app.presentation.friends

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.primeott.app.R
import com.primeott.app.presentation.watch.WatchRoomActivity
import com.primeott.app.presentation.watch.WatchRoomUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * FriendsBottomSheet - نافذة الأصدقاء الفاخرة (إضافة صديق، طلبات الصداقة، حالة المتصلين، ودعوة الأصدقاء لغرفة المشاهدة).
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
        fun dp(v: Int) = WatchRoomUtils.dp(context, v)

        val sheet = BottomSheetDialog(context)
        val screenH = context.resources.displayMetrics.heightPixels

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(context)
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(18), dp(12), dp(18), dp(22))
        }

        // Drag handle
        root.addView(View(context).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        })

        // Title
        val myHandle = FriendsManager.getCurrentUserKey(context)
        root.addView(TextView(context).apply {
            text = if (activeRoomCode != null) context.getString(R.string.friends_invite_title, activeRoomCode) else context.getString(R.string.friends_title)
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(context).apply {
            text = context.getString(R.string.friends_your_handle, myHandle)
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 12f
            typeface = fontRegular ?: Typeface.DEFAULT
            setPadding(0, dp(3), 0, dp(12))
        })

        // Add Friend Input Bar
        val addRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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

        // Tabs: Friends / Requests / Room Invites
        var currentTab = 0
        val tabRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)).apply {
                bottomMargin = dp(12)
            }
        }
        val makeTab = { label: String, marginEndDp: Int ->
            TextView(context).apply {
                text = label
                textSize = 12f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    marginEnd = dp(marginEndDp)
                }
            }
        }
        val tabFriends = makeTab(context.getString(R.string.friends_tab_friends), 6)
        val tabRequests = makeTab(context.getString(R.string.friends_tab_requests), 6)
        val tabInvites = makeTab(context.getString(R.string.friends_tab_invites), 0)
        tabRow.addView(tabFriends)
        tabRow.addView(tabRequests)
        tabRow.addView(tabInvites)
        root.addView(tabRow)

        // Loading spinner + scrollable list container
        val progressBar = ProgressBar(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(20)
                bottomMargin = dp(20)
            }
        }
        root.addView(progressBar)

        val scroll = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (screenH * 0.45).toInt())
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        scroll.addView(listContainer)
        root.addView(scroll)

        var latestSnapshot = FriendsSnapshot()

        fun styleTabs() {
            val all = listOf(tabFriends, tabRequests, tabInvites)
            all.forEachIndexed { idx, tv ->
                val active = idx == currentTab
                tv.setBackgroundResource(if (active) R.drawable.wt_bg_chip_active else R.drawable.wt_bg_chip_inactive)
                tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#B0BACB"))
            }
            val onlineCount = latestSnapshot.friends.count { it.isOnline }
            val fLbl = context.getString(R.string.friends_tab_friends)
            val rLbl = context.getString(R.string.friends_tab_requests)
            val iLbl = context.getString(R.string.friends_tab_invites)
            tabFriends.text = if (latestSnapshot.friends.isNotEmpty()) "$fLbl ($onlineCount/${latestSnapshot.friends.size})" else fLbl
            tabRequests.text = if (latestSnapshot.incomingRequests.isNotEmpty()) "$rLbl (${latestSnapshot.incomingRequests.size})" else rLbl
            tabInvites.text = if (latestSnapshot.roomInvites.isNotEmpty()) "$iLbl (${latestSnapshot.roomInvites.size})" else iLbl
        }

        fun addEmptyView(msg: String) {
            listContainer.addView(TextView(context).apply {
                text = msg
                setTextColor(Color.parseColor("#8D99AE"))
                textSize = 13f
                typeface = fontRegular ?: Typeface.DEFAULT
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(36), dp(16), dp(36))
            })
        }

        lateinit var renderList: () -> Unit
        lateinit var reloadData: () -> Unit

        renderList = {
            styleTabs()
            listContainer.removeAllViews()

            when (currentTab) {
                0 -> {
                    if (latestSnapshot.friends.isEmpty()) {
                        addEmptyView(context.getString(R.string.friends_empty_list))
                    } else {
                        for (f in latestSnapshot.friends) {
                            val card = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setBackgroundResource(R.drawable.wt_bg_glass_card)
                                setPadding(dp(14), dp(11), dp(14), dp(11))
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = dp(8) }
                            }

                            // Avatar photo (circular) + fallback initial + online indicator dot
                            val avatarWrap = FrameLayout(context).apply {
                                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
                            }
                            val tvInitial = TextView(context).apply {
                                setBackgroundResource(R.drawable.wt_bg_avatar_circle)
                                text = f.displayName.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "F" }
                                setTextColor(Color.WHITE)
                                textSize = 15f
                                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                                gravity = Gravity.CENTER
                                layoutParams = FrameLayout.LayoutParams(dp(40), dp(40))
                            }
                            val ivAvatar = android.widget.ImageView(context).apply {
                                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                                visibility = View.GONE
                                outlineProvider = object : android.view.ViewOutlineProvider() {
                                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                                        outline.setOval(0, 0, view.width, view.height)
                                    }
                                }
                                clipToOutline = true
                                layoutParams = FrameLayout.LayoutParams(dp(40), dp(40))
                            }
                            avatarWrap.addView(tvInitial)
                            avatarWrap.addView(ivAvatar)
                            avatarWrap.addView(View(context).apply {
                                setBackgroundResource(if (f.isOnline) R.drawable.wt_bg_online_dot else R.drawable.wt_bg_offline_dot)
                                layoutParams = FrameLayout.LayoutParams(dp(12), dp(12), Gravity.BOTTOM or Gravity.END)
                            })
                            com.primeott.app.presentation.auth.AvatarStorageHelper.loadBase64OrRemoteAvatar(
                                context = context,
                                userKey = f.username,
                                avatarBase64 = f.avatarBase64,
                                ivPhoto = ivAvatar,
                                tvFallback = tvInitial,
                                fallbackText = f.displayName.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "F" }
                            )

                            val textCol = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            textCol.addView(TextView(context).apply {
                                text = f.displayName
                                setTextColor(Color.WHITE)
                                textSize = 14f
                                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            })
                            val statusText = when {
                                f.isOnline && f.activeRoomCode.isNotEmpty() -> context.getString(R.string.friends_in_room, f.activeRoomCode)
                                f.isOnline -> context.getString(R.string.friends_online)
                                else -> context.getString(R.string.friends_offline)
                            }
                            textCol.addView(TextView(context).apply {
                                text = statusText
                                setTextColor(Color.parseColor(if (f.isOnline) "#10B981" else "#64748B"))
                                textSize = 11.5f
                                typeface = fontRegular ?: Typeface.DEFAULT
                            })

                            card.addView(avatarWrap)
                            card.addView(textCol)

                            if (!activeRoomCode.isNullOrBlank()) {
                                card.addView(TextView(context).apply {
                                    text = context.getString(R.string.common_invite)
                                    setTextColor(Color.WHITE)
                                    textSize = 12f
                                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                                    setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                                    setPadding(dp(14), dp(7), dp(14), dp(7))
                                    setOnClickListener {
                                        isEnabled = false
                                        text = context.getString(R.string.common_sent)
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
                                                isEnabled = true
                                                text = context.getString(R.string.common_invite)
                                            }
                                        }
                                    }
                                })
                            } else if (f.isOnline && f.activeRoomCode.isNotEmpty()) {
                                card.addView(TextView(context).apply {
                                    text = context.getString(R.string.common_join)
                                    setTextColor(Color.WHITE)
                                    textSize = 12f
                                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                                    setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                                    setPadding(dp(14), dp(7), dp(14), dp(7))
                                    setOnClickListener {
                                        sheet.dismiss()
                                        if (onJoinRoomCode != null) {
                                            onJoinRoomCode(f.activeRoomCode)
                                        } else {
                                            context.startActivity(Intent(context, WatchRoomActivity::class.java).apply {
                                                putExtra(WatchRoomActivity.EXTRA_ROOM_CODE, f.activeRoomCode)
                                            })
                                        }
                                    }
                                })
                            } else {
                                card.addView(TextView(context).apply {
                                    text = context.getString(R.string.common_delete)
                                    setTextColor(Color.parseColor("#FF8A80"))
                                    textSize = 11.5f
                                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                                    setBackgroundResource(R.drawable.wt_bg_btn_glass)
                                    setPadding(dp(12), dp(6), dp(12), dp(6))
                                    setOnClickListener {
                                        scope.launch {
                                            FriendsManager.removeFriend(context, f.username)
                                            reloadData()
                                        }
                                    }
                                })
                            }

                            listContainer.addView(card)
                        }
                    }
                }
                1 -> {
                    if (latestSnapshot.incomingRequests.isEmpty()) {
                        addEmptyView(context.getString(R.string.friends_empty_requests))
                    } else {
                        for (req in latestSnapshot.incomingRequests) {
                            val card = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setBackgroundResource(R.drawable.wt_bg_glass_card)
                                setPadding(dp(14), dp(11), dp(14), dp(11))
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = dp(8) }
                            }
                            val textCol = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            textCol.addView(TextView(context).apply {
                                text = req.fromDisplayName
                                setTextColor(Color.WHITE)
                                textSize = 14f
                                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                            })
                            textCol.addView(TextView(context).apply {
                                text = context.getString(R.string.friends_req_sub, req.fromUsername)
                                setTextColor(Color.parseColor("#93C5FD"))
                                textSize = 11.5f
                                typeface = fontRegular ?: Typeface.DEFAULT
                            })

                            val btnAccept = TextView(context).apply {
                                text = context.getString(R.string.friends_accept)
                                setTextColor(Color.WHITE)
                                textSize = 12f
                                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                                setBackgroundResource(R.drawable.wt_bg_btn_green)
                                setPadding(dp(14), dp(7), dp(14), dp(7))
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { marginEnd = dp(6) }
                                setOnClickListener {
                                    scope.launch {
                                        val (_, msg) = FriendsManager.respondToRequest(context, req.fromUsername, true)
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        reloadData()
                                    }
                                }
                            }
                            val btnReject = TextView(context).apply {
                                text = context.getString(R.string.friends_reject)
                                setTextColor(Color.parseColor("#FF8A80"))
                                textSize = 12f
                                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                                setBackgroundResource(R.drawable.wt_bg_btn_glass)
                                setPadding(dp(12), dp(7), dp(12), dp(7))
                                setOnClickListener {
                                    scope.launch {
                                        val (_, msg) = FriendsManager.respondToRequest(context, req.fromUsername, false)
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        reloadData()
                                    }
                                }
                            }
                            card.addView(textCol)
                            card.addView(btnAccept)
                            card.addView(btnReject)
                            listContainer.addView(card)
                        }
                    }
                }
                2 -> {
                    if (latestSnapshot.roomInvites.isEmpty()) {
                        addEmptyView(context.getString(R.string.friends_empty_invites))
                    } else {
                        for (inv in latestSnapshot.roomInvites) {
                            val card = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setBackgroundResource(R.drawable.wt_bg_glass_card)
                                setPadding(dp(14), dp(12), dp(14), dp(12))
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = dp(8) }
                            }
                            val textCol = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            textCol.addView(TextView(context).apply {
                                text = context.getString(R.string.friends_invited_you, inv.fromDisplayName)
                                setTextColor(Color.WHITE)
                                textSize = 13.5f
                                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                            })
                            textCol.addView(TextView(context).apply {
                                text = "${inv.roomName} • #${inv.roomCode}"
                                setTextColor(Color.parseColor("#93C5FD"))
                                textSize = 11.5f
                                typeface = fontRegular ?: Typeface.DEFAULT
                            })

                            val btnJoin = TextView(context).apply {
                                text = context.getString(R.string.common_join_now)
                                setTextColor(Color.WHITE)
                                textSize = 12f
                                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                                setPadding(dp(14), dp(7), dp(14), dp(7))
                                setOnClickListener {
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
                            }
                            card.addView(textCol)
                            card.addView(btnJoin)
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

        btnSendReq.setOnClickListener {
            val target = etAddFriend.text.toString().trim()
            if (target.isEmpty()) {
                Toast.makeText(context, "أدخل اسم مستخدم أو إيميل صديقك", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnSendReq.isEnabled = false
            scope.launch {
                val (ok, msg) = FriendsManager.sendFriendRequest(context, target)
                btnSendReq.isEnabled = true
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                if (ok) {
                    etAddFriend.setText("")
                    reloadData()
                }
            }
        }

        sheet.setContentView(root)
        sheet.setOnShowListener {
            val bs = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            bs?.setBackgroundColor(Color.TRANSPARENT)
            if (bs != null) BottomSheetBehavior.from(bs).state = BottomSheetBehavior.STATE_EXPANDED
        }
        sheet.setOnDismissListener { scope.cancel() }
        sheet.show()
        reloadData()
    }
}
