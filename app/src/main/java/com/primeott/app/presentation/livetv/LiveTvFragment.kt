package com.primeott.app.presentation.livetv

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.primeott.app.R
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.databinding.FragmentLiveTvBinding
import com.primeott.app.domain.model.Category
import com.primeott.app.domain.model.Channel
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.presentation.detail.VectorIcons
import com.primeott.app.presentation.player.LiveTvPlayerEngine
import com.primeott.app.presentation.player.PrimePlayerEngine
import com.primeott.app.presentation.watch.WatchRoomActivity
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@UnstableApi
class LiveTvFragment : Fragment() {

    companion object {
        private const val PREF_LIVE_UI = "reyzo_live_ui_prefs"
        private const val KEY_GRID_MODE = "is_grid_mode"
        private const val FILTER_ALL = "ALL"
        private const val FILTER_FAVORITES = "FAVORITES"
        private const val FILTER_RECENT = "RECENT"
    }

    private var _binding: FragmentLiveTvBinding? = null
    private val binding get() = _binding!!

    private var livePlayerEngine: LiveTvPlayerEngine? = null

    private lateinit var categoriesAdapter: CategoriesAdapter
    private lateinit var channelsAdapter: ChannelsAdapter
    private lateinit var drawerChannelsAdapter: ChannelsAdapter

    private var allCategories: List<Category> = emptyList()
    private var allChannelsGlobal: List<Channel> = emptyList()
    private var currentCategoryChannels: List<Channel> = emptyList()
    private var displayedChannels: List<Channel> = emptyList()
    private var selectedCategoryId: String = ""
    private var activeFilterTab: String = FILTER_ALL
    private var isGridViewMode: Boolean = false

    private var currentPlayingChannel: Channel? = null
    private var currentSources: List<StreamSource> = emptyList()
    private var currentSourceIndex: Int = 0
    private var isInlineFullscreen: Boolean = false
    private var isPlayerLocked: Boolean = false
    private var resizeModeIndex: Int = 0
    private val resizeModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_FILL,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    )
    private val resizeLabels = listOf("Fit", "Fill", "Zoom")

    // Swipe gestures state (Fullscreen Brightness & Volume)
    private var swipeMode: Int = 0
    private var swipeStartX: Float = 0f
    private var swipeStartY: Float = 0f
    private var initialBrightness: Float = 0.6f
    private var initialVolume: Float = 0.5f

    private val audioManager: AudioManager by lazy {
        requireContext().getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    private val autoHideRunnable = Runnable {
        hideControlsSmoothly()
    }

    private val hideGestureCardRunnable = Runnable {
        _binding?.liveGestureCard?.let { card ->
            card.animate().alpha(0f).setDuration(160L).withEndAction {
                card.visibility = View.GONE
            }.start()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun dpF(v: Float): Float = v * resources.displayMetrics.density

    private fun computeInline16By9HeightPx(): Int {
        val ctx = context ?: return dp(220)
        if (com.primeott.app.presentation.common.DeviceDisplayUtils.isLargeScreen(ctx)) {
            return com.primeott.app.presentation.common.DeviceDisplayUtils.adaptivePlayerHeightPx(ctx, 220)
        }
        val screenW = min(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        return ((screenW * 9f) / 16f).toInt().coerceIn(dp(210), dp(250))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val b = _binding ?: return
        if (!isInlineFullscreen) {
            val lp = b.inlinePlayerContainer.layoutParams
            val targetH = computeInline16By9HeightPx()
            if (lp != null && lp.height != targetH) {
                lp.height = targetH
                b.inlinePlayerContainer.layoutParams = lp
            }
        }
        if (isGridViewMode) {
            applyChannelsLayoutManager()
        }
    }

    private fun makeGlassBg(
        fillColor: Int,
        radiusDp: Float,
        strokeColor: Int? = null,
        strokeWidthDp: Float = 1f
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(radiusDp)
            setColor(fillColor)
            if (strokeColor != null) {
                setStroke(max(1, dpF(strokeWidthDp).toInt()), strokeColor)
            }
        }
    }

    private fun makeReeznPillBg(isSelected: Boolean): GradientDrawable {
        return makeGlassBg(
            fillColor = if (isSelected) Color.parseColor("#33E50914") else Color.parseColor("#1AFFFFFF"),
            radiusDp = 12f,
            strokeColor = if (isSelected) Color.parseColor("#A6FF4D57") else Color.parseColor("#24FFFFFF"),
            strokeWidthDp = 1f
        )
    }

    private fun readRealSystemBrightness(): Float {
        val winBright = requireActivity().window.attributes.screenBrightness
        if (winBright in 0.01f..1.0f) return winBright
        return runCatching {
            val sysVal = Settings.System.getInt(
                requireContext().contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                140
            )
            (sysVal / 255f).coerceIn(0.05f, 1.0f)
        }.getOrDefault(0.55f)
    }

    private fun showControlsSmoothly() {
        val b = _binding ?: return
        b.inlineControlsOverlay.removeCallbacks(autoHideRunnable)
        b.inlineControlsOverlay.animate().cancel()
        if (!b.inlineControlsOverlay.isVisible) {
            b.inlineControlsOverlay.alpha = 0f
            b.inlineControlsOverlay.visibility = View.VISIBLE
        }
        b.inlineControlsOverlay.animate()
            .alpha(1f)
            .setDuration(190L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        b.inlineControlsOverlay.postDelayed(autoHideRunnable, 3600L)
    }

    private fun hideControlsSmoothly() {
        val b = _binding ?: return
        b.inlineControlsOverlay.removeCallbacks(autoHideRunnable)
        if (!b.inlineControlsOverlay.isVisible) return
        b.inlineControlsOverlay.animate().cancel()
        b.inlineControlsOverlay.animate()
            .alpha(0f)
            .setDuration(190L)
            .withEndAction {
                _binding?.inlineControlsOverlay?.visibility = View.GONE
                _binding?.inlineControlsOverlay?.alpha = 1f
            }
            .start()
    }

    private fun togglePlayerOverlayWithAutoHide() {
        val b = _binding ?: return
        if (isPlayerLocked) {
            b.btnLiveUnlock.isVisible = !b.btnLiveUnlock.isVisible
            return
        }
        if (b.fullscreenChannelDrawer.isVisible) {
            closeFullscreenChannelDrawer()
            return
        }
        if (b.inlineControlsOverlay.isVisible && b.inlineControlsOverlay.alpha > 0.5f) {
            hideControlsSmoothly()
        } else {
            showControlsSmoothly()
        }
    }

    private fun resetOverlayAutoHideTimer() {
        val b = _binding ?: return
        b.inlineControlsOverlay.removeCallbacks(autoHideRunnable)
        b.inlineControlsOverlay.postDelayed(autoHideRunnable, 3600L)
    }

    private fun createLiveTvLuxuryBackdrop(): Drawable {
        return object : Drawable() {
            private val basePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.DITHER_FLAG)
            private val topGlowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.DITHER_FLAG)
            private val sideGlowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.DITHER_FLAG)

            override fun draw(canvas: android.graphics.Canvas) {
                val b = bounds
                val w = b.width().toFloat().coerceAtLeast(1f)
                val h = b.height().toFloat().coerceAtLeast(1f)

                basePaint.shader = android.graphics.LinearGradient(
                    0f, 0f, w * 0.4f, h,
                    intArrayOf(
                        Color.parseColor("#180911"),
                        Color.parseColor("#0A0D18"),
                        Color.parseColor("#05070E"),
                        Color.parseColor("#020306")
                    ),
                    floatArrayOf(0f, 0.28f, 0.65f, 1f),
                    android.graphics.Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h, basePaint)

                // توهج سينمائي قرمزي ناعم خلف المشغل في الأعلى
                topGlowPaint.shader = android.graphics.RadialGradient(
                    w * 0.50f,
                    h * 0.10f,
                    max(w, h) * 0.55f,
                    intArrayOf(
                        Color.parseColor("#52E50914"),
                        Color.parseColor("#1CE50914"),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    android.graphics.Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, 0f, w, h * 0.55f, topGlowPaint)

                // لمعان أزرق ليلي عميق في أسفل منطقة القنوات
                sideGlowPaint.shader = android.graphics.RadialGradient(
                    w * 0.85f,
                    h * 0.78f,
                    max(w, h) * 0.50f,
                    intArrayOf(
                        Color.parseColor("#241D4ED8"),
                        Color.TRANSPARENT
                    ),
                    null,
                    android.graphics.Shader.TileMode.CLAMP
                )
                canvas.drawRect(0f, h * 0.35f, w, h, sideGlowPaint)
            }

            override fun setAlpha(alpha: Int) {
                basePaint.alpha = alpha
                topGlowPaint.alpha = alpha
                sideGlowPaint.alpha = alpha
            }

            override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
                basePaint.colorFilter = colorFilter
                topGlowPaint.colorFilter = colorFilter
                sideGlowPaint.colorFilter = colorFilter
            }

            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
        }
    }

    private fun buildPortraitPlayerLayoutParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            computeInline16By9HeightPx()
        ).apply {
            setMargins(dp(10), dp(8), dp(10), 0)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        return inflater.inflate(R.layout.fragment_live_tv, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentLiveTvBinding.bind(view)

        isGridViewMode = requireContext()
            .getSharedPreferences(PREF_LIVE_UI, Context.MODE_PRIVATE)
            .getBoolean(KEY_GRID_MODE, false)

        // خلفية سينمائية فاخرة بتوهج قرمزي/أزرق عميق
        binding.liveTvRoot.background = createLiveTvLuxuryBackdrop()

        // ضبط ارتفاع المشغل 16:9 داخل إطاره الزجاجي
        binding.inlinePlayerContainer.layoutParams = buildPortraitPlayerLayoutParams()
        binding.inlinePlayerContainer.setBackgroundResource(R.drawable.live_bg_player_frame)
        binding.inlinePlayerContainer.clipToOutline = true

        // توسيع العمود الأيسر للأقسام تلقائياً على التابلت وAndroid TV
        if (com.primeott.app.presentation.common.DeviceDisplayUtils.isLargeScreen(requireContext())) {
            binding.leftCategoriesRail.layoutParams = binding.leftCategoriesRail.layoutParams.apply {
                width = dp(168)
            }
        }

        setupVectorIconsAndGlassStyling()
        setupAdaptersAndRecyclerViews()

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    val b = _binding
                    when {
                        b != null && b.fullscreenChannelDrawer.isVisible -> {
                            closeFullscreenChannelDrawer()
                        }
                        isInlineFullscreen -> {
                            if (isPlayerLocked) {
                                Toast.makeText(requireContext(), getString(R.string.live_tap_unlock), Toast.LENGTH_SHORT).show()
                            } else {
                                setFullscreenMode(false)
                            }
                        }
                        else -> {
                            isEnabled = false
                            requireActivity().onBackPressedDispatcher.onBackPressed()
                            isEnabled = true
                        }
                    }
                }
            }
        )

        initDedicatedLivePlayerEngine()
        setupTapGestureAndControls()
        loadInitialPackagesAndChannels()
    }

    private fun setupVectorIconsAndGlassStyling() {
        val ctx = requireContext()
        val b = binding

        b.inlineControlsOverlay.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#BF000000"), Color.parseColor("#22000000"), Color.parseColor("#CC000000"))
        )

        b.liveBufferingCard.background = makeGlassBg(Color.parseColor("#D90C101A"), 24f, Color.parseColor("#33FFFFFF"), 1f)
        b.liveGestureCard.background = makeGlassBg(Color.parseColor("#CC0D1018"), 18f, Color.parseColor("#4DFFFFFF"), 0.9f)
        b.btnLiveUnlock.background = makeGlassBg(Color.parseColor("#CC000000"), 20f, Color.parseColor("#99FFFFFF"), 1f)
        b.ivLiveUnlockIcon.setImageDrawable(VectorIcons.createLockIcon(ctx, Color.WHITE, locked = true))

        val topBtnBg = { makeGlassBg(Color.parseColor("#2EFFFFFF"), 10f, Color.parseColor("#4DFFFFFF"), 0.8f) }
        b.btnTopLeftMenu.background = topBtnBg()
        b.btnFullChannelsDrawer.background = topBtnBg()
        b.btnInlineWatchParty.background = topBtnBg()
        b.btnInlineServers.background = topBtnBg()
        b.btnInlineServers.setImageDrawable(VectorIcons.createSmallServerStackIcon(ctx, Color.WHITE))
        b.btnInlineQualityBadge.background = topBtnBg()
        b.btnLockPlayer.background = topBtnBg()
        b.btnLockPlayer.setImageDrawable(VectorIcons.createLockIcon(ctx, Color.WHITE, locked = false))

        b.btnPrevChannel.background = makeGlassBg(Color.parseColor("#2BFFFFFF"), 22f, Color.parseColor("#40FFFFFF"), 0.8f)
        b.btnNextChannel.background = makeGlassBg(Color.parseColor("#2BFFFFFF"), 22f, Color.parseColor("#40FFFFFF"), 0.8f)
        b.btnInlinePlayPause.background = makeGlassBg(Color.parseColor("#D9E50914"), 30f, Color.parseColor("#66FFFFFF"), 1f)
        b.btnInlinePlayPause.setImageDrawable(VectorIcons.createPlayPauseIcon(ctx, isPlaying = true))

        b.btnMiniAspect.background = topBtnBg()
        b.btnMiniAspect.setImageDrawable(VectorIcons.createAspectRatioIcon(ctx, Color.WHITE))
        b.btnMiniExpand.background = topBtnBg()
        b.btnMiniExpand.setImageDrawable(VectorIcons.createFullscreenIcon(ctx, isFullscreen = false))

        val chipBg = { makeGlassBg(Color.parseColor("#26FFFFFF"), 16f, Color.parseColor("#40FFFFFF"), 0.8f) }
        b.btnInlineAudio.background = chipBg()
        b.btnInlineAspect.background = chipBg()
        b.btnFullFav.background = chipBg()
        b.btnFullChannelsPill.background = chipBg()

        b.ivLiveAudioIcon.setImageDrawable(VectorIcons.createAudioSpeakerIcon(ctx, Color.WHITE))
        b.ivLiveAspectIcon.setImageDrawable(VectorIcons.createAspectRatioIcon(ctx, Color.WHITE))

        b.btnLiveRetry.background = makeGlassBg(Color.parseColor("#E50914"), 14f)
        b.btnLiveErrorSwitchServer.background = makeGlassBg(Color.parseColor("#24FFFFFF"), 14f, Color.parseColor("#4DFFFFFF"), 1f)
        b.btnCloseDrawer.background = makeGlassBg(Color.parseColor("#1FFFFFFF"), 15f)

        listOf(
            b.btnTopLeftMenu,
            b.btnFullChannelsDrawer,
            b.btnInlineWatchParty,
            b.btnInlineServers,
            b.btnInlineQualityBadge,
            b.btnLockPlayer,
            b.btnPrevChannel,
            b.btnNextChannel,
            b.btnInlinePlayPause,
            b.btnMiniAspect,
            b.btnMiniExpand,
            b.btnInlineAudio,
            b.btnInlineAspect,
            b.btnFullFav,
            b.btnFullChannelsPill,
            b.btnLiveRetry,
            b.btnLiveErrorSwitchServer,
            b.btnCloseDrawer,
            b.btnStripServerQuality,
            b.btnStripReload,
            b.btnStripFavorite,
            b.btnStripWatchParty,
            b.btnToggleViewMode,
            b.tabFilterAll,
            b.tabFilterFavorites,
            b.tabFilterRecent
        ).forEach { ctrl ->
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = ctrl,
                scaleOnFocus = 1.06f,
                cornerRadiusDp = 12f,
                makeFocusable = true
            )
        }
    }

    private fun setupAdaptersAndRecyclerViews() {
        val ctx = requireContext()
        // قائمة الأقسام عمودية على اليسار (واحد فوق واحد مرتّبين حسب البانل)
        binding.rvCategories.layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.VERTICAL, false)
        categoriesAdapter = CategoriesAdapter { cat ->
            selectedCategoryId = cat.id
            activeFilterTab = FILTER_ALL
            if (!binding.etSearchChannel.text.isNullOrEmpty()) {
                binding.etSearchChannel.setText("")
            }
            updateQuickFilterTabsUi()
            loadChannelsForCategory(cat.id, autoPlayFirst = false)
            binding.rvChannels.scrollToPosition(0)
        }
        binding.rvCategories.adapter = categoriesAdapter

        channelsAdapter = ChannelsAdapter(
            isGridMode = isGridViewMode,
            onChannelClick = { ch -> playChannelInline(ch) },
            onFavoriteClick = { ch -> toggleChannelFavorite(ch) }
        )
        applyChannelsLayoutManager()
        binding.rvChannels.adapter = channelsAdapter

        binding.rvDrawerChannels.layoutManager = LinearLayoutManager(ctx)
        drawerChannelsAdapter = ChannelsAdapter(
            isGridMode = false,
            onChannelClick = { ch ->
                playChannelInline(ch)
                closeFullscreenChannelDrawer()
            },
            onFavoriteClick = { ch -> toggleChannelFavorite(ch) }
        )
        binding.rvDrawerChannels.adapter = drawerChannelsAdapter
    }

    private fun applyChannelsLayoutManager() {
        val ctx = requireContext()
        binding.rvChannels.layoutManager = if (isGridViewMode) {
            val cols = if (com.primeott.app.presentation.common.DeviceDisplayUtils.isLargeScreen(ctx)) 3 else 2
            GridLayoutManager(ctx, cols)
        } else {
            LinearLayoutManager(ctx)
        }
        channelsAdapter.setGridMode(isGridViewMode)
        binding.btnToggleViewMode.setImageResource(
            if (isGridViewMode) R.drawable.ic_live_list else R.drawable.ic_live_grid
        )
    }

    @OptIn(UnstableApi::class)
    private fun initDedicatedLivePlayerEngine() {
        val reconnectOverlay = com.primeott.app.presentation.player.PlayerReconnectOverlay(requireContext()) {
            _binding?.liveErrorOverlay?.visibility = View.GONE
            livePlayerEngine?.retryCurrentSource()
        }
        reconnectOverlay.attachTo(binding.inlinePlayerContainer)

        livePlayerEngine = LiveTvPlayerEngine(
            context = requireContext(),
            scope = viewLifecycleOwner.lifecycleScope,
            onSourceSwitched = { idx, src ->
                currentSourceIndex = idx
                reconnectOverlay.hide()
                val b = _binding ?: return@LiveTvPlayerEngine
                b.liveErrorOverlay.visibility = View.GONE
                b.btnInlinePlayPause.setImageDrawable(VectorIcons.createPlayPauseIcon(requireContext(), isPlaying = true))
                updateNowPlayingTelemetry(src.label)
            },
            onTracksUpdated = { badge, _, _ ->
                val b = _binding ?: return@LiveTvPlayerEngine
                b.btnInlineQualityBadge.text = badge
                b.btnStripServerQuality.text = badge
                val srvName = currentSources.getOrNull(currentSourceIndex)?.label.orEmpty()
                updateNowPlayingTelemetry(srvName)
            },
            onBufferingChanged = { isBuffering ->
                val b = _binding ?: return@LiveTvPlayerEngine
                b.liveBufferingCard.visibility = if (isBuffering && !b.liveErrorOverlay.isVisible) View.VISIBLE else View.GONE
            },
            onFirstFrameRendered = {
                reconnectOverlay.hide()
                val b = _binding ?: return@LiveTvPlayerEngine
                b.liveBufferingCard.visibility = View.GONE
                b.liveErrorOverlay.visibility = View.GONE
            },
            onPlaybackExhausted = {
                reconnectOverlay.hide()
                val b = _binding ?: return@LiveTvPlayerEngine
                b.liveBufferingCard.visibility = View.GONE
                b.liveErrorOverlay.visibility = View.VISIBLE
                b.btnLiveRetry.requestFocus()
            },
            onReconnectStateChanged = { attempt, maxAttempts, failed ->
                if (failed) {
                    reconnectOverlay.hide()
                } else {
                    reconnectOverlay.updateState(attempt, maxAttempts, false)
                }
            }
        )
    }

    private fun updateNowPlayingTelemetry(serverName: String) {
        val b = _binding ?: return
        val badge = livePlayerEngine?.getCurrentQualityBadge() ?: "HD"
        val bitrate = livePlayerEngine?.getCurrentBitrateMbpsText().orEmpty()
        val parts = buildList {
            add("● LIVE")
            if (serverName.isNotBlank()) add(serverName)
            add(badge)
            if (bitrate.isNotBlank()) add(bitrate)
        }
        val summary = parts.joinToString("  •  ")
        b.tvNowPlayingSub.text = summary
        b.tvLiveStreamTelemetry.text = if (bitrate.isNotBlank()) "$serverName • $badge • $bitrate" else "$serverName • $badge"
        b.btnStripServerQuality.text = if (serverName.isNotBlank()) "$badge ▾" else badge
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTapGestureAndControls() {
        val gestureDetector = GestureDetector(
            requireContext(),
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    togglePlayerOverlayWithAutoHide()
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (!isPlayerLocked) {
                        togglePlayPause()
                    }
                    return true
                }
            }
        )

        val touchListener = View.OnTouchListener { v, event ->
            gestureDetector.onTouchEvent(event)
            if (isPlayerLocked || !isInlineFullscreen) return@OnTouchListener true

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeMode = 0
                    swipeStartX = event.x
                    swipeStartY = event.y
                    initialBrightness = readRealSystemBrightness()
                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    initialVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat()
                }

                MotionEvent.ACTION_MOVE -> {
                    val dy = swipeStartY - event.y
                    val dx = abs(event.x - swipeStartX)
                    if (swipeMode == 0 && abs(dy) > dp(16) && abs(dy) > dx * 1.3f) {
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        val w = binding.inlinePlayerView.width.coerceAtLeast(1)
                        swipeMode = if (swipeStartX < w * 0.5f) 1 else 2
                        swipeStartY = event.y
                    }
                    if (swipeMode != 0) {
                        val h = binding.inlinePlayerView.height.coerceAtLeast(dp(180)).toFloat()
                        val delta = (swipeStartY - event.y) / (h * 0.72f)
                        if (swipeMode == 1) {
                            val newBright = (initialBrightness + delta).coerceIn(0.05f, 1.0f)
                            val lp = requireActivity().window.attributes
                            lp.screenBrightness = newBright
                            requireActivity().window.attributes = lp
                            showLiveGestureHud(isBrightness = true, percent = (newBright * 100).toInt())
                        } else if (swipeMode == 2) {
                            val newVol = (initialVolume + delta).coerceIn(0f, 1f)
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, (newVol * maxVol).toInt().coerceIn(0, maxVol), 0)
                            showLiveGestureHud(isBrightness = false, percent = (newVol * 100).toInt())
                        }
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (swipeMode != 0) {
                        swipeMode = 0
                        binding.inlinePlayerContainer.removeCallbacks(hideGestureCardRunnable)
                        binding.inlinePlayerContainer.postDelayed(hideGestureCardRunnable, 450L)
                    }
                }
            }
            true
        }

        binding.inlinePlayerView.setOnTouchListener(touchListener)
        binding.inlineControlsOverlay.setOnTouchListener(touchListener)

        binding.btnTopLeftMenu.setOnClickListener {
            if (isInlineFullscreen) setFullscreenMode(false)
        }

        binding.btnLockPlayer.setOnClickListener {
            isPlayerLocked = true
            hideControlsSmoothly()
            binding.btnLiveUnlock.visibility = View.VISIBLE
        }

        binding.btnLiveUnlock.setOnClickListener {
            isPlayerLocked = false
            binding.btnLiveUnlock.visibility = View.GONE
            showControlsSmoothly()
        }

        binding.btnInlinePlayPause.setOnClickListener {
            resetOverlayAutoHideTimer()
            togglePlayPause()
        }

        binding.btnPrevChannel.setOnClickListener {
            resetOverlayAutoHideTimer()
            zapChannel(-1)
        }

        binding.btnNextChannel.setOnClickListener {
            resetOverlayAutoHideTimer()
            zapChannel(+1)
        }

        binding.btnLiveEdgePill.setOnClickListener {
            resetOverlayAutoHideTimer()
            livePlayerEngine?.jumpToLiveEdge()
            Toast.makeText(requireContext(), "● LIVE", Toast.LENGTH_SHORT).show()
        }

        val openPrefs = {
            resetOverlayAutoHideTimer()
            showReeznPreferencesPanel()
        }
        binding.btnInlineServers.setOnClickListener { openPrefs() }
        binding.btnInlineQualityBadge.setOnClickListener { openPrefs() }
        binding.btnStripServerQuality.setOnClickListener { showReeznPreferencesPanel() }
        binding.btnStripReload.setOnClickListener { v ->
            v.animate().rotationBy(360f).setDuration(420L).start()
            binding.liveErrorOverlay.visibility = View.GONE
            binding.liveBufferingCard.visibility = View.VISIBLE
            livePlayerEngine?.retryCurrentSource()
        }
        binding.btnLiveErrorSwitchServer.setOnClickListener { showReeznPreferencesPanel() }

        binding.btnLiveRetry.setOnClickListener {
            binding.liveErrorOverlay.visibility = View.GONE
            binding.liveBufferingCard.visibility = View.VISIBLE
            livePlayerEngine?.retryCurrentSource()
        }

        binding.btnInlineAudio.setOnClickListener {
            resetOverlayAutoHideTimer()
            showAudioTracksDialog()
        }

        val cycleAspect = {
            resetOverlayAutoHideTimer()
            resizeModeIndex = (resizeModeIndex + 1) % resizeModes.size
            binding.inlinePlayerView.resizeMode = resizeModes[resizeModeIndex]
            binding.tvLiveAspectLabel.text = resizeLabels[resizeModeIndex]
            Toast.makeText(requireContext(), resizeLabels[resizeModeIndex], Toast.LENGTH_SHORT).show()
        }
        binding.btnMiniAspect.setOnClickListener { cycleAspect() }
        binding.btnInlineAspect.setOnClickListener { cycleAspect() }

        val favCurrentAction = {
            currentPlayingChannel?.let { toggleChannelFavorite(it) }
        }
        binding.btnFullFav.setOnClickListener { resetOverlayAutoHideTimer(); favCurrentAction() }
        binding.btnStripFavorite.setOnClickListener { favCurrentAction() }

        binding.btnMiniExpand.setOnClickListener {
            setFullscreenMode(!isInlineFullscreen)
        }

        val openDrawerAction = { openFullscreenChannelDrawer() }
        binding.btnFullChannelsDrawer.setOnClickListener { openDrawerAction() }
        binding.btnFullChannelsPill.setOnClickListener { openDrawerAction() }
        binding.btnCloseDrawer.setOnClickListener { closeFullscreenChannelDrawer() }

        val watchPartyAction = { launchWatchPartyForCurrentChannel() }
        binding.btnInlineWatchParty.setOnClickListener { watchPartyAction() }
        binding.btnStripWatchParty.setOnClickListener { watchPartyAction() }

        // البحث الموحد الذكي (يبحث في جميع القنوات فور الكتابة)
        binding.etSearchChannel.doAfterTextChanged { text ->
            val hasText = !text.isNullOrBlank()
            binding.btnClearSearch.visibility = if (hasText) View.VISIBLE else View.GONE
            renderChannelsList()
        }
        binding.btnClearSearch.setOnClickListener {
            binding.etSearchChannel.setText("")
        }

        // تبديل عرض القائمة / الشبكة
        binding.btnToggleViewMode.setOnClickListener {
            isGridViewMode = !isGridViewMode
            requireContext().getSharedPreferences(PREF_LIVE_UI, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_GRID_MODE, isGridViewMode).apply()
            applyChannelsLayoutManager()
        }

        // الفلاتر السريعة: الكل | المفضلة | الأخيرة
        binding.tabFilterAll.setOnClickListener {
            activeFilterTab = FILTER_ALL
            updateQuickFilterTabsUi()
            renderChannelsList()
        }
        binding.tabFilterFavorites.setOnClickListener {
            activeFilterTab = FILTER_FAVORITES
            updateQuickFilterTabsUi()
            renderChannelsList()
        }
        binding.tabFilterRecent.setOnClickListener {
            activeFilterTab = FILTER_RECENT
            updateQuickFilterTabsUi()
            renderChannelsList()
        }
    }

    private fun showLiveGestureHud(isBrightness: Boolean, percent: Int) {
        val b = _binding ?: return
        b.inlinePlayerContainer.removeCallbacks(hideGestureCardRunnable)
        val clamped = percent.coerceIn(0, 100)
        b.ivLiveGestureIcon.setImageDrawable(
            if (isBrightness) VectorIcons.createBrightnessSunIcon(requireContext(), Color.WHITE)
            else VectorIcons.createAudioSpeakerIcon(requireContext(), Color.WHITE)
        )
        b.pbLiveGestureLevel.progress = clamped
        b.tvLiveGesturePct.text = "$clamped%"
        if (!b.liveGestureCard.isVisible) {
            b.liveGestureCard.alpha = 1f
            b.liveGestureCard.visibility = View.VISIBLE
        }
    }

    private fun togglePlayPause() {
        val engine = livePlayerEngine ?: return
        val ctx = requireContext()
        if (engine.isPlaying()) {
            engine.pause()
            binding.btnInlinePlayPause.setImageDrawable(VectorIcons.createPlayPauseIcon(ctx, isPlaying = false))
        } else {
            engine.resume()
            binding.btnInlinePlayPause.setImageDrawable(VectorIcons.createPlayPauseIcon(ctx, isPlaying = true))
        }
    }

    private fun zapChannel(delta: Int) {
        val list = if (displayedChannels.isNotEmpty()) displayedChannels else currentCategoryChannels
        if (list.isEmpty()) return
        val curIdx = list.indexOfFirst { it.id == currentPlayingChannel?.id }
        val nextIdx = if (curIdx == -1) 0 else (curIdx + delta + list.size) % list.size
        playChannelInline(list[nextIdx])
    }

    private fun openFullscreenChannelDrawer() {
        val b = _binding ?: return
        hideControlsSmoothly()
        val drawerList = if (displayedChannels.isNotEmpty()) displayedChannels else currentCategoryChannels
        drawerChannelsAdapter.submitChannels(drawerList, currentPlayingChannel?.id.orEmpty())
        b.fullscreenChannelDrawer.translationX = dpF(300f)
        b.fullscreenChannelDrawer.visibility = View.VISIBLE
        b.fullscreenChannelDrawer.animate()
            .translationX(0f)
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun closeFullscreenChannelDrawer() {
        val b = _binding ?: return
        if (!b.fullscreenChannelDrawer.isVisible) return
        b.fullscreenChannelDrawer.animate()
            .translationX(dpF(300f))
            .setDuration(190L)
            .withEndAction { _binding?.fullscreenChannelDrawer?.visibility = View.GONE }
            .start()
    }

    private fun updateQuickFilterTabsUi() {
        val b = _binding ?: return
        val tabs = listOf(
            FILTER_ALL to b.tabFilterAll,
            FILTER_FAVORITES to b.tabFilterFavorites,
            FILTER_RECENT to b.tabFilterRecent
        )
        tabs.forEach { (key, tv) ->
            val active = activeFilterTab == key
            tv.setBackgroundResource(if (active) R.drawable.live_bg_cat_pill_active else R.drawable.live_bg_cat_pill)
            tv.setTextColor(if (active) Color.WHITE else Color.parseColor("#CBD5E1"))
        }
        // شريط الباقات ظاهر في وضع "الكل" ومخفي تلقائياً في المفضلة والأخيرة لتركيز كامل على القنوات
        b.rvCategories.visibility = if (activeFilterTab == FILTER_ALL && allCategories.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun toggleChannelFavorite(ch: Channel) {
        val ctx = requireContext()
        OttRepository.toggleFavorite(ch.id, ctx)
        val isFav = OttRepository.isChannelFavorite(ch.id)
        allChannelsGlobal = allChannelsGlobal.map { if (it.id == ch.id) it.copy(isFavorite = isFav) else it }
        currentCategoryChannels = currentCategoryChannels.map { if (it.id == ch.id) it.copy(isFavorite = isFav) else it }
        if (currentPlayingChannel?.id == ch.id) {
            currentPlayingChannel = currentPlayingChannel?.copy(isFavorite = isFav)
            updateCurrentChannelFavoriteIcons(isFav)
        }
        if (activeFilterTab == FILTER_FAVORITES) {
            renderChannelsList()
        } else {
            channelsAdapter.updateFavoriteState(ch.id, isFav)
            drawerChannelsAdapter.updateFavoriteState(ch.id, isFav)
        }
    }

    private fun updateCurrentChannelFavoriteIcons(isFav: Boolean) {
        val b = _binding ?: return
        val iconRes = if (isFav) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        b.btnStripFavorite.setImageResource(iconRes)
        b.ivLiveFullFavIcon.setImageResource(iconRes)
    }

    private fun launchWatchPartyForCurrentChannel() {
        val ctx = requireContext()
        if (com.primeott.app.presentation.watch.WatchRoomUtils.isGuestUser(ctx)) {
            startActivity(Intent(ctx, WatchRoomActivity::class.java))
            return
        }
        val ch = currentPlayingChannel ?: return
        val url = currentSources.getOrNull(currentSourceIndex)?.url ?: ch.streamUrls.firstOrNull() ?: ""
        val displayName = com.primeott.app.presentation.friends.FriendsManager.getCurrentDisplayName(ctx)
            .ifBlank { SessionManager.getUserName(ctx) }
        val userHandle = com.primeott.app.presentation.friends.FriendsManager.getCurrentUserKey(ctx)
        val userRoomName = getString(R.string.wt_default_room_name, displayName)
        viewLifecycleOwner.lifecycleScope.launch {
            val (ok, code) = OttRepository.createWatchRoom(
                deviceId = SessionManager.getDeviceId(ctx),
                userName = displayName,
                roomName = userRoomName,
                roomIcon = "📺",
                isPrivate = false,
                password = "",
                allowGuestsControl = false,
                contentType = "LIVE",
                streamId = ch.id,
                contentTitle = ch.name,
                contentPoster = PrimePlayerEngine.sanitizeImageUrl(ch.logoUrl),
                streamUrl = url,
                userHandle = userHandle
            )
            if (ok) {
                if (isInlineFullscreen) setFullscreenMode(false)
                livePlayerEngine?.pauseAndReleaseSocket()
                startActivity(Intent(ctx, WatchRoomActivity::class.java).apply {
                    putExtra(WatchRoomActivity.EXTRA_ROOM_CODE, code)
                })
            }
        }
    }

    private fun setFullscreenMode(enterFullscreen: Boolean) {
        val act = activity ?: return
        val b = _binding ?: return
        isInlineFullscreen = enterFullscreen
        val bottomBar = act.findViewById<View>(R.id.floatingBottomBar)

        b.btnMiniExpand.setImageDrawable(VectorIcons.createFullscreenIcon(requireContext(), isFullscreen = enterFullscreen))

        if (enterFullscreen) {
            b.nowPlayingStrip.visibility = View.GONE
            b.bottomListsContainer.visibility = View.GONE
            b.playerDividerLine.visibility = View.GONE
            bottomBar?.visibility = View.GONE

            b.btnTopLeftMenu.visibility = View.VISIBLE
            b.btnLockPlayer.visibility = View.VISIBLE
            b.btnFullChannelsDrawer.visibility = View.VISIBLE
            b.fullBottomActionsRow.visibility = View.VISIBLE

            b.inlinePlayerContainer.setBackgroundColor(Color.BLACK)
            b.inlinePlayerContainer.clipToOutline = false
            b.inlinePlayerContainer.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            WindowCompat.setDecorFitsSystemWindows(act.window, false)
            WindowInsetsControllerCompat(act.window, b.root).let { controller ->
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            isPlayerLocked = false
            b.btnLiveUnlock.visibility = View.GONE
            closeFullscreenChannelDrawer()

            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            WindowCompat.setDecorFitsSystemWindows(act.window, true)
            WindowInsetsControllerCompat(act.window, b.root).show(WindowInsetsCompat.Type.systemBars())

            b.inlinePlayerContainer.setBackgroundResource(R.drawable.live_bg_player_frame)
            b.inlinePlayerContainer.clipToOutline = true
            b.inlinePlayerContainer.layoutParams = buildPortraitPlayerLayoutParams()

            b.btnTopLeftMenu.visibility = View.GONE
            b.btnLockPlayer.visibility = View.GONE
            b.btnFullChannelsDrawer.visibility = View.GONE
            b.fullBottomActionsRow.visibility = View.GONE

            b.nowPlayingStrip.visibility = View.VISIBLE
            b.playerDividerLine.visibility = View.VISIBLE
            b.bottomListsContainer.visibility = View.VISIBLE
            bottomBar?.visibility = View.VISIBLE
        }
        b.inlinePlayerContainer.requestLayout()
        resetOverlayAutoHideTimer()
    }

    private fun showReeznPreferencesPanel() {
        if (currentSources.isEmpty()) return
        val ctx = requireContext()
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val panelWidth = if (isInlineFullscreen) (screenW * 0.56).toInt() else (screenW * 0.92).toInt()
        val panelHeight = if (isInlineFullscreen) screenH else ViewGroup.LayoutParams.WRAP_CONTENT

        val rootPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = makeGlassBg(
                Color.parseColor("#F50E1119"),
                if (isInlineFullscreen) 0f else 20f,
                Color.parseColor("#2EFFFFFF"),
                1f
            )
            setPadding(dp(20), dp(18), dp(20), dp(18))
            layoutParams = ViewGroup.LayoutParams(panelWidth, panelHeight)
        }

        val tvTitle = TextView(ctx).apply {
            text = getString(R.string.live_servers_quality_title)
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(14))
        }
        rootPanel.addView(tvTitle)

        val subHeadersRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        val tvSourceHeader = TextView(ctx).apply {
            text = getString(R.string.player_servers_title)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvQualityHeader = TextView(ctx).apply {
            text = getString(R.string.player_quality_title)
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(12)
            }
        }
        subHeadersRow.addView(tvSourceHeader)
        subHeadersRow.addView(tvQualityHeader)
        rootPanel.addView(subHeadersRow)

        val columnsContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (isInlineFullscreen) 0 else dp(260),
                if (isInlineFullscreen) 1f else 0f
            )
        }

        val leftScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val leftSourcesCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        leftScroll.addView(leftSourcesCol)

        val rightScroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = dp(12)
            }
        }
        val rightQualitiesCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        rightScroll.addView(rightQualitiesCol)

        columnsContainer.addView(leftScroll)
        columnsContainer.addView(rightScroll)
        rootPanel.addView(columnsContainer)

        fun renderColumns() {
            leftSourcesCol.removeAllViews()
            rightQualitiesCol.removeAllViews()

            val activeKey = livePlayerEngine?.getSelectedQualityKey() ?: "AUTO"

            currentSources.forEachIndexed { idx, src ->
                val isSelectedServer = (idx == currentSourceIndex)
                val btnSource = TextView(ctx).apply {
                    text = if (isSelectedServer) "✓  ${src.label}" else src.label
                    setTextColor(if (isSelectedServer) Color.WHITE else Color.parseColor("#CBD5E1"))
                    textSize = 13.5f
                    setTypeface(typeface, if (isSelectedServer) Typeface.BOLD else Typeface.NORMAL)
                    background = makeReeznPillBg(isSelectedServer)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                    setOnClickListener {
                        currentSourceIndex = idx
                        livePlayerEngine?.switchSource(idx)
                        renderColumns()
                    }
                }
                leftSourcesCol.addView(btnSource)
            }

            val currentServer = currentSources.getOrNull(currentSourceIndex)
            val isAutoSelected = (activeKey == "AUTO")
            val btnAuto = TextView(ctx).apply {
                text = if (isAutoSelected) "✓  Auto" else "Auto"
                setTextColor(if (isAutoSelected) Color.WHITE else Color.parseColor("#CBD5E1"))
                textSize = 13.5f
                setTypeface(typeface, if (isAutoSelected) Typeface.BOLD else Typeface.NORMAL)
                background = makeReeznPillBg(isAutoSelected)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setOnClickListener {
                    livePlayerEngine?.selectQualityForCurrentServer("AUTO")
                    dialog.dismiss()
                }
            }
            rightQualitiesCol.addView(btnAuto)

            val customQualities = currentServer?.qualities.orEmpty()
            customQualities.forEach { qOpt ->
                val qKey = "CUSTOM_${qOpt.label}"
                val isSel = (activeKey == qKey)
                val btnQ = TextView(ctx).apply {
                    text = if (isSel) "✓  ${qOpt.label}" else qOpt.label
                    setTextColor(if (isSel) Color.WHITE else Color.parseColor("#CBD5E1"))
                    textSize = 13.5f
                    setTypeface(typeface, if (isSel) Typeface.BOLD else Typeface.NORMAL)
                    background = makeReeznPillBg(isSel)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                    setOnClickListener {
                        livePlayerEngine?.selectQualityForCurrentServer(qKey, customQualityUrl = qOpt.url)
                        binding.btnInlineQualityBadge.text = qOpt.label
                        binding.btnStripServerQuality.text = "${qOpt.label} ▾"
                        dialog.dismiss()
                    }
                }
                rightQualitiesCol.addView(btnQ)
            }

            val hlsQualities = livePlayerEngine?.getDetectedHlsQualities().orEmpty()
            if (customQualities.isEmpty() && hlsQualities.size > 1) {
                hlsQualities.forEach { hTrack ->
                    val qKey = "HLS_${hTrack.label}"
                    val isSel = (activeKey == qKey)
                    val btnHlsQ = TextView(ctx).apply {
                        text = if (isSel) "✓  ${hTrack.label}" else hTrack.label
                        setTextColor(if (isSel) Color.WHITE else Color.parseColor("#CBD5E1"))
                        textSize = 13f
                        setTypeface(typeface, if (isSel) Typeface.BOLD else Typeface.NORMAL)
                        background = makeReeznPillBg(isSel)
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(8) }
                        setOnClickListener {
                            livePlayerEngine?.selectQualityForCurrentServer(qKey, hlsTrack = hTrack)
                            dialog.dismiss()
                        }
                    }
                    rightQualitiesCol.addView(btnHlsQ)
                }
            }
        }

        renderColumns()

        dialog.setContentView(rootPanel)
        dialog.window?.apply {
            setGravity(if (isInlineFullscreen) Gravity.END else Gravity.CENTER)
            setLayout(panelWidth, panelHeight)
        }
        dialog.show()
    }

    private fun showAudioTracksDialog() {
        val ctx = requireContext()
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = dp(310)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = makeGlassBg(Color.parseColor("#F50E1119"), 18f, Color.parseColor("#2EFFFFFF"), 1f)
            setPadding(dp(20), dp(18), dp(20), dp(18))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val title = TextView(ctx).apply {
            text = getString(R.string.player_audio_title)
            setTextColor(Color.WHITE)
            textSize = 16.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(title)

        val audioTracks = livePlayerEngine?.getDetectedAudioTracks().orEmpty()
        if (audioTracks.isEmpty()) {
            val defaultRow = TextView(ctx).apply {
                text = "✓  Default Stream Audio"
                setTextColor(Color.WHITE)
                textSize = 14f
                background = makeReeznPillBg(true)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener { dialog.dismiss() }
            }
            root.addView(defaultRow)
        } else {
            audioTracks.forEach { track ->
                val row = TextView(ctx).apply {
                    text = if (track.isSelected) "✓  ${track.label}" else track.label
                    setTextColor(if (track.isSelected) Color.WHITE else Color.parseColor("#CBD5E1"))
                    textSize = 14f
                    setTypeface(typeface, if (track.isSelected) Typeface.BOLD else Typeface.NORMAL)
                    background = makeReeznPillBg(track.isSelected)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                    setOnClickListener {
                        livePlayerEngine?.selectAudioTrack(track)
                        dialog.dismiss()
                    }
                }
                root.addView(row)
            }
        }

        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun loadInitialPackagesAndChannels() {
        binding.catalogLoadingSpinner.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            allCategories = OttRepository.fetchLiveCategories()
            allChannelsGlobal = OttRepository.fetchChannelsByCategory("ALL")
            _binding?.catalogLoadingSpinner?.visibility = View.GONE

            val countsByCat = HashMap<String, Int>()
            allChannelsGlobal.forEach { ch ->
                countsByCat[ch.categoryId] = (countsByCat[ch.categoryId] ?: 0) + 1
            }

            if (allCategories.isNotEmpty()) {
                selectedCategoryId = allCategories.first().id
                categoriesAdapter.submitCategories(allCategories, countsByCat, selectedCategoryId)
                updateQuickFilterTabsUi()
                loadChannelsForCategory(selectedCategoryId, autoPlayFirst = true)
            } else {
                updateQuickFilterTabsUi()
                loadChannelsForCategory("ALL", autoPlayFirst = true)
            }
        }
    }

    private fun loadChannelsForCategory(categoryId: String, autoPlayFirst: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            currentCategoryChannels = OttRepository.fetchChannelsByCategory(categoryId)
            renderChannelsList()
            if (autoPlayFirst && currentCategoryChannels.isNotEmpty() && currentPlayingChannel == null) {
                playChannelInline(currentCategoryChannels.first())
            }
        }
    }

    private fun renderChannelsList() {
        val b = _binding ?: return
        val q = b.etSearchChannel.text?.toString()?.trim().orEmpty()

        val sourcePool: List<Channel> = when {
            // عند الكتابة في البحث نبحث في كل القنوات العالمية لسرعة الوصول لأي قناة فوراً!
            q.isNotEmpty() -> allChannelsGlobal.ifEmpty { currentCategoryChannels }
            activeFilterTab == FILTER_FAVORITES -> allChannelsGlobal.filter { it.isFavorite }
            activeFilterTab == FILTER_RECENT -> {
                val recentIds = SessionManager.getRecentEntries(requireContext()).map { it.first }
                val byId = allChannelsGlobal.associateBy { it.id }
                recentIds.mapNotNull { byId[it] }
            }
            else -> currentCategoryChannels
        }

        val filtered = if (q.isEmpty()) {
            sourcePool
        } else {
            sourcePool.filter { ch ->
                ch.name.contains(q, ignoreCase = true)
            }
        }

        displayedChannels = filtered
        channelsAdapter.submitChannels(filtered, currentPlayingChannel?.id.orEmpty())
        b.tvChannelCountSummary.text = "${filtered.size}"
        b.tvActiveCategoryTitle.text = when {
            q.isNotEmpty() -> getString(R.string.live_search_results_label)
            activeFilterTab == FILTER_FAVORITES -> getString(R.string.live_tab_favorites)
            activeFilterTab == FILTER_RECENT -> getString(R.string.live_tab_recent)
            else -> allCategories.firstOrNull { it.id == selectedCategoryId }?.name.orEmpty()
        }

        if (filtered.isEmpty()) {
            b.liveEmptyState.visibility = View.VISIBLE
            b.tvLiveEmptyTitle.text = when {
                q.isNotEmpty() -> getString(R.string.live_empty_search)
                activeFilterTab == FILTER_FAVORITES -> getString(R.string.live_empty_favorites)
                activeFilterTab == FILTER_RECENT -> getString(R.string.live_empty_recent)
                else -> getString(R.string.live_empty_channels)
            }
        } else {
            b.liveEmptyState.visibility = View.GONE
        }
    }

    private fun playChannelInline(ch: Channel) {
        if (currentPlayingChannel?.id == ch.id && livePlayerEngine?.isPlaying() == true) {
            return
        }
        val b = _binding ?: return
        currentPlayingChannel = ch

        b.tvInlineChannelTitle.text = ch.name
        b.tvNowPlayingName.text = ch.name
        b.tvLiveConnecting.text = ch.name
        b.liveErrorOverlay.visibility = View.GONE

        val monogram = buildChannelMonogram(ch.name)
        b.tvNowPlayingMonogram.text = monogram
        b.tvNowPlayingMonogram.visibility = View.VISIBLE
        val cleanLogo = PrimePlayerEngine.sanitizeImageUrl(ch.logoUrl)
        if (cleanLogo.isNotEmpty()) {
            b.ivNowPlayingLogo.visibility = View.VISIBLE
            Glide.with(this)
                .load(cleanLogo)
                .diskCacheStrategy(DiskCacheStrategy.DATA)
                .listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                        _binding?.tvNowPlayingMonogram?.visibility = View.VISIBLE
                        _binding?.ivNowPlayingLogo?.visibility = View.GONE
                        return false
                    }
                    override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                        _binding?.tvNowPlayingMonogram?.visibility = View.GONE
                        return false
                    }
                })
                .into(b.ivNowPlayingLogo)
        } else {
            b.ivNowPlayingLogo.setImageDrawable(null)
            b.ivNowPlayingLogo.visibility = View.GONE
        }

        val isFav = OttRepository.isChannelFavorite(ch.id)
        updateCurrentChannelFavoriteIcons(isFav)

        currentSources = if (ch.namedSources.isNotEmpty()) {
            ch.namedSources
        } else {
            ch.streamUrls.mapIndexed { idx, u ->
                val lbl = when (idx) {
                    0 -> "REYZO Main"
                    1 -> "REYZO FHD"
                    2 -> "REYZO HD"
                    else -> "Server ${idx + 1}"
                }
                StreamSource(lbl, u)
            }
        }

        val firstUrl = currentSources.firstOrNull()?.url.orEmpty()
        SessionManager.addRecentChannel(requireContext(), ch.id, ch.name, firstUrl)

        currentSourceIndex = 0
        updateNowPlayingTelemetry(currentSources.firstOrNull()?.label.orEmpty())
        b.inlineControlsOverlay.visibility = View.GONE
        livePlayerEngine?.playSources(b.inlinePlayerView, currentSources, 0)
        channelsAdapter.setPlayingChannelId(ch.id)
        drawerChannelsAdapter.setPlayingChannelId(ch.id)
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (hidden) {
            if (isInlineFullscreen) setFullscreenMode(false)
            livePlayerEngine?.pauseAndReleaseSocket()
            _binding?.btnInlinePlayPause?.setImageDrawable(VectorIcons.createPlayPauseIcon(requireContext(), isPlaying = false))
        } else {
            if (currentPlayingChannel != null && livePlayerEngine?.isPlaying() == false) {
                livePlayerEngine?.resume()
                _binding?.btnInlinePlayPause?.setImageDrawable(VectorIcons.createPlayPauseIcon(requireContext(), isPlaying = true))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden && currentPlayingChannel != null && livePlayerEngine?.isPlaying() == false) {
            livePlayerEngine?.resume()
            _binding?.btnInlinePlayPause?.setImageDrawable(VectorIcons.createPlayPauseIcon(requireContext(), isPlaying = true))
        }
    }

    override fun onPause() {
        super.onPause()
        if (!requireActivity().isChangingConfigurations) {
            livePlayerEngine?.pauseAndReleaseSocket()
            _binding?.btnInlinePlayPause?.setImageDrawable(VectorIcons.createPlayPauseIcon(requireContext(), isPlaying = false))
        }
    }

    override fun onDestroyView() {
        _binding?.inlineControlsOverlay?.removeCallbacks(autoHideRunnable)
        _binding?.inlinePlayerContainer?.removeCallbacks(hideGestureCardRunnable)
        livePlayerEngine?.release()
        livePlayerEngine = null
        _binding = null
        super.onDestroyView()
    }
}