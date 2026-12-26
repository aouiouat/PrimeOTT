package com.primeott.app.presentation.watch

import com.primeott.app.R

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.presentation.detail.VectorIcons
import com.primeott.app.presentation.player.LiveTvPlayerEngine
import com.primeott.app.presentation.player.PrimePlayerEngine
import kotlinx.coroutines.*
import org.videolan.libvlc.MediaPlayer
import kotlin.math.max
import kotlin.math.min

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class WatchRoomPlayerUI(
    private val hostContext: Context,
    private val rootView: View,
    private val hostActivity: Activity?,
    private val watchPlayerView: PlayerView,
    private val playerFrameContainer: FrameLayout,
    private val playerEngine: PrimePlayerEngine,
    private val liveTvPlayerEngine: LiveTvPlayerEngine,
    private val isUsingLiveVlc: () -> Boolean,
    private val subtitleManager: WatchRoomSubtitleManager,
    private val scope: CoroutineScope,
    private val onTogglePlayPause: () -> Unit,
    private val onSeekByDeltaMs: (Long) -> Unit,
    private val onSeekToExactMs: (Long) -> Unit,
    private val onServerSelected: (Int, StreamSource) -> Unit,
    private val getProviderTargets: () -> List<StreamSource>,
    private val getCurrentProviderIndex: () -> Int,
    private val getCurrentStreamId: () -> String,
    private val onPlayStateTextUpdate: (Boolean) -> Unit
) {
    private data class WatchScreenSizeMode(
        val vlcScaleType: MediaPlayer.ScaleType,
        val fillExactBounds: Boolean,
        val exoResizeMode: Int,
        val labelRes: Int
    )

    private val screenSizeModes = listOf(
        WatchScreenSizeMode(MediaPlayer.ScaleType.SURFACE_BEST_FIT, false, AspectRatioFrameLayout.RESIZE_MODE_FIT, R.string.live_size_fit),
        WatchScreenSizeMode(MediaPlayer.ScaleType.SURFACE_FILL, true, AspectRatioFrameLayout.RESIZE_MODE_FILL, R.string.live_size_fill),
        WatchScreenSizeMode(MediaPlayer.ScaleType.SURFACE_FIT_SCREEN, false, AspectRatioFrameLayout.RESIZE_MODE_ZOOM, R.string.live_size_zoom),
        WatchScreenSizeMode(MediaPlayer.ScaleType.SURFACE_16_9, false, AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH, R.string.live_size_16_9),
        WatchScreenSizeMode(MediaPlayer.ScaleType.SURFACE_4_3, false, AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT, R.string.live_size_4_3)
    )

    lateinit var appCustomControlsOverlay: FrameLayout
    lateinit var tvAppPlayerTitle: TextView
    lateinit var btnAppServerPill: TextView
    lateinit var btnAppQualityPill: TextView
    lateinit var btnAppSubtitlesCc: ImageView
    lateinit var btnAppPipIcon: ImageView
    lateinit var btnAppRewind15: FrameLayout
    lateinit var vAppRewindCircle: View
    lateinit var btnAppPlayPauseSlot: FrameLayout
    lateinit var vAppPlayPauseCircle: View
    lateinit var ivAppCenterPlayPause: ImageView
    lateinit var pbAppCenterBuffering: ProgressBar
    lateinit var btnAppForward15: FrameLayout
    lateinit var vAppForwardCircle: View
    lateinit var tvAppElapsed: TextView
    lateinit var sbAppRedSeekBar: SeekBar
    lateinit var tvAppDuration: TextView
    lateinit var tvAppLiveBadge: TextView
    lateinit var vAppLiveSpacer: View
    lateinit var btnAppLiveReload: ImageView
    lateinit var btnAppSizeToggle: TextView
    lateinit var btnAppFullscreenToggle: ImageView
    private var tvSizeHud: TextView? = null

    var selectedQualityHeight: Int? = null
    var isFullscreenPlayer = false
    var isInPipMode = false
    var currentResizeModeIndex = 0
    private var isUserSeekingRedBar = false
    private var progressTickJob: Job? = null
    private var originalPlayerHeightPx = 0
    private var isDestroyed = false

    private fun isActivePlayerPlaying(): Boolean =
        if (isUsingLiveVlc()) liveTvPlayerEngine.isPlaying() else playerEngine.isPlaying()

    private val hideSizeHudRunnable = Runnable {
        tvSizeHud?.let { hud ->
            hud.animate().alpha(0f).setDuration(180L).withEndAction {
                hud.visibility = View.GONE
                hud.alpha = 1f
            }.start()
        }
    }

    private val autoHideControlsRunnable = Runnable {
        if (isActivePlayerPlaying() && !isUserSeekingRedBar) {
            hideControlsSmoothly()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun buildOverlayUI() {
        subtitleManager.attachSubtitleOverlay(playerFrameContainer)
        val dp = { v: Int -> WatchRoomUtils.dp(hostContext, v) }
        val dpF = { v: Float -> WatchRoomUtils.dpF(hostContext, v) }

        appCustomControlsOverlay = FrameLayout(hostContext).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#B8000000"), Color.parseColor("#26000000"), Color.parseColor("#CC000000"))
            )
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        // Top Overlay Bar — exact Movie Player design: Title | [Server] [FHD] [CC] [PiP]
        val topBarRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(dp(12), dp(10), dp(12), dp(6))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        }

        val fontBold = runCatching {
            androidx.core.content.res.ResourcesCompat.getFont(hostContext, R.font.product_sans_bold)
        }.getOrNull()

        tvAppPlayerTitle = TextView(hostContext).apply {
            text = ""
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBarRow.addView(tvAppPlayerTitle)

        val makeGlassChip = {
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(9f)
                setColor(Color.parseColor("#2EFFFFFF"))
                setStroke(max(1, dpF(0.8f).toInt()), Color.parseColor("#4DFFFFFF"))
            }
        }

        // 1. Server / Source icon button (matches Movie Player btnTopServerOnly)
        btnAppServerPill = TextView(hostContext).apply {
            text = ""
            contentDescription = hostContext.getString(R.string.wt_menu_server)
            gravity = Gravity.CENTER
            background = makeGlassChip()
            setPadding(dp(7), dp(7), dp(7), dp(7))
            val srvIcon = VectorIcons.createSmallServerStackIcon(hostContext, Color.WHITE).apply {
                setBounds(0, 0, intrinsicWidth, intrinsicHeight)
            }
            setCompoundDrawables(srvIcon, null, null, null)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(7) }
            setOnClickListener { resetAutoHideControls(); showServersPopup() }
        }
        topBarRow.addView(btnAppServerPill)

        // 2. Quality pill (FHD / 4K / HD / SD — matches Movie Player btnTopQualityOnly)
        btnAppQualityPill = TextView(hostContext).apply {
            text = "FHD"
            contentDescription = hostContext.getString(R.string.wt_menu_quality)
            setTextColor(Color.WHITE)
            textSize = 10.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            minWidth = dp(40)
            background = makeGlassChip()
            setPadding(dp(9), 0, dp(9), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(7) }
            setOnClickListener { resetAutoHideControls(); showQualityPopup() }
        }
        topBarRow.addView(btnAppQualityPill)

        // 3. Subtitles CC button (matches Movie Player btnTopSubtitles)
        btnAppSubtitlesCc = ImageView(hostContext).apply {
            contentDescription = hostContext.getString(R.string.wt_menu_subtitles)
            background = makeGlassChip()
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setImageDrawable(VectorIcons.createSubtitlesCcIcon(hostContext, Color.WHITE))
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginEnd = dp(7) }
            setOnClickListener { resetAutoHideControls(); subtitleManager.showSubtitlesDialog(getCurrentStreamId()) }
        }
        topBarRow.addView(btnAppSubtitlesCc)

        // 4. Picture-in-Picture (PiP) button (matches Movie Player btnTopPip)
        btnAppPipIcon = ImageView(hostContext).apply {
            contentDescription = hostContext.getString(R.string.wt_menu_pip)
            background = makeGlassChip()
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setImageDrawable(VectorIcons.createPipMiniPlayerIcon(hostContext, Color.WHITE))
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
            setOnClickListener { resetAutoHideControls(); enterMiniPipMode() }
        }
        topBarRow.addView(btnAppPipIcon)

        // Rounded corners on video frame (removed automatically in fullscreen or PiP)
        playerFrameContainer.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                val r = if (isFullscreenPlayer || isInPipMode) 0f else dpF(14f)
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        playerFrameContainer.clipToOutline = true

        topBarRow.visibility = View.VISIBLE
        appCustomControlsOverlay.addView(topBarRow)

        val centerRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }

        val makeRedTouchCircle = {
            View(hostContext).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ColorUtils.setAlphaComponent(Color.parseColor("#E50914"), 195))
                }
                alpha = 0f
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
        }

        btnAppRewind15 = FrameLayout(hostContext).apply { layoutParams = LinearLayout.LayoutParams(WatchRoomUtils.dp(hostContext, 52), WatchRoomUtils.dp(hostContext, 52)).apply { marginEnd = WatchRoomUtils.dp(hostContext, 28) } }
        vAppRewindCircle = makeRedTouchCircle()
        val ivRewind = ImageView(hostContext).apply {
            setImageDrawable(VectorIcons.createCircularSeekArrowIcon(hostContext, isForward = false))
            setPadding(WatchRoomUtils.dp(hostContext, 8), WatchRoomUtils.dp(hostContext, 8), WatchRoomUtils.dp(hostContext, 8), WatchRoomUtils.dp(hostContext, 8))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        btnAppRewind15.addView(vAppRewindCircle); btnAppRewind15.addView(ivRewind)
        btnAppRewind15.setOnClickListener { pulseCircleFeedback(vAppRewindCircle); onSeekByDeltaMs(-15_000L) }
        centerRow.addView(btnAppRewind15)

        btnAppPlayPauseSlot = FrameLayout(hostContext).apply { layoutParams = LinearLayout.LayoutParams(WatchRoomUtils.dp(hostContext, 64), WatchRoomUtils.dp(hostContext, 64)) }
        vAppPlayPauseCircle = makeRedTouchCircle()
        ivAppCenterPlayPause = ImageView(hostContext).apply {
            setImageDrawable(VectorIcons.createPlayPauseIcon(hostContext, isPlaying = true))
            setPadding(WatchRoomUtils.dp(hostContext, 10), WatchRoomUtils.dp(hostContext, 10), WatchRoomUtils.dp(hostContext, 10), WatchRoomUtils.dp(hostContext, 10))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        pbAppCenterBuffering = ProgressBar(hostContext).apply {
            indeterminateTintList = ColorStateList.valueOf(Color.parseColor("#E50914"))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(WatchRoomUtils.dp(hostContext, 46), WatchRoomUtils.dp(hostContext, 46), Gravity.CENTER)
        }
        btnAppPlayPauseSlot.addView(vAppPlayPauseCircle); btnAppPlayPauseSlot.addView(ivAppCenterPlayPause); btnAppPlayPauseSlot.addView(pbAppCenterBuffering)
        btnAppPlayPauseSlot.setOnClickListener { pulseCircleFeedback(vAppPlayPauseCircle); onTogglePlayPause() }
        centerRow.addView(btnAppPlayPauseSlot)

        btnAppForward15 = FrameLayout(hostContext).apply { layoutParams = LinearLayout.LayoutParams(WatchRoomUtils.dp(hostContext, 52), WatchRoomUtils.dp(hostContext, 52)).apply { marginStart = WatchRoomUtils.dp(hostContext, 28) } }
        vAppForwardCircle = makeRedTouchCircle()
        val ivForward = ImageView(hostContext).apply {
            setImageDrawable(VectorIcons.createCircularSeekArrowIcon(hostContext, isForward = true))
            setPadding(WatchRoomUtils.dp(hostContext, 8), WatchRoomUtils.dp(hostContext, 8), WatchRoomUtils.dp(hostContext, 8), WatchRoomUtils.dp(hostContext, 8))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        btnAppForward15.addView(vAppForwardCircle); btnAppForward15.addView(ivForward)
        btnAppForward15.setOnClickListener { pulseCircleFeedback(vAppForwardCircle); onSeekByDeltaMs(15_000L) }
        centerRow.addView(btnAppForward15)

        appCustomControlsOverlay.addView(centerRow)

        val bottomSeekRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 4), WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 8))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        }

        tvAppElapsed = TextView(hostContext).apply {
            text = "00:00"
            setTextColor(Color.WHITE)
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
        }
        bottomSeekRow.addView(tvAppElapsed)

        sbAppRedSeekBar = SeekBar(hostContext).apply {
            max = 1000
            progress = 0
            progressTintList = ColorStateList.valueOf(Color.parseColor("#E50914"))
            thumbTintList = ColorStateList.valueOf(Color.parseColor("#E50914"))
            secondaryProgressTintList = ColorStateList.valueOf(Color.parseColor("#66FFFFFF"))
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#3DFFFFFF"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = WatchRoomUtils.dp(hostContext, 6); marginEnd = WatchRoomUtils.dp(hostContext, 6) }
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        resetAutoHideControls()
                        val dur = playerEngine.player?.duration ?: 0L
                        if (dur > 0) tvAppElapsed.text = WatchRoomUtils.formatTimeMs((dur * p) / 1000L)
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {
                    isUserSeekingRedBar = true
                    appCustomControlsOverlay.removeCallbacks(autoHideControlsRunnable)
                }
                override fun onStopTrackingTouch(s: SeekBar?) {
                    isUserSeekingRedBar = false
                    val exo = playerEngine.player
                    if (exo != null && exo.duration > 0) {
                        val targetPos = (exo.duration * (s?.progress ?: 0)) / 1000L
                        onSeekToExactMs(targetPos)
                    }
                    resetAutoHideControls()
                }
            })
        }
        bottomSeekRow.addView(sbAppRedSeekBar)

        tvAppDuration = TextView(hostContext).apply {
            text = "00:00"
            setTextColor(Color.parseColor("#D0D7E2"))
            textSize = 11.5f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = WatchRoomUtils.dp(hostContext, 10) }
        }
        bottomSeekRow.addView(tvAppDuration)

        // Live TV mode controls (shown only on Live TV channels inside Watch Room)
        tvAppLiveBadge = TextView(hostContext).apply {
            text = "● LIVE"
            setTextColor(Color.parseColor("#FF5C66"))
            textSize = 10.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            setBackgroundResource(R.drawable.wt_bg_live_pill)
            setPadding(dp(9), dp(3), dp(9), dp(3))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        }
        bottomSeekRow.addView(tvAppLiveBadge)

        vAppLiveSpacer = View(hostContext).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        bottomSeekRow.addView(vAppLiveSpacer)

        btnAppLiveReload = ImageView(hostContext).apply {
            setImageResource(R.drawable.ic_wt_refresh)
            setColorFilter(Color.WHITE)
            background = makeGlassChip()
            setPadding(dp(7), dp(7), dp(7), dp(7))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                marginEnd = dp(7)
            }
            setOnClickListener {
                resetAutoHideControls()
                it.animate().rotationBy(360f).setDuration(380L).start()
                setBuffering(true)
                liveTvPlayerEngine.retryCurrentSource()
            }
        }
        bottomSeekRow.addView(btnAppLiveReload)

        btnAppSizeToggle = TextView(hostContext).apply {
            text = "⊞"
            setTextColor(Color.WHITE)
            textSize = 15f
            gravity = Gravity.CENTER
            background = makeGlassChip()
            layoutParams = LinearLayout.LayoutParams(WatchRoomUtils.dp(hostContext, 30), WatchRoomUtils.dp(hostContext, 30)).apply {
                marginEnd = WatchRoomUtils.dp(hostContext, 7)
            }
            setOnClickListener {
                resetAutoHideControls()
                toggleAspectRatio()
            }
        }
        bottomSeekRow.addView(btnAppSizeToggle)

        btnAppFullscreenToggle = ImageView(hostContext).apply {
            setImageDrawable(VectorIcons.createFullscreenIcon(hostContext, isFullscreen = false))
            setPadding(WatchRoomUtils.dp(hostContext, 6), WatchRoomUtils.dp(hostContext, 6), WatchRoomUtils.dp(hostContext, 6), WatchRoomUtils.dp(hostContext, 6))
            layoutParams = LinearLayout.LayoutParams(WatchRoomUtils.dp(hostContext, 32), WatchRoomUtils.dp(hostContext, 32))
            setOnClickListener { toggleFullscreen(!isFullscreenPlayer) }
        }
        bottomSeekRow.addView(btnAppFullscreenToggle)

        appCustomControlsOverlay.addView(bottomSeekRow)
        playerFrameContainer.addView(appCustomControlsOverlay)

        // Floating HUD pill for Phone-Fitted Screen Size mode feedback (Fit / Fill / Zoom / 16:9 / 4:3)
        tvSizeHud = TextView(hostContext).apply {
            setTextColor(Color.WHITE)
            textSize = 13.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC0A0C12"))
                cornerRadius = dpF(999f)
                setStroke(max(1, dp(1)), Color.parseColor("#55FFFFFF"))
            }
            setPadding(dp(18), dp(8), dp(18), dp(8))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        playerFrameContainer.addView(tvSizeHud)

        // Attach Android TV D-Pad focus highlights to all interactive player controls
        listOf(
            btnAppServerPill,
            btnAppQualityPill,
            btnAppSubtitlesCc,
            btnAppPipIcon,
            btnAppRewind15,
            btnAppPlayPauseSlot,
            btnAppForward15,
            btnAppLiveReload,
            btnAppSizeToggle,
            btnAppFullscreenToggle
        ).forEach { ctrl ->
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = ctrl,
                scaleOnFocus = 1.07f,
                cornerRadiusDp = 10f,
                makeFocusable = true
            )
        }

        val gestureDetector = GestureDetector(hostContext, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isInPipMode) return true
                if (appCustomControlsOverlay.isVisible && appCustomControlsOverlay.alpha > 0.5f) {
                    hideControlsSmoothly()
                } else {
                    showControlsWithFade()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (isInPipMode || isUsingLiveVlc()) return true
                val w = playerFrameContainer.width.coerceAtLeast(1)
                if (e.x < w * 0.48f) {
                    pulseCircleFeedback(vAppRewindCircle)
                    onSeekByDeltaMs(-15_000L)
                } else {
                    pulseCircleFeedback(vAppForwardCircle)
                    onSeekByDeltaMs(15_000L)
                }
                return true
            }
        })

        val touchListener = View.OnTouchListener { _, ev ->
            gestureDetector.onTouchEvent(ev)
            true
        }
        // Attach to ALL video surfaces (ExoPlayer + LibVLC + container + overlay) so Live TV taps NEVER lock out!
        playerFrameContainer.setOnTouchListener(touchListener)
        rootView.findViewById<View>(R.id.watchVlcLayout)?.setOnTouchListener(touchListener)
        watchPlayerView.setOnTouchListener(touchListener)
        appCustomControlsOverlay.setOnTouchListener(touchListener)

        startProgressLoop()
    }

    /**
     * Switches player controls cleanly between Live TV mode (no seekbar/±15s/CC, shows ● LIVE + Reload)
     * and Movie/VOD mode (full seekbar, ±15s, CC subtitles).
     */
    fun applyMediaModeUI(isLiveStream: Boolean) {
        if (!this::btnAppRewind15.isInitialized) return
        val vodVis = if (isLiveStream) View.GONE else View.VISIBLE
        val liveVis = if (isLiveStream) View.VISIBLE else View.GONE

        btnAppRewind15.visibility = vodVis
        btnAppForward15.visibility = vodVis
        btnAppSubtitlesCc.visibility = vodVis
        tvAppElapsed.visibility = vodVis
        sbAppRedSeekBar.visibility = vodVis
        tvAppDuration.visibility = vodVis

        tvAppLiveBadge.visibility = liveVis
        vAppLiveSpacer.visibility = liveVis
        btnAppLiveReload.visibility = liveVis
    }

    private fun startProgressLoop() {
        progressTickJob?.cancel()
        progressTickJob = scope.launch {
            while (isActive && !isDestroyed) {
                delay(300)
                if (isUsingLiveVlc()) {
                    val vlcPlaying = liveTvPlayerEngine.isPlaying()
                    updatePlayPauseIcon(vlcPlaying)
                    val qBadge = liveTvPlayerEngine.getCurrentQualityBadge()
                    if (qBadge.isNotBlank()) {
                        updateQualityPillText(qBadge)
                    }
                    continue
                }

                val p = playerEngine.player ?: continue

                updatePlayPauseIcon(p.isPlaying)
                if (p.playbackState == Player.STATE_BUFFERING) {
                    setBuffering(true)
                } else if (p.playbackState == Player.STATE_READY) {
                    setBuffering(false)
                }

                if (selectedQualityHeight == null) {
                    val detected = playerEngine.getCurrentDetectedQualityLabel()
                    if (detected.isNotBlank()) {
                        updateQualityPillText(detected)
                    }
                }

                val pos = p.currentPosition.coerceAtLeast(0L)
                val dur = p.duration

                if (dur > 0 && !isUserSeekingRedBar) {
                    sbAppRedSeekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                    sbAppRedSeekBar.secondaryProgress = (p.bufferedPercentage * 10).coerceIn(0, 1000)
                    tvAppElapsed.text = WatchRoomUtils.formatTimeMs(pos)
                    tvAppDuration.text = WatchRoomUtils.formatTimeMs(dur)
                }

                subtitleManager.updateSubtitleTick(pos, p.isPlaying)
            }
        }
    }

    private fun formatShortQualityLogo(raw: String): String {
        return when {
            raw.contains("2160") || raw.contains("4K", true) -> "4K"
            raw.contains("1080") || raw.contains("FHD", true) -> "FHD"
            raw.contains("720") || raw.contains("HD", true) -> "HD"
            raw.contains("480") || raw.contains("SD", true) -> "SD"
            else -> "FHD"
        }
    }

    fun updateServerPillText(text: String) {
        if (this::btnAppServerPill.isInitialized) {
            // Keep clean icon-only square button matching Movie Player top overlay
            btnAppServerPill.text = ""
            btnAppServerPill.contentDescription = text.trim().ifBlank { hostContext.getString(R.string.wt_menu_server) }
        }
    }

    fun updateQualityPillText(text: String) {
        if (this::btnAppQualityPill.isInitialized) {
            btnAppQualityPill.text = formatShortQualityLogo(text)
        }
    }

    fun updatePlayerTitleText(title: String) {
        if (this::tvAppPlayerTitle.isInitialized) {
            tvAppPlayerTitle.text = title
        }
    }

    fun enterMiniPipMode() {
        val act = hostActivity
        if (act != null &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            act.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            try {
                val appOps = act.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager
                val allowed = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    appOps?.unsafeCheckOpNoThrow(
                        android.app.AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                        android.os.Process.myUid(),
                        act.packageName
                    ) == android.app.AppOpsManager.MODE_ALLOWED
                } else true

                if (allowed) {
                    onPictureInPictureModeChanged(true)
                    val params = android.app.PictureInPictureParams.Builder()
                        .setAspectRatio(android.util.Rational(16, 9))
                        .build()
                    val entered = act.enterPictureInPictureMode(params)
                    if (entered) return
                    onPictureInPictureModeChanged(false)
                }
            } catch (_: Exception) {
                onPictureInPictureModeChanged(false)
            }
        }
        toggleAspectRatio()
    }

    fun onPictureInPictureModeChanged(inPip: Boolean) {
        isInPipMode = inPip
        val roomTopBar = rootView.findViewById<View>(com.primeott.app.R.id.roomTopBar)
        val roomInfoRow = rootView.findViewById<View>(com.primeott.app.R.id.roomInfoRow)
        val participantsRow = rootView.findViewById<View>(com.primeott.app.R.id.participantsScrollRow)
        val chatPanel = rootView.findViewById<View>(com.primeott.app.R.id.chatPanelContainer)
        val lp = playerFrameContainer.layoutParams as? ViewGroup.MarginLayoutParams

        if (inPip) {
            if (lp != null) {
                if (originalPlayerHeightPx == 0 && lp.height > 0) originalPlayerHeightPx = lp.height
                if (savedMarginStart < 0) {
                    savedMarginStart = lp.marginStart
                    savedMarginEnd = lp.marginEnd
                }
            }
            if (this::appCustomControlsOverlay.isInitialized) {
                appCustomControlsOverlay.removeCallbacks(autoHideControlsRunnable)
                appCustomControlsOverlay.visibility = View.GONE
            }
            roomTopBar?.visibility = View.GONE
            roomInfoRow?.visibility = View.GONE
            participantsRow?.visibility = View.GONE
            chatPanel?.visibility = View.GONE
            (hostActivity as? com.primeott.app.MainActivity)?.setBottomNavVisible(false)
            playerFrameContainer.clipToOutline = false
            playerFrameContainer.invalidateOutline()
            if (lp != null) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                if (lp is LinearLayout.LayoutParams) lp.weight = 1f
                lp.marginStart = 0
                lp.marginEnd = 0
                playerFrameContainer.layoutParams = lp
            }
            playerFrameContainer.requestLayout()
        } else {
            if (!isFullscreenPlayer) {
                roomTopBar?.visibility = View.VISIBLE
                roomInfoRow?.visibility = View.VISIBLE
                participantsRow?.visibility = View.VISIBLE
                chatPanel?.visibility = View.VISIBLE
                playerFrameContainer.clipToOutline = true
                playerFrameContainer.invalidateOutline()
                if (lp != null) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    lp.height = if (originalPlayerHeightPx > 0) originalPlayerHeightPx else WatchRoomUtils.dp(hostContext, 220)
                    if (lp is LinearLayout.LayoutParams) lp.weight = 0f
                    lp.marginStart = if (savedMarginStart >= 0) savedMarginStart else WatchRoomUtils.dp(hostContext, 12)
                    lp.marginEnd = if (savedMarginEnd >= 0) savedMarginEnd else WatchRoomUtils.dp(hostContext, 12)
                    playerFrameContainer.layoutParams = lp
                }
                playerFrameContainer.requestLayout()
            }
            showControlsWithFade()
        }
    }

    fun applyActiveVideoScale(showHud: Boolean = false) {
        val mode = screenSizeModes.getOrElse(currentResizeModeIndex) { screenSizeModes[0] }
        watchPlayerView.resizeMode = mode.exoResizeMode
        liveTvPlayerEngine.setVideoScaleType(mode.vlcScaleType, mode.fillExactBounds)
        if (showHud) {
            tvSizeHud?.let { hud ->
                hud.removeCallbacks(hideSizeHudRunnable)
                hud.animate().cancel()
                hud.alpha = 1f
                hud.text = hostContext.getString(mode.labelRes)
                hud.visibility = View.VISIBLE
                hud.postDelayed(hideSizeHudRunnable, 1400L)
            }
        }
    }

    fun syncActiveVideoSurface() {
        applyActiveVideoScale(showHud = false)
        if (isUsingLiveVlc()) {
            playerFrameContainer.post { liveTvPlayerEngine.syncVideoSurfaceNow() }
            playerFrameContainer.postDelayed({ liveTvPlayerEngine.syncVideoSurfaceNow() }, 180L)
        }
    }

    fun toggleAspectRatio() {
        currentResizeModeIndex = (currentResizeModeIndex + 1) % screenSizeModes.size
        applyActiveVideoScale(showHud = true)
    }

    fun setBuffering(buffering: Boolean) {
        if (!this::pbAppCenterBuffering.isInitialized) return
        if (buffering) {
            ivAppCenterPlayPause.visibility = View.INVISIBLE
            pbAppCenterBuffering.visibility = View.VISIBLE
        } else {
            pbAppCenterBuffering.visibility = View.GONE
            ivAppCenterPlayPause.visibility = View.VISIBLE
        }
    }

    fun updatePlayPauseIcon(isPlaying: Boolean) {
        if (!this::ivAppCenterPlayPause.isInitialized) return
        ivAppCenterPlayPause.setImageDrawable(VectorIcons.createPlayPauseIcon(hostContext, isPlaying = isPlaying))
        onPlayStateTextUpdate(isPlaying)
    }

    fun resetProgressUI() {
        if (!this::tvAppElapsed.isInitialized) return
        tvAppElapsed.text = "00:00"
        tvAppDuration.text = "00:00"
        sbAppRedSeekBar.progress = 0
        subtitleManager.resetSubtitles()
    }

    fun updateSeekProgressUI(newPos: Long, dur: Long) {
        if (dur > 0 && this::sbAppRedSeekBar.isInitialized) {
            sbAppRedSeekBar.progress = ((newPos * 1000L) / dur).toInt().coerceIn(0, 1000)
            tvAppElapsed.text = WatchRoomUtils.formatTimeMs(newPos)
        }
    }

    private fun pulseCircleFeedback(circleView: View) {
        circleView.animate().cancel()
        circleView.alpha = 0.95f
        circleView.scaleX = 0.78f
        circleView.scaleY = 0.78f
        circleView.animate()
            .scaleX(1.08f)
            .scaleY(1.08f)
            .alpha(0f)
            .setDuration(300L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun showControlsWithFade() {
        if (!this::appCustomControlsOverlay.isInitialized) return
        appCustomControlsOverlay.removeCallbacks(autoHideControlsRunnable)
        appCustomControlsOverlay.animate().cancel()
        if (!appCustomControlsOverlay.isVisible) {
            appCustomControlsOverlay.alpha = 0f
            appCustomControlsOverlay.visibility = View.VISIBLE
        }
        appCustomControlsOverlay.animate().alpha(1f).setDuration(200L).start()
        scheduleAutoHideControls()
    }

    fun hideControlsSmoothly() {
        if (!this::appCustomControlsOverlay.isInitialized) return
        appCustomControlsOverlay.removeCallbacks(autoHideControlsRunnable)
        if (!appCustomControlsOverlay.isVisible) return
        appCustomControlsOverlay.animate().cancel()
        appCustomControlsOverlay.animate()
            .alpha(0f)
            .setDuration(200L)
            .withEndAction {
                appCustomControlsOverlay.visibility = View.GONE
                appCustomControlsOverlay.alpha = 1f
            }
            .start()
    }

    fun resetAutoHideControls() {
        if (!this::appCustomControlsOverlay.isInitialized) return
        appCustomControlsOverlay.removeCallbacks(autoHideControlsRunnable)
        if (!appCustomControlsOverlay.isVisible || appCustomControlsOverlay.alpha < 0.9f) {
            showControlsWithFade()
        } else {
            scheduleAutoHideControls()
        }
    }

    fun scheduleAutoHideControls() {
        if (!this::appCustomControlsOverlay.isInitialized) return
        appCustomControlsOverlay.removeCallbacks(autoHideControlsRunnable)
        if (isActivePlayerPlaying() && !isUserSeekingRedBar) {
            appCustomControlsOverlay.postDelayed(autoHideControlsRunnable, 3400L)
        }
    }

    private var savedMarginStart = -1
    private var savedMarginEnd = -1
    private var fullscreenChatToastView: LinearLayout? = null
    private var fullscreenChatToastText: TextView? = null
    private val hideFullscreenChatToastRunnable = Runnable {
        fullscreenChatToastView?.let { toast ->
            toast.animate().cancel()
            toast.animate()
                .alpha(0f)
                .setDuration(320L)
                .withEndAction { toast.visibility = View.GONE }
                .start()
        }
    }

    fun showFullscreenChatNotification(senderName: String, messageText: String) {
        if (!isFullscreenPlayer || isDestroyed) return
        val toast = fullscreenChatToastView ?: run {
            val dp = { v: Int -> WatchRoomUtils.dp(hostContext, v) }
            val pill = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = WatchRoomUtils.makeRoundedBg(
                    hostContext,
                    Color.parseColor("#A60A0F1A"),
                    18f,
                    Color.parseColor("#33FFFFFF"),
                    1f
                )
                setPadding(dp(10), dp(6), dp(12), dp(6))
                elevation = dp(6).toFloat()
                visibility = View.GONE
                setOnClickListener { toggleFullscreen(false) }
            }
            val dot = View(hostContext).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#FF2A36"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(7) }
            }
            val tv = TextView(hostContext).apply {
                setTextColor(Color.parseColor("#F1F5F9"))
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(220)
            }
            pill.addView(dot)
            pill.addView(tv)
            val params = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                topMargin = dp(12)
                marginStart = dp(14)
            }
            playerFrameContainer.addView(pill, params)
            fullscreenChatToastView = pill
            fullscreenChatToastText = tv
            pill
        }

        val cleanSender = senderName.trim().take(18)
        val cleanText = messageText.trim().replace("\n", " ")
        fullscreenChatToastText?.text = "$cleanSender: $cleanText"

        toast.removeCallbacks(hideFullscreenChatToastRunnable)
        toast.animate().cancel()
        toast.visibility = View.VISIBLE
        toast.alpha = 0f
        toast.translationY = -WatchRoomUtils.dp(hostContext, 8).toFloat()
        toast.animate()
            .alpha(0.92f)
            .translationY(0f)
            .setDuration(180L)
            .start()
        toast.postDelayed(hideFullscreenChatToastRunnable, 2800L)
    }

    fun toggleFullscreen(enterFullscreen: Boolean) {
        applyFullscreenMode(enterFullscreen, changeOrientation = true)
    }

    fun applyFullscreenMode(enterFullscreen: Boolean, changeOrientation: Boolean) {
        val act = hostActivity ?: return
        isFullscreenPlayer = enterFullscreen
        if (this::btnAppFullscreenToggle.isInitialized) {
            btnAppFullscreenToggle.setImageDrawable(VectorIcons.createFullscreenIcon(hostContext, isFullscreen = enterFullscreen))
        }

        val lp = playerFrameContainer.layoutParams as? ViewGroup.MarginLayoutParams
        if (lp != null) {
            if (originalPlayerHeightPx == 0 && lp.height > 0) {
                originalPlayerHeightPx = lp.height
            }
            if (savedMarginStart < 0) {
                savedMarginStart = lp.marginStart
                savedMarginEnd = lp.marginEnd
            }
        }

        val rootWatch = rootView.findViewById<View>(com.primeott.app.R.id.rootWatchTogether) ?: rootView
        val activeContainer = rootView.findViewById<View>(com.primeott.app.R.id.layoutActiveRoomContainer)
        val roomTopBar = rootView.findViewById<View>(com.primeott.app.R.id.roomTopBar)
        val roomInfoRow = rootView.findViewById<View>(com.primeott.app.R.id.roomInfoRow)
        val participantsRow = rootView.findViewById<View>(com.primeott.app.R.id.participantsScrollRow)
        val chatPanel = rootView.findViewById<View>(com.primeott.app.R.id.chatPanelContainer)

        val insetsController = WindowInsetsControllerCompat(act.window, act.window.decorView)

        if (enterFullscreen) {
            if (changeOrientation) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            roomTopBar?.visibility = View.GONE
            roomInfoRow?.visibility = View.GONE
            participantsRow?.visibility = View.GONE
            chatPanel?.visibility = View.GONE
            (act as? com.primeott.app.MainActivity)?.setBottomNavVisible(false)

            rootWatch.setBackgroundColor(Color.BLACK)
            rootWatch.setPadding(0, 0, 0, 0)
            activeContainer?.setPadding(0, 0, 0, 0)

            WindowCompat.setDecorFitsSystemWindows(act.window, false)
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                val attrs = act.window.attributes
                attrs.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                act.window.attributes = attrs
            }

            // Fill 100% of phone screen edge-to-edge for Movies, Series, and Live TV channels (Fill mode = index 1)
            currentResizeModeIndex = 1
            watchPlayerView.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            playerFrameContainer.clipToOutline = false
            playerFrameContainer.invalidateOutline()
            if (lp != null) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                if (lp is LinearLayout.LayoutParams) lp.weight = 1f
                lp.marginStart = 0
                lp.marginEnd = 0
                lp.topMargin = 0
                lp.bottomMargin = 0
                playerFrameContainer.layoutParams = lp
            }
            playerFrameContainer.requestLayout()
            syncActiveVideoSurface()
            // Start clean without any controls cluttering the video
            hideControlsSmoothly()
        } else {
            if (changeOrientation) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                rootView.postDelayed({
                    if (!isDestroyed && !isFullscreenPlayer) {
                        runCatching { act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
                    }
                }, 1500L)
            }
            fullscreenChatToastView?.let {
                it.removeCallbacks(hideFullscreenChatToastRunnable)
                it.animate().cancel()
                it.visibility = View.GONE
            }
            rootWatch.setBackgroundResource(com.primeott.app.R.drawable.wt_bg_screen)
            roomTopBar?.visibility = View.VISIBLE
            roomInfoRow?.visibility = View.VISIBLE
            participantsRow?.visibility = View.VISIBLE
            chatPanel?.visibility = View.VISIBLE

            WindowCompat.setDecorFitsSystemWindows(act.window, true)
            insetsController.show(WindowInsetsCompat.Type.systemBars())

            currentResizeModeIndex = 0

            playerFrameContainer.clipToOutline = true
            playerFrameContainer.invalidateOutline()
            if (lp != null) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                lp.height = if (originalPlayerHeightPx > 0) originalPlayerHeightPx else WatchRoomUtils.dp(hostContext, 220)
                if (lp is LinearLayout.LayoutParams) lp.weight = 0f
                lp.marginStart = if (savedMarginStart >= 0) savedMarginStart else WatchRoomUtils.dp(hostContext, 12)
                lp.marginEnd = if (savedMarginEnd >= 0) savedMarginEnd else WatchRoomUtils.dp(hostContext, 12)
                playerFrameContainer.layoutParams = lp
            }
            playerFrameContainer.requestLayout()
            syncActiveVideoSurface()
        }
    }

    private fun showServersPopup() {
        val providers = if (isUsingLiveVlc()) {
            liveTvPlayerEngine.getSources().ifEmpty { getProviderTargets() }
        } else {
            getProviderTargets().ifEmpty { playerEngine.getSources() }
        }
        if (providers.isEmpty()) {
            Toast.makeText(hostContext, hostContext.getString(R.string.wt_server_active), Toast.LENGTH_SHORT).show()
            return
        }

        val dialog = Dialog(hostContext)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = WatchRoomUtils.dp(hostContext, 275)
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = WatchRoomUtils.makeRoundedBg(hostContext, Color.parseColor("#EE10131A"), 18f, Color.parseColor("#33FFFFFF"), 1f)
            setPadding(WatchRoomUtils.dp(hostContext, 18), WatchRoomUtils.dp(hostContext, 16), WatchRoomUtils.dp(hostContext, 18), WatchRoomUtils.dp(hostContext, 14))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val header = TextView(hostContext).apply {
            text = "Servers"
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(WatchRoomUtils.dp(hostContext, 4), 0, WatchRoomUtils.dp(hostContext, 4), WatchRoomUtils.dp(hostContext, 10))
        }
        card.addView(header)

        val scroll = ScrollView(hostContext)
        val listCol = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listCol)
        card.addView(scroll)

        val currentIdx = getCurrentProviderIndex()
        providers.forEachIndexed { idx, srv ->
            val isSel = idx == currentIdx
            val row = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = if (isSel) WatchRoomUtils.makeRoundedBg(hostContext, Color.parseColor("#26FFFFFF"), 10f, Color.parseColor("#55FFFFFF"), 1f) else null
                setPadding(WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10), WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10))
                setOnClickListener {
                    dialog.dismiss()
                    onServerSelected(idx, srv)
                }
            }
            val nameTv = TextView(hostContext).apply {
                text = srv.label.ifBlank { "REYZO ${idx + 1}" }
                setTextColor(if (isSel) Color.WHITE else Color.parseColor("#CBD5E1"))
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(nameTv)
            if (isSel) {
                val ivCheck = ImageView(hostContext).apply {
                    setImageDrawable(VectorIcons.createCheckMarkIcon(hostContext, Color.WHITE))
                    layoutParams = LinearLayout.LayoutParams(WatchRoomUtils.dp(hostContext, 16), WatchRoomUtils.dp(hostContext, 16))
                }
                row.addView(ivCheck)
            }
            listCol.addView(row)
        }

        dialog.setContentView(card)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showQualityPopup() {
        val dialog = Dialog(hostContext)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = WatchRoomUtils.dp(hostContext, 260)
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = WatchRoomUtils.makeRoundedBg(hostContext, Color.parseColor("#EE10131A"), 18f, Color.parseColor("#33FFFFFF"), 1f)
            setPadding(WatchRoomUtils.dp(hostContext, 18), WatchRoomUtils.dp(hostContext, 16), WatchRoomUtils.dp(hostContext, 18), WatchRoomUtils.dp(hostContext, 14))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val header = TextView(hostContext).apply {
            text = "Quality"
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(WatchRoomUtils.dp(hostContext, 4), 0, WatchRoomUtils.dp(hostContext, 4), WatchRoomUtils.dp(hostContext, 10))
        }
        card.addView(header)

        if (isUsingLiveVlc()) {
            val activeSrc = liveTvPlayerEngine.getSources().getOrNull(liveTvPlayerEngine.getCurrentIndex())
            val selectedKey = liveTvPlayerEngine.getSelectedQualityKey()
            val detectedBadge = liveTvPlayerEngine.getCurrentQualityBadge().ifBlank { "AUTO" }

            val isAutoSel = selectedKey == "AUTO"
            card.addView(TextView(hostContext).apply {
                text = "Auto ($detectedBadge)"
                setTextColor(if (isAutoSel) Color.WHITE else Color.parseColor("#CBD5E1"))
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                background = if (isAutoSel) WatchRoomUtils.makeRoundedBg(hostContext, Color.parseColor("#26FFFFFF"), 10f, Color.parseColor("#55FFFFFF"), 1f) else null
                setPadding(WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10), WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10))
                setOnClickListener {
                    liveTvPlayerEngine.selectQualityForCurrentServer("AUTO", null)
                    updateQualityPillText("  $detectedBadge")
                    dialog.dismiss()
                }
            })

            activeSrc?.qualities?.forEach { qOpt ->
                val isSel = selectedKey.equals(qOpt.label, ignoreCase = true)
                card.addView(TextView(hostContext).apply {
                    text = qOpt.label
                    setTextColor(if (isSel) Color.WHITE else Color.parseColor("#CBD5E1"))
                    textSize = 13.5f
                    setTypeface(typeface, Typeface.BOLD)
                    background = if (isSel) WatchRoomUtils.makeRoundedBg(hostContext, Color.parseColor("#26FFFFFF"), 10f, Color.parseColor("#55FFFFFF"), 1f) else null
                    setPadding(WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10), WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10))
                    setOnClickListener {
                        liveTvPlayerEngine.selectQualityForCurrentServer(qOpt.label, qOpt.url)
                        updateQualityPillText("  ${qOpt.label}")
                        dialog.dismiss()
                    }
                })
            }

            dialog.setContentView(card)
            dialog.show()
            dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
            return
        }

        val realQualities = playerEngine.getAvailableQualityTracks()
        val detectedBadge = playerEngine.getCurrentDetectedQualityLabel()

        val isAutoSelected = selectedQualityHeight == null
        val autoRow = TextView(hostContext).apply {
            text = "Auto ($detectedBadge)"
            setTextColor(if (isAutoSelected) Color.WHITE else Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            background = if (isAutoSelected) WatchRoomUtils.makeRoundedBg(hostContext, Color.parseColor("#26FFFFFF"), 10f, Color.parseColor("#55FFFFFF"), 1f) else null
            setPadding(WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10), WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10))
            setOnClickListener {
                selectedQualityHeight = null
                playerEngine.selectVideoQualityHeight(null)
                updateQualityPillText("  $detectedBadge")
                dialog.dismiss()
            }
        }
        card.addView(autoRow)

        realQualities.forEach { qTrack ->
            val qLabel = when {
                qTrack.height >= 2160 -> "4K Ultra HD (2160p)"
                qTrack.height >= 1080 -> "Full HD (1080p)"
                qTrack.height >= 720 -> "HD (720p)"
                qTrack.height >= 480 -> "SD (480p)"
                else -> "${qTrack.height}p"
            }
            val isSel = selectedQualityHeight == qTrack.height
            val row = TextView(hostContext).apply {
                text = qLabel
                setTextColor(if (isSel) Color.WHITE else Color.parseColor("#CBD5E1"))
                textSize = 13.5f
                setTypeface(typeface, Typeface.BOLD)
                background = if (isSel) WatchRoomUtils.makeRoundedBg(hostContext, Color.parseColor("#26FFFFFF"), 10f, Color.parseColor("#55FFFFFF"), 1f) else null
                setPadding(WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10), WatchRoomUtils.dp(hostContext, 12), WatchRoomUtils.dp(hostContext, 10))
                setOnClickListener {
                    selectedQualityHeight = qTrack.height
                    playerEngine.selectVideoQualityHeight(qTrack.height)
                    updateQualityPillText("  ${qTrack.height}p")
                    dialog.dismiss()
                }
            }
            card.addView(row)
        }

        dialog.setContentView(card)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun openServerPicker() { showServersPopup() }
    fun openQualityPicker() { showQualityPopup() }
    fun openSubtitlesPicker() { subtitleManager.showSubtitlesDialog(getCurrentStreamId()) }
    fun togglePipAspect() { toggleAspectRatio() }

    fun release() {
        isDestroyed = true
        progressTickJob?.cancel()
        tvSizeHud?.removeCallbacks(hideSizeHudRunnable)
        if (this::appCustomControlsOverlay.isInitialized) {
            appCustomControlsOverlay.removeCallbacks(autoHideControlsRunnable)
        }
    }
}