package com.primeott.app.presentation.detail

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.Dialog
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Rational
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.primeott.app.R
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.domain.model.SubtitleCue
import com.primeott.app.domain.model.SubtitleTrack
import com.primeott.app.presentation.player.PrimePlayerEngine
import com.primeott.app.presentation.player.SubtitleEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@OptIn(UnstableApi::class)
class MovieInlinePlayerController(
    private val activity: AppCompatActivity,
    private val scope: LifecycleCoroutineScope,
    private val fontBold: Typeface,
    private val fontRegular: Typeface,
    private val onMinimizeToCover: () -> Unit,
    private val onFullscreenChanged: (Boolean) -> Unit,
    private val onServerSelected: (Int, StreamSource) -> Unit,
    private val onRequestRefreshSubtitles: (onResult: (List<SubtitleTrack>) -> Unit) -> Unit,
    private val onDownloadSubtitleTrack: suspend (SubtitleTrack) -> List<SubtitleCue>,
    private val onPickLocalSubtitleFile: () -> Unit,
    private val onSaveProgressTick: (positionMs: Long, durationMs: Long) -> Unit,
    private val onRetryPlayback: () -> Unit = {},
    private val onNextEpisodeRequested: (() -> Unit)? = null
) {

    companion object {
        private const val PREFS_SUB_STYLE = "prime_sub_style_prefs"
        private const val DOUBLE_TAP_SEEK_MS = 10_000L
    }

    lateinit var playerContainer: FrameLayout
        private set
    lateinit var playerView: PlayerView
        private set

    private lateinit var tvSubtitleOverlay: TextView
    private lateinit var vTopEdgeSoftGradient: View
    private lateinit var vBottomPlayerSeparator: View

    private lateinit var unobtrusiveBufferingPill: FrameLayout
    private lateinit var doubleTapLeftFeedback: LinearLayout
    private lateinit var tvDoubleTapLeftLabel: TextView
    private lateinit var doubleTapRightFeedback: LinearLayout
    private lateinit var tvDoubleTapRightLabel: TextView
    private lateinit var swipeSeekCard: LinearLayout
    private lateinit var tvSwipeSeekTarget: TextView
    private lateinit var tvSwipeSeekDelta: TextView

    private lateinit var controlsOverlay: FrameLayout
    private lateinit var btnMinimizePlayer: ImageView
    private lateinit var tvTopPlayerTitle: TextView
    private lateinit var btnTopPip: ImageView
    private lateinit var btnTopLock: ImageView
    private lateinit var btnTopServerOnly: TextView
    private lateinit var btnTopQualityOnly: TextView
    private lateinit var btnTopSubtitles: ImageView

    private lateinit var btnRewind15Container: FrameLayout
    private lateinit var btnRewind15BgCircle: View
    private lateinit var btnRewind15: ImageView

    private lateinit var centerActionSlot: FrameLayout
    private lateinit var btnCenterPlayPauseBgCircle: View
    private lateinit var btnCenterPlayPause: ImageView
    private lateinit var centerBufferingSpinner: ProgressBar

    private lateinit var btnForward15Container: FrameLayout
    private lateinit var btnForward15BgCircle: View
    private lateinit var btnForward15: ImageView

    private lateinit var holdSpeed2xPill: LinearLayout
    private lateinit var btnSkipIntro: LinearLayout
    private lateinit var btnFloatingNextEpisode: LinearLayout

    private lateinit var gestureIndicatorCard: LinearLayout
    private lateinit var ivGestureIcon: ImageView
    private lateinit var pbGestureLevel: ProgressBar
    private lateinit var tvGesturePercent: TextView

    private lateinit var playerErrorOverlay: LinearLayout
    private lateinit var tvPlayerErrorTitle: TextView
    private lateinit var btnPlayerErrorRetry: TextView
    private lateinit var btnPlayerErrorServers: TextView

    private lateinit var vServerBlackShutter: View
    private lateinit var tvServerSwitchingPill: TextView
    private var currentActiveServerName: String = "Server 1"

    private lateinit var tvElapsed: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var tvDuration: TextView
    private lateinit var btnInlineFullscreen: ImageView
    private lateinit var fullscreenBottomActionsRow: LinearLayout
    private lateinit var btnBottomSubtitles: LinearLayout
    private lateinit var btnBottomAudio: LinearLayout
    private lateinit var btnBottomSpeed: LinearLayout
    private lateinit var tvBottomSpeedLabel: TextView
    private lateinit var btnBottomAspect: LinearLayout
    private lateinit var tvBottomAspectLabel: TextView
    private lateinit var btnBottomNextEpisode: LinearLayout
    private lateinit var btnUnlockScreenOnly: LinearLayout

    var isFullscreen: Boolean = false
        private set
    private var isInPipMode: Boolean = false
    private var isControlsLocked: Boolean = false
    private var isUserSeeking: Boolean = false
    private var isHold2xActive: Boolean = false
    private var isBufferingNow: Boolean = true
    private var hasRenderedInitialFrameForStream: Boolean = false
    private var hasNextEpisodeAvailable: Boolean = false
    private var currentPlaybackSpeed: Float = 1.0f

    private var dynamicThemeAccentColor: Int = "#E50914".toColorInt()

    private var isCurrentMediaSeries: Boolean = false
    private var detectedIntroStartMs: Long = -1L
    private var detectedIntroEndMs: Long = -1L
    private var hasSkippedIntroForCurrentMedia: Boolean = false
    private var selectedQualityHeight: Int? = null

    private var availableSubtitles: List<SubtitleTrack> = emptyList()
    private var activeSubtitleCues: List<SubtitleCue> = emptyList()
    private var selectedSubtitleId: String = ""
    private var subtitleOffsetMs: Long = 0L
    private var subtitleTextSizeSp: Float = 16f
    private var subtitleTextColor: Int = Color.WHITE
    private var subtitleBgAlpha: Int = 0
    private var subtitleExtraLiftDp: Int = 0

    private var resizeModeIndex: Int = 0
    private val resizeModes = listOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_FILL,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    )
    private val resizeLabels = listOf("Fit", "Stretch", "Zoom")

    private var progressJob: Job? = null
    private var lastSavedTick: Int = 0
    private var attachedPlayer: Player? = null
    private var currentProvidersProvider: () -> List<StreamSource> = { emptyList() }
    private var currentProviderIdxProvider: () -> Int = { 0 }

    private val audioManager: AudioManager by lazy {
        activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    // 0 = none, 1 = left brightness, 2 = right volume, 3 = horizontal seek
    private var swipeMode: Int = 0
    private var swipeStartY: Float = 0f
    private var swipeStartX: Float = 0f
    private var initialBrightness: Float = 0.6f
    private var initialVolume: Float = 0f
    private var currentGestureValue: Float = 0f
    private var swipeSeekBasePosMs: Long = 0L
    private var swipeSeekTargetMs: Long = 0L

    private var doubleTapAccumulatedSecs: Int = 0
    private var doubleTapLastDirection: Int = 0 // -1 left, +1 right
    private var doubleTapLastTimeMs: Long = 0L

    private val playerStateListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayPauseVectorIcon(isPlaying)
            if (isPlaying && attachedPlayer?.playbackState == Player.STATE_READY) {
                setBufferingState(false)
                scheduleAutoHideIfPlaying()
            } else if (!isPlaying) {
                controlsOverlay.removeCallbacks(autoHideRunnable)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    setBufferingState(true)
                }
                Player.STATE_READY -> {
                    setBufferingState(false)
                    playerErrorOverlay.visibility = View.GONE
                    val playing = attachedPlayer?.isPlaying == true
                    updatePlayPauseVectorIcon(playing)
                    if (playing) {
                        scheduleAutoHideIfPlaying()
                    }
                }
                Player.STATE_ENDED -> {
                    setBufferingState(false)
                    updatePlayPauseVectorIcon(false)
                    if (hasNextEpisodeAvailable && !isInPipMode) {
                        showFloatingNextEpisodePill()
                    }
                }
                Player.STATE_IDLE -> {}
            }
        }
    }

    private val autoHideRunnable = Runnable {
        if (!isBufferingNow && attachedPlayer?.isPlaying == true && !isUserSeeking) {
            hideControlsSmoothly()
        }
    }

    private val hideGestureIndicatorRunnable = Runnable {
        gestureIndicatorCard.animate()
            .alpha(0f)
            .setDuration(160L)
            .withEndAction { gestureIndicatorCard.visibility = View.GONE }
            .start()
    }

    private val hideDoubleTapLeftRunnable = Runnable {
        doubleTapLeftFeedback.animate()
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                doubleTapLeftFeedback.visibility = View.GONE
                doubleTapAccumulatedSecs = 0
                doubleTapLastDirection = 0
            }
            .start()
    }

    private val hideDoubleTapRightRunnable = Runnable {
        doubleTapRightFeedback.animate()
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                doubleTapRightFeedback.visibility = View.GONE
                doubleTapAccumulatedSecs = 0
                doubleTapLastDirection = 0
            }
            .start()
    }

    private fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).toInt()
    private fun dpF(value: Float): Float = value * activity.resources.displayMetrics.density

    private fun computeInline16By9HeightPx(): Int {
        if (com.primeott.app.presentation.common.DeviceDisplayUtils.isLargeScreen(activity)) {
            return com.primeott.app.presentation.common.DeviceDisplayUtils.adaptivePlayerHeightPx(activity, 220)
        }
        val screenW = min(
            activity.resources.displayMetrics.widthPixels,
            activity.resources.displayMetrics.heightPixels
        )
        return ((screenW * 9f) / 16f).toInt().coerceIn(dp(205), dp(250))
    }

    private fun readRealSystemBrightness(): Float {
        val winBright = activity.window.attributes.screenBrightness
        if (winBright in 0.01f..1.0f) return winBright
        return runCatching {
            val sysVal = Settings.System.getInt(
                activity.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                140
            )
            (sysVal / 255f).coerceIn(0.05f, 1.0f)
        }.getOrDefault(0.55f)
    }

    private fun makeRoundedBg(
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

    fun bindFromXml(rootPlayerFrame: FrameLayout) {
        val prefs = activity.getSharedPreferences(PREFS_SUB_STYLE, Context.MODE_PRIVATE)
        subtitleTextSizeSp = prefs.getFloat("sub_size_sp", 16f).coerceIn(12f, 28f)
        subtitleTextColor = prefs.getInt("sub_text_color", Color.WHITE)
        subtitleBgAlpha = prefs.getInt("sub_bg_alpha", 0)
        subtitleExtraLiftDp = prefs.getInt("sub_extra_lift_dp", 0).coerceIn(-10, 90)

        playerContainer = rootPlayerFrame
        playerView = rootPlayerFrame.findViewById(R.id.playerView)
        vTopEdgeSoftGradient = rootPlayerFrame.findViewById(R.id.vTopEdgeSoftGradient)
        tvSubtitleOverlay = rootPlayerFrame.findViewById(R.id.tvSubtitleOverlay)

        unobtrusiveBufferingPill = rootPlayerFrame.findViewById(R.id.unobtrusiveBufferingPill)
        doubleTapLeftFeedback = rootPlayerFrame.findViewById(R.id.doubleTapLeftFeedback)
        tvDoubleTapLeftLabel = rootPlayerFrame.findViewById(R.id.tvDoubleTapLeftLabel)
        doubleTapRightFeedback = rootPlayerFrame.findViewById(R.id.doubleTapRightFeedback)
        tvDoubleTapRightLabel = rootPlayerFrame.findViewById(R.id.tvDoubleTapRightLabel)
        swipeSeekCard = rootPlayerFrame.findViewById(R.id.swipeSeekCard)
        tvSwipeSeekTarget = rootPlayerFrame.findViewById(R.id.tvSwipeSeekTarget)
        tvSwipeSeekDelta = rootPlayerFrame.findViewById(R.id.tvSwipeSeekDelta)

        holdSpeed2xPill = rootPlayerFrame.findViewById(R.id.holdSpeed2xPill)
        gestureIndicatorCard = rootPlayerFrame.findViewById(R.id.gestureIndicatorCard)
        ivGestureIcon = rootPlayerFrame.findViewById(R.id.ivGestureIcon)
        pbGestureLevel = rootPlayerFrame.findViewById(R.id.pbGestureLevel)
        tvGesturePercent = rootPlayerFrame.findViewById(R.id.tvGesturePercent)
        btnSkipIntro = rootPlayerFrame.findViewById(R.id.btnSkipIntro)
        btnFloatingNextEpisode = rootPlayerFrame.findViewById(R.id.btnFloatingNextEpisode)

        controlsOverlay = rootPlayerFrame.findViewById(R.id.controlsOverlay)
        btnMinimizePlayer = rootPlayerFrame.findViewById(R.id.btnMinimizePlayer)
        tvTopPlayerTitle = rootPlayerFrame.findViewById(R.id.tvTopPlayerTitle)
        btnTopServerOnly = rootPlayerFrame.findViewById(R.id.btnTopServerOnly)
        btnTopQualityOnly = rootPlayerFrame.findViewById(R.id.btnTopQualityOnly)
        btnTopSubtitles = rootPlayerFrame.findViewById(R.id.btnTopSubtitles)
        btnTopPip = rootPlayerFrame.findViewById(R.id.btnTopPip)
        btnTopLock = rootPlayerFrame.findViewById(R.id.btnTopLock)

        btnRewind15Container = rootPlayerFrame.findViewById(R.id.btnRewind15Container)
        btnRewind15BgCircle = rootPlayerFrame.findViewById(R.id.btnRewind15BgCircle)
        btnRewind15 = rootPlayerFrame.findViewById(R.id.btnRewind15)

        centerActionSlot = rootPlayerFrame.findViewById(R.id.centerActionSlot)
        btnCenterPlayPauseBgCircle = rootPlayerFrame.findViewById(R.id.btnCenterPlayPauseBgCircle)
        btnCenterPlayPause = rootPlayerFrame.findViewById(R.id.btnCenterPlayPause)
        centerBufferingSpinner = rootPlayerFrame.findViewById(R.id.centerBufferingSpinner)

        btnForward15Container = rootPlayerFrame.findViewById(R.id.btnForward15Container)
        btnForward15BgCircle = rootPlayerFrame.findViewById(R.id.btnForward15BgCircle)
        btnForward15 = rootPlayerFrame.findViewById(R.id.btnForward15)

        tvElapsed = rootPlayerFrame.findViewById(R.id.tvElapsed)
        seekBar = rootPlayerFrame.findViewById(R.id.seekBar)
        tvDuration = rootPlayerFrame.findViewById(R.id.tvDuration)
        btnInlineFullscreen = rootPlayerFrame.findViewById(R.id.btnInlineFullscreen)
        fullscreenBottomActionsRow = rootPlayerFrame.findViewById(R.id.fullscreenBottomActionsRow)
        btnBottomSubtitles = rootPlayerFrame.findViewById(R.id.btnBottomSubtitles)
        btnBottomAudio = rootPlayerFrame.findViewById(R.id.btnBottomAudio)
        btnBottomSpeed = rootPlayerFrame.findViewById(R.id.btnBottomSpeed)
        tvBottomSpeedLabel = rootPlayerFrame.findViewById(R.id.tvBottomSpeedLabel)
        btnBottomAspect = rootPlayerFrame.findViewById(R.id.btnBottomAspect)
        tvBottomAspectLabel = rootPlayerFrame.findViewById(R.id.tvBottomAspectLabel)
        btnBottomNextEpisode = rootPlayerFrame.findViewById(R.id.btnBottomNextEpisode)
        vBottomPlayerSeparator = rootPlayerFrame.findViewById(R.id.vBottomPlayerSeparator)
        btnUnlockScreenOnly = rootPlayerFrame.findViewById(R.id.btnUnlockScreenOnly)

        playerErrorOverlay = rootPlayerFrame.findViewById(R.id.playerErrorOverlay)
        tvPlayerErrorTitle = rootPlayerFrame.findViewById(R.id.tvPlayerErrorTitle)
        btnPlayerErrorRetry = rootPlayerFrame.findViewById(R.id.btnPlayerErrorRetry)
        btnPlayerErrorServers = rootPlayerFrame.findViewById(R.id.btnPlayerErrorServers)

        // ضبط ارتفاع 16:9 المثالي للمشغل المصغّر
        playerContainer.layoutParams = (playerContainer.layoutParams ?: LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            computeInline16By9HeightPx()
        )).apply {
            height = computeInline16By9HeightPx()
        }

        listOf(
            btnMinimizePlayer,
            btnTopServerOnly,
            btnTopQualityOnly,
            btnTopSubtitles,
            btnTopPip,
            btnTopLock,
            btnRewind15Container,
            centerActionSlot,
            btnForward15Container,
            btnInlineFullscreen,
            btnBottomSubtitles,
            btnBottomAudio,
            btnBottomSpeed,
            btnBottomAspect,
            btnBottomNextEpisode,
            btnSkipIntro,
            btnFloatingNextEpisode,
            btnUnlockScreenOnly,
            btnPlayerErrorRetry,
            btnPlayerErrorServers
        ).forEach { ctrl ->
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = ctrl,
                scaleOnFocus = 1.07f,
                cornerRadiusDp = 12f,
                makeFocusable = true
            )
        }

        vTopEdgeSoftGradient.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf("#75000000".toColorInt(), Color.TRANSPARENT)
        )
        controlsOverlay.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf("#B8000000".toColorInt(), "#26000000".toColorInt(), "#CC000000".toColorInt())
        )
        vBottomPlayerSeparator.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(
                Color.TRANSPARENT,
                "#45FFFFFF".toColorInt(),
                "#25FFFFFF".toColorInt(),
                Color.TRANSPARENT
            )
        )

        unobtrusiveBufferingPill.background = makeRoundedBg("#B80A0C12".toColorInt(), 27f, "#33FFFFFF".toColorInt(), 1f)
        doubleTapLeftFeedback.background = makeRoundedBg("#B30A0C12".toColorInt(), 22f, "#4DFFFFFF".toColorInt(), 1f)
        doubleTapRightFeedback.background = makeRoundedBg("#B30A0C12".toColorInt(), 22f, "#4DFFFFFF".toColorInt(), 1f)
        swipeSeekCard.background = makeRoundedBg("#E00A0C12".toColorInt(), 18f, "#4DFFFFFF".toColorInt(), 1f)

        holdSpeed2xPill.background = makeRoundedBg("#E010131C".toColorInt(), 20f, "#4DFFFFFF".toColorInt(), 1f)
        rootPlayerFrame.findViewById<ImageView>(R.id.ivHoldFastIcon)
            .setImageDrawable(VectorIcons.createFastForwardDoubleArrowIcon(activity, Color.WHITE))

        btnSkipIntro.background = makeRoundedBg("#E612151E".toColorInt(), 18f, "#CCFFFFFF".toColorInt(), 1.1f)
        rootPlayerFrame.findViewById<ImageView>(R.id.ivSkipIntroArrow)
            .setImageDrawable(VectorIcons.createSkipNextIcon(activity, Color.WHITE))

        btnFloatingNextEpisode.background = makeRoundedBg("#E6E50914".toColorInt(), 18f, "#99FFFFFF".toColorInt(), 1f)
        rootPlayerFrame.findViewById<ImageView>(R.id.ivFloatingNextEpArrow)
            .setImageDrawable(VectorIcons.createSkipNextIcon(activity, Color.WHITE))
        btnFloatingNextEpisode.setOnClickListener {
            btnFloatingNextEpisode.visibility = View.GONE
            onNextEpisodeRequested?.invoke()
        }

        btnPlayerErrorRetry.background = makeRoundedBg("#E50914".toColorInt(), 14f)
        btnPlayerErrorServers.background = makeRoundedBg("#24FFFFFF".toColorInt(), 14f, "#4DFFFFFF".toColorInt(), 1f)
        btnPlayerErrorRetry.setOnClickListener {
            playerErrorOverlay.visibility = View.GONE
            setBufferingState(true)
            onRetryPlayback()
        }
        btnPlayerErrorServers.setOnClickListener {
            showServersOnlyPopup(currentProvidersProvider(), currentProviderIdxProvider())
        }

        btnMinimizePlayer.background = makeRoundedBg("#2EFFFFFF".toColorInt(), 18f)
        btnMinimizePlayer.setOnClickListener {
            if (isFullscreen) applyFullscreenState(false) else onMinimizeToCover()
        }

        gestureIndicatorCard.background = makeRoundedBg("#CC0D1018".toColorInt(), 18f, "#4DFFFFFF".toColorInt(), 0.9f)

        btnTopServerOnly.background = makeRoundedBg("#2EFFFFFF".toColorInt(), 9f, "#4DFFFFFF".toColorInt(), 0.8f)
        btnTopServerOnly.text = ""
        val srvIcon = VectorIcons.createSmallServerStackIcon(activity, Color.WHITE).apply {
            setBounds(0, 0, intrinsicWidth, intrinsicHeight)
        }
        btnTopServerOnly.setCompoundDrawables(srvIcon, null, null, null)

        btnTopQualityOnly.background = makeRoundedBg("#2EFFFFFF".toColorInt(), 9f, "#4DFFFFFF".toColorInt(), 0.8f)
        btnTopQualityOnly.setCompoundDrawables(null, null, null, null)
        btnTopQualityOnly.visibility = View.VISIBLE

        btnTopSubtitles.background = makeRoundedBg("#2EFFFFFF".toColorInt(), 9f, "#4DFFFFFF".toColorInt(), 0.8f)
        btnTopSubtitles.setImageDrawable(VectorIcons.createSubtitlesCcIcon(activity, Color.WHITE))

        btnTopPip.background = makeRoundedBg("#2EFFFFFF".toColorInt(), 9f, "#4DFFFFFF".toColorInt(), 0.8f)
        btnTopPip.setImageDrawable(VectorIcons.createPipMiniPlayerIcon(activity, Color.WHITE))
        btnTopPip.setOnClickListener { enterMiniPipMode() }

        btnTopLock.background = makeRoundedBg("#2EFFFFFF".toColorInt(), 9f, "#4DFFFFFF".toColorInt(), 0.8f)
        btnTopLock.setImageDrawable(VectorIcons.createLockIcon(activity, Color.WHITE, locked = false))
        btnTopLock.setOnClickListener {
            isControlsLocked = true
            hideControlsSmoothly()
            btnUnlockScreenOnly.visibility = View.VISIBLE
        }

        updateTouchCirclesThemeColor(dynamicThemeAccentColor)

        btnRewind15.setImageDrawable(VectorIcons.createCircularSeekArrowIcon(activity, isForward = false))
        btnCenterPlayPause.setImageDrawable(VectorIcons.createPlayPauseIcon(activity, isPlaying = true))
        btnForward15.setImageDrawable(VectorIcons.createCircularSeekArrowIcon(activity, isForward = true))

        btnInlineFullscreen.setImageDrawable(VectorIcons.createFullscreenIcon(activity, isFullscreen = false))
        btnInlineFullscreen.setOnClickListener { applyFullscreenState(!isFullscreen) }

        val chipBg = { makeRoundedBg("#24FFFFFF".toColorInt(), 16f, "#40FFFFFF".toColorInt(), 0.8f) }
        btnBottomSubtitles.background = chipBg()
        btnBottomAudio.background = chipBg()
        btnBottomSpeed.background = chipBg()
        btnBottomAspect.background = chipBg()
        btnBottomNextEpisode.background = makeRoundedBg("#38E50914".toColorInt(), 16f, "#80FF4D57".toColorInt(), 0.9f)

        rootPlayerFrame.findViewById<ImageView>(R.id.ivBottomSubIcon)
            .setImageDrawable(VectorIcons.createSubtitlesCcIcon(activity, Color.WHITE))
        rootPlayerFrame.findViewById<ImageView>(R.id.ivBottomAudioIcon)
            .setImageDrawable(VectorIcons.createAudioSpeakerIcon(activity, Color.WHITE))
        rootPlayerFrame.findViewById<ImageView>(R.id.ivBottomAspectIcon)
            .setImageDrawable(VectorIcons.createAspectRatioIcon(activity, Color.WHITE))
        rootPlayerFrame.findViewById<ImageView>(R.id.ivBottomNextEpIcon)
            .setImageDrawable(VectorIcons.createSkipNextIcon(activity, Color.WHITE))

        btnBottomAspect.setOnClickListener {
            resizeModeIndex = (resizeModeIndex + 1) % resizeModes.size
            playerView.resizeMode = resizeModes[resizeModeIndex]
            tvBottomAspectLabel.text = resizeLabels[resizeModeIndex]
            Toast.makeText(activity, "Scale: ${resizeLabels[resizeModeIndex]}", Toast.LENGTH_SHORT).show()
        }

        btnBottomNextEpisode.setOnClickListener {
            btnFloatingNextEpisode.visibility = View.GONE
            onNextEpisodeRequested?.invoke()
        }

        btnUnlockScreenOnly.background = makeRoundedBg("#CC000000".toColorInt(), 20f, "#99FFFFFF".toColorInt(), 1f)
        rootPlayerFrame.findViewById<ImageView>(R.id.ivUnlockIcon)
            .setImageDrawable(VectorIcons.createLockIcon(activity, Color.WHITE, locked = true))
        btnUnlockScreenOnly.setOnClickListener {
            isControlsLocked = false
            btnUnlockScreenOnly.visibility = View.GONE
            showControlsWithFade()
        }

        applySubtitleStyleToOverlay()
        animateSubtitlePositionForControls(controlsVisible = true, animate = false)

        vServerBlackShutter = View(activity).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rootPlayerFrame.addView(vServerBlackShutter, 1)

        tvServerSwitchingPill = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = fontBold
            gravity = Gravity.CENTER
            background = makeRoundedBg("#D910131C".toColorInt(), 18f, "#4DFFFFFF".toColorInt(), 0.9f)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            visibility = View.GONE
            elevation = dpF(8f)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(48)
            }
        }
        rootPlayerFrame.addView(tvServerSwitchingPill)
    }

    fun setHasNextEpisode(hasNext: Boolean) {
        hasNextEpisodeAvailable = hasNext
        if (this::btnBottomNextEpisode.isInitialized) {
            btnBottomNextEpisode.visibility = if (hasNext) View.VISIBLE else View.GONE
        }
        if (!hasNext && this::btnFloatingNextEpisode.isInitialized) {
            btnFloatingNextEpisode.visibility = View.GONE
        }
    }

    private fun showFloatingNextEpisodePill() {
        if (!hasNextEpisodeAvailable || btnFloatingNextEpisode.isVisible) return
        btnFloatingNextEpisode.alpha = 0f
        btnFloatingNextEpisode.visibility = View.VISIBLE
        btnFloatingNextEpisode.animate().alpha(1f).setDuration(220L).start()
    }

    fun setDynamicThemeColor(themeColor: Int) {
        val vividAccent = ColorUtils.blendARGB(themeColor, Color.WHITE, 0.15f)
        dynamicThemeAccentColor = vividAccent
        if (this::btnCenterPlayPauseBgCircle.isInitialized) {
            updateTouchCirclesThemeColor(vividAccent)
        }
    }

    private fun updateTouchCirclesThemeColor(color: Int) {
        val circleAlphaColor = ColorUtils.setAlphaComponent(color, 195)
        val makeCircle = {
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(circleAlphaColor)
            }
        }
        btnRewind15BgCircle.background = makeCircle()
        btnCenterPlayPauseBgCircle.background = makeCircle()
        btnForward15BgCircle.background = makeCircle()
    }

    /**
     * التحميل الذكي غير المزعج:
     * - قبل أول إطار (بداية فتح الفيلم): يُظهر مؤشر التحميل في الوسط بشكل واضح
     * - أثناء المشاهدة (Micro-Buffer): يُظهر دائرة تحميل زجاجية نظيفة بدون إجبار واجهة الأزرار على الظهور!
     */
    private fun setBufferingState(buffering: Boolean) {
        isBufferingNow = buffering
        if (buffering) {
            if (controlsOverlay.isVisible) {
                btnCenterPlayPause.visibility = View.INVISIBLE
                centerBufferingSpinner.visibility = View.VISIBLE
                unobtrusiveBufferingPill.visibility = View.GONE
            } else {
                btnCenterPlayPause.visibility = View.INVISIBLE
                centerBufferingSpinner.visibility = View.GONE
                if (!isInPipMode) {
                    unobtrusiveBufferingPill.visibility = View.VISIBLE
                }
            }
            controlsOverlay.removeCallbacks(autoHideRunnable)
            if (!hasRenderedInitialFrameForStream && !controlsOverlay.isVisible && !isInPipMode && !isControlsLocked) {
                controlsOverlay.alpha = 1f
                controlsOverlay.visibility = View.VISIBLE
                centerBufferingSpinner.visibility = View.VISIBLE
                unobtrusiveBufferingPill.visibility = View.GONE
                animateSubtitlePositionForControls(controlsVisible = true, animate = true)
            }
        } else {
            centerBufferingSpinner.visibility = View.GONE
            unobtrusiveBufferingPill.visibility = View.GONE
            btnCenterPlayPause.visibility = View.VISIBLE
        }
    }

    fun onServerSwitchingStarted(serverName: String) {
        currentActiveServerName = serverName
        hasRenderedInitialFrameForStream = false
        playerErrorOverlay.visibility = View.GONE

        vServerBlackShutter.animate().cancel()
        vServerBlackShutter.alpha = 0.85f
        vServerBlackShutter.visibility = View.VISIBLE

        setBufferingState(true)

        tvServerSwitchingPill.animate().cancel()
        tvServerSwitchingPill.background = makeRoundedBg("#D910131C".toColorInt(), 18f, "#4DFFFFFF".toColorInt(), 0.9f)
        tvServerSwitchingPill.setTextColor(Color.WHITE)
        tvServerSwitchingPill.text = "Switching to $serverName..."
        tvServerSwitchingPill.alpha = 1f
        tvServerSwitchingPill.visibility = View.VISIBLE
    }

    fun onAllServersExhausted() {
        setBufferingState(false)
        updatePlayPauseVectorIcon(false)
        tvServerSwitchingPill.visibility = View.GONE
        vServerBlackShutter.visibility = View.GONE
        tvPlayerErrorTitle.text = activity.getString(R.string.player_stream_unavailable)
        btnPlayerErrorRetry.text = activity.getString(R.string.player_retry)
        btnPlayerErrorServers.text = activity.getString(R.string.player_switch_server)
        playerErrorOverlay.visibility = View.VISIBLE
    }

    fun onFirstFrameRendered() {
        setBufferingState(false)
        playerErrorOverlay.visibility = View.GONE
        updatePlayPauseVectorIcon(true)

        if (vServerBlackShutter.isVisible) {
            vServerBlackShutter.animate()
                .alpha(0f)
                .setDuration(180L)
                .withEndAction { vServerBlackShutter.visibility = View.GONE }
                .start()
        }

        if (tvServerSwitchingPill.isVisible) {
            tvServerSwitchingPill.background = makeRoundedBg("#D910131C".toColorInt(), 18f, "#4DFFFFFF".toColorInt(), 0.9f)
            tvServerSwitchingPill.setTextColor(Color.WHITE)
            tvServerSwitchingPill.text = "Playing on $currentActiveServerName"
            tvServerSwitchingPill.animate()
                .alpha(0f)
                .setStartDelay(900L)
                .setDuration(240L)
                .withEndAction { tvServerSwitchingPill.visibility = View.GONE }
                .start()
        }

        if (!hasRenderedInitialFrameForStream) {
            hasRenderedInitialFrameForStream = true
            controlsOverlay.removeCallbacks(autoHideRunnable)
            controlsOverlay.postDelayed(autoHideRunnable, 1200L)
        }
    }

    private fun scheduleAutoHideIfPlaying() {
        controlsOverlay.removeCallbacks(autoHideRunnable)
        if (!isBufferingNow && attachedPlayer?.isPlaying == true && !isUserSeeking) {
            controlsOverlay.postDelayed(autoHideRunnable, 3400L)
        }
    }

    private fun pulseCircleFeedback(circleView: View) {
        circleView.animate().cancel()
        circleView.alpha = 0.95f
        circleView.scaleX = 0.78f
        circleView.scaleY = 0.78f
        circleView.animate()
            .scaleX(1.06f)
            .scaleY(1.06f)
            .alpha(0f)
            .setDuration(300L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun showDoubleTapSeekFeedback(isForward: Boolean) {
        val now = System.currentTimeMillis()
        val dir = if (isForward) 1 else -1
        val stepSecs = (DOUBLE_TAP_SEEK_MS / 1000L).toInt()
        if (dir == doubleTapLastDirection && (now - doubleTapLastTimeMs) < 900L) {
            doubleTapAccumulatedSecs += stepSecs
        } else {
            doubleTapAccumulatedSecs = stepSecs
        }
        doubleTapLastDirection = dir
        doubleTapLastTimeMs = now

        if (isForward) {
            doubleTapRightFeedback.removeCallbacks(hideDoubleTapRightRunnable)
            doubleTapRightFeedback.animate().cancel()
            tvDoubleTapRightLabel.text = "+${doubleTapAccumulatedSecs}s »"
            doubleTapRightFeedback.alpha = 1f
            doubleTapRightFeedback.scaleX = 0.92f
            doubleTapRightFeedback.scaleY = 0.92f
            doubleTapRightFeedback.visibility = View.VISIBLE
            doubleTapRightFeedback.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
            doubleTapRightFeedback.postDelayed(hideDoubleTapRightRunnable, 650L)
        } else {
            doubleTapLeftFeedback.removeCallbacks(hideDoubleTapLeftRunnable)
            doubleTapLeftFeedback.animate().cancel()
            tvDoubleTapLeftLabel.text = "« -${doubleTapAccumulatedSecs}s"
            doubleTapLeftFeedback.alpha = 1f
            doubleTapLeftFeedback.scaleX = 0.92f
            doubleTapLeftFeedback.scaleY = 0.92f
            doubleTapLeftFeedback.visibility = View.VISIBLE
            doubleTapLeftFeedback.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
            doubleTapLeftFeedback.postDelayed(hideDoubleTapLeftRunnable, 650L)
        }
    }

    private fun animateSubtitlePositionForControls(controlsVisible: Boolean, animate: Boolean = true) {
        val baseControlsLift = if (controlsVisible) {
            if (isFullscreen) -dpF(64f) else -dpF(36f)
        } else {
            0f
        }
        val userCustomLift = -dpF(subtitleExtraLiftDp.toFloat())
        val targetLiftY = baseControlsLift + userCustomLift

        tvSubtitleOverlay.animate().cancel()
        if (animate) {
            tvSubtitleOverlay.animate()
                .translationY(targetLiftY)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            tvSubtitleOverlay.translationY = targetLiftY
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun bindEngineAndActions(
        engine: PrimePlayerEngine,
        getProviders: () -> List<StreamSource>,
        getCurrentProviderIdx: () -> Int
    ) {
        currentProvidersProvider = getProviders
        currentProviderIdxProvider = getCurrentProviderIdx

        centerActionSlot.setOnClickListener {
            pulseCircleFeedback(btnCenterPlayPauseBgCircle)
            val exo = engine.player
            if (exo != null && exo.isPlaying) {
                engine.pause()
                updatePlayPauseVectorIcon(false)
                controlsOverlay.removeCallbacks(autoHideRunnable)
            } else {
                setBufferingState(false)
                engine.resume()
                updatePlayPauseVectorIcon(true)
                resetAutoHide()
            }
        }

        btnRewind15Container.setOnClickListener {
            resetAutoHide()
            pulseCircleFeedback(btnRewind15BgCircle)
            seekByDeltaMs(engine, -15_000L)
        }

        btnForward15Container.setOnClickListener {
            resetAutoHide()
            pulseCircleFeedback(btnForward15BgCircle)
            seekByDeltaMs(engine, 15_000L)
        }

        btnSkipIntro.setOnClickListener {
            val exo = engine.player ?: return@setOnClickListener
            hasSkippedIntroForCurrentMedia = true
            btnSkipIntro.visibility = View.GONE
            val dur = exo.duration
            val targetPos = if (detectedIntroEndMs > exo.currentPosition) {
                detectedIntroEndMs
            } else {
                exo.currentPosition + 80_000L
            }.let { t ->
                if (dur > 0) min(t, (dur - 5000L).coerceAtLeast(0L)) else t
            }
            exo.seekTo(targetPos)
            if (dur > 0) {
                seekBar.progress = ((targetPos * 1000L) / dur).toInt().coerceIn(0, 1000)
                tvElapsed.text = formatTimeMs(targetPos)
            }
        }

        btnTopServerOnly.setOnClickListener {
            showServersOnlyPopup(getProviders(), getCurrentProviderIdx())
        }

        btnTopQualityOnly.setOnClickListener {
            showQualityOnlyPopup(engine)
        }

        btnBottomAudio.setOnClickListener {
            showAudioTracksDialog(engine)
        }

        val openSubsAction = { showSubtitlesDialog() }
        btnTopSubtitles.setOnClickListener { openSubsAction() }
        btnBottomSubtitles.setOnClickListener { openSubsAction() }

        btnBottomSpeed.setOnClickListener {
            showPlaybackSpeedDialog(engine)
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) {
                    resetAutoHide()
                    val exo = engine.player ?: return
                    val dur = exo.duration
                    if (dur > 0) {
                        val previewMs = (dur * p) / 1000L
                        tvElapsed.text = formatTimeMs(previewMs)
                        renderSubtitleAtPosition(previewMs)
                    }
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {
                isUserSeeking = true
                controlsOverlay.removeCallbacks(autoHideRunnable)
            }
            override fun onStopTrackingTouch(s: SeekBar?) {
                isUserSeeking = false
                val exo = engine.player ?: return
                val dur = exo.duration
                if (dur > 0) {
                    val targetMs = (dur * (s?.progress ?: 0)) / 1000L
                    exo.seekTo(targetMs)
                    renderSubtitleAtPosition(targetMs)
                }
                resetAutoHide()
            }
        })

        val gestureDetector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isControlsLocked) {
                    btnUnlockScreenOnly.isVisible = !btnUnlockScreenOnly.isVisible
                } else {
                    if (controlsOverlay.isVisible && controlsOverlay.alpha > 0.5f) {
                        hideControlsSmoothly()
                    } else {
                        showControlsWithFade()
                    }
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!isControlsLocked) {
                    val width = playerContainer.width.coerceAtLeast(1)
                    if (e.x < width * 0.48f) {
                        showDoubleTapSeekFeedback(isForward = false)
                        if (controlsOverlay.isVisible) pulseCircleFeedback(btnRewind15BgCircle)
                        seekByDeltaMs(engine, -DOUBLE_TAP_SEEK_MS, keepOverlayHidden = !controlsOverlay.isVisible)
                    } else {
                        showDoubleTapSeekFeedback(isForward = true)
                        if (controlsOverlay.isVisible) pulseCircleFeedback(btnForward15BgCircle)
                        seekByDeltaMs(engine, DOUBLE_TAP_SEEK_MS, keepOverlayHidden = !controlsOverlay.isVisible)
                    }
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!isControlsLocked && swipeMode == 0 && engine.isPlaying()) {
                    isHold2xActive = true
                    engine.player?.playbackParameters = PlaybackParameters(2.0f)
                    holdSpeed2xPill.alpha = 0f
                    holdSpeed2xPill.visibility = View.VISIBLE
                    holdSpeed2xPill.animate().alpha(1f).setDuration(150L).start()
                }
            }
        })

        val touchHandler = View.OnTouchListener { v, ev ->
            gestureDetector.onTouchEvent(ev)

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipeMode = 0
                    swipeStartX = ev.x
                    swipeStartY = ev.y
                    initialBrightness = readRealSystemBrightness()
                    val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    initialVolume = curVol.toFloat() / maxVol.toFloat()
                    swipeSeekBasePosMs = engine.player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                    swipeSeekTargetMs = swipeSeekBasePosMs
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!isControlsLocked && !isHold2xActive) {
                        val dy = swipeStartY - ev.y
                        val dx = ev.x - swipeStartX
                        val touchSlop = dp(16)

                        if (swipeMode == 0 && (abs(dy) > touchSlop || abs(dx) > touchSlop)) {
                            if (abs(dy) > abs(dx) * 1.25f) {
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                                val width = playerView.width.coerceAtLeast(1)
                                swipeMode = if (swipeStartX < width * 0.5f) 1 else 2
                                swipeStartY = ev.y
                            } else if (isFullscreen && abs(dx) > abs(dy) * 1.35f) {
                                val dur = engine.player?.duration ?: 0L
                                if (dur > 10_000L) {
                                    v.parent?.requestDisallowInterceptTouchEvent(true)
                                    swipeMode = 3
                                    swipeStartX = ev.x
                                    swipeSeekBasePosMs = engine.player?.currentPosition?.coerceAtLeast(0L) ?: 0L
                                    swipeSeekTargetMs = swipeSeekBasePosMs
                                    isUserSeeking = true
                                }
                            }
                        }

                        when (swipeMode) {
                            1 -> {
                                val height = playerView.height.coerceAtLeast(dp(180)).toFloat()
                                val deltaPercent = (swipeStartY - ev.y) / (height * 0.72f)
                                currentGestureValue = (initialBrightness + deltaPercent).coerceIn(0.05f, 1.0f)
                                val lp = activity.window.attributes
                                lp.screenBrightness = currentGestureValue
                                activity.window.attributes = lp
                                showSwipeGestureIndicator(
                                    isBrightness = true,
                                    percent = (currentGestureValue * 100).toInt()
                                )
                            }
                            2 -> {
                                val height = playerView.height.coerceAtLeast(dp(180)).toFloat()
                                val deltaPercent = (swipeStartY - ev.y) / (height * 0.72f)
                                currentGestureValue = (initialVolume + deltaPercent).coerceIn(0f, 1.0f)
                                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                val targetVol = (currentGestureValue * maxVol).toInt().coerceIn(0, maxVol)
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                                showSwipeGestureIndicator(
                                    isBrightness = false,
                                    percent = (currentGestureValue * 100).toInt()
                                )
                            }
                            3 -> {
                                val dur = engine.player?.duration ?: 0L
                                if (dur > 0L) {
                                    val width = playerView.width.coerceAtLeast(dp(240)).toFloat()
                                    val ratio = (ev.x - swipeStartX) / width
                                    // سحب الشاشة بالكامل يقدّم/يؤخر دقيقتين بدقة ناعمة
                                    val deltaMs = (ratio * 120_000L).toLong()
                                    swipeSeekTargetMs = (swipeSeekBasePosMs + deltaMs).coerceIn(0L, dur)
                                    val appliedDelta = swipeSeekTargetMs - swipeSeekBasePosMs
                                    val sign = if (appliedDelta >= 0) "+" else "-"
                                    tvSwipeSeekTarget.text = formatTimeMs(swipeSeekTargetMs)
                                    tvSwipeSeekDelta.text = "$sign${formatTimeMs(abs(appliedDelta))}"
                                    if (!swipeSeekCard.isVisible) {
                                        swipeSeekCard.alpha = 1f
                                        swipeSeekCard.visibility = View.VISIBLE
                                    }
                                    renderSubtitleAtPosition(swipeSeekTargetMs)
                                }
                            }
                        }
                    }
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    if (swipeMode == 1 || swipeMode == 2) {
                        swipeMode = 0
                        playerContainer.removeCallbacks(hideGestureIndicatorRunnable)
                        playerContainer.postDelayed(hideGestureIndicatorRunnable, 450L)
                    } else if (swipeMode == 3) {
                        swipeMode = 0
                        isUserSeeking = false
                        swipeSeekCard.visibility = View.GONE
                        val exo = engine.player
                        if (exo != null && exo.duration > 0L) {
                            exo.seekTo(swipeSeekTargetMs)
                            seekBar.progress = ((swipeSeekTargetMs * 1000L) / exo.duration).toInt().coerceIn(0, 1000)
                            tvElapsed.text = formatTimeMs(swipeSeekTargetMs)
                        }
                    }
                    if (isHold2xActive) {
                        isHold2xActive = false
                        engine.player?.playbackParameters = PlaybackParameters(currentPlaybackSpeed)
                        holdSpeed2xPill.animate().alpha(0f).setDuration(150L).withEndAction {
                            holdSpeed2xPill.visibility = View.GONE
                        }.start()
                    }
                }
            }
            true
        }

        playerView.setOnTouchListener(touchHandler)
        controlsOverlay.setOnTouchListener(touchHandler)
    }

    private fun showSwipeGestureIndicator(isBrightness: Boolean, percent: Int) {
        playerContainer.removeCallbacks(hideGestureIndicatorRunnable)
        val clamped = percent.coerceIn(0, 100)
        ivGestureIcon.setImageDrawable(
            if (isBrightness) {
                VectorIcons.createBrightnessSunIcon(activity, Color.WHITE)
            } else {
                VectorIcons.createAudioSpeakerIcon(activity, Color.WHITE)
            }
        )
        pbGestureLevel.progress = clamped
        tvGesturePercent.text = "$clamped%"
        if (!gestureIndicatorCard.isVisible) {
            gestureIndicatorCard.alpha = 1f
            gestureIndicatorCard.visibility = View.VISIBLE
        }
    }

    /**
     * تحديث فائق الدقة:
     * - الترجمة تُفحص كل 70ms عبر بحث ثنائي O(log N) حتى أثناء التوقف المؤقت (Paused)!
     * - شريط التقدم وحفظ السجل يتحدثان كل 4 دورات (~280ms) لتخفيف استهلاك البطارية
     */
    fun startProgressAndNetworkLoop(engine: PrimePlayerEngine) {
        progressJob?.cancel()

        progressJob = scope.launch {
            var uiTickCounter = 0
            while (isActive) {
                delay(70)
                if (!playerContainer.isVisible) continue

                val p = engine.player
                if (p != null && p !== attachedPlayer) {
                    attachedPlayer?.removeListener(playerStateListener)
                    attachedPlayer = p
                    p.addListener(playerStateListener)
                    updatePlayPauseVectorIcon(p.isPlaying)
                }

                if (p == null) continue
                if (p.isPlaying && isBufferingNow && p.playbackState == Player.STATE_READY) {
                    setBufferingState(false)
                }

                val pos = p.currentPosition.coerceAtLeast(0L)
                if (!isUserSeeking) {
                    renderSubtitleAtPosition(pos)
                }

                uiTickCounter++
                if (uiTickCounter < 4) continue
                uiTickCounter = 0

                val dur = p.duration
                if (dur > 0) {
                    if (!isUserSeeking && controlsOverlay.isVisible) {
                        seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                        seekBar.secondaryProgress = (p.bufferedPercentage * 10).coerceIn(0, 1000)
                        tvElapsed.text = formatTimeMs(pos)
                        tvDuration.text = formatTimeMs(dur)
                    }

                    val hasValidIntroWindow = detectedIntroStartMs >= 0L && detectedIntroEndMs > detectedIntroStartMs
                    val shouldShowSkipIntro = hasValidIntroWindow &&
                            !isInPipMode &&
                            !activity.isInPictureInPictureMode &&
                            !hasSkippedIntroForCurrentMedia &&
                            dur > 180_000L &&
                            pos in detectedIntroStartMs..detectedIntroEndMs

                    if (shouldShowSkipIntro && btnSkipIntro.visibility != View.VISIBLE) {
                        btnSkipIntro.alpha = 0f
                        btnSkipIntro.visibility = View.VISIBLE
                        btnSkipIntro.animate().alpha(1f).setDuration(220L).start()
                    } else if (!shouldShowSkipIntro && btnSkipIntro.visibility == View.VISIBLE) {
                        btnSkipIntro.visibility = View.GONE
                    }

                    // إظهار زر الحلقة التالية قبل نهاية الحلقة بـ 45 ثانية
                    val nearEndForNextEp = hasNextEpisodeAvailable &&
                            !isInPipMode &&
                            !activity.isInPictureInPictureMode &&
                            dur > 120_000L &&
                            (dur - pos) in 1_000L..45_000L
                    if (nearEndForNextEp) {
                        showFloatingNextEpisodePill()
                    } else if (btnFloatingNextEpisode.isVisible && (dur - pos) > 50_000L) {
                        btnFloatingNextEpisode.visibility = View.GONE
                    }

                    lastSavedTick++
                    if (lastSavedTick >= 15 && pos > 5000L) {
                        lastSavedTick = 0
                        onSaveProgressTick(pos, dur)
                    }
                }
            }
        }
    }

    private fun renderSubtitleAtPosition(posMs: Long) {
        if (selectedSubtitleId == "NONE" || activeSubtitleCues.isEmpty()) {
            if (tvSubtitleOverlay.isVisible) {
                tvSubtitleOverlay.text = ""
                tvSubtitleOverlay.visibility = View.GONE
            }
            return
        }
        val syncedPos = (posMs - subtitleOffsetMs).coerceAtLeast(0L)
        val activeText = SubtitleEngine.findActiveSubtitleText(activeSubtitleCues, syncedPos)
        if (activeText.isNotEmpty()) {
            if (tvSubtitleOverlay.text.toString() != activeText) {
                tvSubtitleOverlay.text = activeText
            }
            if (!tvSubtitleOverlay.isVisible) tvSubtitleOverlay.visibility = View.VISIBLE
        } else if (tvSubtitleOverlay.isVisible) {
            tvSubtitleOverlay.text = ""
            tvSubtitleOverlay.visibility = View.GONE
        }
    }

    private fun showServersOnlyPopup(providers: List<StreamSource>, currentIdx: Int) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = dp(285)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRoundedBg("#F210131A".toColorInt(), 18f, "#33FFFFFF".toColorInt(), 1f)
            setPadding(dp(18), dp(16), dp(18), dp(14))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val header = TextView(activity).apply {
            text = activity.getString(R.string.player_servers_title)
            setTextColor(Color.WHITE)
            textSize = 15.5f
            typeface = fontBold
            setPadding(dp(4), 0, dp(4), dp(10))
        }
        card.addView(header)

        val divider = View(activity).apply {
            setBackgroundColor("#22FFFFFF".toColorInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                bottomMargin = dp(8)
            }
        }
        card.addView(divider)

        val scroll = ScrollView(activity)
        val listCol = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listCol)
        card.addView(scroll)

        providers.forEachIndexed { idx, srv ->
            val isSel = idx == currentIdx
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = if (isSel) makeRoundedBg("#2EE50914".toColorInt(), 11f, "#80FF4D57".toColorInt(), 1f) else null
                setPadding(dp(12), dp(11), dp(12), dp(11))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
                setOnClickListener {
                    selectedQualityHeight = null
                    onServerSelected(idx, srv)
                    dialog.dismiss()
                }
            }
            val nameTv = TextView(activity).apply {
                text = if (srv.isDirectStream) "${srv.label}  ⚡" else srv.label
                setTextColor(if (isSel) Color.WHITE else "#CBD5E1".toColorInt())
                textSize = 13.5f
                typeface = fontBold
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(nameTv)
            if (isSel) {
                val ivCheck = ImageView(activity).apply {
                    setImageDrawable(VectorIcons.createCheckMarkIcon(activity, Color.WHITE))
                    layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
                }
                row.addView(ivCheck)
            }
            listCol.addView(row)
        }

        dialog.setContentView(card)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showQualityOnlyPopup(engine: PrimePlayerEngine) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = dp(270)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRoundedBg("#F210131A".toColorInt(), 18f, "#33FFFFFF".toColorInt(), 1f)
            setPadding(dp(18), dp(16), dp(18), dp(14))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val header = TextView(activity).apply {
            text = activity.getString(R.string.player_quality_title)
            setTextColor(Color.WHITE)
            textSize = 15.5f
            typeface = fontBold
            setPadding(dp(4), 0, dp(4), dp(10))
        }
        card.addView(header)

        val divider = View(activity).apply {
            setBackgroundColor("#22FFFFFF".toColorInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                bottomMargin = dp(8)
            }
        }
        card.addView(divider)

        val realQualities = engine.getAvailableQualityTracks()
        val detectedBadge = engine.getCurrentDetectedQualityLabel()

        val isAutoSelected = selectedQualityHeight == null
        val autoRow = TextView(activity).apply {
            text = "Auto ($detectedBadge)"
            setTextColor(if (isAutoSelected) Color.WHITE else "#CBD5E1".toColorInt())
            textSize = 13.5f
            typeface = fontBold
            background = if (isAutoSelected) makeRoundedBg("#2EE50914".toColorInt(), 11f, "#80FF4D57".toColorInt(), 1f) else null
            setPadding(dp(12), dp(11), dp(12), dp(11))
            setOnClickListener {
                selectedQualityHeight = null
                engine.selectVideoQualityHeight(null)
                btnTopQualityOnly.text = formatShortQualityLogo(engine.getCurrentDetectedQualityLabel())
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
            val mbpsSuffix = if (qTrack.bitrate > 0) {
                String.format(Locale.US, " • %.1fM", qTrack.bitrate / 1_000_000f)
            } else ""
            val shortBadge = when {
                qTrack.height >= 2160 -> "4K"
                qTrack.height >= 1080 -> "FHD"
                qTrack.height >= 720 -> "HD"
                else -> "${qTrack.height}p"
            }
            val isSel = selectedQualityHeight == qTrack.height
            val row = TextView(activity).apply {
                text = "$qLabel$mbpsSuffix"
                setTextColor(if (isSel) Color.WHITE else "#CBD5E1".toColorInt())
                textSize = 13.5f
                typeface = fontBold
                background = if (isSel) makeRoundedBg("#2EE50914".toColorInt(), 11f, "#80FF4D57".toColorInt(), 1f) else null
                setPadding(dp(12), dp(11), dp(12), dp(11))
                setOnClickListener {
                    selectedQualityHeight = qTrack.height
                    engine.selectVideoQualityHeight(qTrack.height)
                    btnTopQualityOnly.text = shortBadge
                    dialog.dismiss()
                }
            }
            card.addView(row)
        }

        dialog.setContentView(card)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showAudioTracksDialog(engine: PrimePlayerEngine) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = dp(285)
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRoundedBg("#F210131A".toColorInt(), 18f, "#33FFFFFF".toColorInt(), 1f)
            setPadding(dp(18), dp(16), dp(18), dp(14))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val header = TextView(activity).apply {
            text = activity.getString(R.string.player_audio_title)
            setTextColor(Color.WHITE)
            textSize = 15.5f
            typeface = fontBold
            setPadding(dp(4), 0, dp(4), dp(10))
        }
        card.addView(header)

        val audioTracks = engine.getAvailableAudioTracks()
        if (audioTracks.isEmpty()) {
            val defaultRow = TextView(activity).apply {
                text = "Original Audio Track"
                setTextColor(Color.WHITE)
                textSize = 13.5f
                typeface = fontBold
                background = makeRoundedBg("#26FFFFFF".toColorInt(), 10f, "#55FFFFFF".toColorInt(), 1f)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener { dialog.dismiss() }
            }
            card.addView(defaultRow)
        } else {
            audioTracks.forEach { track ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = if (track.isSelected) makeRoundedBg("#2EE50914".toColorInt(), 11f, "#80FF4D57".toColorInt(), 1f) else null
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    setOnClickListener {
                        engine.selectAudioTrack(track)
                        Toast.makeText(activity, "Audio: ${track.label}", Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    }
                }
                val tv = TextView(activity).apply {
                    text = track.label
                    setTextColor(if (track.isSelected) Color.WHITE else "#CBD5E1".toColorInt())
                    textSize = 13.5f
                    typeface = fontBold
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                row.addView(tv)
                if (track.isSelected) {
                    val ivCheck = ImageView(activity).apply {
                        setImageDrawable(VectorIcons.createCheckMarkIcon(activity, Color.WHITE))
                        layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
                    }
                    row.addView(ivCheck)
                }
                card.addView(row)
            }
        }

        dialog.setContentView(card)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showSubtitlesDialog() {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val screenW = activity.resources.displayMetrics.widthPixels
        val dialogWidthPx = min((screenW * 0.90f).toInt(), dp(380))

        val root = LayoutInflater.from(activity)
            .inflate(R.layout.dialog_subtitles_sheet, null, false) as LinearLayout
        root.background = makeRoundedBg("#F4101218".toColorInt(), 20f, "#33FFFFFF".toColorInt(), 1f)

        val tabSwitchBox = root.findViewById<LinearLayout>(R.id.tabSwitchBox)
        tabSwitchBox.background = makeRoundedBg("#14FFFFFF".toColorInt(), 12f, "#22FFFFFF".toColorInt(), 1f)

        val tabTracksBtn = root.findViewById<TextView>(R.id.tabTracksBtn)
        val tabSettingsBtn = root.findViewById<TextView>(R.id.tabSettingsBtn)
        val btnClosePopup = root.findViewById<TextView>(R.id.btnClosePopup)
        val tracksPanel = root.findViewById<LinearLayout>(R.id.tracksPanel)
        val settingsPanel = root.findViewById<LinearLayout>(R.id.settingsPanel)

        val btnDisableSubs = root.findViewById<TextView>(R.id.btnDisableSubs)
        val btnUploadSrt = root.findViewById<TextView>(R.id.btnUploadSrt)
        val btnRefreshSubs = root.findViewById<TextView>(R.id.btnRefreshSubs)
        val filterRow = root.findViewById<LinearLayout>(R.id.filterRow)
        val tracksContainer = root.findViewById<LinearLayout>(R.id.tracksContainer)

        val subtitlePreviewBox = root.findViewById<FrameLayout>(R.id.subtitlePreviewBox)
        val tvSubtitlePreview = root.findViewById<TextView>(R.id.tvSubtitlePreview)
        val sizeOptionsRow = root.findViewById<LinearLayout>(R.id.sizeOptionsRow)
        val colorOptionsRow = root.findViewById<LinearLayout>(R.id.colorOptionsRow)
        val bgOptionsRow = root.findViewById<LinearLayout>(R.id.bgOptionsRow)

        val positionRow = root.findViewById<LinearLayout>(R.id.positionRow)
        val tvPositionStatus = root.findViewById<TextView>(R.id.tvPositionStatus)
        val btnSubPosDown = root.findViewById<TextView>(R.id.btnSubPosDown)
        val btnSubPosReset = root.findViewById<TextView>(R.id.btnSubPosReset)
        val btnSubPosUp = root.findViewById<TextView>(R.id.btnSubPosUp)

        val syncRow = root.findViewById<LinearLayout>(R.id.syncRow)
        val tvSyncStatus = root.findViewById<TextView>(R.id.tvSyncStatus)
        val btnMinusHalf = root.findViewById<TextView>(R.id.btnMinusHalf)
        val btnMinusFine = root.findViewById<TextView>(R.id.btnMinusFine)
        val btnResetSync = root.findViewById<TextView>(R.id.btnResetSync)
        val btnPlusFine = root.findViewById<TextView>(R.id.btnPlusFine)
        val btnPlusHalf = root.findViewById<TextView>(R.id.btnPlusHalf)

        subtitlePreviewBox.background = makeRoundedBg("#FF0A0D14".toColorInt(), 12f, "#28FFFFFF".toColorInt(), 1f)

        fun updateLivePreview() {
            tvSubtitlePreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleTextSizeSp.coerceAtMost(21f))
            tvSubtitlePreview.setTextColor(subtitleTextColor)
            if (subtitleBgAlpha <= 10) {
                tvSubtitlePreview.background = null
                tvSubtitlePreview.setShadowLayer(10f, 0f, 3f, Color.BLACK)
            } else {
                tvSubtitlePreview.setShadowLayer(5f, 0f, 2f, Color.BLACK)
                tvSubtitlePreview.background = makeRoundedBg(
                    ColorUtils.setAlphaComponent("#0B0D13".toColorInt(), subtitleBgAlpha),
                    8f
                )
            }
        }
        updateLivePreview()

        fun flashTap(v: TextView, isWhiteRest: Boolean = false, action: () -> Unit) {
            v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(60L).withEndAction {
                v.animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
            }.start()
            v.background = makeRoundedBg(Color.WHITE, 8f)
            v.setTextColor("#0E1015".toColorInt())
            v.postDelayed({
                v.background = makeRoundedBg(if (isWhiteRest) Color.WHITE else "#24FFFFFF".toColorInt(), 8f)
                v.setTextColor(if (isWhiteRest) "#0E1015".toColorInt() else Color.WHITE)
            }, 130L)
            action()
        }

        tabTracksBtn.background = makeRoundedBg(Color.WHITE, 10f)
        btnClosePopup.background = makeRoundedBg("#1FFFFFFF".toColorInt(), 16f)
        btnClosePopup.setOnClickListener { dialog.dismiss() }

        val isOff = selectedSubtitleId == "NONE"
        btnDisableSubs.setTextColor(if (isOff) "#0E1015".toColorInt() else Color.WHITE)
        btnDisableSubs.background = makeRoundedBg(
            if (isOff) Color.WHITE else "#1AFFFFFF".toColorInt(),
            10f,
            "#33FFFFFF".toColorInt(),
            0.8f
        )
        btnDisableSubs.setOnClickListener {
            selectedSubtitleId = "NONE"
            tvSubtitleOverlay.text = ""
            tvSubtitleOverlay.visibility = View.GONE
            dialog.dismiss()
        }

        btnUploadSrt.background = makeRoundedBg("#1AFFFFFF".toColorInt(), 10f, "#33FFFFFF".toColorInt(), 0.8f)
        btnUploadSrt.setOnClickListener {
            dialog.dismiss()
            onPickLocalSubtitleFile()
        }

        btnRefreshSubs.background = makeRoundedBg("#1AFFFFFF".toColorInt(), 10f, "#33FFFFFF".toColorInt(), 0.8f)

        val sizePresets = listOf(
            13f to "S",
            16f to "M",
            19.5f to "L",
            23f to "XL",
            26f to "Max"
        )
        fun rebuildSizePills() {
            sizeOptionsRow.removeAllViews()
            sizePresets.forEach { (spVal, label) ->
                val isSel = abs(subtitleTextSizeSp - spVal) < 1.5f
                val pill = TextView(activity).apply {
                    text = label
                    textSize = 11.5f
                    typeface = fontBold
                    gravity = Gravity.CENTER
                    setTextColor(if (isSel) "#0E1015".toColorInt() else Color.WHITE)
                    background = makeRoundedBg(
                        if (isSel) Color.WHITE else "#1AFFFFFF".toColorInt(),
                        10f,
                        "#33FFFFFF".toColorInt()
                    )
                    setPadding(dp(4), dp(7), dp(4), dp(7))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(5)
                    }
                    setOnClickListener {
                        vibrateTap(this)
                        subtitleTextSizeSp = spVal
                        saveAndApplySubtitleStyle()
                        updateLivePreview()
                        rebuildSizePills()
                    }
                }
                sizeOptionsRow.addView(pill)
            }
        }
        rebuildSizePills()

        val colorPresets = listOf(
            Color.WHITE to "White",
            "#FFE066".toColorInt() to "Yellow",
            "#67E8F9".toColorInt() to "Cyan",
            "#86EFAC".toColorInt() to "Green"
        )
        fun rebuildColorPills() {
            colorOptionsRow.removeAllViews()
            colorPresets.forEach { (colVal, label) ->
                val isSel = subtitleTextColor == colVal
                val pill = TextView(activity).apply {
                    text = label
                    textSize = 11.5f
                    typeface = fontBold
                    gravity = Gravity.CENTER
                    setTextColor(colVal)
                    background = makeRoundedBg(
                        if (isSel) "#33FFFFFF".toColorInt() else "#14FFFFFF".toColorInt(),
                        10f,
                        if (isSel) colVal else "#2EFFFFFF".toColorInt(),
                        if (isSel) 1.5f else 0.9f
                    )
                    setPadding(dp(6), dp(7), dp(6), dp(7))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(5)
                    }
                    setOnClickListener {
                        vibrateTap(this)
                        subtitleTextColor = colVal
                        saveAndApplySubtitleStyle()
                        updateLivePreview()
                        rebuildColorPills()
                    }
                }
                colorOptionsRow.addView(pill)
            }
        }
        rebuildColorPills()

        val bgPresets = listOf(
            0 to "Shadow",
            135 to "Glass",
            220 to "Dark Box"
        )
        fun rebuildBgPills() {
            bgOptionsRow.removeAllViews()
            bgPresets.forEach { (alphaVal, label) ->
                val isSel = abs(subtitleBgAlpha - alphaVal) < 25
                val pill = TextView(activity).apply {
                    text = label
                    textSize = 11.5f
                    typeface = fontBold
                    gravity = Gravity.CENTER
                    setTextColor(if (isSel) "#0E1015".toColorInt() else Color.WHITE)
                    background = makeRoundedBg(
                        if (isSel) Color.WHITE else "#1AFFFFFF".toColorInt(),
                        10f,
                        "#33FFFFFF".toColorInt()
                    )
                    setPadding(dp(6), dp(7), dp(6), dp(7))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(5)
                    }
                    setOnClickListener {
                        vibrateTap(this)
                        subtitleBgAlpha = alphaVal
                        saveAndApplySubtitleStyle()
                        updateLivePreview()
                        rebuildBgPills()
                    }
                }
                bgOptionsRow.addView(pill)
            }
        }
        rebuildBgPills()

        positionRow.background = makeRoundedBg("#14FFFFFF".toColorInt(), 12f, "#28FFFFFF".toColorInt(), 1f)
        tvPositionStatus.text = String.format(Locale.US, "Position: %+ddp", subtitleExtraLiftDp)
        btnSubPosDown.background = makeRoundedBg("#24FFFFFF".toColorInt(), 8f)
        btnSubPosReset.background = makeRoundedBg(Color.WHITE, 8f)
        btnSubPosUp.background = makeRoundedBg("#24FFFFFF".toColorInt(), 8f)

        btnSubPosDown.setOnClickListener {
            flashTap(btnSubPosDown) {
                subtitleExtraLiftDp = (subtitleExtraLiftDp - 6).coerceIn(-10, 90)
                tvPositionStatus.text = String.format(Locale.US, "Position: %+ddp", subtitleExtraLiftDp)
                saveAndApplySubtitleStyle()
            }
        }
        btnSubPosReset.setOnClickListener {
            flashTap(btnSubPosReset, isWhiteRest = true) {
                subtitleExtraLiftDp = 0
                tvPositionStatus.text = "Position: +0dp"
                saveAndApplySubtitleStyle()
            }
        }
        btnSubPosUp.setOnClickListener {
            flashTap(btnSubPosUp) {
                subtitleExtraLiftDp = (subtitleExtraLiftDp + 6).coerceIn(-10, 90)
                tvPositionStatus.text = String.format(Locale.US, "Position: %+ddp", subtitleExtraLiftDp)
                saveAndApplySubtitleStyle()
            }
        }

        syncRow.background = makeRoundedBg("#14FFFFFF".toColorInt(), 12f, "#28FFFFFF".toColorInt(), 1f)
        fun refreshSyncStatusAndRender() {
            tvSyncStatus.text = String.format(Locale.US, "Sync Offset: %+.1fs", subtitleOffsetMs / 1000.0)
            attachedPlayer?.currentPosition?.let { renderSubtitleAtPosition(it) }
        }
        refreshSyncStatusAndRender()

        btnMinusHalf.background = makeRoundedBg("#24FFFFFF".toColorInt(), 8f)
        btnMinusFine.background = makeRoundedBg("#24FFFFFF".toColorInt(), 8f)
        btnResetSync.background = makeRoundedBg(Color.WHITE, 8f)
        btnPlusFine.background = makeRoundedBg("#24FFFFFF".toColorInt(), 8f)
        btnPlusHalf.background = makeRoundedBg("#24FFFFFF".toColorInt(), 8f)

        btnMinusHalf.setOnClickListener {
            flashTap(btnMinusHalf) {
                subtitleOffsetMs -= 500L
                refreshSyncStatusAndRender()
            }
        }
        btnMinusFine.setOnClickListener {
            flashTap(btnMinusFine) {
                subtitleOffsetMs -= 100L
                refreshSyncStatusAndRender()
            }
        }
        btnResetSync.setOnClickListener {
            flashTap(btnResetSync, isWhiteRest = true) {
                subtitleOffsetMs = 0L
                refreshSyncStatusAndRender()
            }
        }
        btnPlusFine.setOnClickListener {
            flashTap(btnPlusFine) {
                subtitleOffsetMs += 100L
                refreshSyncStatusAndRender()
            }
        }
        btnPlusHalf.setOnClickListener {
            flashTap(btnPlusHalf) {
                subtitleOffsetMs += 500L
                refreshSyncStatusAndRender()
            }
        }

        tabTracksBtn.setOnClickListener {
            vibrateTap(tabTracksBtn)
            tracksPanel.visibility = View.VISIBLE
            settingsPanel.visibility = View.GONE
            tabTracksBtn.background = makeRoundedBg(Color.WHITE, 10f)
            tabTracksBtn.setTextColor("#0E1015".toColorInt())
            tabSettingsBtn.background = null
            tabSettingsBtn.setTextColor("#B0BAC9".toColorInt())
        }
        tabSettingsBtn.setOnClickListener {
            vibrateTap(tabSettingsBtn)
            tracksPanel.visibility = View.GONE
            settingsPanel.visibility = View.VISIBLE
            tabSettingsBtn.background = makeRoundedBg(Color.WHITE, 10f)
            tabSettingsBtn.setTextColor("#0E1015".toColorInt())
            tabTracksBtn.background = null
            tabTracksBtn.setTextColor("#B0BAC9".toColorInt())
        }

        var selectedLangFilter = "ALL"

        fun renderAvailableLanguageChipsAndTracks() {
            filterRow.removeAllViews()
            tracksContainer.removeAllViews()

            val groupedLangs = availableSubtitles.groupBy {
                SubtitleEngine.normalizeLangCode(it.languageCode)
            }
            val dynamicFilters = mutableListOf("ALL" to "All (${availableSubtitles.size})")
            groupedLangs.forEach { (code, list) ->
                val cleanName = SubtitleEngine.getCleanShortLangName(code, list.first().languageLabel)
                dynamicFilters.add(code to "$cleanName (${list.size})")
            }

            dynamicFilters.forEach { (code, label) ->
                val isCurrent = selectedLangFilter == code
                val chip = TextView(activity).apply {
                    text = label
                    textSize = 11f
                    typeface = fontBold
                    setTextColor(if (isCurrent) "#0E1015".toColorInt() else Color.WHITE)
                    background = makeRoundedBg(
                        if (isCurrent) Color.WHITE else "#16FFFFFF".toColorInt(),
                        14f,
                        "#2EFFFFFF".toColorInt()
                    )
                    setPadding(dp(12), dp(5), dp(12), dp(5))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) }
                    setOnClickListener {
                        vibrateTap(this)
                        selectedLangFilter = code
                        renderAvailableLanguageChipsAndTracks()
                    }
                }
                filterRow.addView(chip)
            }

            val filtered = availableSubtitles.filter {
                selectedLangFilter == "ALL" || SubtitleEngine.normalizeLangCode(it.languageCode) == selectedLangFilter
            }

            if (filtered.isEmpty()) {
                val emptyTv = TextView(activity).apply {
                    text = activity.getString(R.string.player_no_subtitles)
                    setTextColor("#94A3B8".toColorInt())
                    textSize = 12.5f
                    typeface = fontRegular
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(24), dp(12), dp(24))
                }
                tracksContainer.addView(emptyTv)
            } else {
                val langCounter = mutableMapOf<String, Int>()
                filtered.forEach { track ->
                    val isSelected = track.id == selectedSubtitleId
                    val normCode = SubtitleEngine.normalizeLangCode(track.languageCode)
                    val baseLang = SubtitleEngine.getCleanShortLangName(normCode, track.languageLabel)
                    val count = (langCounter[baseLang] ?: 0) + 1
                    langCounter[baseLang] = count
                    val isStreamSynced = track.id.startsWith("hls_sub_") ||
                            track.id.startsWith("stream_sync_") ||
                            track.releaseName.contains("Stream", true)
                    val cleanDisplayTitle = if (count == 1) baseLang else "$baseLang  #$count"

                    val itemLayout = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        background = if (isSelected) makeRoundedBg("#2EE50914".toColorInt(), 11f, "#80FF4D57".toColorInt(), 1f) else null
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(3) }
                        setOnClickListener {
                            vibrateTap(this)
                            Toast.makeText(activity, "Loading $baseLang...", Toast.LENGTH_SHORT).show()
                            scope.launch {
                                val parsed = onDownloadSubtitleTrack(track)
                                if (parsed.isNotEmpty()) {
                                    selectedSubtitleId = track.id
                                    subtitleOffsetMs = 0L
                                    activeSubtitleCues = parsed
                                    attachedPlayer?.currentPosition?.let { renderSubtitleAtPosition(it) }
                                    Toast.makeText(activity, "✓ $baseLang (${parsed.size})", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(activity, "Failed to load track — try another", Toast.LENGTH_SHORT).show()
                                }
                            }
                            dialog.dismiss()
                        }
                    }

                    val langTv = TextView(activity).apply {
                        text = cleanDisplayTitle
                        setTextColor(if (isSelected) Color.WHITE else "#D0D7E2".toColorInt())
                        textSize = 13.5f
                        typeface = fontBold
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    itemLayout.addView(langTv)

                    if (isStreamSynced) {
                        val badge = TextView(activity).apply {
                            text = "⚡ SYNC"
                            setTextColor("#FFE066".toColorInt())
                            textSize = 9.5f
                            typeface = fontBold
                            background = makeRoundedBg("#28FFE066".toColorInt(), 8f, "#66FFE066".toColorInt(), 0.8f)
                            setPadding(dp(7), dp(2), dp(7), dp(2))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { marginEnd = dp(8) }
                        }
                        itemLayout.addView(badge)
                    }

                    if (isSelected) {
                        val ivCheck = ImageView(activity).apply {
                            setImageDrawable(VectorIcons.createCheckMarkIcon(activity, Color.WHITE))
                            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
                        }
                        itemLayout.addView(ivCheck)
                    }
                    tracksContainer.addView(itemLayout)
                }
            }
        }

        btnRefreshSubs.setOnClickListener {
            flashTap(btnRefreshSubs) {
                btnRefreshSubs.text = "..."
                onRequestRefreshSubtitles { freshSubs ->
                    availableSubtitles = freshSubs
                    btnRefreshSubs.text = "Reload"
                    renderAvailableLanguageChipsAndTracks()
                }
            }
        }

        if (availableSubtitles.isEmpty()) {
            btnRefreshSubs.performClick()
        } else {
            renderAvailableLanguageChipsAndTracks()
        }

        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setLayout(dialogWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun vibrateTap(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    private fun saveAndApplySubtitleStyle() {
        activity.getSharedPreferences(PREFS_SUB_STYLE, Context.MODE_PRIVATE).edit()
            .putFloat("sub_size_sp", subtitleTextSizeSp)
            .putInt("sub_text_color", subtitleTextColor)
            .putInt("sub_bg_alpha", subtitleBgAlpha)
            .putInt("sub_extra_lift_dp", subtitleExtraLiftDp)
            .apply()
        applySubtitleStyleToOverlay()
        animateSubtitlePositionForControls(controlsVisible = controlsOverlay.isVisible, animate = true)
    }

    private fun applySubtitleStyleToOverlay() {
        if (!isInPipMode) {
            tvSubtitleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleTextSizeSp)
        }
        tvSubtitleOverlay.setTextColor(subtitleTextColor)
        if (subtitleBgAlpha <= 10) {
            tvSubtitleOverlay.background = null
            tvSubtitleOverlay.setShadowLayer(12f, 0f, 3.5f, Color.BLACK)
        } else {
            tvSubtitleOverlay.setShadowLayer(6f, 0f, 2f, Color.BLACK)
            tvSubtitleOverlay.background = makeRoundedBg(
                ColorUtils.setAlphaComponent("#0B0D13".toColorInt(), subtitleBgAlpha),
                8f
            )
        }
    }

    fun loadExternalSubtitleFromUri(uri: Uri) {
        scope.launch {
            val parsedCues = SubtitleEngine.parseLocalSubtitleUri(activity, uri)
            if (parsedCues.isNotEmpty()) {
                val localTrack = SubtitleTrack(
                    id = "local_user_sub_${System.currentTimeMillis()}",
                    languageCode = "custom",
                    languageLabel = "Custom Subtitle",
                    releaseName = "Local File",
                    url = uri.toString()
                )
                availableSubtitles = listOf(localTrack) + availableSubtitles
                selectedSubtitleId = localTrack.id
                activeSubtitleCues = parsedCues
                subtitleOffsetMs = 0L
                attachedPlayer?.currentPosition?.let { renderSubtitleAtPosition(it) }
                Toast.makeText(activity, "✓ Subtitle Loaded (${parsedCues.size})", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(activity, "Invalid .SRT / .VTT / .ASS file", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun enterMiniPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            try {
                val appOps = activity.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                val allowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    appOps?.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_PICTURE_IN_PICTURE,
                        Process.myUid(),
                        activity.packageName
                    ) == AppOpsManager.MODE_ALLOWED
                } else true

                if (allowed) {
                    isInPipMode = true
                    controlsOverlay.visibility = View.GONE
                    unobtrusiveBufferingPill.visibility = View.GONE
                    btnSkipIntro.visibility = View.GONE
                    btnFloatingNextEpisode.visibility = View.GONE
                    holdSpeed2xPill.visibility = View.GONE
                    gestureIndicatorCard.visibility = View.GONE
                    animateSubtitlePositionForControls(controlsVisible = false, animate = false)
                    val params = PictureInPictureParams.Builder()
                        .setAspectRatio(Rational(16, 9))
                        .build()
                    val entered = activity.enterPictureInPictureMode(params)
                    if (entered) return
                }
            } catch (_: Exception) {
            }
        }
        if (isFullscreen) {
            applyFullscreenState(false)
        }
    }

    fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        isInPipMode = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            controlsOverlay.visibility = View.GONE
            unobtrusiveBufferingPill.visibility = View.GONE
            btnSkipIntro.visibility = View.GONE
            btnFloatingNextEpisode.visibility = View.GONE
            holdSpeed2xPill.visibility = View.GONE
            gestureIndicatorCard.visibility = View.GONE
            tvSubtitleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            tvSubtitleOverlay.setPadding(dp(6), dp(1), dp(6), dp(1))
            (tvSubtitleOverlay.layoutParams as? FrameLayout.LayoutParams)?.apply {
                setMargins(dp(6), 0, dp(6), dp(4))
                tvSubtitleOverlay.layoutParams = this
            }
            animateSubtitlePositionForControls(controlsVisible = false, animate = false)
        } else {
            tvSubtitleOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, subtitleTextSizeSp)
            tvSubtitleOverlay.setPadding(dp(12), dp(5), dp(12), dp(5))
            (tvSubtitleOverlay.layoutParams as? FrameLayout.LayoutParams)?.apply {
                setMargins(dp(18), 0, dp(18), dp(14))
                tvSubtitleOverlay.layoutParams = this
            }
            showControlsWithFade()
        }
    }

    private fun showPlaybackSpeedDialog(engine: PrimePlayerEngine) {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val speeds = listOf(
            0.5f to "0.5x",
            0.75f to "0.75x",
            1.0f to "1x (Normal)",
            1.25f to "1.25x",
            1.5f to "1.5x",
            1.75f to "1.75x",
            2.0f to "2x"
        )

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRoundedBg("#F210131A".toColorInt(), 16f, "#33FFFFFF".toColorInt(), 1f)
            setPadding(dp(22), dp(14), dp(22), dp(14))
        }

        speeds.forEach { (spd, label) ->
            val isSel = spd == currentPlaybackSpeed
            val tv = TextView(activity).apply {
                text = label
                textSize = 13.5f
                typeface = fontBold
                setTextColor(if (isSel) Color.WHITE else "#94A3B8".toColorInt())
                background = if (isSel) makeRoundedBg("#2EE50914".toColorInt(), 9f, "#80FF4D57".toColorInt(), 1f) else null
                setPadding(dp(14), dp(9), dp(24), dp(9))
                setOnClickListener {
                    currentPlaybackSpeed = spd
                    engine.player?.playbackParameters = PlaybackParameters(spd)
                    val shortLbl = if (spd == 1.0f) "1x" else "${spd}x"
                    tvBottomSpeedLabel.text = shortLbl
                    dialog.dismiss()
                }
            }
            card.addView(tv)
        }

        dialog.setContentView(card)
        dialog.show()
    }

    fun applyFullscreenState(enterFullscreen: Boolean) {
        isFullscreen = enterFullscreen
        btnInlineFullscreen.setImageDrawable(
            VectorIcons.createFullscreenIcon(activity, isFullscreen = enterFullscreen)
        )
        onFullscreenChanged(enterFullscreen)

        if (enterFullscreen) {
            btnMinimizePlayer.visibility = View.VISIBLE
            btnTopServerOnly.visibility = View.VISIBLE
            btnTopQualityOnly.visibility = View.VISIBLE
            btnTopLock.visibility = View.VISIBLE
            fullscreenBottomActionsRow.visibility = View.VISIBLE
            btnBottomNextEpisode.visibility = if (hasNextEpisodeAvailable) View.VISIBLE else View.GONE
            vBottomPlayerSeparator.visibility = View.GONE

            playerContainer.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )

            WindowCompat.setDecorFitsSystemWindows(activity.window, false)
            WindowInsetsControllerCompat(activity.window, playerContainer).let { controller ->
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            WindowCompat.setDecorFitsSystemWindows(activity.window, true)
            WindowInsetsControllerCompat(activity.window, playerContainer).show(WindowInsetsCompat.Type.systemBars())

            btnMinimizePlayer.visibility = View.GONE
            btnTopServerOnly.visibility = View.VISIBLE
            btnTopQualityOnly.visibility = View.VISIBLE
            btnTopLock.visibility = View.GONE
            fullscreenBottomActionsRow.visibility = View.GONE
            vBottomPlayerSeparator.visibility = View.VISIBLE

            resizeModeIndex = 0
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            tvBottomAspectLabel.text = "Fit"

            playerContainer.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                computeInline16By9HeightPx()
            )
        }
        playerContainer.requestLayout()
        animateSubtitlePositionForControls(controlsVisible = controlsOverlay.isVisible, animate = false)
        resetAutoHide()
    }

    fun setTitle(title: String) {
        tvTopPlayerTitle.text = title
    }

    fun setServerBadgeLabel(serverName: String) {
        currentActiveServerName = serverName
        btnTopServerOnly.text = ""
    }

    fun onEngineQualityDetected(qualityBadge: String) {
        if (selectedQualityHeight == null) {
            btnTopQualityOnly.text = formatShortQualityLogo(qualityBadge)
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

    fun setLoadingState(visible: Boolean) {
        setBufferingState(visible)
    }

    fun resetForNewStream(isActiveMode: Boolean, isSeries: Boolean = false) {
        isCurrentMediaSeries = isSeries
        hasSkippedIntroForCurrentMedia = false
        hasRenderedInitialFrameForStream = false
        selectedQualityHeight = null
        btnSkipIntro.visibility = View.GONE
        btnFloatingNextEpisode.visibility = View.GONE
        playerErrorOverlay.visibility = View.GONE

        if (isSeries) {
            detectedIntroStartMs = 15_000L
            detectedIntroEndMs = 90_000L
        } else {
            detectedIntroStartMs = -1L
            detectedIntroEndMs = -1L
        }

        tvElapsed.text = "00:00"
        tvDuration.text = "00:00"
        seekBar.progress = 0
        seekBar.secondaryProgress = 0
        tvSubtitleOverlay.text = ""
        tvSubtitleOverlay.visibility = View.GONE
        setBufferingState(isActiveMode)
    }

    fun updateAvailableSubtitles(
        subs: List<SubtitleTrack>,
        activeCues: List<SubtitleCue>? = null,
        selectedId: String? = null
    ) {
        availableSubtitles = subs
        if (activeCues != null) {
            activeSubtitleCues = activeCues
            if (!isCurrentMediaSeries) {
                val introCue = activeCues.firstOrNull { cue ->
                    cue.startMs in 5_000L..120_000L &&
                            (cue.text.contains("intro", ignoreCase = true) ||
                                    cue.text.contains("theme", ignoreCase = true) ||
                                    cue.text.contains("opening", ignoreCase = true))
                }
                if (introCue != null) {
                    detectedIntroStartMs = introCue.startMs
                    detectedIntroEndMs = (introCue.endMs + 45_000L).coerceAtMost(130_000L)
                }
            }
        }
        if (selectedId != null) selectedSubtitleId = selectedId
        attachedPlayer?.currentPosition?.let { renderSubtitleAtPosition(it) }
    }

    fun getAvailableSubtitles(): List<SubtitleTrack> = availableSubtitles
    fun getSelectedSubtitleId(): String = selectedSubtitleId
    fun getActiveSubtitleCues(): List<SubtitleCue> = activeSubtitleCues

    fun updatePlayPauseVectorIcon(isPlaying: Boolean) {
        btnCenterPlayPause.setImageDrawable(
            VectorIcons.createPlayPauseIcon(activity, isPlaying = isPlaying)
        )
    }

    fun showControlsWithFade() {
        if (isInPipMode) return
        controlsOverlay.removeCallbacks(autoHideRunnable)
        controlsOverlay.animate().cancel()

        val p = attachedPlayer
        if (p != null) {
            updatePlayPauseVectorIcon(p.isPlaying)
            val dur = p.duration
            val pos = p.currentPosition.coerceAtLeast(0L)
            if (dur > 0 && !isUserSeeking) {
                seekBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                seekBar.secondaryProgress = (p.bufferedPercentage * 10).coerceIn(0, 1000)
                tvElapsed.text = formatTimeMs(pos)
                tvDuration.text = formatTimeMs(dur)
            }
        }

        if (isBufferingNow) {
            unobtrusiveBufferingPill.visibility = View.GONE
            centerBufferingSpinner.visibility = View.VISIBLE
            btnCenterPlayPause.visibility = View.INVISIBLE
        }

        if (!controlsOverlay.isVisible) {
            controlsOverlay.alpha = 0f
            controlsOverlay.visibility = View.VISIBLE
        }
        controlsOverlay.animate()
            .alpha(1f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .start()

        animateSubtitlePositionForControls(controlsVisible = true, animate = true)
        scheduleAutoHideIfPlaying()
    }

    fun hideControlsSmoothly() {
        controlsOverlay.removeCallbacks(autoHideRunnable)
        if (!controlsOverlay.isVisible) return

        animateSubtitlePositionForControls(controlsVisible = false, animate = true)
        controlsOverlay.animate().cancel()
        controlsOverlay.animate()
            .alpha(0f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                controlsOverlay.visibility = View.GONE
                controlsOverlay.alpha = 1f
                if (isBufferingNow && !isInPipMode) {
                    unobtrusiveBufferingPill.visibility = View.VISIBLE
                }
            }
            .start()
    }

    private fun resetAutoHide() {
        if (isInPipMode) return
        controlsOverlay.removeCallbacks(autoHideRunnable)
        if (!controlsOverlay.isVisible || controlsOverlay.alpha < 0.9f) {
            showControlsWithFade()
        } else {
            scheduleAutoHideIfPlaying()
        }
    }

    private fun seekByDeltaMs(
        engine: PrimePlayerEngine,
        deltaMs: Long,
        keepOverlayHidden: Boolean = false
    ) {
        val exo = engine.player ?: return
        val dur = exo.duration
        val target = (exo.currentPosition + deltaMs).coerceAtLeast(0L)
        val newPos = if (dur > 0) min(target, dur) else target
        exo.seekTo(newPos)
        if (dur > 0) {
            seekBar.progress = ((newPos * 1000L) / dur).toInt().coerceIn(0, 1000)
            tvElapsed.text = formatTimeMs(newPos)
        }
        renderSubtitleAtPosition(newPos)
        if (!keepOverlayHidden) {
            resetAutoHide()
        }
    }

    private fun formatTimeMs(ms: Long): String {
        val totalSecs = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSecs / 3600
        val mins = (totalSecs % 3600) / 60
        val secs = totalSecs % 60
        return if (hours > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun release() {
        attachedPlayer?.removeListener(playerStateListener)
        attachedPlayer = null
        progressJob?.cancel()
        controlsOverlay.removeCallbacks(autoHideRunnable)
        playerContainer.removeCallbacks(hideGestureIndicatorRunnable)
        doubleTapLeftFeedback.removeCallbacks(hideDoubleTapLeftRunnable)
        doubleTapRightFeedback.removeCallbacks(hideDoubleTapRightRunnable)
    }
}