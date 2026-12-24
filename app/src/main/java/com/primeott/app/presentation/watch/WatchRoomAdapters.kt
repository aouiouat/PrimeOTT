package com.primeott.app.presentation.watch

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.primeott.app.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val chatTimeFormatter = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.US)
}

class ActiveRoomsAdapter(
    private val context: Context,
    private val items: MutableList<WatchRoomModel>,
    private val onJoinClick: (WatchRoomModel) -> Unit
) : RecyclerView.Adapter<ActiveRoomsAdapter.VH>() {

    private val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
    private val fontRegular = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()
    private fun dp(v: Int) = WatchRoomUtils.dp(context, v)

    inner class VH(
        val root: LinearLayout,
        val tvTitle: TextView,
        val tvCode: TextView,
        val ivPrivacy: ImageView,
        val tvBadgePrivacy: TextView,
        val tvBadgeMedia: TextView,
        val tvStream: TextView,
        val tvAvatar: TextView,
        val ivAvatar: ImageView,
        val tvHost: TextView,
        val tvOnline: TextView,
        val btnJoin: TextView
    ) : RecyclerView.ViewHolder(root)

    private fun makePillBg(fillColorHex: String, strokeColorHex: String): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(Color.parseColor(fillColorHex))
            setStroke(dp(1), Color.parseColor(strokeColorHex))
        }
    }

    fun submitList(newItems: List<WatchRoomModel>) {
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = items.size
            override fun getNewListSize() = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int) = items[oldPos].roomCode == newItems[newPos].roomCode
            override fun areContentsTheSame(oldPos: Int, newPos: Int) =
                items[oldPos].roomName == newItems[newPos].roomName &&
                    items[oldPos].onlineCount == newItems[newPos].onlineCount &&
                    items[oldPos].streamTitle == newItems[newPos].streamTitle &&
                    items[oldPos].isPrivate == newItems[newPos].isPrivate &&
                    items[oldPos].isMovie == newItems[newPos].isMovie &&
                    items[oldPos].hostAvatarBase64 == newItems[newPos].hostAvatarBase64
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.wt_bg_glass_card)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = this,
                scaleOnFocus = 1.02f,
                cornerRadiusDp = 16f,
                makeFocusable = true
            )
        }

        // Top row: Live dot + Title + Privacy icon + Room code pill
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val liveDot = View(context).apply {
            setBackgroundResource(R.drawable.wt_bg_live_dot)
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
        }

        val tvTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val ivPrivacy = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginStart = dp(8) }
            setColorFilter(Color.parseColor("#9AA5B8"))
        }

        val tvCode = TextView(context).apply {
            setTextColor(Color.parseColor("#D0D7E2"))
            textSize = 11f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        }

        topRow.addView(liveDot)
        topRow.addView(tvTitle)
        topRow.addView(ivPrivacy)
        topRow.addView(tvCode)

        // Category badges row: Public/Private + Movie/Live TV
        val badgesRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val tvBadgePrivacy = TextView(context).apply {
            textSize = 10.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            setPadding(dp(9), dp(3), dp(9), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        }
        val tvBadgeMedia = TextView(context).apply {
            textSize = 10.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            setPadding(dp(9), dp(3), dp(9), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        badgesRow.addView(tvBadgePrivacy)
        badgesRow.addView(tvBadgeMedia)

        // Middle: Currently playing stream
        val tvStream = TextView(context).apply {
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 12.5f
            typeface = fontRegular ?: Typeface.DEFAULT
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, dp(12))
        }

        // Bottom row: Host circular avatar photo + Host name + Online pill + Join CTA
        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val avatarFrame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(8) }
        }
        val tvAvatar = TextView(context).apply {
            setBackgroundResource(R.drawable.wt_bg_avatar_circle)
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(dp(30), dp(30))
        }
        val ivAvatar = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(dp(30), dp(30))
        }
        avatarFrame.addView(tvAvatar)
        avatarFrame.addView(ivAvatar)

        val tvHost = TextView(context).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvOnline = TextView(context).apply {
            setBackgroundResource(R.drawable.wt_bg_live_pill)
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        }

        val btnJoin = TextView(context).apply {
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            text = context.getString(R.string.common_join)
            setPadding(dp(16), dp(7), dp(16), dp(7))
        }

        bottomRow.addView(avatarFrame)
        bottomRow.addView(tvHost)
        bottomRow.addView(tvOnline)
        bottomRow.addView(btnJoin)

        card.addView(topRow)
        card.addView(badgesRow)
        card.addView(tvStream)
        card.addView(bottomRow)

        return VH(card, tvTitle, tvCode, ivPrivacy, tvBadgePrivacy, tvBadgeMedia, tvStream, tvAvatar, ivAvatar, tvHost, tvOnline, btnJoin)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = items[position]
        holder.tvTitle.text = r.roomName
        holder.tvCode.text = "#${r.roomCode}"
        holder.ivPrivacy.setImageResource(if (r.isPrivate) R.drawable.ic_wt_lock else R.drawable.ic_wt_globe)
        holder.ivPrivacy.setColorFilter(Color.parseColor(if (r.isPrivate) "#FFD54F" else "#60A5FA"))

        if (r.isPrivate) {
            holder.tvBadgePrivacy.text = context.getString(R.string.wt_badge_private)
            holder.tvBadgePrivacy.setTextColor(Color.parseColor("#FDE68A"))
            holder.tvBadgePrivacy.background = makePillBg("#29F59E0B", "#55F59E0B")
        } else {
            holder.tvBadgePrivacy.text = context.getString(R.string.wt_badge_public)
            holder.tvBadgePrivacy.setTextColor(Color.parseColor("#93C5FD"))
            holder.tvBadgePrivacy.background = makePillBg("#243B82F6", "#553B82F6")
        }

        if (r.isMovie) {
            holder.tvBadgeMedia.text = context.getString(R.string.wt_badge_movie)
            holder.tvBadgeMedia.setTextColor(Color.parseColor("#FCA5A5"))
            holder.tvBadgeMedia.background = makePillBg("#26EF4444", "#55EF4444")
        } else {
            holder.tvBadgeMedia.text = context.getString(R.string.wt_badge_channel)
            holder.tvBadgeMedia.setTextColor(Color.parseColor("#6EE7B7"))
            holder.tvBadgeMedia.background = makePillBg("#2610B981", "#5510B981")
        }

        holder.tvStream.text = r.streamTitle.ifBlank { context.getString(R.string.wt_choose_media_prompt) }
        val initChar = r.hostName.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "R" }
        com.primeott.app.presentation.auth.AvatarStorageHelper.loadBase64OrRemoteAvatar(
            context = context,
            userKey = r.hostHandle.ifBlank { r.hostName.lowercase(Locale.US) },
            avatarBase64 = r.hostAvatarBase64,
            ivPhoto = holder.ivAvatar,
            tvFallback = holder.tvAvatar,
            fallbackText = initChar
        )
        holder.tvHost.text = r.hostName
        holder.tvOnline.text = context.getString(R.string.wt_online_count, r.onlineCount)
        holder.btnJoin.text = context.getString(R.string.common_join)
        holder.btnJoin.setOnClickListener { onJoinClick(r) }
        holder.root.setOnClickListener { onJoinClick(r) }
    }

    override fun getItemCount(): Int = items.size
}

class ChatAdapter(
    private val context: Context,
    private val localUserId: String,
    private val items: List<ChatMessageModel>,
    private val participantLookup: (String) -> ParticipantModel? = { null },
    private val onMessageClick: (ChatMessageModel) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_SYSTEM = 0
        private const val TYPE_ME = 1
        private const val TYPE_OTHER = 2
    }

    private val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
    private val fontRegular = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()
    private fun dp(v: Int) = WatchRoomUtils.dp(context, v)

    inner class SystemVH(val root: FrameLayout, val tv: TextView) : RecyclerView.ViewHolder(root)
    inner class BubbleVH(
        val root: LinearLayout,
        val bubble: LinearLayout,
        val tvSender: TextView,
        val tvBody: TextView,
        val tvTime: TextView,
        val tvAvatar: TextView?,
        val ivAvatar: ImageView?
    ) : RecyclerView.ViewHolder(root)

    override fun getItemViewType(position: Int): Int {
        val m = items[position]
        return when {
            m.isSystemEvent -> TYPE_SYSTEM
            m.senderId == localUserId -> TYPE_ME
            else -> TYPE_OTHER
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == TYPE_SYSTEM) {
            val wrap = FrameLayout(context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4); bottomMargin = dp(6) }
            }
            val tv = TextView(context).apply {
                setBackgroundResource(R.drawable.wt_bg_chat_system)
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 11f
                typeface = fontRegular ?: Typeface.DEFAULT
                setPadding(dp(12), dp(5), dp(12), dp(5))
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL
                )
            }
            wrap.addView(tv)
            return SystemVH(wrap, tv)
        }

        val isMe = viewType == TYPE_ME
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = (if (isMe) Gravity.START else Gravity.END) or Gravity.BOTTOM
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(7) }
        }

        val maxBubbleWidth = (context.resources.displayMetrics.widthPixels * 0.72).toInt()
        val bubble = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(if (isMe) R.drawable.wt_bg_chat_bubble_me else R.drawable.wt_bg_chat_bubble_other)
            setPadding(dp(12), dp(8), dp(12), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val tvSender = TextView(context).apply {
            textSize = 11f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxWidth = maxBubbleWidth
            setPadding(0, 0, 0, dp(2))
        }
        bubble.addView(tvSender)

        val tvBody = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = fontRegular ?: Typeface.DEFAULT
            maxWidth = maxBubbleWidth
        }

        val tvTime = TextView(context).apply {
            setTextColor(Color.parseColor(if (isMe) "#CCFFFFFF" else "#7E8BA3"))
            textSize = 10f
            gravity = Gravity.END
            setPadding(0, dp(3), 0, 0)
        }

        bubble.addView(tvBody)
        bubble.addView(tvTime)

        var tvAvatar: TextView? = null
        var ivAvatar: ImageView? = null
        if (!isMe) {
            val avatarWrap = FrameLayout(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                    marginStart = dp(6)
                    bottomMargin = dp(2)
                }
            }
            tvAvatar = TextView(context).apply {
                setBackgroundResource(R.drawable.wt_bg_avatar_circle)
                setTextColor(Color.WHITE)
                textSize = 10.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(dp(26), dp(26))
            }
            ivAvatar = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                visibility = View.GONE
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: android.graphics.Outline) {
                        outline.setOval(0, 0, view.width, view.height)
                    }
                }
                clipToOutline = true
                layoutParams = FrameLayout.LayoutParams(dp(26), dp(26))
            }
            avatarWrap.addView(tvAvatar)
            avatarWrap.addView(ivAvatar)
            row.addView(bubble)
            row.addView(avatarWrap)
        } else {
            row.addView(bubble)
        }

        return BubbleVH(row, bubble, tvSender, tvBody, tvTime, tvAvatar, ivAvatar)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val m = items[position]
        val timeStr = chatTimeFormatter.get()?.format(Date(m.timestamp)) ?: ""
        if (holder is SystemVH) {
            holder.tv.text = m.text
        } else if (holder is BubbleVH) {
            val participant = participantLookup(m.senderId)
            val resolvedName = participant?.userName?.takeIf { it.isNotBlank() } ?: m.senderName
            val isHost = m.senderRole == "HOST" || participant?.role == "HOST"
            val hostLabel = context.getString(R.string.wt_participant_host)
            val isMe = m.senderId == localUserId

            if (isMe) {
                holder.tvSender.visibility = View.GONE
                holder.tvSender.text = ""
            } else {
                holder.tvSender.visibility = View.VISIBLE
                holder.tvSender.text = if (isHost) "$resolvedName • $hostLabel" else resolvedName
                holder.tvSender.setTextColor(Color.parseColor(if (isHost) "#FFD54F" else "#7DD3FC"))
                if (holder.ivAvatar != null && holder.tvAvatar != null) {
                    val initChar = resolvedName.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "R" }
                    com.primeott.app.presentation.auth.AvatarStorageHelper.loadBase64OrRemoteAvatar(
                        context = context,
                        userKey = participant?.userHandle?.ifBlank { resolvedName.lowercase(Locale.US) }
                            ?: resolvedName.lowercase(Locale.US),
                        avatarBase64 = participant?.avatarBase64 ?: "",
                        ivPhoto = holder.ivAvatar,
                        tvFallback = holder.tvAvatar,
                        fallbackText = initChar
                    )
                }
            }
            holder.tvBody.text = m.text
            holder.tvTime.text = timeStr
            if (!isMe) {
                holder.bubble.setOnClickListener { onMessageClick(m) }
            } else {
                holder.bubble.setOnClickListener(null)
            }
        }
    }

    override fun getItemCount(): Int = items.size
}

class ParticipantsAdapter(
    private val context: Context,
    private val onItemClick: (ParticipantModel) -> Unit
) : RecyclerView.Adapter<ParticipantsAdapter.VH>() {

    private val items = mutableListOf<ParticipantModel>()
    private val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
    private val fontRegular = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()
    private fun dp(v: Int) = WatchRoomUtils.dp(context, v)

    fun submitList(newItems: List<ParticipantModel>) {
        val snapshot = newItems.map { it.copy() }
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = items.size
            override fun getNewListSize() = snapshot.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int) = items[oldPos].userId == snapshot[newPos].userId
            override fun areContentsTheSame(oldPos: Int, newPos: Int) = items[oldPos] == snapshot[newPos]
        })
        items.clear()
        items.addAll(snapshot)
        diff.dispatchUpdatesTo(this)
    }

    inner class VH(
        val root: LinearLayout,
        val avatarRing: FrameLayout,
        val tvAvatar: TextView,
        val ivAvatar: ImageView,
        val ivSpeakingBadge: ImageView,
        val tvName: TextView,
        val tvRole: TextView,
        val ivMic: ImageView
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.wt_bg_glass_card)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        val avatarOuter = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(12) }
        }
        val avatarRing = FrameLayout(context).apply {
            setPadding(dp(3), dp(3), dp(3), dp(3))
            layoutParams = FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER)
        }
        val tvAvatar = TextView(context).apply {
            setBackgroundResource(R.drawable.wt_bg_avatar_circle)
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val ivAvatar = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        avatarRing.addView(tvAvatar)
        avatarRing.addView(ivAvatar)

        val ivSpeakingBadge = ImageView(context).apply {
            setImageResource(R.drawable.ic_wt_mic_on)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#10B981"))
                setStroke(dp(2), Color.parseColor("#0B0E17"))
            }
            setPadding(dp(3), dp(3), dp(3), dp(3))
            visibility = View.GONE
            elevation = dp(4).toFloat()
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END)
        }

        avatarOuter.addView(avatarRing)
        avatarOuter.addView(ivSpeakingBadge)

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvName = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        val tvRole = TextView(context).apply {
            textSize = 11.5f
            typeface = fontRegular ?: Typeface.DEFAULT
            setPadding(0, dp(2), 0, 0)
        }

        textCol.addView(tvName)
        textCol.addView(tvRole)

        val ivMic = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(10) }
        }

        row.addView(avatarOuter)
        row.addView(textCol)
        row.addView(ivMic)

        return VH(row, avatarRing, tvAvatar, ivAvatar, ivSpeakingBadge, tvName, tvRole, ivMic)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val p = items[position]
        val initChar = p.userName.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "R" }
        com.primeott.app.presentation.auth.AvatarStorageHelper.loadBase64OrRemoteAvatar(
            context = context,
            userKey = p.userHandle.ifBlank { p.userName.lowercase(Locale.US) },
            avatarBase64 = p.avatarBase64,
            ivPhoto = holder.ivAvatar,
            tvFallback = holder.tvAvatar,
            fallbackText = initChar
        )
        holder.avatarRing.background = if (p.isSpeaking) {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#3310B981"))
                setStroke(dp(2), Color.parseColor("#10B981"))
            }
        } else {
            null
        }
        holder.ivSpeakingBadge.visibility = if (p.isSpeaking) View.VISIBLE else View.GONE

        holder.tvName.text = p.userName
        holder.tvName.setTextColor(Color.parseColor(if (p.isSpeaking) "#34D399" else "#FFFFFF"))
        val isHost = p.role == "HOST"
        holder.tvRole.text = when {
            p.isSpeaking -> context.getString(R.string.wt_participant_speaking)
            isHost -> context.getString(R.string.wt_participant_host)
            else -> context.getString(R.string.wt_participant_viewer)
        }
        holder.tvRole.setTextColor(
            Color.parseColor(
                when {
                    p.isSpeaking -> "#10B981"
                    isHost -> "#FFD54F"
                    else -> "#8D99AE"
                }
            )
        )
        holder.ivMic.setImageResource(if (p.isMuted) R.drawable.ic_wt_mic_off else R.drawable.ic_wt_mic_on)
        holder.ivMic.setColorFilter(
            Color.parseColor(
                when {
                    p.isSpeaking -> "#10B981"
                    p.isMuted -> "#FF6B74"
                    else -> "#FFFFFF"
                }
            )
        )
        holder.root.setOnClickListener { onItemClick(p) }
    }

    override fun getItemCount(): Int = items.size
}

class MediaPickerAdapter(
    private val context: Context,
    private val items: List<MediaStreamOption>,
    private val onSelect: (MediaStreamOption) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_MOVIE = 1
        private const val TYPE_CHANNEL = 2
    }

    private val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
    private val fontRegular = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()
    private fun dp(v: Int) = WatchRoomUtils.dp(context, v)

    inner class MoviePosterVH(
        val cardRoot: LinearLayout,
        val ivPoster: ImageView,
        val tvRatingBadge: TextView,
        val tvMovieTitle: TextView
    ) : RecyclerView.ViewHolder(cardRoot)

    inner class ChannelRowVH(
        val rowRoot: LinearLayout,
        val tvTitle: TextView,
        val tvSub: TextView,
        val btnPlay: TextView
    ) : RecyclerView.ViewHolder(rowRoot)

    override fun getItemViewType(position: Int): Int =
        if (items[position].isMovie) TYPE_MOVIE else TYPE_CHANNEL

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return if (viewType == TYPE_MOVIE) {
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(4), dp(4), dp(8))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val posterFrame = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#161C2A"))
                    cornerRadius = WatchRoomUtils.dpF(context, 12f)
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(154)
                )
            }

            val ivPoster = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            val tvRating = TextView(context).apply {
                setTextColor(Color.parseColor("#FFD54F"))
                textSize = 10f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                setPadding(dp(7), dp(2), dp(7), dp(2))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#CC0A0D14"))
                    cornerRadius = WatchRoomUtils.dpF(context, 8f)
                }
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply { topMargin = dp(6); marginEnd = dp(6) }
            }

            posterFrame.addView(ivPoster)
            posterFrame.addView(tvRating)

            val tvTitle = TextView(context).apply {
                setTextColor(Color.WHITE)
                textSize = 11.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(2), dp(6), dp(2), 0)
            }

            container.addView(posterFrame)
            container.addView(tvTitle)
            MoviePosterVH(container, ivPoster, tvRating, tvTitle)
        } else {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.wt_bg_glass_card)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            val iconBox = FrameLayout(context).apply {
                setBackgroundResource(R.drawable.wt_bg_live_pill)
                layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) }
            }
            val iv = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_wt_tv))
                setColorFilter(Color.parseColor("#FF4D57"))
                layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
            }
            iconBox.addView(iv)

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvTitle = TextView(context).apply {
                setTextColor(Color.WHITE)
                textSize = 13.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val tvSub = TextView(context).apply {
                setTextColor(Color.parseColor("#8D99AE"))
                textSize = 11f
                typeface = fontRegular ?: Typeface.DEFAULT
            }
            textCol.addView(tvTitle)
            textCol.addView(tvSub)

            val btnPlay = TextView(context).apply {
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                setTextColor(Color.WHITE)
                textSize = 11.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                text = context.getString(R.string.wt_play_short)
                setPadding(dp(14), dp(6), dp(14), dp(6))
            }

            row.addView(iconBox)
            row.addView(textCol)
            row.addView(btnPlay)
            ChannelRowVH(row, tvTitle, tvSub, btnPlay)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        if (holder is MoviePosterVH) {
            holder.tvMovieTitle.text = item.title
            holder.tvRatingBadge.text = "★ ${item.rating}"
            Glide.with(context)
                .load(item.posterUrl)
                .centerCrop()
                .transition(DrawableTransitionOptions.withCrossFade(180))
                .into(holder.ivPoster)
            holder.cardRoot.setOnClickListener { onSelect(item) }
        } else if (holder is ChannelRowVH) {
            holder.tvTitle.text = item.title
            holder.tvSub.text = item.subtitle
            holder.btnPlay.setOnClickListener { onSelect(item) }
            holder.rowRoot.setOnClickListener { onSelect(item) }
        }
    }

    override fun getItemCount(): Int = items.size
}