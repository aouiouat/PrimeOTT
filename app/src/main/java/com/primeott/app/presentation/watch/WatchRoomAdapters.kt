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
        val root: FrameLayout,
        val ivBackdrop: ImageView,
        val tvLiveTag: TextView,
        val tvBadgeMedia: TextView,
        val tvCode: TextView,
        val ivPrivacy: ImageView,
        val tvTitle: TextView,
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
                    items[oldPos].hostAvatarBase64 == newItems[newPos].hostAvatarBase64 &&
                    items[oldPos].posterUrl == newItems[newPos].posterUrl
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val radiusPx = dp(20).toFloat()
        val rootCard = FrameLayout(context).apply {
            setBackgroundResource(R.drawable.wt_bg_glass_card)
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            clipToOutline = true
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = this,
                scaleOnFocus = 1.02f,
                cornerRadiusDp = 20f,
                makeFocusable = true
            )
        }

        // Layer 1: Cinema poster / backdrop image
        val ivBackdrop = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.42f
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Layer 2: Luxury dark cinema gradient scrim for razor-sharp readability
        val scrim = View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#B80A0B0F"),
                    Color.parseColor("#D90A0B0F"),
                    Color.parseColor("#F508090D")
                )
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Layer 3: Foreground content
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Top row: ● LIVE pill + Media badge + Spacer + Privacy icon + #CODE pill
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tvLiveTag = TextView(context).apply {
            text = "● LIVE"
            setTextColor(Color.parseColor("#FF5C66"))
            textSize = 10f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            background = makePillBg("#33E50914", "#66E50914")
            setPadding(dp(8), dp(3), dp(8), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(6) }
        }

        val tvBadgeMedia = TextView(context).apply {
            textSize = 10f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(3), dp(8), dp(3))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val spacer = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }

        val ivPrivacy = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(6) }
        }

        val tvCode = TextView(context).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 10.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            background = makePillBg("#AA151720", "#2AFFFFFF")
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }

        topRow.addView(tvLiveTag)
        topRow.addView(tvBadgeMedia)
        topRow.addView(spacer)
        topRow.addView(ivPrivacy)
        topRow.addView(tvCode)

        // Room title
        val tvTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(10), 0, 0)
        }

        // Currently playing stream title
        val tvStream = TextView(context).apply {
            setTextColor(Color.parseColor("#B8C4D8"))
            textSize = 12.5f
            typeface = fontRegular ?: Typeface.DEFAULT
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, dp(13))
        }

        // Bottom row: Host circular avatar + Host name + Online pill + Crimson Join CTA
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
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 12.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val tvOnline = TextView(context).apply {
            background = makePillBg("#2422C55E", "#5522C55E")
            setTextColor(Color.parseColor("#86EFAC"))
            textSize = 11f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            setPadding(dp(9), dp(4), dp(9), dp(4))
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
            setPadding(dp(15), dp(7), dp(15), dp(7))
        }

        bottomRow.addView(avatarFrame)
        bottomRow.addView(tvHost)
        bottomRow.addView(tvOnline)
        bottomRow.addView(btnJoin)

        content.addView(topRow)
        content.addView(tvTitle)
        content.addView(tvStream)
        content.addView(bottomRow)

        rootCard.addView(ivBackdrop)
        rootCard.addView(scrim)
        rootCard.addView(content)

        return VH(rootCard, ivBackdrop, tvLiveTag, tvBadgeMedia, tvCode, ivPrivacy, tvTitle, tvStream, tvAvatar, ivAvatar, tvHost, tvOnline, btnJoin)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = items[position]
        holder.tvTitle.text = r.roomName
        holder.tvCode.text = "#${r.roomCode}"
        holder.ivPrivacy.setImageResource(if (r.isPrivate) R.drawable.ic_wt_lock else R.drawable.ic_wt_globe)
        holder.ivPrivacy.setColorFilter(Color.parseColor(if (r.isPrivate) "#FBBF24" else "#93C5FD"))

        if (r.posterUrl.isNotBlank() && (r.posterUrl.startsWith("http://") || r.posterUrl.startsWith("https://"))) {
            holder.ivBackdrop.visibility = View.VISIBLE
            Glide.with(context)
                .load(r.posterUrl)
                .centerCrop()
                .transition(DrawableTransitionOptions.withCrossFade(220))
                .into(holder.ivBackdrop)
        } else {
            holder.ivBackdrop.visibility = View.GONE
            Glide.with(context).clear(holder.ivBackdrop)
        }

        if (r.isMovie) {
            holder.tvBadgeMedia.text = context.getString(R.string.wt_badge_movie)
            holder.tvBadgeMedia.setTextColor(Color.parseColor("#FCA5A5"))
            holder.tvBadgeMedia.background = makePillBg("#28EF4444", "#55EF4444")
        } else {
            holder.tvBadgeMedia.text = context.getString(R.string.wt_badge_channel)
            holder.tvBadgeMedia.setTextColor(Color.parseColor("#6EE7B7"))
            holder.tvBadgeMedia.background = makePillBg("#2810B981", "#5510B981")
        }

        val streamLabel = r.streamTitle.ifBlank { context.getString(R.string.wt_choose_media_prompt) }
        holder.tvStream.text = "▶  $streamLabel"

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
        holder.btnJoin.text = "${context.getString(R.string.common_join)} ▶"
        holder.btnJoin.setOnClickListener { onJoinClick(r) }
        holder.root.setOnClickListener { onJoinClick(r) }
    }

    override fun getItemCount(): Int = items.size
}

/**
 * Horizontal "Tonight's Picks" movie poster carousel for 1-tap Watch Party launch.
 */
class QuickPartyPicksAdapter(
    private val context: Context,
    private val items: MutableList<MediaStreamOption>,
    private val onPickClick: (MediaStreamOption) -> Unit
) : RecyclerView.Adapter<QuickPartyPicksAdapter.VH>() {

    private val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
    private fun dp(v: Int) = WatchRoomUtils.dp(context, v)

    inner class VH(
        val card: FrameLayout,
        val ivPoster: ImageView,
        val tvRating: TextView,
        val tvTitle: TextView,
        val tvPartyPill: TextView
    ) : RecyclerView.ViewHolder(card)

    fun submitList(newItems: List<MediaStreamOption>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val radiusPx = dp(16).toFloat()
        val card = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor("#14151C"))
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                }
            }
            clipToOutline = true
            layoutParams = RecyclerView.LayoutParams(dp(118), dp(178)).apply {
                marginEnd = dp(10)
            }
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = this,
                scaleOnFocus = 1.06f,
                cornerRadiusDp = 16f,
                makeFocusable = true
            )
        }

        val ivPoster = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val scrim = View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#2A000000"),
                    Color.parseColor("#24000000"),
                    Color.parseColor("#FA050508")
                )
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val tvRating = TextView(context).apply {
            setTextColor(Color.parseColor("#FBBF24"))
            textSize = 10f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#CC0A0B0F"))
            }
            setPadding(dp(7), dp(2), dp(7), dp(2))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                topMargin = dp(7)
                marginStart = dp(7)
            }
        }

        val bottomCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), dp(8))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        val tvTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(4f, 0f, 1.5f, Color.BLACK)
        }

        val tvPartyPill = TextView(context).apply {
            text = "▶ ${context.getString(R.string.wt_quick_party_cta)}"
            setTextColor(Color.WHITE)
            textSize = 10f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_party_pill_glass)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }

        bottomCol.addView(tvTitle)
        bottomCol.addView(tvPartyPill)

        card.addView(ivPoster)
        card.addView(scrim)
        card.addView(tvRating)
        card.addView(bottomCol)

        return VH(card, ivPoster, tvRating, tvTitle, tvPartyPill)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val m = items[position]
        holder.tvTitle.text = m.title
        holder.tvRating.text = "★ ${m.rating.ifBlank { "7.5" }}"
        if (m.posterUrl.isNotBlank()) {
            Glide.with(context)
                .load(m.posterUrl)
                .centerCrop()
                .transition(DrawableTransitionOptions.withCrossFade(200))
                .into(holder.ivPoster)
        } else {
            holder.ivPoster.setImageResource(R.drawable.ic_wt_movie)
        }
        holder.card.setOnClickListener { onPickClick(m) }
        holder.tvPartyPill.setOnClickListener { onPickClick(m) }
    }

    override fun getItemCount(): Int = items.size
}

/**
 * Horizontal "Popular Live TV Channels" carousel for 1-tap Match / Live Party launch.
 */
class QuickLiveChannelsAdapter(
    private val context: Context,
    private val items: MutableList<MediaStreamOption>,
    private val onChannelClick: (MediaStreamOption) -> Unit
) : RecyclerView.Adapter<QuickLiveChannelsAdapter.VH>() {

    private val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
    private fun dp(v: Int) = WatchRoomUtils.dp(context, v)

    inner class VH(
        val card: LinearLayout,
        val tvName: TextView,
        val tvCta: TextView
    ) : RecyclerView.ViewHolder(card)

    fun submitList(newItems: List<MediaStreamOption>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.wt_bg_live_quick_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = RecyclerView.LayoutParams(dp(158), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10)
            }
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = this,
                scaleOnFocus = 1.05f,
                cornerRadiusDp = 16f,
                makeFocusable = true
            )
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvLivePill = TextView(context).apply {
            text = "● LIVE"
            setTextColor(Color.parseColor("#6EE7B7"))
            textSize = 9.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            setBackgroundResource(R.drawable.wt_bg_live_pill_green)
            setPadding(dp(7), dp(2), dp(7), dp(2))
        }
        val spacer = View(context).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        val ivTv = ImageView(context).apply {
            setImageResource(R.drawable.ic_wt_tv)
            setColorFilter(Color.parseColor("#94A3B8"))
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
        }
        topRow.addView(tvLivePill)
        topRow.addView(spacer)
        topRow.addView(ivTv)

        val tvName = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, dp(8))
        }

        val tvCta = TextView(context).apply {
            text = "▶ ${context.getString(R.string.wt_quick_party_cta)}"
            setTextColor(Color.WHITE)
            textSize = 10.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_party_pill_glass)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        card.addView(topRow)
        card.addView(tvName)
        card.addView(tvCta)

        return VH(card, tvName, tvCta)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val ch = items[position]
        holder.tvName.text = ch.title
        holder.card.setOnClickListener { onChannelClick(ch) }
        holder.tvCta.setOnClickListener { onChannelClick(ch) }
    }

    override fun getItemCount(): Int = items.size
}

/**
 * Universal Lobby Search results adapter: lets users launch a Watch Party directly
 * from matching Movies or Live TV Channels typed into the lobby search bar.
 */
class LobbyInstantSearchAdapter(
    private val context: Context,
    private val items: MutableList<MediaStreamOption>,
    private val onLaunchClick: (MediaStreamOption) -> Unit
) : RecyclerView.Adapter<LobbyInstantSearchAdapter.VH>() {

    private val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
    private val fontRegular = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()
    private fun dp(v: Int) = WatchRoomUtils.dp(context, v)

    inner class VH(
        val row: LinearLayout,
        val ivThumb: ImageView,
        val tvTitle: TextView,
        val tvSub: TextView,
        val btnLaunch: TextView
    ) : RecyclerView.ViewHolder(row)

    fun submitList(newItems: List<MediaStreamOption>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.wt_bg_glass_card)
            setPadding(dp(10), dp(9), dp(12), dp(9))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = this,
                scaleOnFocus = 1.02f,
                cornerRadiusDp = 18f,
                makeFocusable = true
            )
        }

        val thumbRadius = dp(10).toFloat()
        val ivThumb = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#1A1C26"))
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, thumbRadius)
                }
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(54)).apply { marginEnd = dp(11) }
        }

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
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            typeface = fontRegular ?: Typeface.DEFAULT
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }
        textCol.addView(tvTitle)
        textCol.addView(tvSub)

        val btnLaunch = TextView(context).apply {
            text = "▶ ${context.getString(R.string.wt_quick_party_cta)}"
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            }
        }

        row.addView(ivThumb)
        row.addView(textCol)
        row.addView(btnLaunch)
        return VH(row, ivThumb, tvTitle, tvSub, btnLaunch)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val m = items[position]
        holder.tvTitle.text = m.title
        if (m.isMovie) {
            holder.tvSub.text = "🎬 ${m.subtitle.ifBlank { context.getString(R.string.wt_badge_movie) }}"
            holder.tvSub.setTextColor(Color.parseColor("#FCA5A5"))
            if (m.posterUrl.isNotBlank()) {
                holder.ivThumb.setPadding(0, 0, 0, 0)
                holder.ivThumb.scaleType = ImageView.ScaleType.CENTER_CROP
                Glide.with(context).load(m.posterUrl).centerCrop().into(holder.ivThumb)
            } else {
                Glide.with(context).clear(holder.ivThumb)
                holder.ivThumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
                holder.ivThumb.setPadding(dp(10), dp(10), dp(10), dp(10))
                holder.ivThumb.setImageResource(R.drawable.ic_wt_movie)
            }
        } else {
            holder.tvSub.text = "● LIVE • ${context.getString(R.string.wt_badge_channel)}"
            holder.tvSub.setTextColor(Color.parseColor("#6EE7B7"))
            Glide.with(context).clear(holder.ivThumb)
            holder.ivThumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
            holder.ivThumb.setPadding(dp(10), dp(10), dp(10), dp(10))
            holder.ivThumb.setImageResource(R.drawable.ic_wt_tv)
        }
        holder.row.setOnClickListener { onLaunchClick(m) }
        holder.btnLaunch.setOnClickListener { onLaunchClick(m) }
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

    private data class IncomingBubbleTheme(
        val startColor: Int,
        val centerColor: Int,
        val endColor: Int,
        val strokeColor: Int,
        val nameColor: Int,
        val avatarRingColor: Int
    )

    private val hostBubbleTheme = IncomingBubbleTheme(
        startColor = Color.parseColor("#EB4A310B"),
        centerColor = Color.parseColor("#E633210A"),
        endColor = Color.parseColor("#E6211508"),
        strokeColor = Color.parseColor("#8CFBBF24"),
        nameColor = Color.parseColor("#FDE68A"),
        avatarRingColor = Color.parseColor("#F59E0B")
    )

    private val participantThemes = listOf(
        // Royal Sapphire
        IncomingBubbleTheme(
            startColor = Color.parseColor("#EB213D73"),
            centerColor = Color.parseColor("#E6192C56"),
            endColor = Color.parseColor("#E6131E3D"),
            strokeColor = Color.parseColor("#7860A5FA"),
            nameColor = Color.parseColor("#93C5FD"),
            avatarRingColor = Color.parseColor("#60A5FA")
        ),
        // Deep Amethyst Violet
        IncomingBubbleTheme(
            startColor = Color.parseColor("#EB412475"),
            centerColor = Color.parseColor("#E62E1957"),
            endColor = Color.parseColor("#E61E113D"),
            strokeColor = Color.parseColor("#78A78BFA"),
            nameColor = Color.parseColor("#C4B5FD"),
            avatarRingColor = Color.parseColor("#A78BFA")
        ),
        // Emerald Teal
        IncomingBubbleTheme(
            startColor = Color.parseColor("#EB124E48"),
            centerColor = Color.parseColor("#E60E3939"),
            endColor = Color.parseColor("#E60B282B"),
            strokeColor = Color.parseColor("#7834D399"),
            nameColor = Color.parseColor("#6EE7B7"),
            avatarRingColor = Color.parseColor("#34D399")
        ),
        // Ocean Cyan
        IncomingBubbleTheme(
            startColor = Color.parseColor("#EB124769"),
            centerColor = Color.parseColor("#E60E3450"),
            endColor = Color.parseColor("#E60B243B"),
            strokeColor = Color.parseColor("#7838BDF8"),
            nameColor = Color.parseColor("#7DD3FC"),
            avatarRingColor = Color.parseColor("#38BDF8")
        ),
        // Velvet Rose
        IncomingBubbleTheme(
            startColor = Color.parseColor("#EB5E1F4F"),
            centerColor = Color.parseColor("#E644173B"),
            endColor = Color.parseColor("#E62D102A"),
            strokeColor = Color.parseColor("#78F472B6"),
            nameColor = Color.parseColor("#F9A8D4"),
            avatarRingColor = Color.parseColor("#F472B6")
        )
    )

    private fun resolveIncomingTheme(senderKey: String, isHost: Boolean): IncomingBubbleTheme {
        if (isHost) return hostBubbleTheme
        val hash = senderKey.hashCode() and 0x7fffffff
        return participantThemes[hash % participantThemes.size]
    }

    private fun buildThemedBubbleDrawable(theme: IncomingBubbleTheme, isMe: Boolean): GradientDrawable {
        val rBig = dp(18).toFloat()
        val rTail = dp(5).toFloat()
        val isRtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val tailOnLeft = (isMe && !isRtl) || (!isMe && isRtl)
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(theme.startColor, theme.centerColor, theme.endColor)
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadii = if (tailOnLeft) {
                floatArrayOf(rBig, rBig, rBig, rBig, rBig, rBig, rTail, rTail)
            } else {
                floatArrayOf(rBig, rBig, rBig, rBig, rTail, rTail, rBig, rBig)
            }
            setStroke((dp(1) * 1.25f).toInt().coerceAtLeast(1), theme.strokeColor)
        }
    }

    private fun buildAvatarRingDrawable(ringColor: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#161B28"))
            setStroke((dp(1) * 1.5f).toInt().coerceAtLeast(2), ringColor)
        }
    }

    private fun buildHostPillDrawable(): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(Color.parseColor("#38F59E0B"))
            setStroke(dp(1), Color.parseColor("#88FBBF24"))
        }
    }

    inner class SystemVH(val root: FrameLayout, val tv: TextView) : RecyclerView.ViewHolder(root)
    inner class BubbleVH(
        val root: LinearLayout,
        val bubble: LinearLayout,
        val headerRow: LinearLayout,
        val tvSender: TextView,
        val tvHostBadge: TextView,
        val tvBody: TextView,
        val tvTime: TextView,
        val avatarWrap: FrameLayout?,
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
            ).apply { bottomMargin = dp(8) }
        }

        val maxBubbleWidth = (context.resources.displayMetrics.widthPixels * 0.74).toInt()
        val bubble = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(if (isMe) R.drawable.wt_bg_chat_bubble_me else R.drawable.wt_bg_chat_bubble_other)
            setPadding(dp(14), dp(9), dp(14), dp(8))
            elevation = dp(if (isMe) 4 else 3).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Unified header row for both incoming messages AND Host's own outgoing messages
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(3))
            visibility = if (isMe) View.GONE else View.VISIBLE
        }
        val tvSender = TextView(context).apply {
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (maxBubbleWidth * 0.72f).toInt()
        }
        val tvHostBadge = TextView(context).apply {
            text = context.getString(R.string.wt_participant_host)
            setTextColor(Color.parseColor("#FDE68A"))
            textSize = 9.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            background = buildHostPillDrawable()
            setPadding(dp(7), dp(1), dp(7), dp(1))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        }
        headerRow.addView(tvSender)
        headerRow.addView(tvHostBadge)
        bubble.addView(headerRow)

        val tvBody = TextView(context).apply {
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 13.5f
            typeface = fontRegular ?: Typeface.DEFAULT
            setLineSpacing(dp(2).toFloat(), 1.0f)
            maxWidth = maxBubbleWidth
        }

        val tvTime = TextView(context).apply {
            setTextColor(Color.parseColor(if (isMe) "#D9FFFFFF" else "#B8CBD5E1"))
            textSize = 10f
            typeface = fontRegular ?: Typeface.DEFAULT
            gravity = Gravity.END
            setPadding(0, dp(4), 0, 0)
        }

        bubble.addView(tvBody)
        bubble.addView(tvTime)

        var avatarWrap: FrameLayout? = null
        var tvAvatar: TextView? = null
        var ivAvatar: ImageView? = null
        if (!isMe) {
            avatarWrap = FrameLayout(context).apply {
                setPadding(dp(2), dp(2), dp(2), dp(2))
                elevation = dp(3).toFloat()
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                    marginStart = dp(7)
                    bottomMargin = dp(2)
                }
            }
            tvAvatar = TextView(context).apply {
                setBackgroundResource(R.drawable.wt_bg_avatar_circle)
                setTextColor(Color.WHITE)
                textSize = 11f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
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
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            avatarWrap.addView(tvAvatar)
            avatarWrap.addView(ivAvatar)
            row.addView(bubble)
            row.addView(avatarWrap)
        } else {
            row.addView(bubble)
        }

        return BubbleVH(row, bubble, headerRow, tvSender, tvHostBadge, tvBody, tvTime, avatarWrap, tvAvatar, ivAvatar)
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
            val isMe = m.senderId == localUserId

            if (isMe) {
                if (isHost) {
                    // Unified royal gold HOST bubble + name + HOST badge for the Host's own messages
                    holder.bubble.background = buildThemedBubbleDrawable(hostBubbleTheme, isMe = true)
                    holder.headerRow.visibility = View.VISIBLE
                    holder.tvSender.visibility = View.VISIBLE
                    holder.tvSender.text = resolvedName
                    holder.tvSender.setTextColor(hostBubbleTheme.nameColor)
                    holder.tvHostBadge.visibility = View.VISIBLE
                    holder.tvTime.setTextColor(Color.parseColor("#CCFDE68A"))
                } else {
                    holder.bubble.setBackgroundResource(R.drawable.wt_bg_chat_bubble_me)
                    holder.headerRow.visibility = View.GONE
                    holder.tvSender.visibility = View.GONE
                    holder.tvSender.text = ""
                    holder.tvHostBadge.visibility = View.GONE
                    holder.tvTime.setTextColor(Color.parseColor("#D9FFFFFF"))
                }
            } else {
                val theme = resolveIncomingTheme(m.senderId.ifBlank { resolvedName }, isHost)
                holder.bubble.background = buildThemedBubbleDrawable(theme, isMe = false)
                holder.avatarWrap?.background = buildAvatarRingDrawable(theme.avatarRingColor)

                holder.headerRow.visibility = View.VISIBLE
                holder.tvSender.visibility = View.VISIBLE
                holder.tvSender.text = resolvedName
                holder.tvSender.setTextColor(theme.nameColor)
                holder.tvHostBadge.visibility = if (isHost) View.VISIBLE else View.GONE
                holder.tvTime.setTextColor(Color.parseColor(if (isHost) "#CCFDE68A" else "#B8CBD5E1"))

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
    private val localUserId: String = "",
    private val friendStatusProvider: (ParticipantModel) -> String = { "none" },
    private val onAddFriendClick: ((ParticipantModel) -> Unit)? = null,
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
        val btnFriendInline: TextView,
        val ivMic: ImageView
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.wt_bg_glass_card)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        val avatarOuter = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { marginEnd = dp(11) }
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

        // Inline Add Friend / Status pill right on each participant row
        val btnFriendInline = TextView(context).apply {
            textSize = 11f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
        }

        val ivMic = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(21), dp(21)).apply { marginStart = dp(8) }
        }

        row.addView(avatarOuter)
        row.addView(textCol)
        row.addView(btnFriendInline)
        row.addView(ivMic)

        return VH(row, avatarRing, tvAvatar, ivAvatar, ivSpeakingBadge, tvName, tvRole, btnFriendInline, ivMic)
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

        // Bind inline Add Friend pill for all other users in the Participants list
        val isSelf = localUserId.isNotBlank() && p.userId == localUserId
        if (!isSelf && onAddFriendClick != null) {
            val status = friendStatusProvider(p)
            holder.btnFriendInline.visibility = View.VISIBLE
            when (status) {
                "friend" -> {
                    holder.btnFriendInline.text = "✓"
                    holder.btnFriendInline.setTextColor(Color.parseColor("#86EFAC"))
                    holder.btnFriendInline.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(999).toFloat()
                        setColor(Color.parseColor("#2422C55E"))
                        setStroke(dp(1), Color.parseColor("#5522C55E"))
                    }
                    holder.btnFriendInline.setOnClickListener { onItemClick(p) }
                }
                "pending" -> {
                    holder.btnFriendInline.text = "⏳"
                    holder.btnFriendInline.setTextColor(Color.parseColor("#FDE68A"))
                    holder.btnFriendInline.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(999).toFloat()
                        setColor(Color.parseColor("#24F59E0B"))
                        setStroke(dp(1), Color.parseColor("#55F59E0B"))
                    }
                    holder.btnFriendInline.setOnClickListener { onItemClick(p) }
                }
                else -> {
                    holder.btnFriendInline.text = "+ ${context.getString(R.string.wt_add_short_btn)}"
                    holder.btnFriendInline.setTextColor(Color.WHITE)
                    holder.btnFriendInline.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(999).toFloat()
                        setColor(Color.parseColor("#FF16A34A"))
                    }
                    holder.btnFriendInline.setOnClickListener {
                        onAddFriendClick.invoke(p)
                        holder.btnFriendInline.text = "⏳"
                        holder.btnFriendInline.setTextColor(Color.parseColor("#FDE68A"))
                        holder.btnFriendInline.background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dp(999).toFloat()
                            setColor(Color.parseColor("#24F59E0B"))
                            setStroke(dp(1), Color.parseColor("#55F59E0B"))
                        }
                    }
                }
            }
        } else {
            holder.btnFriendInline.visibility = View.GONE
        }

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