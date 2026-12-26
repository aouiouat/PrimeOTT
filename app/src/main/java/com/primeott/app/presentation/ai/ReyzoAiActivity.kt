package com.primeott.app.presentation.ai

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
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
import com.primeott.app.data.repository.PrimeVodExtractor
import com.primeott.app.data.repository.ReyzoAiRepository
import com.primeott.app.presentation.common.DeviceDisplayUtils
import com.primeott.app.presentation.common.LocaleHelper
import com.primeott.app.presentation.detail.ContentDetailActivity
import com.primeott.app.presentation.friends.FriendsManager
import com.primeott.app.presentation.player.PlayerActivity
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
    private val animatedEntryIds = HashSet<Long>()
    private var isSending = false
    private var currentMode = "chat"

    private val micPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startUniversalVoiceInput()
        } else {
            Toast.makeText(this, getString(R.string.ai_voice_perm_needed), Toast.LENGTH_LONG).show()
        }
    }

    private lateinit var rvChat: RecyclerView
    private lateinit var chatAdapter: AiChatAdapter
    private lateinit var welcomeScroll: ScrollView
    private lateinit var etPrompt: EditText
    private lateinit var btnSend: TextView
    private lateinit var btnVoiceMic: ImageView
    private lateinit var tvQuotaPill: TextView
    private lateinit var tvModeBadge: TextView
    private lateinit var voiceListeningBar: LinearLayout
    private lateinit var tvVoiceStatus: TextView
    private lateinit var btnVoiceSend: TextView
    private val voiceWaveBars = mutableListOf<View>()
    private var voiceCapture: UniversalVoiceCapture? = null
    private var isTranscribingVoice = false
    private var orbPulseAnimator: ObjectAnimator? = null
    private var globalLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var rootViewRef: View? = null
    private var fontBold: Typeface? = null
    private var fontReg: Typeface? = null

    private fun ensureVoiceCapture(): UniversalVoiceCapture {
        voiceCapture?.let { return it }
        return UniversalVoiceCapture(
            context = this,
            onStateChanged = { listening, _ ->
                updateVoiceBarUi(listening = listening, transcribing = isTranscribingVoice)
            },
            onRmsLevel = { level ->
                updateVoiceWaveLevel(level)
            },
            onPartialText = { partial ->
                if (partial.isNotBlank()) {
                    tvVoiceStatus.text = partial
                }
            },
            onFinalText = { spoken ->
                deliverSpokenTextToAi(spoken)
            },
            onRecordedWavReady = { wavBytes ->
                isTranscribingVoice = true
                updateVoiceBarUi(listening = false, transcribing = true)
                lifecycleScope.launch {
                    val (ok, textOrErr) = ReyzoAiRepository.transcribeVoiceWav(this@ReyzoAiActivity, wavBytes)
                    isTranscribingVoice = false
                    updateVoiceBarUi(listening = false, transcribing = false)
                    if (ok && textOrErr.isNotBlank()) {
                        deliverSpokenTextToAi(textOrErr)
                    } else if (textOrErr.isNotBlank()) {
                        Toast.makeText(this@ReyzoAiActivity, textOrErr, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onError = { errCode ->
                updateVoiceBarUi(listening = false, transcribing = false)
                if (errCode == "mic_unavailable") {
                    Toast.makeText(this, getString(R.string.ai_voice_unavailable), Toast.LENGTH_SHORT).show()
                }
            }
        ).also { voiceCapture = it }
    }

    private fun deliverSpokenTextToAi(spoken: String) {
        val clean = spoken.trim()
        if (clean.isEmpty()) return
        val activeMode = currentMode
        currentMode = "chat"
        etPrompt.hint = getString(R.string.ai_input_hint)
        tvModeBadge.visibility = View.GONE
        sendUserPrompt(clean, activeMode)
    }

    private fun updateVoiceBarUi(listening: Boolean, transcribing: Boolean) {
        if (!::voiceListeningBar.isInitialized || !::btnVoiceMic.isInitialized) return
        val showBar = listening || transcribing
        voiceListeningBar.visibility = if (showBar) View.VISIBLE else View.GONE
        btnVoiceSend.visibility = if (listening) View.VISIBLE else View.GONE
        if (listening) {
            tvVoiceStatus.text = getString(R.string.ai_voice_listening)
            btnVoiceMic.setBackgroundResource(R.drawable.wt_bg_circle_crimson)
            btnVoiceMic.setColorFilter(Color.WHITE)
        } else if (transcribing) {
            tvVoiceStatus.text = getString(R.string.ai_voice_transcribing)
            btnVoiceMic.setBackgroundResource(R.drawable.wt_bg_circle_glass)
            btnVoiceMic.setColorFilter(Color.parseColor("#C084FC"))
        } else {
            btnVoiceMic.setBackgroundResource(R.drawable.wt_bg_circle_glass)
            btnVoiceMic.setColorFilter(Color.parseColor("#CBD5E1"))
        }
    }

    private fun updateVoiceWaveLevel(norm01: Float) {
        val multipliers = floatArrayOf(0.55f, 0.85f, 1.0f, 0.78f, 0.50f)
        voiceWaveBars.forEachIndexed { idx, bar ->
            val factor = multipliers.getOrElse(idx) { 0.7f }
            val targetH = dp((6 + (16f * norm01 * factor)).toInt().coerceIn(5, 22))
            val lp = bar.layoutParams
            if (lp != null && lp.height != targetH) {
                lp.height = targetH
                bar.layoutParams = lp
            }
        }
    }

    private fun launchVoicePrompt() {
        if (isSending || isTranscribingVoice) return
        val cap = ensureVoiceCapture()
        if (cap.isActive()) {
            cap.finishAndSend()
            return
        }
        val hasPerm = androidx.core.content.ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            micPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
            return
        }
        startUniversalVoiceInput()
    }

    private fun startUniversalVoiceInput() {
        ensureVoiceCapture().start(SessionManager.getLanguage(this))
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.applyLocale(newBase))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Float): Float = v * resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.parseColor("#08080D")

        fontBold = runCatching { ResourcesCompat.getFont(this, R.font.product_sans_bold) }.getOrNull()
        fontReg = runCatching { ResourcesCompat.getFont(this, R.font.product_sans_egular) }.getOrNull()

        val layoutDir = LocaleHelper.layoutDirection(this)
        val screenWidthDp = resources.configuration.screenWidthDp
        val isCompactPhone = screenWidthDp < 360
        val isWideScreen = screenWidthDp >= 680

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = layoutDir
            setBackgroundResource(R.drawable.wt_bg_screen)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rootViewRef = root

        // ---- 1. CLEAN SINGLE-LINE TOP HEADER ----
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val btnBack = TextView(this).apply {
            text = if (layoutDir == View.LAYOUT_DIRECTION_RTL) "→" else "←"
            setTextColor(Color.WHITE)
            textSize = 19f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(10) }
            DeviceDisplayUtils.attachTvFocusEffect(this, 1.06f, 19f, true)
            setOnClickListener { finish() }
        }
        header.addView(btnBack)

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        brandRow.addView(TextView(this).apply {
            text = getString(R.string.ai_title)
            setTextColor(Color.WHITE)
            textSize = if (isCompactPhone) 16.5f else 18f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        // Subtle live emerald dot
        brandRow.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#34D399"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginStart = dp(7) }
        })
        header.addView(brandRow)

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

        // Subtle gradient divider below header
        root.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.parseColor("#44A855F7"),
                    Color.parseColor("#44E50914"),
                    Color.TRANSPARENT
                )
            )
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        })

        // ---- 2. QUICK MOOD CHIPS STRIP ----
        val chipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val chipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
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
                textSize = if (isCompactPhone) 11.5f else 12.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    setColor(if (mode == "describe") Color.parseColor("#2A9333EA") else Color.parseColor("#18FFFFFF"))
                    cornerRadius = dpF(999f)
                    setStroke(dp(1), if (mode == "describe") Color.parseColor("#77C084FC") else Color.parseColor("#2EFFFFFF"))
                }
                setPadding(dp(13), dp(7), dp(13), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                DeviceDisplayUtils.attachTvFocusEffect(this, 1.05f, 20f, true)
                setOnClickListener {
                    if (mode == "describe") {
                        activateDescribeMode()
                    } else {
                        sendUserPrompt(getString(promptRes), mode)
                    }
                }
            }
            chipsRow.addView(chip)
        }
        chipsScroll.addView(chipsRow)
        root.addView(chipsScroll)

        // ---- 3. MAIN CONTENT AREA (CENTERED ON TABLET/TV, FULL WIDTH ON PHONE) ----
        val bodyContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                if (isWideScreen) dp(660) else ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }

        // 3A. Stunning Animated Welcome Bento Hero (shown when chat is fresh)
        welcomeScroll = buildWelcomeHero(isCompactPhone)
        bodyContainer.addView(welcomeScroll)

        // 3B. Live Chat RecyclerView (shown as soon as conversation starts)
        rvChat = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ReyzoAiActivity).apply { stackFromEnd = false }
            clipToPadding = false
            setPadding(dp(14), dp(8), dp(14), dp(16))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        chatAdapter = AiChatAdapter()
        rvChat.adapter = chatAdapter
        bodyContainer.addView(rvChat)
        root.addView(bodyContainer)

        // ---- 4. RESPONSIVE NAVIGATION-BAR & IME-SAFE COMPOSER DOCK ----
        val composerOuter = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F508080D"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        // Top glowing hairline above composer
        composerOuter.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.parseColor("#18FFFFFF"),
                    Color.parseColor("#55A855F7"),
                    Color.parseColor("#55E50914"),
                    Color.parseColor("#18FFFFFF")
                )
            )
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        })

        // Active mode badge (shown only when Describe-to-Find mode is active)
        tvModeBadge = TextView(this).apply {
            text = "${getString(R.string.ai_mood_describe)}  ✕"
            setTextColor(Color.parseColor("#E9D5FF"))
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#339333EA"))
                cornerRadius = dpF(999f)
                setStroke(dp(1), Color.parseColor("#66C084FC"))
            }
            setPadding(dp(12), dp(4), dp(12), dp(4))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                marginStart = dp(14)
                marginEnd = dp(14)
            }
            setOnClickListener {
                currentMode = "chat"
                etPrompt.hint = getString(R.string.ai_input_hint)
                visibility = View.GONE
            }
        }
        composerOuter.addView(tvModeBadge)

        // Live OLED Equalizer Voice Bar (visible while listening or transcribing)
        voiceListeningBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E614101D"))
                cornerRadius = dpF(16f)
                setStroke(dp(1), Color.parseColor("#66E50914"))
            }
            setPadding(dp(12), dp(8), dp(10), dp(8))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                if (isWideScreen) dp(640) else ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
                marginStart = dp(12)
                marginEnd = dp(12)
            }
        }
        val waveRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(24)).apply {
                marginEnd = dp(10)
            }
        }
        voiceWaveBars.clear()
        val barColors = intArrayOf(
            Color.parseColor("#A855F7"),
            Color.parseColor("#D946EF"),
            Color.parseColor("#FF4D57"),
            Color.parseColor("#D946EF"),
            Color.parseColor("#A855F7")
        )
        barColors.forEach { col ->
            val b = View(this).apply {
                background = GradientDrawable().apply {
                    setColor(col)
                    cornerRadius = dpF(99f)
                }
                layoutParams = LinearLayout.LayoutParams(dp(3), dp(10)).apply {
                    marginEnd = dp(3)
                }
            }
            voiceWaveBars.add(b)
            waveRow.addView(b)
        }
        voiceListeningBar.addView(waveRow)

        tvVoiceStatus = TextView(this).apply {
            text = getString(R.string.ai_voice_listening)
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        voiceListeningBar.addView(tvVoiceStatus)

        btnVoiceSend = TextView(this).apply {
            text = getString(R.string.ai_voice_tap_stop)
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            setPadding(dp(11), dp(5), dp(11), dp(5))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { voiceCapture?.finishAndSend() }
        }
        voiceListeningBar.addView(btnVoiceSend)

        voiceListeningBar.addView(TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_circle_glass)
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            setOnClickListener { voiceCapture?.stopAndCancel() }
        })
        composerOuter.addView(voiceListeningBar)

        val composerInner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#181A24"))
                cornerRadius = dpF(26f)
                setStroke(dp(1), Color.parseColor("#44A855F7"))
            }
            setPadding(dp(14), dp(5), dp(6), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                if (isWideScreen) dp(640) else ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
                marginStart = dp(12)
                marginEnd = dp(12)
            }
        }

        etPrompt = EditText(this).apply {
            hint = getString(R.string.ai_input_hint)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#94A3B8"))
            textSize = if (isCompactPhone) 13.5f else 14.5f
            typeface = fontReg ?: Typeface.DEFAULT
            maxLines = 4
            minHeight = dp(40)
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEND
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setPadding(dp(4), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitFromInput()
                    true
                } else false
            }
        }
        composerInner.addView(etPrompt)

        btnVoiceMic = ImageView(this).apply {
            setImageResource(R.drawable.ic_wt_mic_on)
            setColorFilter(Color.parseColor("#CBD5E1"))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9), dp(9), dp(9), dp(9))
            setBackgroundResource(R.drawable.wt_bg_circle_glass)
            contentDescription = getString(R.string.ai_voice_hint)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(6) }
            DeviceDisplayUtils.attachTvFocusEffect(this, 1.07f, 19f, true)
            setOnClickListener { launchVoicePrompt() }
        }
        composerInner.addView(btnVoiceMic)

        btnSend = TextView(this).apply {
            text = "✦"
            setTextColor(Color.WHITE)
            textSize = 19f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_ai_pill_glow)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            DeviceDisplayUtils.attachTvFocusEffect(this, 1.07f, 21f, true)
            setOnClickListener { submitFromInput() }
        }
        composerInner.addView(btnSend)
        composerOuter.addView(composerInner)
        root.addView(composerOuter)

        // ---- BULLETPROOF SYSTEM BARS + 3-BUTTON NAV + GESTURE NAV + IME INSETS ----
        var lastNavBottom = 0
        var lastLeftInset = 0
        var lastRightInset = 0
        var lastImeInset = 0

        fun applyComposerInsets(bottomPx: Int) {
            val safeBottom = maxOf(bottomPx, lastNavBottom) + dp(10)
            composerOuter.setPadding(lastLeftInset, 0, lastRightInset, safeBottom)
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sysBars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            lastNavBottom = sysBars.bottom
            lastLeftInset = sysBars.left
            lastRightInset = sysBars.right
            lastImeInset = ime.bottom

            header.setPadding(
                dp(14) + sysBars.left,
                sysBars.top + dp(10),
                dp(14) + sysBars.right,
                dp(10)
            )
            applyComposerInsets(ime.bottom)
            if (ime.bottom > 0 && entries.isNotEmpty()) {
                rvChat.post { rvChat.scrollToPosition(entries.size - 1) }
            }
            insets
        }

        // OEM fallback (Android 9/10 / MIUI / ColorOS where WindowInsetsCompat.Type.ime() can report 0)
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (lastImeInset > 0) return@OnGlobalLayoutListener
            val visibleRect = Rect()
            root.getWindowVisibleDisplayFrame(visibleRect)
            val totalHeight = root.rootView.height
            val coveredBottom = (totalHeight - visibleRect.bottom).coerceAtLeast(0)
            val threshold = (totalHeight * 0.15f).toInt()
            if (coveredBottom > threshold) {
                applyComposerInsets(coveredBottom)
            } else {
                applyComposerInsets(lastNavBottom)
            }
        }
        globalLayoutListener = listener
        root.viewTreeObserver.addOnGlobalLayoutListener(listener)

        setContentView(root)
        ViewCompat.requestApplyInsets(root)

        val contentHost = findViewById<ViewGroup>(android.R.id.content)
        if (contentHost != null) {
            aiMaintenanceOverlay = com.primeott.app.presentation.common.SectionMaintenanceOverlay(
                context = this,
                sectionKey = SessionManager.SECTION_AI_ASSISTANT,
                bottomClearanceDp = 24,
                showBackButton = true,
                onBackClicked = { finish() }
            ).also { it.attachTo(contentHost) }
        }

        // Initial welcome + quota check
        resetConversation()
        refreshQuota()

        val initialPrompt = intent.getStringExtra(EXTRA_INITIAL_PROMPT)?.trim().orEmpty()
        val initialMode = intent.getStringExtra(EXTRA_INITIAL_MODE)?.trim().orEmpty().ifBlank { "chat" }
        if (initialPrompt.isNotEmpty() && !SessionManager.isSectionInMaintenance(SessionManager.SECTION_AI_ASSISTANT)) {
            sendUserPrompt(initialPrompt, initialMode)
        }
    }

    private var aiMaintenanceOverlay: com.primeott.app.presentation.common.SectionMaintenanceOverlay? = null

    override fun onResume() {
        super.onResume()
        aiMaintenanceOverlay?.refresh()
    }

    override fun onDestroy() {
        aiMaintenanceOverlay?.detach()
        aiMaintenanceOverlay = null
        voiceCapture?.release()
        voiceCapture = null
        orbPulseAnimator?.cancel()
        globalLayoutListener?.let { l ->
            rootViewRef?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(l)
        }
        super.onDestroy()
    }

    private fun buildWelcomeHero(isCompactPhone: Boolean): ScrollView {
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(if (isCompactPhone) 12 else 22), dp(16), dp(16))
        }

        // Breathing glowing orb with ✦
        val orbWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(if (isCompactPhone) 72 else 86), dp(if (isCompactPhone) 72 else 86)).apply {
                bottomMargin = dp(14)
            }
        }
        val glowRing = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#669333EA"), Color.parseColor("#66E50914"))
            ).apply { shape = GradientDrawable.OVAL }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        val innerOrb = TextView(this).apply {
            text = "✦"
            setTextColor(Color.WHITE)
            textSize = if (isCompactPhone) 28f else 32f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#7C3AED"), Color.parseColor("#E50914"))
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(1), Color.parseColor("#99FFFFFF"))
            }
            layoutParams = FrameLayout.LayoutParams(
                dp(if (isCompactPhone) 56 else 66),
                dp(if (isCompactPhone) 56 else 66),
                Gravity.CENTER
            )
        }
        orbWrap.addView(glowRing)
        orbWrap.addView(innerOrb)
        col.addView(orbWrap)

        orbPulseAnimator = ObjectAnimator.ofPropertyValuesHolder(
            glowRing,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.92f, 1.15f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.92f, 1.15f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 0.45f, 0.95f)
        ).apply {
            duration = 2000L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }

        col.addView(TextView(this).apply {
            text = getString(R.string.ai_subtitle)
            setTextColor(Color.WHITE)
            textSize = if (isCompactPhone) 17f else 20f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        })

        col.addView(TextView(this).apply {
            text = getString(R.string.ai_welcome_msg)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = if (isCompactPhone) 12.5f else 13.5f
            typeface = fontReg ?: Typeface.DEFAULT
            gravity = Gravity.CENTER
            setLineSpacing(dpF(3f), 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(18)
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        })

        // 2x2 Luxury Bento Starter Cards
        data class BentoCard(val emoji: String, val titleRes: Int, val promptRes: Int, val mode: String, val accentHex: String)
        val cards = listOf(
            BentoCard("🤯", R.string.ai_mood_twist, R.string.ai_mood_twist_prompt, "mood", "#9333EA"),
            BentoCard("🔥", R.string.ai_mood_party, R.string.ai_mood_party_prompt, "party", "#E50914"),
            BentoCard("🔎", R.string.ai_mood_describe, 0, "describe", "#3B82F6"),
            BentoCard("📺", R.string.ai_mood_live, R.string.ai_mood_live_prompt, "chat", "#10B981")
        )

        fun buildBentoRow(left: BentoCard, right: BentoCard): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            listOf(left, right).forEachIndexed { idx, item ->
                val accent = Color.parseColor(item.accentHex)
                val accentAlpha = Color.argb(42, Color.red(accent), Color.green(accent), Color.blue(accent))
                val strokeAlpha = Color.argb(110, Color.red(accent), Color.green(accent), Color.blue(accent))

                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(accentAlpha, Color.parseColor("#E610121C"))
                    ).apply {
                        cornerRadius = dpF(16f)
                        setStroke(dp(1), strokeAlpha)
                    }
                    setPadding(dp(13), dp(13), dp(13), dp(13))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (idx == 0) marginEnd = dp(10)
                    }
                    DeviceDisplayUtils.attachTvFocusEffect(this, 1.04f, 16f, true)
                    setOnClickListener {
                        if (item.mode == "describe") {
                            activateDescribeMode()
                        } else {
                            sendUserPrompt(getString(item.promptRes), item.mode)
                        }
                    }
                }
                card.addView(TextView(this).apply {
                    text = item.emoji
                    textSize = 20f
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                })
                card.addView(TextView(this).apply {
                    text = getString(item.titleRes).replace(item.emoji, "").trim()
                    setTextColor(Color.WHITE)
                    textSize = if (isCompactPhone) 12.5f else 13.5f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(card)
            }
            return row
        }

        col.addView(buildBentoRow(cards[0], cards[1]))
        col.addView(buildBentoRow(cards[2], cards[3]))

        scroll.addView(col)
        return scroll
    }

    private fun activateDescribeMode() {
        currentMode = "describe"
        etPrompt.hint = getString(R.string.ai_describe_hint)
        tvModeBadge.visibility = View.VISIBLE
        etPrompt.requestFocus()
        runCatching {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(etPrompt, InputMethodManager.SHOW_IMPLICIT)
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
        tvModeBadge.visibility = View.GONE
        welcomeScroll.visibility = View.VISIBLE
        rvChat.visibility = View.GONE
        chatAdapter.notifyDataSetChanged()
    }

    private fun submitFromInput() {
        val text = etPrompt.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() || isSending) return
        etPrompt.setText("")
        val activeMode = currentMode
        currentMode = "chat"
        etPrompt.hint = getString(R.string.ai_input_hint)
        tvModeBadge.visibility = View.GONE
        sendUserPrompt(text, activeMode)
    }

    private fun sendUserPrompt(prompt: String, mode: String) {
        if (isSending) return
        if (!SessionManager.AI_ENABLED) {
            Toast.makeText(this, getString(R.string.ai_disabled_msg), Toast.LENGTH_LONG).show()
            return
        }
        isSending = true
        btnSend.alpha = 0.55f

        if (welcomeScroll.visibility == View.VISIBLE) {
            welcomeScroll.visibility = View.GONE
            rvChat.visibility = View.VISIBLE
        }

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

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("REYZO AI", text))
        Toast.makeText(this, getString(R.string.ai_copied), Toast.LENGTH_SHORT).show()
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
                ).apply { bottomMargin = dp(14) }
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
                        intArrayOf(Color.parseColor("#E50914"), Color.parseColor("#991B1B"))
                    ).apply { cornerRadius = dpF(18f) }
                    setPadding(dp(15), dp(10), dp(15), dp(10))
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
                    setPadding(dp(14), dp(11), dp(16), dp(11))
                }
                loadRow.addView(ProgressBar(this@ReyzoAiActivity).apply {
                    isIndeterminate = true
                    indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#C084FC"))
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
                val bubbleCard = LinearLayout(this@ReyzoAiActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_ai_card_oled)
                    setPadding(dp(14), dp(11), dp(14), dp(11))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = if (item.recommendations.isNotEmpty() || item.liveChannels.isNotEmpty()) dp(10) else dp(4)
                    }
                }
                val topRow = LinearLayout(this@ReyzoAiActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) }
                }
                topRow.addView(TextView(this@ReyzoAiActivity).apply {
                    text = "✦ REYZO AI"
                    setTextColor(Color.parseColor("#C084FC"))
                    textSize = 11f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                topRow.addView(TextView(this@ReyzoAiActivity).apply {
                    text = "⧉"
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 14f
                    setPadding(dp(8), 0, dp(2), 0)
                    setOnClickListener { copyText(item.text) }
                })
                bubbleCard.addView(topRow)

                bubbleCard.addView(TextView(this@ReyzoAiActivity).apply {
                    text = item.text
                    setTextColor(Color.parseColor("#F8FAFC"))
                    textSize = 14f
                    typeface = fontReg ?: Typeface.DEFAULT
                    setLineSpacing(dpF(3.5f), 1f)
                })
                box.addView(bubbleCard)
            }

            // Real TMDB Movie/Series Cards with floating ★ rating + Watch Now + Watch Together
            item.recommendations.forEach { rec ->
                box.addView(buildMovieCardView(rec))
            }

            // Real Live Channel Cards
            item.liveChannels.forEach { ch ->
                box.addView(buildLiveChannelCardView(ch))
            }

            // Dual smart follow-up chips after the latest assistant reply with recommendations
            if (position == entries.lastIndex && item.recommendations.isNotEmpty()) {
                val followRow = LinearLayout(this@ReyzoAiActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(2) }
                }
                fun makeFollowChip(labelRes: Int, promptRes: Int, accentBg: String, accentStroke: String, textColor: String): TextView {
                    return TextView(this@ReyzoAiActivity).apply {
                        text = getString(labelRes)
                        setTextColor(Color.parseColor(textColor))
                        textSize = 12f
                        typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor(accentBg))
                            cornerRadius = dpF(999f)
                            setStroke(dp(1), Color.parseColor(accentStroke))
                        }
                        setPadding(dp(14), dp(7), dp(14), dp(7))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = dp(8) }
                        DeviceDisplayUtils.attachTvFocusEffect(this, 1.05f, 18f, true)
                        setOnClickListener { sendUserPrompt(getString(promptRes), "chat") }
                    }
                }
                followRow.addView(makeFollowChip(R.string.ai_more_picks, R.string.ai_more_picks_prompt, "#2A9333EA", "#66C084FC", "#E9D5FF"))
                followRow.addView(makeFollowChip(R.string.ai_more_thriller, R.string.ai_more_thriller_prompt, "#2AE50914", "#66FF4D57", "#FECACA"))
                box.addView(followRow)
            }

            // Smooth one-shot fade + slide-up entrance animation for newly arrived AI replies
            if (animatedEntryIds.add(item.id)) {
                box.alpha = 0f
                box.translationY = dpF(12f)
                box.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(260L)
                    .setInterpolator(AccelerateDecelerateInterpolator())
                    .start()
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

            // Poster container with floating glass gold ★ badge
            val posterFrame = FrameLayout(this@ReyzoAiActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(86), dp(128)).apply { marginEnd = dp(12) }
                setOnClickListener { openRecommendationDetails(rec) }
            }
            val ivPoster = ImageView(this@ReyzoAiActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#181A24"))
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }
            if (rec.posterUrl.isNotBlank()) {
                Glide.with(this@ReyzoAiActivity)
                    .load(rec.posterUrl)
                    .transform(CenterCrop(), RoundedCorners(dp(10)))
                    .into(ivPoster)
            }
            posterFrame.addView(ivPoster)

            if (rec.rating > 0.0) {
                posterFrame.addView(TextView(this@ReyzoAiActivity).apply {
                    text = "★ ${String.format(java.util.Locale.US, "%.1f", rec.rating)}"
                    setTextColor(Color.parseColor("#FBBF24"))
                    textSize = 10.5f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    background = GradientDrawable().apply {
                        setColor(Color.parseColor("#CC0A0B10"))
                        cornerRadius = dpF(8f)
                        setStroke(dp(1), Color.parseColor("#55FBBF24"))
                    }
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP or Gravity.START
                    ).apply {
                        topMargin = dp(5)
                        marginStart = dp(5)
                    }
                })
            }
            card.addView(posterFrame)

            val infoCol = LinearLayout(this@ReyzoAiActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }

            infoCol.addView(TextView(this@ReyzoAiActivity).apply {
                text = rec.title
                setTextColor(Color.WHITE)
                textSize = 15f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setOnClickListener { openRecommendationDetails(rec) }
            })

            val metaParts = listOfNotNull(
                rec.year.takeIf { it.isNotBlank() },
                if (rec.mediaType == "tv") getString(R.string.lib_series) else getString(R.string.lib_movies)
            ).joinToString(" • ")
            if (metaParts.isNotBlank()) {
                infoCol.addView(TextView(this@ReyzoAiActivity).apply {
                    text = metaParts
                    setTextColor(Color.parseColor("#A78BFA"))
                    textSize = 11.5f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    setPadding(0, dp(3), 0, dp(4))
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
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                setPadding(dp(8), dp(8), dp(8), dp(8))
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
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setBackgroundResource(R.drawable.wt_bg_party_pill_glass)
                setPadding(dp(8), dp(8), dp(8), dp(8))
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
