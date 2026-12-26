package com.primeott.app.presentation.ai

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.primeott.app.R
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.AiChatTurn
import com.primeott.app.data.repository.AiLiveChannel
import com.primeott.app.data.repository.AiQuota
import com.primeott.app.data.repository.AiRecommendation
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.ReyzoAiRepository
import com.primeott.app.presentation.common.DeviceDisplayUtils
import com.primeott.app.presentation.common.KeyboardInsetsHelper
import com.primeott.app.presentation.common.LocaleHelper
import com.primeott.app.presentation.detail.ContentDetailActivity
import com.primeott.app.presentation.friends.FriendsManager
import com.primeott.app.presentation.player.PlayerActivity
import com.primeott.app.data.repository.PrimeVodExtractor
import com.primeott.app.presentation.watch.WatchRoomActivity
import com.primeott.app.presentation.watch.WatchRoomUtils
import kotlinx.coroutines.launch

class ReyzoAiActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INITIAL_PROMPT = "extra_ai_initial_prompt"
        const val EXTRA_INITIAL_MODE = "extra_ai_initial_mode"

        fun createIntent(context: Context, initialPrompt: String = "", mode: String = "chat"): Intent {
            return Intent(context, ReyzoAiActivity::class.java).apply {
                if (initialPrompt.isNotBlank()) putExtra(EXTRA_INITIAL_PROMPT, initialPrompt)
                if (mode.isNotBlank()) putExtra(EXTRA_INITIAL_MODE, mode)
            }
        }
    }

    private data class ChatEntry(
        val id: Long = System.nanoTime(),
        val isUser: Boolean,
        val isLoading: Boolean = false,
        val text: String = "",
        val recommendations: List<AiRecommendation> = emptyList(),
        val liveChannels: List<AiLiveChannel> = emptyList()
    )

    private val entries = mutableListOf<ChatEntry>()
    private val historyTurns = mutableListOf<AiChatTurn>()
    private var isSending = false
    private var currentMode = "chat"

    private lateinit var rvChat: RecyclerView
    private lateinit var chatAdapter: AiChatAdapter
    private lateinit var etPrompt: EditText
    private lateinit var btnSend: TextView
    private lateinit var tvQuotaPill: TextView
    private var fontBold: Typeface? = null
    private var fontReg: Typeface? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.applyLocale(newBase))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Float): Float = v * resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.parseColor("#000000")

        fontBold = runCatching { ResourcesCompat.getFont(this, R.font.product_sans_bold) }.getOrNull()
        fontReg = runCatching { ResourcesCompat.getFont(this, R.font.product_sans_egular) }.getOrNull()

        val layoutDir = LocaleHelper.layoutDirection(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = layoutDir
            setBackgroundResource(R.drawable.wt_bg_screen)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // ---- 1. TOP HEADER ----
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        ViewCompat.setOnApplyWindowInsetsListener(header) { v, insets ->
            val sysTop = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.setPadding(dp(14), sysTop + dp(10), dp(14), dp(10))
            insets
        }

        val btnBack = TextView(this).apply {
            text = if (layoutDir == View.LAYOUT_DIRECTION_RTL) "→" else "←"
            setTextColor(Color.WHITE)
            textSize = 20f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(10) }
            DeviceDisplayUtils.attachTvFocusEffect(this, 1.06f, 20f, true)
            setOnClickListener { finish() }
        }
        header.addView(btnBack)

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.ai_title)
            setTextColor(Color.WHITE)
            textSize = 18.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.ai_subtitle)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            typeface = fontReg ?: Typeface.DEFAULT
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        header.addView(titleCol)

        tvQuotaPill = TextView(this).apply {
            text = getString(R.string.ai_quota_left, SessionManager.AI_DAILY_LIMIT, SessionManager.AI_DAILY_LIMIT)
            setTextColor(Color.parseColor("#F5D0FE"))
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2A9333EA"))
                cornerRadius = dpF(999f)
                setStroke(dp(1), Color.parseColor("#66C084FC"))
            }
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
        }
        header.addView(tvQuotaPill)

        val btnReset = TextView(this).apply {
            text = "↻"
            contentDescription = getString(R.string.ai_new_chat)
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            DeviceDisplayUtils.attachTvFocusEffect(this, 1.06f, 19f, true)
            setOnClickListener { resetConversation() }
        }
        header.addView(btnReset)
        root.addView(header)

        // ---- 2. MOOD QUICK-CHIPS STRIP ----
        val chipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val chipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(2), dp(14), dp(10))
        }

        val quickMoods = listOf(
            Triple(R.string.ai_mood_twist, R.string.ai_mood_twist_prompt, "mood"),
            Triple(R.string.ai_mood_party, R.string.ai_mood_party_prompt, "party"),
            Triple(R.string.ai_mood_comedy, R.string.ai_mood_comedy_prompt, "mood"),
            Triple(R.string.ai_mood_horror, R.string.ai_mood_horror_prompt, "mood"),
            Triple(R.string.ai_mood_gems, R.string.ai_mood_gems_prompt, "mood"),
            Triple(R.string.ai_mood_describe, 0, "describe"),
            Triple(R.string.ai_mood_live, R.string.ai_mood_live_prompt, "chat")
        )

        quickMoods.forEach { (labelRes, promptRes, mode) ->
            val chip = TextView(this).apply {
                text = getString(labelRes)
                setTextColor(Color.parseColor("#F1F5F9"))
                textSize = 12.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#18FFFFFF"))
                    cornerRadius = dpF(999f)
                    setStroke(dp(1), Color.parseColor("#33FFFFFF"))
                }
                setPadding(dp(14), dp(8), dp(14), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                DeviceDisplayUtils.attachTvFocusEffect(this, 1.05f, 20f, true)
                setOnClickListener {
                    if (mode == "describe") {
                        currentMode = "describe"
                        etPrompt.hint = getString(R.string.ai_describe_hint)
                        etPrompt.requestFocus()
                        Toast.makeText(this@ReyzoAiActivity, getString(R.string.ai_describe_hint), Toast.LENGTH_SHORT).show()
                    } else {
                        val promptText = getString(promptRes)
                        sendUserPrompt(promptText, mode)
                    }
                }
            }
            chipsRow.addView(chip)
        }
        chipsScroll.addView(chipsRow)
        root.addView(chipsScroll)

        // ---- 3. CHAT STREAM ----
        rvChat = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ReyzoAiActivity).apply { stackFromEnd = false }
            clipToPadding = false
            setPadding(dp(14), dp(6), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        chatAdapter = AiChatAdapter()
        rvChat.adapter = chatAdapter
        root.addView(rvChat)

        // ---- 4. KEYBOARD-SAFE COMPOSER BAR ----
        val composerWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#F208080C"))
            setPadding(dp(12), dp(10), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        KeyboardInsetsHelper.attachRobustImeObserver(
            observeView = root,
            paddingTarget = composerWrap,
            applySafeBottomPadding = true
        )

        etPrompt = EditText(this).apply {
            hint = getString(R.string.ai_input_hint)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#8899AA"))
            textSize = 14f
            typeface = fontReg ?: Typeface.DEFAULT
            maxLines = 3
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setBackgroundResource(R.drawable.wt_bg_pill_input)
            setPadding(dp(16), dp(11), dp(16), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitFromInput()
                    true
                } else false
            }
        }
        composerWrap.addView(etPrompt)

        btnSend = TextView(this).apply {
            text = "✦"
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_ai_pill_glow)
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            DeviceDisplayUtils.attachTvFocusEffect(this, 1.07f, 23f, true)
            setOnClickListener { submitFromInput() }
        }
        composerWrap.addView(btnSend)
        root.addView(composerWrap)

        setContentView(root)

        // Initial welcome + quota check
        resetConversation()
        refreshQuota()

        val initialPrompt = intent.getStringExtra(EXTRA_INITIAL_PROMPT)?.trim().orEmpty()
        val initialMode = intent.getStringExtra(EXTRA_INITIAL_MODE)?.trim().orEmpty().ifBlank { "chat" }
        if (initialPrompt.isNotEmpty()) {
            sendUserPrompt(initialPrompt, initialMode)
        }
    }

    private fun refreshQuota() {
        lifecycleScope.launch {
            val q = ReyzoAiRepository.fetchQuota(this@ReyzoAiActivity)
            updateQuotaPill(q)
        }
    }

    private fun updateQuotaPill(q: AiQuota?) {
        if (q == null) return
        tvQuotaPill.text = getString(R.string.ai_quota_left, q.remaining, q.limit)
    }

    private fun resetConversation() {
        entries.clear()
        historyTurns.clear()
        currentMode = "chat"
        etPrompt.hint = getString(R.string.ai_input_hint)
        entries.add(ChatEntry(isUser = false, text = getString(R.string.ai_welcome_msg)))
        chatAdapter.notifyDataSetChanged()
    }

    private fun submitFromInput() {
        val text = etPrompt.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() || isSending) return
        etPrompt.setText("")
        sendUserPrompt(text, currentMode)
        currentMode = "chat"
    }

    private fun sendUserPrompt(prompt: String, mode: String) {
        if (isSending) return
        if (!SessionManager.AI_ENABLED) {
            Toast.makeText(this, getString(R.string.ai_disabled_msg), Toast.LENGTH_LONG).show()
            return
        }
        isSending = true
        btnSend.alpha = 0.55f

        entries.add(ChatEntry(isUser = true, text = prompt))
        val loadingEntry = ChatEntry(isUser = false, isLoading = true, text = getString(R.string.ai_thinking))
        entries.add(loadingEntry)
        chatAdapter.notifyDataSetChanged()
        rvChat.scrollToPosition(entries.size - 1)

        lifecycleScope.launch {
            val res = ReyzoAiRepository.sendChat(
                context = this@ReyzoAiActivity,
                mode = mode,
                message = prompt,
                history = historyTurns.toList()
            )
            val loadIdx = entries.indexOfFirst { it.id == loadingEntry.id }
            if (loadIdx >= 0) entries.removeAt(loadIdx)

            updateQuotaPill(res.quota)
            if (res.success) {
                historyTurns.add(AiChatTurn("user", prompt))
                if (res.reply.isNotBlank()) historyTurns.add(AiChatTurn("assistant", res.reply))
                entries.add(
                    ChatEntry(
                        isUser = false,
                        text = res.reply,
                        recommendations = res.recommendations,
                        liveChannels = res.liveChannels
                    )
                )
            } else {
                val errText = res.errorMessage.ifBlank { getString(R.string.ai_error_generic) }
                entries.add(ChatEntry(isUser = false, text = errText))
            }

            isSending = false
            btnSend.alpha = 1f
            chatAdapter.notifyDataSetChanged()
            rvChat.scrollToPosition(entries.size - 1)
        }
    }

    private fun openRecommendationDetails(rec: AiRecommendation) {
        val vod = rec.toVodItem()
        PrimeVodExtractor.prefetchForVod(vod)
        startActivity(Intent(this, ContentDetailActivity::class.java).apply {
            putExtra(ContentDetailActivity.EXTRA_VOD, vod)
        })
    }

    private fun launchWatchTogetherForRecommendation(rec: AiRecommendation) {
        if (WatchRoomUtils.isGuestUser(this)) {
            startActivity(Intent(this, WatchRoomActivity::class.java))
            return
        }
        val vod = rec.toVodItem()
        PrimeVodExtractor.prefetchForVod(vod)
        val displayName = FriendsManager.getCurrentDisplayName(this).ifBlank { SessionManager.getUserName(this) }
        val userHandle = FriendsManager.getCurrentUserKey(this)
        val userRoomName = getString(R.string.wt_default_room_name, displayName)

        lifecycleScope.launch {
            val (ok, codeOrErr) = OttRepository.createWatchRoom(
                deviceId = SessionManager.getDeviceId(this@ReyzoAiActivity),
                userName = displayName,
                roomName = userRoomName,
                roomIcon = "🎬",
                isPrivate = false,
                password = "",
                allowGuestsControl = true,
                contentType = "VOD",
                streamId = vod.id,
                contentTitle = vod.title,
                contentPoster = vod.posterUrl,
                streamUrl = "",
                userHandle = userHandle
            )
            startActivity(Intent(this@ReyzoAiActivity, WatchRoomActivity::class.java).apply {
                putExtra(WatchRoomActivity.EXTRA_ROOM_CODE, if (ok) codeOrErr else "")
                putExtra(WatchRoomActivity.EXTRA_ROOM_NAME, userRoomName)
                putExtra(WatchRoomActivity.EXTRA_STREAM_URL, "")
                putExtra(WatchRoomActivity.EXTRA_STREAM_TITLE, vod.title)
                putExtra(WatchRoomActivity.EXTRA_IS_HOST, true)
                putExtra("direct_movie_launch", true)
                putExtra("stream_id", vod.id)
            })
        }
    }

    private fun openLiveChannel(ch: AiLiveChannel) {
        startActivity(Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_CHANNEL, ch.toChannel())
        })
    }

    private inner class AiChatAdapter : RecyclerView.Adapter<AiChatAdapter.VH>() {

        inner class VH(val container: LinearLayout) : RecyclerView.ViewHolder(container)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val box = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            }
            return VH(box)
        }

        override fun getItemCount(): Int = entries.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = entries[position]
            val box = holder.container
            box.removeAllViews()

            if (item.isUser) {
                box.gravity = Gravity.END
                val bubble = TextView(this@ReyzoAiActivity).apply {
                    text = item.text
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    typeface = fontReg ?: Typeface.DEFAULT
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(Color.parseColor("#E50914"), Color.parseColor("#B91C1C"))
                    ).apply { cornerRadius = dpF(16f) }
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    maxWidth = (resources.displayMetrics.widthPixels * 0.80).toInt()
                }
                box.addView(bubble)
                return
            }

            box.gravity = Gravity.START
            if (item.isLoading) {
                val loadRow = LinearLayout(this@ReyzoAiActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_ai_card_oled)
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                }
                loadRow.addView(ProgressBar(this@ReyzoAiActivity).apply {
                    isIndeterminate = true
                    indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#E50914"))
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10) }
                })
                loadRow.addView(TextView(this@ReyzoAiActivity).apply {
                    text = item.text
                    setTextColor(Color.parseColor("#E2E8F0"))
                    textSize = 13f
                    typeface = fontReg ?: Typeface.DEFAULT
                })
                box.addView(loadRow)
                return
            }

            if (item.text.isNotBlank()) {
                val bubble = TextView(this@ReyzoAiActivity).apply {
                    text = item.text
                    setTextColor(Color.parseColor("#F8FAFC"))
                    textSize = 14f
                    typeface = fontReg ?: Typeface.DEFAULT
                    setLineSpacing(dpF(3f), 1f)
                    setBackgroundResource(R.drawable.bg_ai_card_oled)
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = if (item.recommendations.isNotEmpty() || item.liveChannels.isNotEmpty()) dp(10) else 0 }
                }
                box.addView(bubble)
            }

            // Real TMDB Movie/Series Cards with Watch Now + Watch Together buttons
            item.recommendations.forEach { rec ->
                box.addView(buildMovieCardView(rec))
            }

            // Real Live Channel Cards
            item.liveChannels.forEach { ch ->
                box.addView(buildLiveChannelCardView(ch))
            }
        }

        private fun buildMovieCardView(rec: AiRecommendation): View {
            val card = LinearLayout(this@ReyzoAiActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundResource(R.drawable.bg_ai_card_oled)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }

            val ivPoster = ImageView(this@ReyzoAiActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#181A24"))
                layoutParams = LinearLayout.LayoutParams(dp(86), dp(126)).apply { marginEnd = dp(12) }
            }
            if (rec.posterUrl.isNotBlank()) {
                Glide.with(this@ReyzoAiActivity)
                    .load(rec.posterUrl)
                    .transform(CenterCrop(), RoundedCorners(dp(10)))
                    .into(ivPoster)
            }
            card.addView(ivPoster)

            val infoCol = LinearLayout(this@ReyzoAiActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            val topLine = LinearLayout(this@ReyzoAiActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topLine.addView(TextView(this@ReyzoAiActivity).apply {
                text = rec.title
                setTextColor(Color.WHITE)
                textSize = 15f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (rec.rating > 0.0) {
                topLine.addView(TextView(this@ReyzoAiActivity).apply {
                    text = "★ ${String.format(java.util.Locale.US, "%.1f", rec.rating)}"
                    setTextColor(Color.parseColor("#FBBF24"))
                    textSize = 12f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    setPadding(dp(6), 0, 0, 0)
                })
            }
            infoCol.addView(topLine)

            val metaParts = listOfNotNull(
                rec.year.takeIf { it.isNotBlank() },
                if (rec.mediaType == "tv") getString(R.string.lib_series) else getString(R.string.lib_movies)
            ).joinToString(" • ")
            if (metaParts.isNotBlank()) {
                infoCol.addView(TextView(this@ReyzoAiActivity).apply {
                    text = metaParts
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 11.5f
                    typeface = fontReg ?: Typeface.DEFAULT
                    setPadding(0, dp(2), 0, dp(4))
                })
            }

            val reasonText = rec.reason.ifBlank { rec.overview }
            if (reasonText.isNotBlank()) {
                infoCol.addView(TextView(this@ReyzoAiActivity).apply {
                    text = reasonText
                    setTextColor(Color.parseColor("#CBD5E1"))
                    textSize = 12.5f
                    typeface = fontReg ?: Typeface.DEFAULT
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, 0, 0, dp(10))
                })
            }

            val btnRow = LinearLayout(this@ReyzoAiActivity).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val btnWatch = TextView(this@ReyzoAiActivity).apply {
                text = getString(R.string.ai_btn_watch_now)
                setTextColor(Color.WHITE)
                textSize = 12f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                setPadding(dp(10), dp(7), dp(10), dp(7))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                DeviceDisplayUtils.attachTvFocusEffect(this, 1.05f, 10f, true)
                setOnClickListener { openRecommendationDetails(rec) }
            }
            val btnParty = TextView(this@ReyzoAiActivity).apply {
                text = getString(R.string.ai_btn_watch_together)
                setTextColor(Color.parseColor("#F8FAFC"))
                textSize = 12f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_party_pill_glass)
                setPadding(dp(10), dp(7), dp(10), dp(7))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                DeviceDisplayUtils.attachTvFocusEffect(this, 1.05f, 10f, true)
                setOnClickListener { launchWatchTogetherForRecommendation(rec) }
            }
            btnRow.addView(btnWatch)
            btnRow.addView(btnParty)
            infoCol.addView(btnRow)

            card.addView(infoCol)
            return card
        }

        private fun buildLiveChannelCardView(ch: AiLiveChannel): View {
            val card = LinearLayout(this@ReyzoAiActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.wt_bg_live_quick_card)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }

            val ivLogo = ImageView(this@ReyzoAiActivity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundResource(R.drawable.live_bg_logo_frame)
                setPadding(dp(4), dp(4), dp(4), dp(4))
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(10) }
            }
            if (ch.logoUrl.isNotBlank()) {
                Glide.with(this@ReyzoAiActivity)
                    .load(ch.logoUrl)
                    .placeholder(R.drawable.ic_live_channel_default)
                    .error(R.drawable.ic_live_channel_default)
                    .into(ivLogo)
            } else {
                ivLogo.setImageResource(R.drawable.ic_live_channel_default)
            }
            card.addView(ivLogo)

            val info = LinearLayout(this@ReyzoAiActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            info.addView(TextView(this@ReyzoAiActivity).apply {
                text = ch.name
                setTextColor(Color.WHITE)
                textSize = 14f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (ch.categoryName.isNotBlank()) {
                info.addView(TextView(this@ReyzoAiActivity).apply {
                    text = "● LIVE • ${ch.categoryName}"
                    setTextColor(Color.parseColor("#34D399"))
                    textSize = 11.5f
                    typeface = fontReg ?: Typeface.DEFAULT
                    maxLines = 1
                })
            }
            card.addView(info)

            val btnPlayLive = TextView(this@ReyzoAiActivity).apply {
                text = getString(R.string.ai_btn_watch_live)
                setTextColor(Color.WHITE)
                textSize = 12f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                DeviceDisplayUtils.attachTvFocusEffect(this, 1.06f, 10f, true)
                setOnClickListener { openLiveChannel(ch) }
            }
            card.addView(btnPlayLive)
            return card
        }
    }
}
