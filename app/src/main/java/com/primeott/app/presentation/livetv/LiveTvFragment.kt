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
import org.videolan.libvlc.MediaPlayer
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
        private const val KEY_FULLSCREEN_SIZE_MODE = "fullscreen_size_mode"
        private const val FILTER_ALL = "ALL"
        private const val FILTER_FAVORITES = "FAVORITES"
        private const val FILTER_RECENT = "RECENT"
    }

    private data class LiveScreenSizeMode(
        val scaleType: MediaPlayer.ScaleType,
        val fillContainerBounds: Boolean,
        val labelResId: Int
    )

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
    private var manualFullscreenLockUntilMs: Long = 0L
    private var isPlayerLocked: Boolean = false
    private var resizeModeIndex: Int = 1 // الافتراضي في ملء الشاشة: Fill (ملء شاشة الهاتف بالكامل)
    private val screenSizeModes = listOf(
        LiveScreenSizeMode(MediaPlayer.ScaleType.SURFACE_BEST_FIT, false, R.string.live_size_fit),
        LiveScreenSizeMode(MediaPlayer.ScaleType.SURFACE_FILL, true, R.string.live_size_fill),
        LiveScreenSizeMode(MediaPlayer.ScaleType.SURFACE_FIT_SCREEN, false, R.string.live_size_zoom),
        LiveScreenSizeMode(MediaPlayer.ScaleType.SURFACE_16_9, false, R.string.live_size_16_9),
        LiveScreenSizeMode(MediaPlayer.ScaleType.SURFACE_4_3, false, R.string.live_size_4_3)
    )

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

    private val hideSizeHudRunnable = Runnable {
        _binding?.tvLiveSizeHud?.let { hud ->
            hud.animate().alpha(0f).setDuration(180L).withEndAction {
                hud.visibility = View.GONE
                hud.alpha = 1f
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

    fun isFullscreenOrLandscape(): Boolean {
        val ctx = context ?: return isInlineFullscreen
        val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val isTv = com.primeott.app.presentation.common.DeviceDisplayUtils.isTv(ctx)
        return isInlineFullscreen || (isLandscape && !isTv)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val b = _binding ?: return
        val ctx = context ?: return
        val isLandscape = newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val isTv = com.primeott.app.presentation.common.DeviceDisplayUtils.isTv(ctx)
        val insideManualLock = android.os.SystemClock.elapsedRealtime() < manualFullscreenLockUntilMs

        if (!isHidden && !isTv) {
            if (isLandscape && !isInlineFullscreen && !insideManualLock) {
                setFullscreenMode(enterFullscreen = true, changeOrientation = false)
            } else if (!isLandscape && isInlineFullscreen && !insideManualLock) {
                setFullscreenMode(enterFullscreen = false, changeOrientation = false)
            } else {
                (activity as? com.primeott.app.MainActivity)?.ensureBottomNavState()
            }
        } else {
            (activity as? com.primeott.app.MainActivity)?.ensureBottomNavState()
        }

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
        b.inlinePlayerContainer.post {
            applyActiveVideoScale(showHud = false)
        }
        b.inlinePlayerContainer.postDelayed({
            if (isAdded) livePlayerEngine?.syncVideoSurfaceNow()
        }, 160L)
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

    private fun buildPortraitPlayerLayoutParams(): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            computeInline16By9HeightPx()
        )
    }

    private var liveMaintenanceOverlay: com.primeott.app.presentation.common.SectionMaintenanceOverlay? = null
    private var liveInnerContentView: View? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val wrapper = android.widget.FrameLayout(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val content = inflater.inflate(R.layout.fragment_live_tv, wrapper, false)
        liveInnerContentView = content
        wrapper.addView(content)
        return wrapper
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val content = liveInnerContentView ?: view
        _binding = FragmentLiveTvBinding.bind(content)

        if (view is ViewGroup) {
            liveMaintenanceOverlay = com.primeott.app.presentation.common.SectionMaintenanceOverlay(
                context = requireContext(),
                sectionKey = SessionManager.SECTION_LIVE_TV,
                bottomClearanceDp = 92,
                showBackButton = false,
                onStateChanged = { locked ->
                    if (locked) {
                        if (isInlineFullscreen) setFullscreenMode(false)
                        livePlayerEngine?.pauseAndReleaseSocket()
                        _binding?.btnInlinePlayPause?.setImageDrawable(
                            VectorIcons.createPlayPauseIcon(requireContext(), isPlaying = false)
                        )
                    } else if (!isHidden && isResumed && currentPlayingChannel != null) {
                        livePlayerEngine?.resume()
                        _binding?.btnInlinePlayPause?.setImageDrawable(
                            VectorIcons.createPlayPauseIcon(requireContext(), isPlaying = true)
                        )
                    }
                    (activity as? com.primeott.app.MainActivity)?.ensureBottomNavState()
                }
            ).also { it.attachTo(view) }
        }

        val livePrefs = requireContext().getSharedPreferences(PREF_LIVE_UI, Context.MODE_PRIVATE)
        isGridViewMode = livePrefs.getBoolean(KEY_GRID_MODE, false)
        resizeModeIndex = livePrefs.getInt(KEY_FULLSCREEN_SIZE_MODE, 1).coerceIn(0, screenSizeModes.lastIndex)

        // أسود OLED خالص للحاوية الرئيسية، بينما liveBelowPlayerSurface يعرض خلفية Watch Together 3.3.7 بتوهجها القرمزي مباشرة أسفل المشغّل
        binding.liveTvRoot.setBackgroundColor(Color.BLACK)
        binding.liveBelowPlayerSurface.setBackgroundResource(R.drawable.live_bg_wt_surface)
        binding.inlinePlayerContainer.layoutParams = buildPortraitPlayerLayoutParams()
        binding.inlinePlayerContainer.setBackgroundColor(Color.BLACK)
        binding.inlinePlayerContainer.clipToOutline = false

        binding.tvNowPlayingName.isSelected = true
        binding.tvActiveCategoryTitle.isSelected = true

        // منع تقلّص فيديو LibVLC تلقائياً عند أي تغيير في أبعاد الحاوية (عمودي <-> ملء الشاشة أو تدوير)
        binding.inlinePlayerContainer.addOnLayoutChangeListener { _, l, t, r, bot, ol, ot, or, obot ->
            if ((r - l) != (or - ol) || (bot - t) != (obot - ot)) {
                livePlayerEngine?.syncVideoSurfaceNow()
            }
        }

        setupVectorIconsAndGlassStyling()
        setupAdaptersAndRecyclerViews()
        (activity as? com.primeott.app.MainActivity)?.apply {
            attachBottomBarScrollBehavior(binding.rvCategories)
            attachBottomBarScrollBehavior(binding.rvChannels)
        }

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
        updateAspectLabelUi()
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
        b.tvLiveSizeHud.background = makeGlassBg(Color.parseColor("#E00B0D14"), 20f, Color.parseColor("#59E50914"), 1f)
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
                b.btnInlineQualityBadge.text = badge.ifBlank { "AUTO" }
                updateNowPlayingTelemetry("")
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
                val b = _binding
                if (failed) {
                    reconnectOverlay.hide()
                } else {
                    if (attempt > 0) {
                        b?.liveBufferingCard?.visibility = View.GONE
                    }
                    reconnectOverlay.updateState(attempt, maxAttempts, false)
                }
            }
        )
    }

    private fun updateNowPlayingTelemetry(@Suppress("UNUSED_PARAMETER") serverName: String = "") {
        val b = _binding ?: return
        val detectedQuality = livePlayerEngine?.getCurrentQualityBadge().orEmpty().trim()
        val fallbackChannelQuality = if (detectedQuality.isEmpty()) {
            currentPlayingChannel?.let { detectChannelQualityHint(it) }.orEmpty()
        } else {
            ""
        }
        val realQuality = detectedQuality.ifBlank { fallbackChannelQuality }

        b.tvNowPlayingSub.text = "LIVE"
        if (realQuality.isNotEmpty()) {
            val qualityColor = when (realQuality) {
                "4K" -> Color.parseColor("#FBBF24")
                "FHD" -> Color.parseColor("#FF525D")
                "HD" -> Color.parseColor("#F8FAFC")
                else -> Color.parseColor("#CBD5E1")
            }
            b.tvNowPlayingQualityPill.visibility = View.VISIBLE
            b.tvNowPlayingQualityPill.text = realQuality
            b.tvNowPlayingQualityPill.setTextColor(qualityColor)

            b.tvStripQualityText.visibility = View.VISIBLE
            b.tvStripQualityText.text = realQuality
            b.tvStripQualityText.setTextColor(qualityColor)

            b.tvLiveStreamTelemetry.text = "● LIVE  •  $realQuality"
            b.btnInlineQualityBadge.text = realQuality
        } else {
            b.tvNowPlayingQualityPill.visibility = View.GONE
            b.tvStripQualityText.visibility = View.GONE
            b.tvLiveStreamTelemetry.text = "● LIVE"
            b.btnInlineQualityBadge.text = "AUTO"
        }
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
                        val w = binding.inlineVlcLayout.width.coerceAtLeast(1)
                        swipeMode = if (swipeStartX < w * 0.5f) 1 else 2
                        swipeStartY = event.y
                    }
                    if (swipeMode != 0) {
                        val h = binding.inlineVlcLayout.height.coerceAtLeast(dp(180)).toFloat()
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

        binding.inlineVlcLayout.setOnTouchListener(touchListener)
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
            resizeModeIndex = (resizeModeIndex + 1) % screenSizeModes.size
            requireContext().getSharedPreferences(PREF_LIVE_UI, Context.MODE_PRIVATE)
                .edit().putInt(KEY_FULLSCREEN_SIZE_MODE, resizeModeIndex).apply()
            applyActiveVideoScale(showHud = true, forceSelectedEvenInPortrait = true)
        }
        binding.btnMiniAspect.setOnClickListener { cycleAspect() }
        binding.btnInlineAspect.setOnClickListener {
            resetOverlayAutoHideTimer()
            showScreenSizeDialog()
        }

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

    private fun updateAspectLabelUi() {
        val b = _binding ?: return
        val mode = screenSizeModes[resizeModeIndex.coerceIn(0, screenSizeModes.lastIndex)]
        b.tvLiveAspectLabel.text = getString(mode.labelResId)
    }

    private fun applyActiveVideoScale(showHud: Boolean, forceSelectedEvenInPortrait: Boolean = false) {
        val b = _binding ?: return
        val mode = screenSizeModes[resizeModeIndex.coerceIn(0, screenSizeModes.lastIndex)]
        updateAspectLabelUi()
        if (isInlineFullscreen || forceSelectedEvenInPortrait) {
            livePlayerEngine?.setVideoScaleType(mode.scaleType, mode.fillContainerBounds)
        } else {
            // في الوضع العمودي 16:9 نُبقي الصورة مضبوطة بالكامل بدون قص أو تقلّص
            livePlayerEngine?.setVideoScaleType(MediaPlayer.ScaleType.SURFACE_BEST_FIT, false)
        }
        if (showHud) {
            b.tvLiveSizeHud.removeCallbacks(hideSizeHudRunnable)
            b.tvLiveSizeHud.animate().cancel()
            b.tvLiveSizeHud.alpha = 1f
            b.tvLiveSizeHud.text = "⛶  ${getString(mode.labelResId)}"
            b.tvLiveSizeHud.visibility = View.VISIBLE
            b.tvLiveSizeHud.postDelayed(hideSizeHudRunnable, 1150L)
        }
    }

    private fun showScreenSizeDialog() {
        val ctx = requireContext()
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = dp(310)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = makeGlassBg(Color.parseColor("#F50B0D14"), 20f, Color.parseColor("#2EFFFFFF"), 1f)
            setPadding(dp(20), dp(18), dp(20), dp(16))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val title = TextView(ctx).apply {
            text = getString(R.string.live_screen_size_title)
            setTextColor(Color.WHITE)
            textSize = 16.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(title)

        screenSizeModes.forEachIndexed { idx, mode ->
            val isSelected = idx == resizeModeIndex
            val label = getString(mode.labelResId)
            val row = TextView(ctx).apply {
                text = if (isSelected) "✓  $label" else label
                setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#CBD5E1"))
                textSize = 14f
                setTypeface(typeface, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                background = makeReeznPillBg(isSelected)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setOnClickListener {
                    resizeModeIndex = idx
                    ctx.getSharedPreferences(PREF_LIVE_UI, Context.MODE_PRIVATE)
                        .edit().putInt(KEY_FULLSCREEN_SIZE_MODE, idx).apply()
                    applyActiveVideoScale(showHud = true, forceSelectedEvenInPortrait = true)
                    dialog.dismiss()
                }
            }
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(row, 1.03f, 12f, true)
            root.addView(row)
        }

        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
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
        // عمود الباقات ظاهر في وضع "الكل" ومخفي تلقائياً في المفضلة والأخيرة لتركيز كامل على القنوات
        val showCats = activeFilterTab == FILTER_ALL && allCategories.isNotEmpty()
        b.leftCategoriesRail.visibility = if (showCats) View.VISIBLE else View.GONE
        b.splitVerticalDivider.visibility = if (showCats) View.VISIBLE else View.GONE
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

    private fun setFullscreenMode(enterFullscreen: Boolean, changeOrientation: Boolean = true) {
        val act = activity ?: return
        val b = _binding ?: return
        isInlineFullscreen = enterFullscreen
        if (changeOrientation) {
            manualFullscreenLockUntilMs = android.os.SystemClock.elapsedRealtime() + 1600L
        }
        val mainAct = act as? com.primeott.app.MainActivity
        val bottomBar = act.findViewById<View>(R.id.floatingBottomBar)

        b.btnMiniExpand.setImageDrawable(VectorIcons.createFullscreenIcon(requireContext(), isFullscreen = enterFullscreen))

        if (enterFullscreen) {
            b.liveTvRoot.setBackgroundColor(Color.BLACK)
            b.liveBelowPlayerSurface.visibility = View.GONE
            b.nowPlayingStrip.visibility = View.GONE
            b.bottomListsContainer.visibility = View.GONE
            b.playerDividerLine.visibility = View.GONE
            bottomBar?.visibility = View.GONE
            mainAct?.setBottomNavVisible(false)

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

            // ملء الشاشة الكامل 100% شامل النوتش وثقب الكاميرا بدون أي شريط جانبي أو سفلي
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                act.window.attributes = act.window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            act.window.statusBarColor = Color.TRANSPARENT
            act.window.navigationBarColor = Color.TRANSPARENT
            WindowCompat.setDecorFitsSystemWindows(act.window, false)
            WindowInsetsControllerCompat(act.window, b.root).let { controller ->
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            if (changeOrientation) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }

            // ضمان إخفاء الشريط السفلي ومزامنة أبعاد LibVLC بعد اكتمال التدوير والـ Insets
            b.root.postDelayed({
                if (isAdded && isInlineFullscreen) {
                    mainAct?.setBottomNavVisible(false)
                    applyActiveVideoScale(showHud = false)
                }
            }, 100L)
            b.root.postDelayed({
                if (isAdded && isInlineFullscreen) {
                    mainAct?.setBottomNavVisible(false)
                    livePlayerEngine?.syncVideoSurfaceNow()
                }
            }, 340L)
        } else {
            isPlayerLocked = false
            b.btnLiveUnlock.visibility = View.GONE
            closeFullscreenChannelDrawer()

            if (changeOrientation) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                b.root.postDelayed({
                    if (isAdded && !isInlineFullscreen) {
                        runCatching { act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
                    }
                }, 1500L)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                act.window.attributes = act.window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
            }
            WindowCompat.setDecorFitsSystemWindows(act.window, true)
            WindowInsetsControllerCompat(act.window, b.root).show(WindowInsetsCompat.Type.systemBars())

            b.liveTvRoot.setBackgroundColor(Color.BLACK)
            b.liveBelowPlayerSurface.setBackgroundResource(R.drawable.live_bg_wt_surface)
            b.inlinePlayerContainer.setBackgroundColor(Color.BLACK)
            b.inlinePlayerContainer.clipToOutline = false
            b.inlinePlayerContainer.layoutParams = buildPortraitPlayerLayoutParams()

            b.btnTopLeftMenu.visibility = View.GONE
            b.btnLockPlayer.visibility = View.GONE
            b.btnFullChannelsDrawer.visibility = View.GONE
            b.fullBottomActionsRow.visibility = View.GONE

            b.liveBelowPlayerSurface.visibility = View.VISIBLE
            b.nowPlayingStrip.visibility = View.VISIBLE
            b.bottomListsContainer.visibility = View.VISIBLE
            mainAct?.ensureBottomNavState() ?: run { bottomBar?.visibility = View.VISIBLE }

            b.root.postDelayed({
                if (isAdded && !isInlineFullscreen) {
                    applyActiveVideoScale(showHud = false)
                }
            }, 120L)
            b.root.postDelayed({
                if (isAdded && !isInlineFullscreen) {
                    livePlayerEngine?.syncVideoSurfaceNow()
                }
            }, 320L)
        }
        b.inlinePlayerContainer.requestLayout()
        applyActiveVideoScale(showHud = false)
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
            val activeQualityNow = livePlayerEngine?.getCurrentQualityBadge().orEmpty()
            val autoText = if (isAutoSelected && activeQualityNow.isNotEmpty()) {
                "✓  Auto ($activeQualityNow)"
            } else if (isAutoSelected) {
                "✓  Auto"
            } else {
                "Auto"
            }
            val btnAuto = TextView(ctx).apply {
                text = autoText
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
                    updateNowPlayingTelemetry()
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
                        livePlayerEngine?.selectQualityForCurrentServer(
                            qualityKey = qKey,
                            customQualityUrl = qOpt.url,
                            qualityLabel = qOpt.label
                        )
                        updateNowPlayingTelemetry()
                        dialog.dismiss()
                    }
                }
                rightQualitiesCol.addView(btnQ)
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

    private val catalogSyncListener: () -> Unit = {
        if (isAdded && _binding != null) {
            reloadCatalogInstantly(forceNetwork = true)
        }
    }

    private fun checkInstantCatalogSync() {
        if (!isAdded || _binding == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            val changed = OttRepository.checkCatalogVersionAndRefreshIfNeeded()
            if (changed && isAdded && _binding != null) {
                reloadCatalogInstantly(forceNetwork = false)
            }
        }
    }

    private fun reloadCatalogInstantly(forceNetwork: Boolean) {
        if (!isAdded || _binding == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            allCategories = OttRepository.fetchLiveCategories(forceRefresh = forceNetwork)
            allChannelsGlobal = OttRepository.fetchChannelsByCategory("ALL")
            val b = _binding ?: return@launch
            b.catalogLoadingSpinner.visibility = View.GONE
            b.tvCategoriesCountBadge.text = "${allCategories.size}"

            val countsByCat = HashMap<String, Int>()
            allChannelsGlobal.forEach { ch ->
                countsByCat[ch.categoryId] = (countsByCat[ch.categoryId] ?: 0) + 1
            }

            if (allCategories.isNotEmpty()) {
                val keepCurrent = allCategories.any { it.id == selectedCategoryId }
                if (!keepCurrent) {
                    selectedCategoryId = allCategories.first().id
                }
                categoriesAdapter.submitCategories(allCategories, countsByCat, selectedCategoryId)
                updateQuickFilterTabsUi()
                loadChannelsForCategory(selectedCategoryId, autoPlayFirst = currentPlayingChannel == null)
            } else {
                selectedCategoryId = ""
                categoriesAdapter.submitCategories(emptyList(), emptyMap(), "")
                currentCategoryChannels = emptyList()
                updateQuickFilterTabsUi()
                renderChannelsList()
            }
        }
    }

    private fun loadInitialPackagesAndChannels() {
        SessionManager.addCatalogSyncListener(catalogSyncListener)
        binding.catalogLoadingSpinner.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            allCategories = OttRepository.fetchLiveCategories()
            allChannelsGlobal = OttRepository.fetchChannelsByCategory("ALL")
            _binding?.catalogLoadingSpinner?.visibility = View.GONE
            _binding?.tvCategoriesCountBadge?.text = "${allCategories.size}"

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
            // Instant check against D1 catalog_version on open
            checkInstantCatalogSync()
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
        b.tvNowPlayingName.isSelected = true
        b.tvLiveConnecting.text = ch.name
        b.liveErrorOverlay.visibility = View.GONE

        loadPanelLogoOrHide(b.flNowPlayingLogoContainer, b.ivNowPlayingLogo, ch.logoUrl)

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
        b.inlineControlsOverlay.visibility = View.GONE
        livePlayerEngine?.playSources(b.inlineVlcLayout, currentSources, 0)
        updateNowPlayingTelemetry("")
        applyActiveVideoScale(showHud = false)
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
            checkInstantCatalogSync()
            liveMaintenanceOverlay?.refresh()
            if (!SessionManager.isSectionInMaintenance(SessionManager.SECTION_LIVE_TV)) {
                if (currentPlayingChannel != null && livePlayerEngine?.isPlaying() == false) {
                    livePlayerEngine?.resume()
                    _binding?.btnInlinePlayPause?.setImageDrawable(VectorIcons.createPlayPauseIcon(requireContext(), isPlaying = true))
                }
            }
            val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val isTv = com.primeott.app.presentation.common.DeviceDisplayUtils.isTv(requireContext())
            if (isLandscape && !isTv && !isInlineFullscreen && !SessionManager.isSectionInMaintenance(SessionManager.SECTION_LIVE_TV)) {
                setFullscreenMode(enterFullscreen = true, changeOrientation = false)
            }
        }
        (activity as? com.primeott.app.MainActivity)?.ensureBottomNavState()
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) {
            checkInstantCatalogSync()
            liveMaintenanceOverlay?.refresh()
            if (!SessionManager.isSectionInMaintenance(SessionManager.SECTION_LIVE_TV)) {
                if (currentPlayingChannel != null && livePlayerEngine?.isPlaying() == false) {
                    livePlayerEngine?.resume()
                    _binding?.btnInlinePlayPause?.setImageDrawable(VectorIcons.createPlayPauseIcon(requireContext(), isPlaying = true))
                }
            }
            val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            val isTv = com.primeott.app.presentation.common.DeviceDisplayUtils.isTv(requireContext())
            if (isLandscape && !isTv && !isInlineFullscreen && !SessionManager.isSectionInMaintenance(SessionManager.SECTION_LIVE_TV)) {
                setFullscreenMode(enterFullscreen = true, changeOrientation = false)
            }
            (activity as? com.primeott.app.MainActivity)?.ensureBottomNavState()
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
        liveMaintenanceOverlay?.detach()
        liveMaintenanceOverlay = null
        liveInnerContentView = null
        SessionManager.removeCatalogSyncListener(catalogSyncListener)
        _binding?.inlineControlsOverlay?.removeCallbacks(autoHideRunnable)
        _binding?.inlinePlayerContainer?.removeCallbacks(hideGestureCardRunnable)
        _binding?.tvLiveSizeHud?.removeCallbacks(hideSizeHudRunnable)
        livePlayerEngine?.release()
        livePlayerEngine = null
        _binding = null
        super.onDestroyView()
    }
}