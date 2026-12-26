package com.primeott.app.presentation.detail

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.primeott.app.R
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.PrimeVodExtractor
import com.primeott.app.data.repository.SeriesEpisode
import com.primeott.app.domain.model.CastMember
import com.primeott.app.domain.model.MovieFullDetails
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.domain.model.SubtitleTrack
import com.primeott.app.domain.model.VodItem
import com.primeott.app.presentation.common.AnimUtils
import com.primeott.app.presentation.player.PrimePlayerEngine
import com.primeott.app.presentation.sections.VodGridAdapter
import com.primeott.app.presentation.watch.WatchRoomActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@OptIn(UnstableApi::class)
class ContentDetailActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_VOD = "extra_vod_item"
        private const val SNIFFER_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

        private const val TMDB_API_KEY = com.primeott.app.core.AppConfig.TMDB_API_KEY_ALT

        private val FLIX_INITIAL_LEFT_COLOR = "#233242".toColorInt()
        private val FLIX_INITIAL_RIGHT_COLOR = "#000000".toColorInt()

        private val detailsCache = ConcurrentHashMap<String, MovieFullDetails>()
        private val paletteCache = ConcurrentHashMap<String, Pair<Int, Int>>()
        private val distinctCoverCache = ConcurrentHashMap<String, String>()
        private val actorCreditsCache = ConcurrentHashMap<String, List<VodItem>>()
        private val resolvedStreamCache = ConcurrentHashMap<String, Pair<Int, StreamSource>>()

        private val AD_BLOCK_KEYWORDS = listOf(
            "doubleclick", "googlesyndication", "popads", "popcash", "adsterra",
            "propellerads", "exoclick", "juicyads", "clickadu", "adnxs", "taboola",
            "outbrain", "histats", "yandex.ru/metrika", "google-analytics", "sbx.pages.dev"
        )
    }

    private sealed class NavHistoryEntry {
        data class MovieState(
            val vod: VodItem,
            val scrollY: Int
        ) : NavHistoryEntry()

        data class ActorState(
            val actor: CastMember,
            val credits: List<VodItem>,
            val filterMode: String,
            val sortByYearDesc: Boolean,
            val firstVisibleGridPos: Int
        ) : NavHistoryEntry()
    }

    private val navigationBackStack = ArrayDeque<NavHistoryEntry>()

    private lateinit var playerEngine: PrimePlayerEngine
    private lateinit var moviePlayerController: MovieInlinePlayerController

    private var currentVod: VodItem? = null
    private var fullDetails: MovieFullDetails? = null

    private val resolvedDirectStreams = mutableListOf<StreamSource>()
    private var providerTargets: List<StreamSource> = emptyList()
    private var smartRankedIndices: List<Int> = emptyList()
    private var currentRankPointer: Int = 0
    private var currentProviderIndex: Int = 0
    private var triedServersCount: Int = 0
    @Volatile
    private var hasLockedPrimaryStream: Boolean = false
    @Volatile
    private var isSilentHdUpgradeInProgress: Boolean = false
    private var silentHdUpgradeAttemptedCount: Int = 0
    private val attemptedUpgradeProviderIndices = HashSet<Int>()
    private var isPlayerModeActive: Boolean = false
    private var isSnifferInitialized: Boolean = false

    private var selectedSeason: Int = 1
    private var selectedEpisode: Int = 1
    private var currentSeasonEpisodes: List<SeriesEpisode> = emptyList()

    private var isOverviewExpanded: Boolean = false
    private var fullOverviewRawText: String = ""

    private var snifferTimeoutJob: Job? = null
    private var snifferGraceLaunchJob: Job? = null
    private var silentHdUpgradeTimeoutJob: Job? = null
    private var subtitlePrefetchJob: Job? = null
    private var detailsFetchJob: Job? = null
    private var streamFetchJob: Job? = null
    private var coverResolveJob: Job? = null

    private var currentLeftBrightColor: Int = FLIX_INITIAL_LEFT_COLOR
    private var currentRightDarkColor: Int = FLIX_INITIAL_RIGHT_COLOR
    private var colorExtractionAnimator: ValueAnimator? = null
    private lateinit var fullScreenAmbientDrawable: FlixVisionFullScreenAmbientDrawable

    private lateinit var fontProductBold: Typeface
    private lateinit var fontProductRegular: Typeface

    private lateinit var rootFrameWrapper: FrameLayout
    private lateinit var heroBackdropFixedContainer: FrameLayout
    private lateinit var ivHeroBackdrop: ImageView
    private lateinit var vFullDynamicAmbientBg: View

    private lateinit var rootVerticalLayout: LinearLayout
    private lateinit var heroTopActionsRow: FrameLayout
    private lateinit var btnTopBackHero: ImageView
    private lateinit var btnFavBox: ImageView
    private lateinit var headlessSnifferWebView: WebView
    private var parallelBackupSnifferWebView: WebView? = null
    private var parallelSnifferProviderIndex: Int = -1

    private lateinit var detailsScrollView: ScrollView
    private lateinit var detailsMasterColumn: LinearLayout
    private lateinit var vHeroTopSpacer: View
    private lateinit var contentSheetColumn: LinearLayout

    private lateinit var tvMovieTitle: TextView
    private lateinit var tvMovieGenresLine: TextView
    private lateinit var metaPillsRow: LinearLayout
    private lateinit var btnPlayNowMain: LinearLayout
    private lateinit var tvPlayNowBtnLabel: TextView
    private lateinit var btnWatchPartyBox: LinearLayout
    private lateinit var btnTrailerBox: LinearLayout
    private lateinit var btnDownloadBox: FrameLayout
    private lateinit var ivDownloadIcon: ImageView
    private lateinit var tvDownloadProgressPct: TextView
    private lateinit var btnAiDetailSummary: LinearLayout
    private lateinit var tvAiPeekLabel: TextView
    private var aiPeekAnimator: ValueAnimator? = null
    private var aiPeekExpandRunnable: Runnable? = null
    private var aiPeekCollapseRunnable: Runnable? = null

    private lateinit var seriesContainer: LinearLayout
    private lateinit var seasonTabsRow: LinearLayout
    private lateinit var rvEpisodes: RecyclerView

    private lateinit var tvOverviewText: TextView
    private lateinit var crewMetadataContainer: LinearLayout
    private lateinit var rowDirector: LinearLayout
    private lateinit var tvDirectorValue: TextView
    private lateinit var rowWriters: LinearLayout
    private lateinit var tvWritersValue: TextView

    private lateinit var tvCastHeader: TextView
    private lateinit var rvCast: RecyclerView
    private lateinit var tvRecommendedHeader: TextView
    private lateinit var rvRecommended: RecyclerView
    private lateinit var tvMoreLikeHeader: TextView
    private lateinit var rvMoreLike: RecyclerView

    private lateinit var actorPageOverlay: LinearLayout
    private lateinit var ivActorPageAvatar: ImageView
    private lateinit var tvActorPageName: TextView
    private lateinit var tvActorMoviesTab: TextView
    private lateinit var tvActorSeriesTab: TextView
    private lateinit var btnActorSort: ImageView
    private lateinit var actorPageSpinner: ProgressBar
    private lateinit var rvActorCreditsGrid: RecyclerView
    private var currentActiveActor: CastMember? = null
    private var currentActorCreditsList: List<VodItem> = emptyList()
    private var currentActorFilterMode: String = "ALL"
    private var currentActorSortByYearDesc: Boolean = true

    private var pendingResumePositionMs: Long = 0L

    private val localSubtitleLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            moviePlayerController.loadExternalSubtitleFromUri(uri)
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.primeott.app.presentation.common.LocaleHelper.applyLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        fontProductBold = runCatching {
            ResourcesCompat.getFont(this, R.font.product_sans_bold)
        }.getOrNull() ?: Typeface.create("sans-serif", Typeface.BOLD)

        fontProductRegular = runCatching {
            ResourcesCompat.getFont(this, R.font.product_sans_egular)
        }.getOrNull() ?: Typeface.create("sans-serif", Typeface.NORMAL)

        val item = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_VOD, VodItem::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_VOD)
        } ?: run {
            finish()
            return
        }
        currentVod = item

        setContentView(R.layout.activity_content_detail)

        val detailHost = findViewById<ViewGroup>(android.R.id.content)
        if (detailHost != null) {
            detailMaintenanceOverlay = com.primeott.app.presentation.common.SectionMaintenanceOverlay(
                context = this,
                sectionKey = if (item.isSeries) SessionManager.SECTION_SERIES else SessionManager.SECTION_MOVIES,
                bottomClearanceDp = 24,
                showBackButton = true,
                onBackClicked = { finish() },
                onStateChanged = { locked ->
                    if (locked && ::playerEngine.isInitialized) {
                        playerEngine.pauseAndReleaseSocket()
                    }
                }
            ).also { it.attachTo(detailHost) }
        }

        moviePlayerController = MovieInlinePlayerController(
            activity = this,
            scope = lifecycleScope,
            fontBold = fontProductBold,
            fontRegular = fontProductRegular,
            onMinimizeToCover = { switchToPosterShowcaseMode(saveCurrentPlayerPos = true, animateTransition = true) },
            onFullscreenChanged = { enterFull ->
                if (enterFull) {
                    heroBackdropFixedContainer.visibility = View.GONE
                    heroTopActionsRow.visibility = View.GONE
                    vHeroTopSpacer.visibility = View.GONE
                    detailsScrollView.visibility = View.GONE
                } else {
                    detailsScrollView.visibility = View.VISIBLE
                }
            },
            onServerSelected = { srvIdx, server ->
                ensureSnifferReady()
                playerEngine.player?.let { exo ->
                    if (exo.currentPosition > 3000L) {
                        pendingResumePositionMs = exo.currentPosition
                    }
                }
                playerEngine.pauseAndReleaseSocket()
                stopParallelBackupSniffer()
                currentProviderIndex = srvIdx
                triedServersCount = 0
                hasLockedPrimaryStream = false
                resolvedDirectStreams.clear()

                moviePlayerController.onServerSwitchingStarted(server.label)

                if (server.isDirectStream) {
                    onRawStreamIntercepted(
                        url = server.url,
                        referer = server.referer,
                        origin = server.origin,
                        userAgent = server.userAgent,
                        explicitLabel = server.label,
                        winningProviderIndex = srvIdx
                    )
                } else {
                    loadProviderInHeadlessSniffer(srvIdx, allowParallelRace = false)
                }
            },
            onRequestRefreshSubtitles = { onResult ->
                val vod = currentVod
                if (vod != null) {
                    lifecycleScope.launch {
                        val fresh = withContext(Dispatchers.IO) {
                            OttRepository.fetchRealSubtitlesForMovie(
                                vod.id,
                                fullDetails?.imdbId.orEmpty(),
                                vod.isSeries,
                                selectedSeason,
                                selectedEpisode,
                                forceRefresh = true
                            )
                        }
                        val existingEmbedded = moviePlayerController.getAvailableSubtitles()
                            .filter { it.id.startsWith("hls_sub_") || it.id.startsWith("stream_sync_") || it.id.startsWith("local_") }
                        val merged = com.primeott.app.presentation.player.SubtitleEngine.dedupeAndRankTracks(existingEmbedded + fresh)
                        onResult(merged)
                    }
                } else {
                    onResult(emptyList())
                }
            },
            onDownloadSubtitleTrack = { track ->
                withContext(Dispatchers.IO) {
                    val hdrs = if (track.id.startsWith("hls_sub_") || track.id.startsWith("stream_sync_")) {
                        playerEngine.getActiveStreamHeaders()
                    } else {
                        emptyMap()
                    }
                    OttRepository.downloadAndParseSubtitles(track, hdrs)
                }
            },
            onPickLocalSubtitleFile = {
                runCatching { localSubtitleLauncher.launch("*/*") }
            },
            onSaveProgressTick = { pos, dur ->
                currentVod?.let { v ->
                    pendingResumePositionMs = pos
                    SessionManager.saveWatchProgress(this@ContentDetailActivity, v, pos, dur)
                }
            },
            onRetryPlayback = {
                val vod = currentVod
                if (vod != null) {
                    val cacheKey = "${vod.id}_${selectedSeason}_$selectedEpisode"
                    resolvedStreamCache.remove(cacheKey)
                    startStreamExtractionForEpisodeOrMovie(vod, selectedSeason, selectedEpisode, runWebViewNow = true)
                }
            },
            onNextEpisodeRequested = {
                playNextEpisodeIfAvailable()
            }
        )

        bindXmlViewsAndListeners()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleSmartBackNavigation()
            }
        })

        val reconnectOverlay = com.primeott.app.presentation.player.PlayerReconnectOverlay(this) {
            playerEngine.retryCurrentSource()
        }
        findViewById<android.view.ViewGroup>(R.id.playerContainer)?.let { reconnectOverlay.attachTo(it) }

        playerEngine = PrimePlayerEngine(
            context = this,
            scope = lifecycleScope,
            onSourceSwitched = { _, src ->
                moviePlayerController.setServerBadgeLabel(src.label)
                moviePlayerController.updatePlayPauseVectorIcon(true)
            },
            onRealQualityDetected = { qualityBadge, _ ->
                runOnUiThread {
                    moviePlayerController.onEngineQualityDetected(qualityBadge)
                }
            },
            onFirstFrameRendered = {
                runOnUiThread {
                    reconnectOverlay.hide()
                    moviePlayerController.onFirstFrameRendered()
                }
            },
            onPlaybackExhausted = {
                runOnUiThread {
                    hasLockedPrimaryStream = false
                    tryNextProviderInBackground()
                }
            },
            onEmbeddedSubtitlesFound = { embeddedTracks ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val merged = com.primeott.app.presentation.player.SubtitleEngine.dedupeAndRankTracks(
                        embeddedTracks + moviePlayerController.getAvailableSubtitles()
                    )
                    withContext(Dispatchers.Main) {
                        moviePlayerController.updateAvailableSubtitles(merged)
                    }
                    // إذا وُجدت ترجمة عربية مدمجة في البث أو لم يتم تحميل ترجمة بعد، نفعّلها تلقائياً
                    val preferredEmbedded = embeddedTracks.firstOrNull { it.languageCode == "ar" }
                        ?: embeddedTracks.firstOrNull()
                    if (preferredEmbedded != null &&
                        (preferredEmbedded.languageCode == "ar" || moviePlayerController.getActiveSubtitleCues().isEmpty()) &&
                        moviePlayerController.getSelectedSubtitleId() != "NONE"
                    ) {
                        val cues = OttRepository.downloadAndParseSubtitles(
                            preferredEmbedded,
                            playerEngine.getActiveStreamHeaders()
                        )
                        if (cues.size > 5) {
                            withContext(Dispatchers.Main) {
                                moviePlayerController.updateAvailableSubtitles(merged, cues, preferredEmbedded.id)
                            }
                        }
                    }
                }
            },
            onStreamQualityAnalyzed = { maxAvailableHeight, variantCount ->
                runOnUiThread {
                    val v = currentVod ?: return@runOnUiThread
                    val activeSrc = resolvedDirectStreams.firstOrNull()
                    if (activeSrc != null && maxAvailableHeight > 0) {
                        PrimeVodExtractor.cacheDirectStream(
                            v.id,
                            v.isSeries,
                            selectedSeason,
                            selectedEpisode,
                            activeSrc,
                            knownMaxHeight = maxAvailableHeight
                        )
                    }
                    // إذا كان السيرفر المختار يبث SD فقط (<= 480p بدون جودات أعلى) نبحث في الخلفية بصمت عن سيرفر FHD/HD ونرقّيه تلقائياً!
                    if (maxAvailableHeight in 1..480 && variantCount <= 1) {
                        trySilentUpgradeFromSdInBackground()
                    }
                }
            },
            onReconnectStateChanged = { attempt, maxAttempts, failed ->
                val hasMoreProviders = currentProviderIndex < providerTargets.lastIndex
                if (failed && hasMoreProviders) {
                    reconnectOverlay.hide()
                } else {
                    reconnectOverlay.updateState(attempt, maxAttempts, failed)
                }
            }
        )

        moviePlayerController.bindEngineAndActions(
            engine = playerEngine,
            getProviders = { providerTargets },
            getCurrentProviderIdx = { currentProviderIndex }
        )

        // فتح صفحة الفيلم فوراً في 0ms عند الضغط على الكرت، وبدء التسخين المسبق فوراً
        loadVodItemIntoScreen(item, resetScroll = true, animatePageEntry = false)
        moviePlayerController.startProgressAndNetworkLoop(playerEngine)
        observeActiveDownloadState()

        val offlineUri = intent.getStringExtra("offline_local_uri").orEmpty()
        if (offlineUri.isNotBlank()) {
            val offlineLabel = intent.getStringExtra("offline_quality_label").orEmpty().ifBlank { "Offline" }
            btnDownloadBox.post {
                playDownloadedLocalVideo(offlineUri, offlineLabel)
            }
        }
    }

    private fun ensureSnifferReady() {
        if (!isSnifferInitialized && !isDestroyed && !isFinishing) {
            isSnifferInitialized = true
            setupInvisibleStreamSniffer()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        moviePlayerController.onPictureInPictureModeChanged(isInPictureInPictureMode)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (isPlayerModeActive && this::playerEngine.isInitialized) {
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY,
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (playerEngine.isPlaying()) playerEngine.pause() else playerEngine.resume()
                    moviePlayerController.updatePlayPauseVectorIcon(playerEngine.isPlaying())
                    return true
                }
                android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    playerEngine.player?.let { p ->
                        p.seekTo((p.currentPosition - 10_000L).coerceAtLeast(0L))
                    }
                    return true
                }
                android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    playerEngine.player?.let { p ->
                        val dur = p.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                        p.seekTo((p.currentPosition + 10_000L).coerceAtMost(dur))
                    }
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun handleSmartBackNavigation() {
        when {
            moviePlayerController.isFullscreen -> {
                moviePlayerController.applyFullscreenState(false)
            }
            actorPageOverlay.isVisible -> {
                closeActorPageOverlayAndRestoreIfNeeded()
            }
            isPlayerModeActive -> {
                switchToPosterShowcaseMode(saveCurrentPlayerPos = true, animateTransition = true)
            }
            navigationBackStack.isNotEmpty() -> {
                when (val prev = navigationBackStack.removeLast()) {
                    is NavHistoryEntry.ActorState -> {
                        restoreActorPageFromState(prev)
                    }
                    is NavHistoryEntry.MovieState -> {
                        loadVodItemIntoScreen(
                            vod = prev.vod,
                            resetScroll = false,
                            targetScrollY = prev.scrollY,
                            animatePageEntry = true
                        )
                    }
                }
            }
            else -> {
                finish()
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun dpF(value: Float): Float = value * resources.displayMetrics.density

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

    private fun bindXmlViewsAndListeners() {
        fullScreenAmbientDrawable = FlixVisionFullScreenAmbientDrawable(
            coverHeightPx = dpF(365f),
            bottomFadeStartAtRestPx = dpF(170f),
            fullOpaqueYAtRestPx = dpF(285f),
            scrollToHideDistancePx = dpF(195f)
        )

        rootFrameWrapper = findViewById(R.id.rootFrameWrapper)
        heroBackdropFixedContainer = findViewById(R.id.heroBackdropFixedContainer)
        ivHeroBackdrop = findViewById(R.id.ivHeroBackdrop)
        vFullDynamicAmbientBg = findViewById(R.id.vFullDynamicAmbientBg)
        vFullDynamicAmbientBg.background = fullScreenAmbientDrawable

        headlessSnifferWebView = findViewById(R.id.headlessSnifferWebView)
        rootVerticalLayout = findViewById(R.id.rootVerticalLayout)

        val includedPlayerFrame = findViewById<FrameLayout>(R.id.includedMoviePlayer)
        moviePlayerController.bindFromXml(includedPlayerFrame)

        detailsScrollView = findViewById(R.id.detailsScrollView)
        detailsMasterColumn = findViewById(R.id.detailsMasterColumn)
        vHeroTopSpacer = findViewById(R.id.vHeroTopSpacer)
        contentSheetColumn = findViewById(R.id.contentSheetColumn)

        tvMovieTitle = findViewById(R.id.tvMovieTitle)
        tvMovieGenresLine = findViewById(R.id.tvMovieGenresLine)
        metaPillsRow = findViewById(R.id.metaPillsRow)

        btnPlayNowMain = findViewById(R.id.btnPlayNowMain)
        tvPlayNowBtnLabel = findViewById(R.id.tvPlayNowBtnLabel)
        btnWatchPartyBox = findViewById(R.id.btnWatchPartyBox)
        btnTrailerBox = findViewById(R.id.btnTrailerBox)
        btnDownloadBox = findViewById(R.id.btnDownloadBox)
        ivDownloadIcon = findViewById(R.id.ivDownloadIcon)
        tvDownloadProgressPct = findViewById(R.id.tvDownloadProgressPct)
        btnAiDetailSummary = findViewById(R.id.btnAiDetailSummary)
        tvAiPeekLabel = findViewById(R.id.tvAiPeekLabel)
        btnAiDetailSummary.visibility = if (SessionManager.AI_ENABLED) View.VISIBLE else View.GONE
        com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
            btnAiDetailSummary, scaleOnFocus = 1.06f, cornerRadiusDp = 20f, makeFocusable = true
        )
        btnAiDetailSummary.setOnClickListener {
            cancelAiButtonAutoPeek()
            showAiDetailSummarySheet()
        }
        AnimUtils.attachPressBounce(btnAiDetailSummary)
        if (SessionManager.AI_ENABLED) {
            scheduleAiButtonAutoPeek()
        }

        seriesContainer = findViewById(R.id.seriesContainer)
        seasonTabsRow = findViewById(R.id.seasonTabsRow)
        rvEpisodes = findViewById(R.id.rvEpisodes)
        rvEpisodes.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)

        tvOverviewText = findViewById(R.id.tvOverviewText)
        crewMetadataContainer = findViewById(R.id.crewMetadataContainer)
        rowDirector = findViewById(R.id.rowDirector)
        tvDirectorValue = findViewById(R.id.tvDirectorValue)
        rowWriters = findViewById(R.id.rowWriters)
        tvWritersValue = findViewById(R.id.tvWritersValue)

        tvCastHeader = findViewById(R.id.tvCastHeader)
        rvCast = findViewById(R.id.rvCast)
        rvCast.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvCast.setHasFixedSize(true)

        tvRecommendedHeader = findViewById(R.id.tvRecommendedHeader)
        rvRecommended = findViewById(R.id.rvRecommended)
        rvRecommended.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvRecommended.setHasFixedSize(true)

        tvMoreLikeHeader = findViewById(R.id.tvMoreLikeHeader)
        rvMoreLike = findViewById(R.id.rvMoreLike)
        rvMoreLike.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvMoreLike.setHasFixedSize(true)

        heroTopActionsRow = findViewById(R.id.heroTopActionsRow)
        btnTopBackHero = findViewById(R.id.btnTopBackHero)
        btnFavBox = findViewById(R.id.btnFavBox)

        btnTopBackHero.background = makeRoundedBg("#4D080A10".toColorInt(), 21f, "#36FFFFFF".toColorInt(), 1f)
        btnFavBox.background = makeRoundedBg("#4D080A10".toColorInt(), 21f, "#36FFFFFF".toColorInt(), 1f)

        btnTopBackHero.setOnClickListener { handleSmartBackNavigation() }
        btnFavBox.setOnClickListener {
            val vod = currentVod ?: return@setOnClickListener
            val enrichedVod = fullDetails?.let { d ->
                vod.copy(
                    description = d.overview.ifEmpty { vod.description },
                    rating = d.rating.ifEmpty { vod.rating },
                    year = d.year.ifEmpty { vod.year }
                )
            } ?: vod
            val nowFav = OttRepository.toggleFavoriteVod(enrichedVod, this)
            updateFavoriteIcon(vod.id)
            btnFavBox.animate().scaleX(1.22f).scaleY(1.22f).setDuration(110L).withEndAction {
                btnFavBox.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
            }.start()
            val msg = if (nowFav) getString(R.string.fav_added) else getString(R.string.fav_removed)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        btnPlayNowMain.setOnClickListener { activateInlinePlayerSmoothly() }
        btnWatchPartyBox.setOnClickListener { createWatchTogetherRoom() }
        btnTrailerBox.setOnClickListener {
            val key = fullDetails?.trailerYoutubeKey.orEmpty()
            if (key.isNotEmpty()) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$key")))
            } else {
                val q = Uri.encode("${currentVod?.title ?: ""} official trailer")
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$q")))
            }
        }
        btnDownloadBox.setOnClickListener { handleDirectMovieDownload() }
        tvOverviewText.setOnClickListener { toggleOverviewExpansion() }

        AnimUtils.attachPressBounce(btnTopBackHero)
        AnimUtils.attachPressBounce(btnFavBox)
        AnimUtils.attachPressBounce(btnPlayNowMain)
        AnimUtils.attachPressBounce(btnWatchPartyBox)
        AnimUtils.attachPressBounce(btnTrailerBox)
        AnimUtils.attachPressBounce(btnDownloadBox)

        actorPageOverlay = findViewById(R.id.actorPageOverlay)
        val btnActorBack = findViewById<ImageView>(R.id.btnActorBack)
        val actorAvatarWrap = findViewById<FrameLayout>(R.id.actorAvatarWrap)
        ivActorPageAvatar = findViewById(R.id.ivActorPageAvatar)
        tvActorPageName = findViewById(R.id.tvActorPageName)
        tvActorMoviesTab = findViewById(R.id.tvActorMoviesTab)
        tvActorSeriesTab = findViewById(R.id.tvActorSeriesTab)
        btnActorSort = findViewById(R.id.btnActorSort)
        actorPageSpinner = findViewById(R.id.actorPageSpinner)
        rvActorCreditsGrid = findViewById(R.id.rvActorCreditsGrid)
        rvActorCreditsGrid.layoutManager = GridLayoutManager(this, com.primeott.app.presentation.common.DeviceDisplayUtils.vodGridSpanCount(this))

        btnActorBack.background = makeRoundedBg("#1FFFFFFF".toColorInt(), 20f, "#33FFFFFF".toColorInt(), 1f)
        btnActorBack.setOnClickListener { handleSmartBackNavigation() }

        actorAvatarWrap.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor("#18202C".toColorInt())
            setStroke(dp(2), "#E6FFFFFF".toColorInt())
        }

        btnActorSort.setImageDrawable(VectorIcons.createSortBarsIcon(this, Color.WHITE))
        btnActorSort.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor("#1A202C".toColorInt())
            setStroke(dp(1), "#33FFFFFF".toColorInt())
        }

        tvActorMoviesTab.setOnClickListener {
            currentActorFilterMode = if (currentActorFilterMode == "MOVIES") "ALL" else "MOVIES"
            refreshActorOverlayGrid()
        }
        tvActorSeriesTab.setOnClickListener {
            currentActorFilterMode = if (currentActorFilterMode == "SERIES") "ALL" else "SERIES"
            refreshActorOverlayGrid()
        }
        btnActorSort.setOnClickListener {
            currentActorSortByYearDesc = !currentActorSortByYearDesc
            Toast.makeText(
                this,
                if (currentActorSortByYearDesc) "Sorted by Release Year" else "Sorted by Rating",
                Toast.LENGTH_SHORT
            ).show()
            refreshActorOverlayGrid()
        }

        detailsScrollView.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            fullScreenAmbientDrawable.updateScrollOffset(scrollY.toFloat())
        }
    }

    private fun extractFlixVisionPalette(bitmap: Bitmap): Pair<Int, Int> {
        return try {
            val scaled = Bitmap.createScaledBitmap(bitmap, 64, 64, true)
            val numBins = 72
            val binWeights = FloatArray(numBins)
            val binCosH = FloatArray(numBins)
            val binSinH = FloatArray(numBins)
            val binSatSum = FloatArray(numBins)
            val binValSum = FloatArray(numBins)

            var coolMutedR = 0f
            var coolMutedG = 0f
            var coolMutedB = 0f
            var coolMutedWeight = 0f
            var colorfulPixelCount = 0

            val hsv = FloatArray(3)

            for (y in 4 until 62) {
                val verticalFactor = when {
                    y >= 32 -> 1.85f
                    y >= 18 -> 1.15f
                    else -> 0.70f
                }
                for (x in 2 until 62) {
                    val pixel = scaled.getPixel(x, y)
                    if (Color.alpha(pixel) < 180) continue

                    val r = Color.red(pixel)
                    val g = Color.green(pixel)
                    val b = Color.blue(pixel)
                    Color.colorToHSV(pixel, hsv)

                    val hue = hsv[0]
                    val sat = hsv[1]
                    val value = hsv[2]

                    if (value in 0.12f..0.75f) {
                        val w = (0.15f + sat) * verticalFactor
                        coolMutedR += r * w
                        coolMutedG += g * w
                        coolMutedB += b * w
                        coolMutedWeight += w
                    }

                    if (value < 0.10f || (value > 0.76f && sat < 0.32f) || sat < 0.18f) continue

                    val skinOrBeigePenalty = if (hue in 15f..50f && sat < 0.65f && value > 0.32f) {
                        0.12f
                    } else {
                        1.0f
                    }

                    if (sat >= 0.24f && value in 0.12f..0.72f) {
                        colorfulPixelCount++
                    }

                    val depthFactor = if (value in 0.12f..0.58f) 1.35f else 0.75f
                    val weight = (sat * sat * 2.2f + sat * 0.5f) * depthFactor * verticalFactor * skinOrBeigePenalty

                    val bin = ((hue / 5f).toInt()).coerceIn(0, numBins - 1)
                    val rad = Math.toRadians(hue.toDouble())
                    binWeights[bin] += weight
                    binCosH[bin] += (cos(rad).toFloat() * weight)
                    binSinH[bin] += (sin(rad).toFloat() * weight)
                    binSatSum[bin] += sat * weight
                    binValSum[bin] += value * weight
                }
            }

            var bestBin = -1
            var bestClusterScore = 0f
            for (i in 0 until numBins) {
                val prev = (i - 1 + numBins) % numBins
                val next = (i + 1) % numBins
                val clusterScore = binWeights[i] + (binWeights[prev] * 0.45f) + (binWeights[next] * 0.45f)
                if (clusterScore > bestClusterScore) {
                    bestClusterScore = clusterScore
                    bestBin = i
                }
            }

            if (colorfulPixelCount < 95 || bestBin == -1 || bestClusterScore < 0.05f) {
                return if (coolMutedWeight > 0.01f) {
                    val avgR = (coolMutedR / coolMutedWeight).toInt().coerceIn(0, 255)
                    val avgG = (coolMutedG / coolMutedWeight).toInt().coerceIn(0, 255)
                    val avgB = (coolMutedB / coolMutedWeight).toInt().coerceIn(0, 255)
                    Color.colorToHSV(Color.rgb(avgR, avgG, avgB), hsv)
                    if (hsv[1] < 0.22f) {
                        hsv[0] = 212f
                        hsv[1] = 0.34f
                    } else {
                        hsv[1] = hsv[1].coerceIn(0.24f, 0.42f)
                    }
                    hsv[2] = hsv[2].coerceIn(0.22f, 0.30f)
                    Color.HSVToColor(hsv) to "#000000".toColorInt()
                } else {
                    "#222D3A".toColorInt() to "#000000".toColorInt()
                }
            }

            val prev = (bestBin - 1 + numBins) % numBins
            val next = (bestBin + 1 + numBins) % numBins
            val totalW = (binWeights[bestBin] + binWeights[prev] * 0.45f + binWeights[next] * 0.45f).coerceAtLeast(0.001f)
            val avgCos = (binCosH[bestBin] + binCosH[prev] * 0.45f + binCosH[next] * 0.45f) / totalW
            val avgSin = (binSinH[bestBin] + binSinH[prev] * 0.45f + binSinH[next] * 0.45f) / totalW

            var dominantHue = Math.toDegrees(kotlin.math.atan2(avgSin.toDouble(), avgCos.toDouble())).toFloat()
            if (dominantHue < 0f) dominantHue += 360f

            val rawSat = (binSatSum[bestBin] + binSatSum[prev] * 0.45f + binSatSum[next] * 0.45f) / totalW
            val rawVal = (binValSum[bestBin] + binValSum[prev] * 0.45f + binValSum[next] * 0.45f) / totalW

            val finalSat = (rawSat * 1.05f).coerceIn(0.32f, 0.82f)
            val finalVal = (rawVal * 0.78f).coerceIn(0.24f, 0.38f)

            val leftBrightColor = Color.HSVToColor(floatArrayOf(dominantHue, finalSat, finalVal))
            leftBrightColor to "#000000".toColorInt()
        } catch (_: Exception) {
            "#233242".toColorInt() to "#000000".toColorInt()
        }
    }

    private fun startCoverColorExtractionAnimation(targetLeftColor: Int, targetRightColor: Int) {
        colorExtractionAnimator?.cancel()

        moviePlayerController.setDynamicThemeColor(targetLeftColor)

        val evaluator = ArgbEvaluator()
        val initialBlack = "#000000".toColorInt()
        val standardGreyLeft = FLIX_INITIAL_LEFT_COLOR
        val standardGreyRight = FLIX_INITIAL_RIGHT_COLOR

        colorExtractionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = 0L
            duration = 1650L
            interpolator = DecelerateInterpolator(1.3f)
            addUpdateListener { va ->
                val f = va.animatedFraction
                if (f <= 0.35f) {
                    val step1 = (f / 0.35f).coerceIn(0f, 1f)
                    val liveLeft = evaluator.evaluate(step1, initialBlack, standardGreyLeft) as Int
                    currentLeftBrightColor = liveLeft
                    currentRightDarkColor = standardGreyRight
                    fullScreenAmbientDrawable.updateColors(
                        leftBright = liveLeft,
                        rightDark = standardGreyRight,
                        extractionFraction = step1 * 0.4f
                    )
                } else {
                    val step2 = ((f - 0.35f) / 0.65f).coerceIn(0f, 1f)
                    val liveLeft = evaluator.evaluate(step2, standardGreyLeft, targetLeftColor) as Int
                    val liveRight = evaluator.evaluate(step2, standardGreyRight, targetRightColor) as Int
                    currentLeftBrightColor = liveLeft
                    currentRightDarkColor = liveRight
                    fullScreenAmbientDrawable.updateColors(
                        leftBright = liveLeft,
                        rightDark = liveRight,
                        extractionFraction = 0.4f + (step2 * 0.6f)
                    )
                }
            }
            start()
        }
    }

    private fun openFlixVisionActorPage(actor: CastMember) {
        currentVod?.let { vod ->
            navigationBackStack.addLast(
                NavHistoryEntry.MovieState(
                    vod = vod,
                    scrollY = detailsScrollView.scrollY
                )
            )
        }

        currentActiveActor = actor
        currentActorFilterMode = "ALL"
        currentActorSortByYearDesc = true
        tvActorPageName.text = actor.name

        if (actor.profileUrl.isNotEmpty()) {
            Glide.with(this)
                .load(actor.profileUrl)
                .circleCrop()
                .placeholder(VectorIcons.createPersonAvatarPlaceholder(this))
                .into(ivActorPageAvatar)
        } else {
            ivActorPageAvatar.setImageDrawable(VectorIcons.createPersonAvatarPlaceholder(this))
        }

        actorPageOverlay.animate().cancel()
        actorPageOverlay.alpha = 0f
        actorPageOverlay.translationY = dpF(36f)
        actorPageOverlay.visibility = View.VISIBLE
        actorPageOverlay.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(280L)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .start()

        val cached = actorCreditsCache[actor.id]
        if (cached != null) {
            actorPageSpinner.visibility = View.GONE
            currentActorCreditsList = cached
            updateActorTabsCounts(cached)
            refreshActorOverlayGrid()
        } else {
            actorPageSpinner.visibility = View.GONE
            rvActorCreditsGrid.adapter = com.primeott.app.presentation.sections.PrimeSkeletonHelper.VodSkeletonAdapter(
                itemCountToShow = 9,
                isGrid = true,
                isSeries = false
            )
            tvActorMoviesTab.text = "Movies • ..."
            tvActorSeriesTab.text = "Series • ..."
            lifecycleScope.launch {
                val credits = withContext(Dispatchers.IO) {
                    PrimeVodExtractor.fetchActorCredits(actor.id)
                }
                actorCreditsCache[actor.id] = credits
                actorPageSpinner.visibility = View.GONE
                currentActorCreditsList = credits
                updateActorTabsCounts(credits)
                refreshActorOverlayGrid()
            }
        }
    }

    private fun updateActorTabsCounts(credits: List<VodItem>) {
        val mCount = credits.count { !it.isSeries }
        val sCount = credits.count { it.isSeries }
        tvActorMoviesTab.text = "Movies • $mCount"
        tvActorSeriesTab.text = "Series • $sCount"
    }

    private fun refreshActorOverlayGrid(restoreScrollPos: Int = 0) {
        val filtered = when (currentActorFilterMode) {
            "MOVIES" -> currentActorCreditsList.filter { !it.isSeries }
            "SERIES" -> currentActorCreditsList.filter { it.isSeries }
            else -> currentActorCreditsList
        }
        val sorted = if (currentActorSortByYearDesc) {
            filtered.sortedByDescending { it.year.toIntOrNull() ?: 0 }
        } else {
            filtered.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 }
        }

        tvActorMoviesTab.setTextColor(
            if (currentActorFilterMode == "SERIES") "#94A3B8".toColorInt() else Color.WHITE
        )
        tvActorSeriesTab.setTextColor(
            if (currentActorFilterMode == "SERIES") Color.WHITE else "#94A3B8".toColorInt()
        )

        rvActorCreditsGrid.adapter = ActorCreditsGridAdapter(
            items = sorted,
            boldFont = fontProductBold,
            regularFont = fontProductRegular
        ) { clickedMovie ->
            val actor = currentActiveActor
            if (actor != null) {
                val firstPos = (rvActorCreditsGrid.layoutManager as? GridLayoutManager)
                    ?.findFirstVisibleItemPosition() ?: 0
                navigationBackStack.addLast(
                    NavHistoryEntry.ActorState(
                        actor = actor,
                        credits = currentActorCreditsList,
                        filterMode = currentActorFilterMode,
                        sortByYearDesc = currentActorSortByYearDesc,
                        firstVisibleGridPos = firstPos
                    )
                )
            }
            actorPageOverlay.visibility = View.GONE
            loadVodItemIntoScreen(clickedMovie, resetScroll = true, animatePageEntry = true)
        }

        if (restoreScrollPos > 0) {
            rvActorCreditsGrid.scrollToPosition(restoreScrollPos)
        }
    }

    private fun restoreActorPageFromState(state: NavHistoryEntry.ActorState) {
        currentActiveActor = state.actor
        currentActorCreditsList = state.credits
        currentActorFilterMode = state.filterMode
        currentActorSortByYearDesc = state.sortByYearDesc

        tvActorPageName.text = state.actor.name
        if (state.actor.profileUrl.isNotEmpty()) {
            Glide.with(this)
                .load(state.actor.profileUrl)
                .circleCrop()
                .placeholder(VectorIcons.createPersonAvatarPlaceholder(this))
                .into(ivActorPageAvatar)
        } else {
            ivActorPageAvatar.setImageDrawable(VectorIcons.createPersonAvatarPlaceholder(this))
        }
        actorPageSpinner.visibility = View.GONE
        updateActorTabsCounts(state.credits)
        refreshActorOverlayGrid(restoreScrollPos = state.firstVisibleGridPos)
        actorPageOverlay.animate().cancel()
        actorPageOverlay.alpha = 0f
        actorPageOverlay.translationY = dpF(28f)
        actorPageOverlay.visibility = View.VISIBLE
        actorPageOverlay.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(250L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun closeActorPageOverlayAndRestoreIfNeeded() {
        actorPageOverlay.animate().cancel()
        actorPageOverlay.animate()
            .alpha(0f)
            .translationY(dpF(32f))
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                actorPageOverlay.visibility = View.GONE
                actorPageOverlay.translationY = 0f
            }
            .start()

        val topEntry = navigationBackStack.lastOrNull()
        if (topEntry is NavHistoryEntry.MovieState && topEntry.vod.id == currentVod?.id) {
            val saved = navigationBackStack.removeLast() as NavHistoryEntry.MovieState
            detailsScrollView.post {
                detailsScrollView.scrollTo(0, saved.scrollY)
            }
        }
    }

    private fun renderOverviewWithInlineMore(rawText: String, expanded: Boolean) {
        fullOverviewRawText = rawText.trim()
        val limit = 135
        if (fullOverviewRawText.length <= limit) {
            tvOverviewText.text = fullOverviewRawText
            return
        }

        if (!expanded) {
            val cutIndex = fullOverviewRawText.lastIndexOf(' ', limit).takeIf { it > 60 } ?: limit
            val shortText = fullOverviewRawText.substring(0, cutIndex).trimEnd('.', ',', ' ')
            val ssb = SpannableStringBuilder(shortText)
            val moreTag = "... More"
            val start = ssb.length
            ssb.append(moreTag)
            ssb.setSpan(
                ForegroundColorSpan("#01A3F8".toColorInt()),
                start + 3,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            ssb.setSpan(
                StyleSpan(Typeface.BOLD),
                start + 3,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            tvOverviewText.text = ssb
        } else {
            val ssb = SpannableStringBuilder(fullOverviewRawText)
            val lessTag = "  Less"
            val start = ssb.length
            ssb.append(lessTag)
            ssb.setSpan(
                ForegroundColorSpan("#01A3F8".toColorInt()),
                start,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            ssb.setSpan(
                StyleSpan(Typeface.BOLD),
                start,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            tvOverviewText.text = ssb
        }
    }

    private fun toggleOverviewExpansion() {
        if (fullOverviewRawText.length <= 135) return
        isOverviewExpanded = !isOverviewExpanded
        val transition = TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            addTransition(ChangeBounds())
            addTransition(Fade())
            duration = 240L
            interpolator = DecelerateInterpolator()
        }
        TransitionManager.beginDelayedTransition(detailsMasterColumn, transition)
        renderOverviewWithInlineMore(fullOverviewRawText, isOverviewExpanded)
    }

    private fun activateInlinePlayerSmoothly() {
        isPlayerModeActive = true
        fullScreenAmbientDrawable.setPlayerModeActive(true)

        btnPlayNowMain.visibility = View.GONE
        vHeroTopSpacer.visibility = View.GONE
        heroTopActionsRow.visibility = View.GONE
        heroBackdropFixedContainer.visibility = View.GONE

        val pContainer = moviePlayerController.playerContainer
        pContainer.alpha = 1f
        pContainer.translationY = 0f
        pContainer.visibility = View.VISIBLE
        detailsScrollView.smoothScrollTo(0, 0)

        if (resolvedDirectStreams.isNotEmpty()) {
            moviePlayerController.playerView.onResume()
            if (playerEngine.player != null) {
                val readyNow = playerEngine.attachPlayerViewAndResume(moviePlayerController.playerView)
                moviePlayerController.setLoadingState(!readyNow)
                moviePlayerController.updatePlayPauseVectorIcon(true)
            } else {
                moviePlayerController.setLoadingState(true)
                playerEngine.playSources(
                    moviePlayerController.playerView,
                    resolvedDirectStreams.toList(),
                    0,
                    pendingResumePositionMs,
                    autoPlay = true
                )
            }
        } else {
            ensureSnifferReady()
            moviePlayerController.setLoadingState(true)
            val vod = currentVod ?: return
            if (streamFetchJob?.isActive == true || snifferTimeoutJob?.isActive == true || snifferGraceLaunchJob?.isActive == true) {
                return
            }
            if (providerTargets.isEmpty()) {
                startStreamExtractionForEpisodeOrMovie(vod, selectedSeason, selectedEpisode, runWebViewNow = true)
            } else {
                loadProviderInHeadlessSniffer(currentProviderIndex, allowParallelRace = true)
            }
        }
    }

    private fun switchToPosterShowcaseMode(saveCurrentPlayerPos: Boolean, animateTransition: Boolean) {
        if (saveCurrentPlayerPos && isPlayerModeActive) {
            playerEngine.player?.let { exo ->
                if (exo.currentPosition > 1000L && exo.duration > 0L) {
                    pendingResumePositionMs = exo.currentPosition
                    currentVod?.let { v ->
                        SessionManager.saveWatchProgress(this, v, exo.currentPosition, exo.duration)
                    }
                }
            }
        }
        isPlayerModeActive = false
        playerEngine.pause()
        moviePlayerController.updatePlayPauseVectorIcon(false)
        fullScreenAmbientDrawable.setPlayerModeActive(false)

        val pContainer = moviePlayerController.playerContainer
        pContainer.visibility = View.GONE
        vHeroTopSpacer.visibility = View.VISIBLE

        btnPlayNowMain.visibility = View.VISIBLE
        tvPlayNowBtnLabel.text = if (pendingResumePositionMs > 15_000L) "RESUME" else "PLAY"

        heroBackdropFixedContainer.animate().cancel()
        heroTopActionsRow.animate().cancel()
        ivHeroBackdrop.alpha = 1f

        if (animateTransition) {
            heroBackdropFixedContainer.alpha = 0f
            heroBackdropFixedContainer.scaleX = 1.03f
            heroBackdropFixedContainer.scaleY = 1.03f
            heroBackdropFixedContainer.visibility = View.VISIBLE
            heroBackdropFixedContainer.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(240L)
                .setInterpolator(DecelerateInterpolator())
                .start()

            heroTopActionsRow.alpha = 0f
            heroTopActionsRow.visibility = View.VISIBLE
            heroTopActionsRow.animate()
                .alpha(1f)
                .setDuration(220L)
                .start()
        } else {
            heroBackdropFixedContainer.alpha = 1f
            heroBackdropFixedContainer.scaleX = 1f
            heroBackdropFixedContainer.scaleY = 1f
            heroBackdropFixedContainer.visibility = View.VISIBLE
            heroTopActionsRow.alpha = 1f
            heroTopActionsRow.visibility = View.VISIBLE
        }

        detailsScrollView.smoothScrollTo(0, 0)
    }

    private fun currentDownloadKey(): String {
        val vod = currentVod ?: return ""
        return com.primeott.app.presentation.player.MovieDownloadManager.buildDownloadKey(
            vod.id,
            vod.isSeries,
            selectedSeason,
            selectedEpisode
        )
    }

    private fun observeActiveDownloadState() {
        lifecycleScope.launch {
            com.primeott.app.presentation.player.MovieDownloadManager.activeDownloads.collect { map ->
                val key = currentDownloadKey()
                if (key.isNotEmpty()) {
                    refreshDownloadButtonVisualState(map[key])
                }
            }
        }
    }

    private fun refreshDownloadButtonVisualState(
        activeState: com.primeott.app.presentation.player.ActiveDownloadState? = null
    ) {
        if (!this::ivDownloadIcon.isInitialized || !this::tvDownloadProgressPct.isInitialized) return
        val key = currentDownloadKey()
        val state = activeState ?: com.primeott.app.presentation.player.MovieDownloadManager.getStateForKey(key)
        val vod = currentVod
        val savedRec = if (vod != null) {
            SessionManager.findDownloadedMovie(this, vod.id, vod.isSeries, selectedSeason, selectedEpisode)
                ?.takeIf { com.primeott.app.presentation.player.MovieDownloadManager.isRecordPlayable(this, it) }
        } else null

        when {
            state != null && (
                state.status == com.primeott.app.presentation.player.DownloadStatus.PREPARING ||
                    state.status == com.primeott.app.presentation.player.DownloadStatus.DOWNLOADING ||
                    state.status == com.primeott.app.presentation.player.DownloadStatus.MERGING
                ) -> {
                ivDownloadIcon.visibility = View.GONE
                tvDownloadProgressPct.visibility = View.VISIBLE
                tvDownloadProgressPct.text = if (state.status == com.primeott.app.presentation.player.DownloadStatus.PREPARING) {
                    "..."
                } else {
                    "${state.progressPercent}%"
                }
            }
            savedRec != null || state?.status == com.primeott.app.presentation.player.DownloadStatus.COMPLETED -> {
                tvDownloadProgressPct.visibility = View.GONE
                ivDownloadIcon.visibility = View.VISIBLE
                ivDownloadIcon.setColorFilter("#10B981".toColorInt())
            }
            else -> {
                tvDownloadProgressPct.visibility = View.GONE
                ivDownloadIcon.visibility = View.VISIBLE
                ivDownloadIcon.setColorFilter("#16181E".toColorInt())
            }
        }
    }

    private fun playDownloadedLocalVideo(localUriOrPath: String, qualityLabel: String) {
        val vod = currentVod ?: return
        stopAllSniffersSafely()
        hasLockedPrimaryStream = true
        val offlineSource = StreamSource(
            label = "Offline • $qualityLabel",
            url = localUriOrPath,
            isDirectStream = true
        )
        resolvedDirectStreams.clear()
        resolvedDirectStreams.add(offlineSource)
        moviePlayerController.setServerBadgeLabel("Offline")
        if (!isPlayerModeActive) {
            activateInlinePlayerSmoothly()
        }
        playerEngine.playSources(
            moviePlayerController.playerView,
            listOf(offlineSource),
            0,
            pendingResumePositionMs,
            autoPlay = true
        )
        Toast.makeText(this, getString(R.string.dl_playing_offline), Toast.LENGTH_SHORT).show()
    }

    private fun handleDirectMovieDownload() {
        val vod = currentVod ?: return
        val key = currentDownloadKey()
        val activeState = com.primeott.app.presentation.player.MovieDownloadManager.getStateForKey(key)

        // 1) إذا كان الفيلم قيد التحميل حالياً، نعرض نافذة التقدم الحي مع زر الإلغاء
        if (activeState != null && (
                activeState.status == com.primeott.app.presentation.player.DownloadStatus.PREPARING ||
                    activeState.status == com.primeott.app.presentation.player.DownloadStatus.DOWNLOADING ||
                    activeState.status == com.primeott.app.presentation.player.DownloadStatus.MERGING
                )
        ) {
            showActiveDownloadProgressSheet(key)
            return
        }

        // 2) إذا كان محمّلاً مسبقاً على الجهاز، نعرض خيار التشغيل الفوري بدون إنترنت أو الحذف أو إعادة التحميل
        val savedRecord = SessionManager.findDownloadedMovie(this, vod.id, vod.isSeries, selectedSeason, selectedEpisode)
            ?.takeIf { com.primeott.app.presentation.player.MovieDownloadManager.isRecordPlayable(this, it) }
        if (savedRecord != null) {
            showDownloadedOptionsSheet(savedRecord)
            return
        }

        // 3) بدء تجهيز روابط وجودات التحميل الحقيقية (مع انتظار تلقائي إذا كان الاستخراج ما زال جارياً)
        openDownloadQualityPickerFlow(vod)
    }

    private fun showActiveDownloadProgressSheet(downloadKey: String) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = (resources.displayMetrics.widthPixels * 0.88).toInt().coerceAtMost(dp(360))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRoundedBg("#F50E1119".toColorInt(), 20f, "#2EFFFFFF".toColorInt(), 1f)
            setPadding(dp(20), dp(18), dp(20), dp(18))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val tvTitle = TextView(this).apply {
            text = getString(R.string.dl_downloading_title)
            setTextColor(Color.WHITE)
            textSize = 16.5f
            typeface = fontProductBold
        }
        val tvStatus = TextView(this).apply {
            setTextColor("#94A3B8".toColorInt())
            textSize = 13f
            typeface = fontProductRegular
            setPadding(0, dp(6), 0, dp(12))
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply {
                bottomMargin = dp(16)
            }
        }
        val btnCancelDl = TextView(this).apply {
            text = getString(R.string.dl_cancel_btn)
            setTextColor(Color.WHITE)
            textSize = 13.5f
            typeface = fontProductBold
            gravity = Gravity.CENTER
            background = makeRoundedBg("#33E50914".toColorInt(), 12f, "#80FF4D57".toColorInt(), 1f)
            setPadding(dp(14), dp(11), dp(14), dp(11))
            setOnClickListener {
                com.primeott.app.presentation.player.MovieDownloadManager.cancelDownload(downloadKey)
                dialog.dismiss()
            }
        }
        root.addView(tvTitle)
        root.addView(tvStatus)
        root.addView(progressBar)
        root.addView(btnCancelDl)

        val collectJob = lifecycleScope.launch {
            com.primeott.app.presentation.player.MovieDownloadManager.activeDownloads.collect { map ->
                val st = map[downloadKey]
                if (st == null || st.status == com.primeott.app.presentation.player.DownloadStatus.CANCELED) {
                    if (dialog.isShowing) dialog.dismiss()
                    return@collect
                }
                progressBar.progress = st.progressPercent
                val bytesInfo = if (st.downloadedBytes > 0L) {
                    val dlStr = com.primeott.app.presentation.player.MovieDownloadManager.formatBytes(st.downloadedBytes)
                    val totStr = if (st.totalBytes > 0L) " / ${com.primeott.app.presentation.player.MovieDownloadManager.formatBytes(st.totalBytes)}" else ""
                    " ($dlStr$totStr)"
                } else ""
                tvStatus.text = "${st.qualityLabel}  •  ${st.progressPercent}%$bytesInfo"
                if (st.status == com.primeott.app.presentation.player.DownloadStatus.COMPLETED) {
                    Toast.makeText(this@ContentDetailActivity, getString(R.string.dl_completed_saved), Toast.LENGTH_LONG).show()
                    if (dialog.isShowing) dialog.dismiss()
                } else if (st.status == com.primeott.app.presentation.player.DownloadStatus.FAILED) {
                    Toast.makeText(this@ContentDetailActivity, getString(R.string.dl_failed_retry), Toast.LENGTH_LONG).show()
                    if (dialog.isShowing) dialog.dismiss()
                }
            }
        }
        dialog.setOnDismissListener { collectJob.cancel() }
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showDownloadedOptionsSheet(record: com.primeott.app.data.remote.DownloadedVodRecord) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = (resources.displayMetrics.widthPixels * 0.88).toInt().coerceAtMost(dp(360))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRoundedBg("#F50E1119".toColorInt(), 20f, "#2EFFFFFF".toColorInt(), 1f)
            setPadding(dp(20), dp(18), dp(20), dp(18))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        root.addView(TextView(this).apply {
            text = "✓  ${record.title}"
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = fontProductBold
        })
        root.addView(TextView(this).apply {
            text = "${record.qualityLabel}  •  ${com.primeott.app.presentation.player.MovieDownloadManager.formatBytes(record.fileSizeBytes)}"
            setTextColor("#34D399".toColorInt())
            textSize = 12.5f
            typeface = fontProductRegular
            setPadding(0, dp(4), 0, dp(14))
        })

        fun addActionBtn(label: String, bgHex: String, strokeHex: String, onClick: () -> Unit) {
            root.addView(TextView(this).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 14f
                typeface = fontProductBold
                gravity = Gravity.CENTER
                background = makeRoundedBg(bgHex.toColorInt(), 12f, strokeHex.toColorInt(), 1f)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setOnClickListener {
                    dialog.dismiss()
                    onClick()
                }
            })
        }

        addActionBtn("▶  ${getString(R.string.dl_play_offline)}", "#E50914", "#80FF6B73") {
            val uri = com.primeott.app.presentation.player.MovieDownloadManager.getPlayableUriForRecord(this, record)
            if (uri != null) playDownloadedLocalVideo(uri, record.qualityLabel)
        }
        addActionBtn(getString(R.string.dl_redownload_other), "#1EFFFFFF", "#33FFFFFF") {
            currentVod?.let { openDownloadQualityPickerFlow(it) }
        }
        addActionBtn(getString(R.string.common_delete), "#28E50914", "#55FF4D57") {
            com.primeott.app.presentation.player.MovieDownloadManager.deleteDownloadedRecord(this, record)
            refreshDownloadButtonVisualState(null)
            Toast.makeText(this, getString(R.string.dl_deleted_ok), Toast.LENGTH_SHORT).show()
        }

        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun openDownloadQualityPickerFlow(vod: VodItem) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val widthPx = (resources.displayMetrics.widthPixels * 0.90).toInt().coerceAtMost(dp(370))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = makeRoundedBg("#F50E1119".toColorInt(), 20f, "#2EFFFFFF".toColorInt(), 1f)
            setPadding(dp(20), dp(18), dp(20), dp(18))
            layoutParams = ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.dl_select_quality_title)
            setTextColor(Color.WHITE)
            textSize = 17f
            typeface = fontProductBold
        })
        val tvSub = TextView(this).apply {
            text = getString(R.string.dl_preparing)
            setTextColor("#94A3B8".toColorInt())
            textSize = 12.5f
            typeface = fontProductRegular
            setPadding(0, dp(4), 0, dp(12))
        }
        root.addView(tvSub)

        val optionsCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val spinner = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                topMargin = dp(8)
                bottomMargin = dp(12)
            }
        }
        optionsCol.addView(spinner)
        root.addView(optionsCol)

        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)

        val fetchJob = lifecycleScope.launch {
            var activeSrc = playerEngine.getActiveStreamSource() ?: resolvedDirectStreams.firstOrNull()
            if (activeSrc == null) {
                ensureSnifferReady()
                if (providerTargets.isNotEmpty() && !hasLockedPrimaryStream) {
                    loadProviderInHeadlessSniffer(currentProviderIndex)
                } else if (providerTargets.isEmpty()) {
                    startStreamExtractionForEpisodeOrMovie(vod, selectedSeason, selectedEpisode, runWebViewNow = true)
                }
                // ننتظر تلقائياً حتى 8 ثوانٍ لحين التقاط رابط السيرفر
                repeat(32) {
                    activeSrc = playerEngine.getActiveStreamSource() ?: resolvedDirectStreams.firstOrNull()
                    if (activeSrc != null) return@repeat
                    delay(250L)
                }
            }

            val resolvedSource = activeSrc
            if (resolvedSource == null) {
                if (dialog.isShowing) {
                    optionsCol.removeAllViews()
                    tvSub.text = getString(R.string.player_stream_unavailable)
                }
                return@launch
            }

            val headers = playerEngine.getActiveStreamHeaders()
            val durationMs = playerEngine.player?.duration?.takeIf { it > 0L } ?: 0L
            val qualities = com.primeott.app.presentation.player.MovieDownloadManager.inspectDownloadQualities(
                resolvedSource,
                headers,
                durationMs
            )

            if (!dialog.isShowing || isDestroyed || isFinishing) return@launch
            optionsCol.removeAllViews()
            tvSub.text = "${vod.title}  •  ${resolvedSource.label}"

            qualities.forEachIndexed { idx, opt ->
                val row = LinearLayout(this@ContentDetailActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = makeRoundedBg(
                        if (idx == 0) "#33E50914".toColorInt() else "#1CFFFFFF".toColorInt(),
                        12f,
                        if (idx == 0) "#99FF4D57".toColorInt() else "#2EFFFFFF".toColorInt(),
                        1f
                    )
                    setPadding(dp(14), dp(13), dp(14), dp(13))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }
                val tvLabel = TextView(this@ContentDetailActivity).apply {
                    text = "⬇  ${opt.label}"
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    typeface = fontProductBold
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                row.addView(tvLabel)
                if (opt.estimatedSizeText.isNotBlank()) {
                    row.addView(TextView(this@ContentDetailActivity).apply {
                        text = opt.estimatedSizeText
                        setTextColor("#CBD5E1".toColorInt())
                        textSize = 11.5f
                        typeface = fontProductRegular
                    })
                }
                row.setOnClickListener {
                    dialog.dismiss()
                    val startedKey = com.primeott.app.presentation.player.MovieDownloadManager.startDownload(
                        context = this@ContentDetailActivity,
                        vod = vod,
                        season = selectedSeason,
                        episode = selectedEpisode,
                        option = opt,
                        source = resolvedSource,
                        extraHeaders = headers
                    )
                    Toast.makeText(
                        this@ContentDetailActivity,
                        getString(R.string.dl_started_toast),
                        Toast.LENGTH_SHORT
                    ).show()
                    showActiveDownloadProgressSheet(startedKey)
                }
                optionsCol.addView(row)
            }

            // زر نسخ الرابط لمن يفضّل استخدام برنامج تحميل خارجي (ADM / 1DM)
            optionsCol.addView(TextView(this@ContentDetailActivity).apply {
                text = getString(R.string.dl_copy_link)
                setTextColor("#93C5FD".toColorInt())
                textSize = 12.5f
                typeface = fontProductBold
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(10), dp(12), dp(6))
                setOnClickListener {
                    val cb = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cb.setPrimaryClip(android.content.ClipData.newPlainText("REYZO Stream", resolvedSource.url))
                    Toast.makeText(this@ContentDetailActivity, getString(R.string.dl_link_copied), Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            })
        }
        dialog.setOnDismissListener { fetchJob.cancel() }
    }

    private fun isLikelyPlayableStreamUrl(rawUrl: String): Boolean {
        val lower = rawUrl.lowercase(Locale.ROOT)
        val decoded = runCatching { Uri.decode(lower) }.getOrDefault(lower)
        if (AD_BLOCK_KEYWORDS.any { decoded.contains(it) }) return false
        if (decoded.contains("netnaija.film/wp-content") ||
            decoded.contains("promo") ||
            decoded.contains("trailer") ||
            decoded.contains("preview.mp4") ||
            decoded.contains("sample.mp4") ||
            decoded.contains("/240p/") ||
            decoded.contains("_240p.") ||
            decoded.contains("/360p/") ||
            decoded.contains("_360p.")
        ) {
            return false
        }
        val cleanPath = lower.substringBefore("?").substringBefore("#")
        val forbiddenExts = listOf(
            ".js", ".css", ".png", ".jpg", ".jpeg", ".webp", ".svg", ".gif",
            ".woff", ".woff2", ".ttf", ".ico", ".json", ".xml", ".html", ".htm",
            ".php", ".vtt", ".srt", ".ass", ".wasm", ".ts", ".m4s", ".key"
        )
        if (forbiddenExts.any { cleanPath.endsWith(it) }) return false

        val innerTarget = decoded.substringAfter("url=", decoded).substringBefore("&")
        if (forbiddenExts.any { innerTarget.endsWith(it) }) return false

        return cleanPath.endsWith(".m3u8") ||
                decoded.contains(".m3u8") ||
                cleanPath.endsWith(".mp4") ||
                decoded.contains(".mp4?") ||
                Regex(".*/playlist/\\d+.*").containsMatchIn(decoded) ||
                decoded.contains("master.txt") ||
                decoded.contains("index.txt") ||
                decoded.contains("m3u8-proxy") ||
                decoded.contains("mime=video") ||
                cleanPath.endsWith(".mpd")
    }

    private fun isFastBlockedStaticAsset(lowerUrl: String): Boolean {
        val clean = lowerUrl.substringBefore("?").substringBefore("#")
        return clean.endsWith(".woff") ||
                clean.endsWith(".woff2") ||
                clean.endsWith(".ttf") ||
                clean.endsWith(".otf") ||
                clean.endsWith(".png") ||
                clean.endsWith(".jpg") ||
                clean.endsWith(".jpeg") ||
                clean.endsWith(".webp") ||
                clean.endsWith(".gif") ||
                clean.endsWith(".svg") ||
                clean.endsWith(".ico") ||
                clean.endsWith(".ts") ||
                clean.endsWith(".m4s") ||
                clean.endsWith(".mp3") ||
                clean.endsWith(".aac") ||
                lowerUrl.contains("fonts.googleapis.com") ||
                lowerUrl.contains("fonts.gstatic.com")
    }

    private fun buildFastSnifferHookJs(bridgeName: String): String = """
        (function() {
            if (window.__primeHooked) return;
            window.__primeHooked = true;
            try {
                Object.defineProperty(document, 'hidden', { get: function() { return false; } });
                Object.defineProperty(document, 'visibilityState', { get: function() { return 'visible'; } });
            } catch(e) {}

            function reportUrl(u, isVerifiedHls) {
                if (!u || typeof u !== 'string') return;
                if (u.indexOf('blob:') === 0) return;
                if (u.indexOf('//') === 0) u = 'https:' + u;
                if (u.indexOf('http') === 0) {
                    try {
                        if (isVerifiedHls) {
                            window.$bridgeName.onVerifiedHlsCaptured(u, window.location.origin || '', window.location.href || '');
                        } else {
                            window.$bridgeName.onStreamCaptured(u, window.location.origin || '', window.location.href || '');
                        }
                    } catch(e) {}
                }
            }

            try {
                var mediaDesc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
                if (mediaDesc && mediaDesc.set) {
                    var origMediaSet = mediaDesc.set;
                    Object.defineProperty(HTMLMediaElement.prototype, 'src', {
                        set: function(val) {
                            if (typeof val === 'string' && val.indexOf('http') === 0) {
                                reportUrl(val, true);
                            }
                            return origMediaSet.call(this, val);
                        },
                        get: mediaDesc.get
                    });
                }
            } catch(e) {}

            var origOpen = XMLHttpRequest.prototype.open;
            var origSend = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open = function(method, url) {
                this.__reqUrl = url;
                if (typeof url === 'string' && (url.indexOf('.m3u8') !== -1 || url.indexOf('master.txt') !== -1 || url.indexOf('/playlist/') !== -1)) {
                    reportUrl(url, false);
                }
                return origOpen.apply(this, arguments);
            };
            XMLHttpRequest.prototype.send = function() {
                this.addEventListener('readystatechange', function() {
                    if (this.readyState === 4 && this.status >= 200 && this.status < 300) {
                        try {
                            if (!this.responseType || this.responseType === 'text') {
                                var txt = (this.responseText || '').substring(0, 140).trim();
                                if (txt.indexOf('#EXTM3U') === 0) {
                                    reportUrl(this.responseURL || this.__reqUrl, true);
                                }
                            }
                        } catch(e) {}
                    }
                });
                return origSend.apply(this, arguments);
            };

            if (window.fetch) {
                var origFetch = window.fetch;
                window.fetch = function(input, init) {
                    var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                    if (reqUrl && (reqUrl.indexOf('.m3u8') !== -1 || reqUrl.indexOf('master.txt') !== -1 || reqUrl.indexOf('/playlist/') !== -1)) {
                        reportUrl(reqUrl, false);
                    }
                    return origFetch.apply(this, arguments).then(function(res) {
                        try {
                            var fUrl = res.url || reqUrl;
                            if (fUrl && (fUrl.indexOf('.m3u8') !== -1 || fUrl.indexOf('master.txt') !== -1)) {
                                reportUrl(fUrl, false);
                            } else {
                                res.clone().text().then(function(t) {
                                    if (t && t.substring(0, 140).trim().indexOf('#EXTM3U') === 0) {
                                        reportUrl(fUrl, true);
                                    }
                                }).catch(function(){});
                            }
                        } catch(e) {}
                        return res;
                    });
                };
            }

            var count = 0;
            var timer = setInterval(function() {
                count++;
                if (count > 22) { clearInterval(timer); return; }
                if (window.Hls && window.Hls.prototype && !window.Hls.prototype.__hooked) {
                    window.Hls.prototype.__hooked = true;
                    var origLoadSource = window.Hls.prototype.loadSource;
                    window.Hls.prototype.loadSource = function(src) {
                        reportUrl(src, true);
                        return origLoadSource.apply(this, arguments);
                    };
                }
                if (count >= 2 && document.body) {
                    var bodyTxt = (document.body.innerText || '').toLowerCase();
                    if (bodyTxt.length > 0 && bodyTxt.length < 320 &&
                        (bodyTxt.indexOf('404 not found') !== -1 ||
                         bodyTxt.indexOf('video not found') !== -1 ||
                         bodyTxt.indexOf('media is unavailable') !== -1 ||
                         bodyTxt.indexOf('no sources found') !== -1 ||
                         bodyTxt.indexOf('could not find') !== -1)) {
                        clearInterval(timer);
                        try { window.$bridgeName.onProviderDead(); } catch(e) {}
                        return;
                    }
                }
                var v = document.querySelector('video');
                if (v) {
                    v.muted = true;
                    if (v.paused) { try { v.play(); } catch(e) {} }
                    var vSrc = v.currentSrc || v.src || '';
                    if (vSrc.indexOf('http') === 0) {
                        reportUrl(vSrc, true);
                        clearInterval(timer);
                        return;
                    }
                }
                var btns = document.querySelectorAll('.play-btn, .jw-icon-display, .vjs-big-play-button, [aria-label="Play"], #play-button, .plyr__control--overlaid, .art-state, [data-testid="play-button"]');
                for (var i = 0; i < btns.length && i < 6; i++) {
                    try { btns[i].click(); } catch(e) {}
                }
            }, 180);
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun configureSnifferWebViewInstance(
        wv: WebView,
        isPrimaryWebView: Boolean
    ) {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = SNIFFER_UA
            blockNetworkImage = true
            setSupportMultipleWindows(false)
        }

        val hookJs = buildFastSnifferHookJs("PrimeSnifferBridge")

        wv.addJavascriptInterface(object {
            @JavascriptInterface
            fun onStreamCaptured(streamUrl: String, pageOrigin: String, pageHref: String) {
                if (streamUrl.startsWith("http") && isLikelyPlayableStreamUrl(streamUrl)) {
                    val slotIdx = if (isPrimaryWebView) currentProviderIndex else parallelSnifferProviderIndex
                    val currentProvider = providerTargets.getOrNull(slotIdx)
                    val label = currentProvider?.label ?: "REYZO ${slotIdx + 1}"
                    val validOrigin = if (pageOrigin.startsWith("http", ignoreCase = true)) {
                        pageOrigin
                    } else {
                        currentProvider?.origin.orEmpty()
                    }
                    val validReferer = when {
                        pageHref.startsWith("http", ignoreCase = true) -> pageHref
                        validOrigin.isNotEmpty() -> "$validOrigin/"
                        else -> currentProvider?.referer.orEmpty()
                    }
                    onRawStreamIntercepted(
                        url = streamUrl,
                        referer = validReferer,
                        origin = validOrigin,
                        userAgent = SNIFFER_UA,
                        explicitLabel = label,
                        winningProviderIndex = slotIdx,
                        fromBackupWebView = !isPrimaryWebView
                    )
                }
            }

            @JavascriptInterface
            fun onVerifiedHlsCaptured(streamUrl: String, pageOrigin: String, pageHref: String) {
                val lower = streamUrl.lowercase(Locale.ROOT)
                if (!lower.startsWith("http") || AD_BLOCK_KEYWORDS.any { lower.contains(it) }) return
                val cleanPath = lower.substringBefore("?").substringBefore("#")
                if (cleanPath.endsWith(".ts") || cleanPath.endsWith(".m4s") || cleanPath.endsWith(".vtt") || cleanPath.endsWith(".srt")) return

                val slotIdx = if (isPrimaryWebView) currentProviderIndex else parallelSnifferProviderIndex
                val currentProvider = providerTargets.getOrNull(slotIdx)
                val label = currentProvider?.label ?: "REYZO ${slotIdx + 1}"
                val validOrigin = if (pageOrigin.startsWith("http", ignoreCase = true)) {
                    pageOrigin
                } else {
                    currentProvider?.origin.orEmpty()
                }
                val validReferer = when {
                    pageHref.startsWith("http", ignoreCase = true) -> pageHref
                    validOrigin.isNotEmpty() -> "$validOrigin/"
                    else -> currentProvider?.referer.orEmpty()
                }
                onRawStreamIntercepted(
                    url = streamUrl,
                    referer = validReferer,
                    origin = validOrigin,
                    userAgent = SNIFFER_UA,
                    explicitLabel = label,
                    winningProviderIndex = slotIdx,
                    fromBackupWebView = !isPrimaryWebView
                )
            }

            @JavascriptInterface
            fun onProviderDead() {
                if (!hasLockedPrimaryStream && isPrimaryWebView) {
                    runOnUiThread {
                        snifferTimeoutJob?.cancel()
                        tryNextProviderInBackground()
                    }
                }
            }
        }, "PrimeSnifferBridge")

        wv.webChromeClient = WebChromeClient()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val reqUrl = request?.url?.toString() ?: return true
                val lower = reqUrl.lowercase(Locale.ROOT)
                if (!lower.startsWith("http://") && !lower.startsWith("https://")) return true
                if (AD_BLOCK_KEYWORDS.any { lower.contains(it) }) return true
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                val allowUpgradePass = !isPrimaryWebView && isSilentHdUpgradeInProgress
                if ((hasLockedPrimaryStream && !allowUpgradePass) || url.isNullOrEmpty() || url == "about:blank") return
                view?.evaluateJavascript(hookJs, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val allowUpgradePass = !isPrimaryWebView && isSilentHdUpgradeInProgress
                if ((hasLockedPrimaryStream && !allowUpgradePass) || url.isNullOrEmpty() || url == "about:blank") return
                view?.evaluateJavascript(hookJs, null)
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val allowUpgradePass = !isPrimaryWebView && isSilentHdUpgradeInProgress
                if (hasLockedPrimaryStream && !allowUpgradePass) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                val reqUrl = request?.url?.toString() ?: return null
                val lower = reqUrl.lowercase(Locale.ROOT)

                if (AD_BLOCK_KEYWORDS.any { lower.contains(it) } || isFastBlockedStaticAsset(lower)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }

                if ((lower.contains(".vtt") || lower.contains(".srt")) && !lower.contains("thumb") && !lower.contains("sprite")) {
                    val urlCode = when {
                        lower.contains("arab") || Regex("([/_.-])(ar|ara)([/_.-]|\\.)").containsMatchIn(lower) -> "ar"
                        lower.contains("french") || Regex("([/_.-])(fr|fre|fra)([/_.-]|\\.)").containsMatchIn(lower) -> "fr"
                        lower.contains("turk") || Regex("([/_.-])(tr|tur)([/_.-]|\\.)").containsMatchIn(lower) -> "tr"
                        lower.contains("span") || Regex("([/_.-])(es|spa)([/_.-]|\\.)").containsMatchIn(lower) -> "es"
                        else -> "en"
                    }
                    val reqHeaders = request.requestHeaders ?: emptyMap()
                    lifecycleScope.launch(Dispatchers.IO) {
                        val tempTrack = SubtitleTrack(
                            id = "stream_sync_${reqUrl.hashCode()}",
                            languageCode = urlCode,
                            languageLabel = com.primeott.app.presentation.player.SubtitleEngine.formatLangDisplayName(urlCode),
                            releaseName = "Stream Synced",
                            url = reqUrl
                        )
                        val cues = OttRepository.downloadAndParseSubtitles(tempTrack, reqHeaders)
                        if (cues.isNotEmpty()) {
                            val hasArabicScript = cues.take(10).any { cue ->
                                com.primeott.app.presentation.player.SubtitleEngine.containsArabic(cue.text)
                            }
                            val finalCode = if (hasArabicScript) "ar" else urlCode
                            val finalLabel = "${com.primeott.app.presentation.player.SubtitleEngine.getCleanShortLangName(finalCode)} • ⚡"
                            val verifiedTrack = tempTrack.copy(languageCode = finalCode, languageLabel = finalLabel)
                            withContext(Dispatchers.Main) {
                                val existing = moviePlayerController.getAvailableSubtitles()
                                if (existing.none { it.url == reqUrl }) {
                                    val updated = com.primeott.app.presentation.player.SubtitleEngine.dedupeAndRankTracks(
                                        listOf(verifiedTrack) + existing
                                    )
                                    if (moviePlayerController.getSelectedSubtitleId() != "NONE" &&
                                        (finalCode == "ar" || moviePlayerController.getActiveSubtitleCues().isEmpty())
                                    ) {
                                        moviePlayerController.updateAvailableSubtitles(updated, cues, verifiedTrack.id)
                                    } else {
                                        moviePlayerController.updateAvailableSubtitles(updated)
                                    }
                                }
                            }
                        }
                    }
                }

                if (isLikelyPlayableStreamUrl(reqUrl)) {
                    val headers = request.requestHeaders
                    val slotIdx = if (isPrimaryWebView) currentProviderIndex else parallelSnifferProviderIndex
                    val currentProvider = providerTargets.getOrNull(slotIdx)
                    val ref = headers["Referer"] ?: headers["referer"] ?: currentProvider?.referer ?: "https://vidfast.pro/"
                    val derivedOrigin = runCatching {
                        val u = Uri.parse(ref)
                        if (!u.scheme.isNullOrEmpty() && !u.host.isNullOrEmpty()) "${u.scheme}://${u.host}" else ""
                    }.getOrDefault("")
                    val orig = headers["Origin"] ?: headers["origin"] ?: derivedOrigin.ifBlank { currentProvider?.origin.orEmpty() }
                    val ua = headers["User-Agent"] ?: headers["user-agent"] ?: SNIFFER_UA
                    val label = currentProvider?.label ?: "REYZO ${slotIdx + 1}"
                    onRawStreamIntercepted(reqUrl, ref, orig, ua, label, slotIdx, fromBackupWebView = !isPrimaryWebView)
                    // نوقف تحميل الملف في WebView فوراً لتوفير الشبكة بالكامل لـ ExoPlayer
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }

                return super.shouldInterceptRequest(view, request)
            }
        }
    }

    private fun setupInvisibleStreamSniffer() {
        configureSnifferWebViewInstance(headlessSnifferWebView, isPrimaryWebView = true)
        val backupWv = WebView(this).apply {
            visibility = View.INVISIBLE
            alpha = 0f
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(dp(360), dp(200))
        }
        rootFrameWrapper.addView(backupWv, 0)
        configureSnifferWebViewInstance(backupWv, isPrimaryWebView = false)
        parallelBackupSnifferWebView = backupWv
    }

    private fun stopParallelBackupSniffer() {
        isSilentHdUpgradeInProgress = false
        silentHdUpgradeTimeoutJob?.cancel()
        parallelSnifferProviderIndex = -1
        parallelBackupSnifferWebView?.let { wv ->
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.onPause()
        }
    }

    private fun stopAllSniffersSafely() {
        snifferTimeoutJob?.cancel()
        snifferGraceLaunchJob?.cancel()
        silentHdUpgradeTimeoutJob?.cancel()
        isSilentHdUpgradeInProgress = false
        if (isSnifferInitialized) {
            headlessSnifferWebView.evaluateJavascript(
                "try { var v = document.querySelector('video'); if(v){ v.pause(); v.removeAttribute('src'); v.load(); } } catch(e){}",
                null
            )
            headlessSnifferWebView.stopLoading()
            headlessSnifferWebView.loadUrl("about:blank")
            headlessSnifferWebView.onPause()
            stopParallelBackupSniffer()
            // ملاحظة هامة: لا نستدعي pauseTimers() أبداً لأنها توقف جميع WebViews في التطبيق عالمياً!
        }
    }

    private fun normalizeCapturedStreamUrl(url: String): String {
        return if (url.contains("vixsrc.to/playlist/", ignoreCase = true)) {
            var fixed = url.replace("?b=1&", "?").replace("&b=1", "").replace("?b=1", "")
            if (!fixed.contains("h=1")) {
                fixed += if (fixed.contains("?")) "&h=1" else "?h=1"
            }
            fixed
        } else {
            url
        }
    }

    private fun onRawStreamIntercepted(
        url: String,
        referer: String,
        origin: String,
        userAgent: String,
        explicitLabel: String? = null,
        winningProviderIndex: Int = currentProviderIndex,
        fromBackupWebView: Boolean = false
    ) {
        val normalizedStreamUrl = normalizeCapturedStreamUrl(url)

        val shouldHandleAsSilentUpgrade: Boolean
        synchronized(this) {
            if (hasLockedPrimaryStream) {
                shouldHandleAsSilentUpgrade = fromBackupWebView && isSilentHdUpgradeInProgress
                if (!shouldHandleAsSilentUpgrade) return
                isSilentHdUpgradeInProgress = false
            } else {
                hasLockedPrimaryStream = true
                shouldHandleAsSilentUpgrade = false
            }
        }

        if (shouldHandleAsSilentUpgrade) {
            val providerLabel = explicitLabel
                ?: providerTargets.getOrNull(winningProviderIndex)?.label
                ?: "REYZO ${winningProviderIndex + 1}"
            val candidate = StreamSource(
                label = providerLabel,
                url = normalizedStreamUrl,
                referer = referer,
                origin = origin,
                userAgent = userAgent,
                isDirectStream = true
            )
            handleSilentHdUpgradeCandidate(candidate, winningProviderIndex)
            return
        }

        runOnUiThread {
            stopAllSniffersSafely()
            if (winningProviderIndex in providerTargets.indices) {
                currentProviderIndex = winningProviderIndex
            }
            attemptedUpgradeProviderIndices.add(currentProviderIndex)

            val providerLabel = explicitLabel
                ?: providerTargets.getOrNull(currentProviderIndex)?.label
                ?: "REYZO ${currentProviderIndex + 1}"

            val newDirectSource = StreamSource(
                label = providerLabel,
                url = normalizedStreamUrl,
                referer = referer,
                origin = origin,
                userAgent = userAgent,
                isDirectStream = true
            )

            currentVod?.let { v ->
                val cacheKey = "${v.id}_${selectedSeason}_$selectedEpisode"
                resolvedStreamCache[cacheKey] = currentProviderIndex to newDirectSource
                PrimeVodExtractor.cacheDirectStream(v.id, v.isSeries, selectedSeason, selectedEpisode, newDirectSource)
            }

            resolvedDirectStreams.clear()
            resolvedDirectStreams.add(newDirectSource)
            providerTargets.filter { it.isDirectStream && it.url != normalizedStreamUrl }.forEach {
                resolvedDirectStreams.add(it)
            }

            moviePlayerController.setServerBadgeLabel(providerLabel)

            playerEngine.playSources(
                moviePlayerController.playerView,
                resolvedDirectStreams.toList(),
                0,
                pendingResumePositionMs,
                autoPlay = isPlayerModeActive
            )
        }
    }

    /**
     * ترقية صامتة من سيرفر SD فقط إلى سيرفر HD/FHD في الخلفية بدون انقطاع أو إزعاج للمستخدم
     */
    private fun trySilentUpgradeFromSdInBackground() {
        if (isDestroyed || isFinishing || isSilentHdUpgradeInProgress) return
        if (silentHdUpgradeAttemptedCount >= 2 || providerTargets.size < 2) return
        val ordered = if (smartRankedIndices.isNotEmpty()) smartRankedIndices else providerTargets.indices.toList()
        val nextIdx = ordered.firstOrNull { idx ->
            idx in providerTargets.indices &&
                idx != currentProviderIndex &&
                idx !in attemptedUpgradeProviderIndices
        } ?: return

        attemptedUpgradeProviderIndices.add(nextIdx)
        silentHdUpgradeAttemptedCount++
        val candidateProvider = providerTargets[nextIdx]

        if (candidateProvider.isDirectStream) {
            handleSilentHdUpgradeCandidate(candidateProvider, nextIdx)
            return
        }

        ensureSnifferReady()
        val backupWv = parallelBackupSnifferWebView ?: return
        isSilentHdUpgradeInProgress = true
        parallelSnifferProviderIndex = nextIdx
        backupWv.onResume()
        val hdrs = if (candidateProvider.referer.isNotEmpty()) mapOf("Referer" to candidateProvider.referer) else emptyMap()
        backupWv.loadUrl(candidateProvider.url, hdrs)

        silentHdUpgradeTimeoutJob?.cancel()
        silentHdUpgradeTimeoutJob = lifecycleScope.launch {
            delay(4_500L)
            if (isSilentHdUpgradeInProgress) {
                stopParallelBackupSniffer()
                trySilentUpgradeFromSdInBackground()
            }
        }
    }

    private fun handleSilentHdUpgradeCandidate(candidate: StreamSource, slotIdx: Int) {
        val vodSnapshot = currentVod ?: return
        val activeUrl = resolvedDirectStreams.firstOrNull()?.url
        if (candidate.url == activeUrl) {
            runOnUiThread { stopParallelBackupSniffer() }
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val detectedMaxHeight = probeStreamMaxHeightFast(candidate)
            withContext(Dispatchers.Main) {
                if (isDestroyed || isFinishing || currentVod?.id != vodSnapshot.id) return@withContext
                stopParallelBackupSniffer()
                if (detectedMaxHeight >= 720) {
                    currentProviderIndex = slotIdx.coerceIn(0, (providerTargets.size - 1).coerceAtLeast(0))
                    val cacheKey = "${vodSnapshot.id}_${selectedSeason}_$selectedEpisode"
                    resolvedStreamCache[cacheKey] = currentProviderIndex to candidate
                    PrimeVodExtractor.cacheDirectStream(
                        vodSnapshot.id,
                        vodSnapshot.isSeries,
                        selectedSeason,
                        selectedEpisode,
                        candidate,
                        knownMaxHeight = detectedMaxHeight
                    )
                    resolvedDirectStreams.removeAll { it.url == candidate.url }
                    resolvedDirectStreams.add(0, candidate)
                    moviePlayerController.setServerBadgeLabel(candidate.label)
                    playerEngine.seamlesslyUpgradeSource(candidate)
                } else {
                    // هذا السيرفر أيضاً SD — نجرّب السيرفر الأعلى التالي بصمت
                    trySilentUpgradeFromSdInBackground()
                }
            }
        }
    }

    private fun probeStreamMaxHeightFast(source: StreamSource): Int {
        return try {
            val reqBuilder = okhttp3.Request.Builder()
                .url(source.url)
                .header("User-Agent", source.userAgent.ifBlank { SNIFFER_UA })
            if (source.referer.isNotBlank()) reqBuilder.header("Referer", source.referer)
            if (source.origin.isNotBlank()) reqBuilder.header("Origin", source.origin)
            val isM3u8 = source.url.contains(".m3u8", true) || source.url.contains("/playlist/", true)
            if (!isM3u8) reqBuilder.header("Range", "bytes=0-1024")

            PrimePlayerEngine.vodOkHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) return 0
                if (!isM3u8) {
                    // رابط MP4 مباشر شغّال — نعتبره على الأقل 720p إذا تجاوز حجمه 250MB
                    val contentRange = resp.header("Content-Range").orEmpty()
                    val totalBytes = contentRange.substringAfter("/", "").toLongOrNull()
                        ?: resp.header("Content-Length")?.toLongOrNull() ?: 0L
                    return if (totalBytes > 250L * 1024L * 1024L) 1080 else 720
                }
                val body = resp.body?.string().orEmpty()
                if (!body.contains("#EXTM3U", ignoreCase = true)) return 0
                val heights = Regex("RESOLUTION=\\d+x(\\d+)", RegexOption.IGNORE_CASE)
                    .findAll(body)
                    .mapNotNull { it.groupValues[1].toIntOrNull() }
                    .toList()
                when {
                    heights.isNotEmpty() -> heights.max()
                    body.contains("#EXT-X-STREAM-INF", ignoreCase = true) -> 720
                    else -> 480
                }
            }
        } catch (_: Exception) {
            0
        }
    }

    private fun startStreamExtractionForEpisodeOrMovie(
        vod: VodItem,
        season: Int = 1,
        episode: Int = 1,
        runWebViewNow: Boolean = true
    ) {
        snifferTimeoutJob?.cancel()
        snifferGraceLaunchJob?.cancel()
        silentHdUpgradeTimeoutJob?.cancel()
        streamFetchJob?.cancel()
        hasLockedPrimaryStream = false
        isSilentHdUpgradeInProgress = false
        silentHdUpgradeAttemptedCount = 0
        attemptedUpgradeProviderIndices.clear()
        triedServersCount = 0
        currentRankPointer = 0

        playerEngine.pauseAndReleaseSocket()
        moviePlayerController.playerView.player = null

        resolvedDirectStreams.clear()
        providerTargets = emptyList()
        smartRankedIndices = emptyList()

        stopAllSniffersSafely()

        moviePlayerController.resetForNewStream(
            isActiveMode = isPlayerModeActive,
            isSeries = vod.isSeries
        )

        val cacheKey = "${vod.id}_${season}_$episode"

        // 0. فحص الكاش فوراً في 0ms قبل أي طلب شبكة!
        val instantCached = resolvedStreamCache[cacheKey]
            ?: PrimeVodExtractor.getCachedDirectStream(vod.id, vod.isSeries, season, episode)?.let { 0 to it }
        if (instantCached != null) {
            val (cachedIdx, cachedSource) = instantCached
            onRawStreamIntercepted(
                url = cachedSource.url,
                referer = cachedSource.referer,
                origin = cachedSource.origin,
                userAgent = cachedSource.userAgent,
                explicitLabel = cachedSource.label,
                winningProviderIndex = cachedIdx
            )
        }

        streamFetchJob = lifecycleScope.launch {
            val smartSelection = withContext(Dispatchers.IO) {
                PrimeVodExtractor.fetchSmartPanelSelection(
                    tmdbId = vod.id,
                    imdbId = fullDetails?.imdbId.orEmpty(),
                    title = vod.title,
                    isSeries = vod.isSeries,
                    season = season,
                    episode = episode,
                    onFastestDirectReady = { winIdx, fastestServer ->
                        if (!hasLockedPrimaryStream) {
                            onRawStreamIntercepted(
                                url = fastestServer.url,
                                referer = fastestServer.referer,
                                origin = fastestServer.origin,
                                userAgent = fastestServer.userAgent,
                                explicitLabel = fastestServer.label,
                                winningProviderIndex = winIdx
                            )
                        }
                    },
                    onServersListReady = { earlyServers, fastBest, fastSecond ->
                        runOnUiThread {
                            if (isDestroyed || isFinishing || currentVod?.id != vod.id) return@runOnUiThread
                            if (providerTargets.isEmpty() && earlyServers.isNotEmpty()) {
                                providerTargets = earlyServers
                            }
                            if (!hasLockedPrimaryStream && (runWebViewNow || isPlayerModeActive) && earlyServers.isNotEmpty()) {
                                // نمنح المستخرج المباشر (VixSrc/HTTP) نافذة 550ms فقط ثم نطلق سباق الـ WebView بالتوازي فوراً!
                                snifferGraceLaunchJob?.cancel()
                                snifferGraceLaunchJob = lifecycleScope.launch {
                                    delay(550L)
                                    if (!hasLockedPrimaryStream && !isDestroyed && !isFinishing && providerTargets.isNotEmpty()) {
                                        ensureSnifferReady()
                                        loadProviderInHeadlessSniffer(
                                            index = fastBest.coerceIn(0, providerTargets.lastIndex),
                                            allowParallelRace = true,
                                            backupRaceIndex = fastSecond
                                        )
                                    }
                                }
                            }
                        }
                    }
                )
            }
            val panelServers = smartSelection.servers
            providerTargets = panelServers
            smartRankedIndices = smartSelection.rankedWorkingIndices

            if (panelServers.isEmpty()) {
                if (!hasLockedPrimaryStream) {
                    moviePlayerController.onAllServersExhausted()
                }
                return@launch
            }

            if (hasLockedPrimaryStream) {
                val activeUrl = resolvedDirectStreams.firstOrNull()?.url
                val matchedIdx = panelServers.indexOfFirst { it.url == activeUrl }
                if (matchedIdx != -1) {
                    currentProviderIndex = matchedIdx
                    moviePlayerController.setServerBadgeLabel(panelServers[matchedIdx].label)
                }
                val backups = panelServers.filter { it.isDirectStream && it.url != activeUrl }
                playerEngine.appendBackupSourcesSilently(backups)
                return@launch
            }

            // إذا كان السباق لم يبدأ بعد، نطلقه الآن على أفضل سيرفرين
            if (snifferTimeoutJob?.isActive != true) {
                snifferGraceLaunchJob?.cancel()
                val bestIdx = smartSelection.bestStartIndex.coerceIn(0, panelServers.lastIndex)
                currentProviderIndex = bestIdx
                val chosenServer = panelServers[bestIdx]
                moviePlayerController.setServerBadgeLabel(chosenServer.label)

                if (chosenServer.isDirectStream) {
                    onRawStreamIntercepted(
                        url = chosenServer.url,
                        referer = chosenServer.referer,
                        origin = chosenServer.origin,
                        userAgent = chosenServer.userAgent,
                        explicitLabel = chosenServer.label,
                        winningProviderIndex = bestIdx
                    )
                } else if (runWebViewNow || isPlayerModeActive) {
                    ensureSnifferReady()
                    loadProviderInHeadlessSniffer(
                        index = bestIdx,
                        allowParallelRace = true,
                        backupRaceIndex = smartSelection.secondBestIndex
                    )
                }
            }
        }
    }

    private fun loadProviderInHeadlessSniffer(
        index: Int,
        allowParallelRace: Boolean = true,
        backupRaceIndex: Int = -1
    ) {
        if (providerTargets.isEmpty() || hasLockedPrimaryStream) return
        ensureSnifferReady()
        currentProviderIndex = index.coerceIn(0, providerTargets.lastIndex)
        val target = providerTargets[currentProviderIndex]
        moviePlayerController.setServerBadgeLabel(target.label)
        moviePlayerController.setLoadingState(isPlayerModeActive)

        headlessSnifferWebView.onResume()
        val headers = if (target.referer.isNotEmpty()) mapOf("Referer" to target.referer) else emptyMap()
        headlessSnifferWebView.loadUrl(target.url, headers)

        val secondCandidateIdx = if (backupRaceIndex in providerTargets.indices && backupRaceIndex != currentProviderIndex) {
            backupRaceIndex
        } else {
            smartRankedIndices.firstOrNull { it != currentProviderIndex && it in providerTargets.indices } ?: -1
        }

        if (allowParallelRace && secondCandidateIdx != -1) {
            val backupTarget = providerTargets[secondCandidateIdx]
            if (!backupTarget.isDirectStream) {
                parallelSnifferProviderIndex = secondCandidateIdx
                parallelBackupSnifferWebView?.let { wv ->
                    wv.onResume()
                    val bHeaders = if (backupTarget.referer.isNotEmpty()) mapOf("Referer" to backupTarget.referer) else emptyMap()
                    wv.loadUrl(backupTarget.url, bHeaders)
                }
            }
        } else {
            stopParallelBackupSniffer()
        }

        snifferTimeoutJob?.cancel()
        snifferTimeoutJob = lifecycleScope.launch {
            delay(4200L)
            if (!hasLockedPrimaryStream && !playerEngine.isPlaying()) {
                tryNextProviderInBackground()
            }
        }
    }

    private fun tryNextProviderInBackground() {
        if (providerTargets.isEmpty()) return
        hasLockedPrimaryStream = false
        triedServersCount++

        val orderedList = if (smartRankedIndices.isNotEmpty()) smartRankedIndices else providerTargets.indices.toList()

        if (triedServersCount >= orderedList.size) {
            stopAllSniffersSafely()
            if (isPlayerModeActive) {
                moviePlayerController.onAllServersExhausted()
            } else {
                moviePlayerController.setLoadingState(false)
            }
            return
        }

        currentRankPointer = (currentRankPointer + 1) % orderedList.size
        val nextIdx = orderedList[currentRankPointer].coerceIn(0, providerTargets.lastIndex)
        val nextServer = providerTargets[nextIdx]
        currentProviderIndex = nextIdx

        if (isPlayerModeActive) {
            moviePlayerController.onServerSwitchingStarted(nextServer.label)
        } else {
            moviePlayerController.setServerBadgeLabel(nextServer.label)
        }

        if (nextServer.isDirectStream) {
            onRawStreamIntercepted(
                url = nextServer.url,
                referer = nextServer.referer,
                origin = nextServer.origin,
                userAgent = nextServer.userAgent,
                explicitLabel = nextServer.label,
                winningProviderIndex = nextIdx
            )
        } else {
            loadProviderInHeadlessSniffer(nextIdx, allowParallelRace = false)
        }
    }

    private fun upgradeTmdbImageQuality(url: String, preferredSize: String = "w1280"): String {
        if (!url.contains("image.tmdb.org/t/p/")) return url
        return url.replace(Regex("/t/p/w\\d+/"), "/t/p/$preferredSize/")
    }

    private fun renderCoverUrlAndExtractPalette(vodId: String, coverUrl: String) {
        if (coverUrl.isEmpty()) return
        val cacheKey = "${vodId}_${coverUrl.hashCode()}"
        val cachedPalette = paletteCache[cacheKey]

        Glide.with(this)
            .asBitmap()
            .load(coverUrl)
            .diskCacheStrategy(DiskCacheStrategy.ALL)
            .dontAnimate()
            .into(object : CustomTarget<Bitmap>() {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    if (currentVod?.id != vodId || isDestroyed || isFinishing) return
                    ivHeroBackdrop.setImageBitmap(resource)
                    val extracted = cachedPalette ?: extractFlixVisionPalette(resource).also {
                        paletteCache[cacheKey] = it
                    }
                    startCoverColorExtractionAnimation(extracted.first, extracted.second)
                }

                override fun onLoadCleared(placeholder: Drawable?) {}
            })
    }

    private fun loadPosterAndExtractPalette(vod: VodItem) {
        coverResolveJob?.cancel()
        colorExtractionAnimator?.cancel()
        ivHeroBackdrop.setImageDrawable(null)

        currentLeftBrightColor = Color.BLACK
        currentRightDarkColor = Color.BLACK
        fullScreenAmbientDrawable.updateColors(
            leftBright = Color.BLACK,
            rightDark = Color.BLACK,
            extractionFraction = 0f
        )

        val outsideFileName = vod.posterUrl.substringAfterLast("/", "")
        val cachedDistinctCover = distinctCoverCache[vod.id]

        val hasDistinctBackdrop = vod.backdropUrl.isNotEmpty() &&
                !vod.backdropUrl.endsWith(outsideFileName)

        val initialCoverUrl = when {
            !cachedDistinctCover.isNullOrEmpty() -> cachedDistinctCover
            hasDistinctBackdrop -> upgradeTmdbImageQuality(vod.backdropUrl, "w1280")
            vod.posterUrl.isNotEmpty() -> upgradeTmdbImageQuality(vod.posterUrl, "w780")
            else -> vod.backdropUrl
        }

        if (initialCoverUrl.isNotEmpty()) {
            renderCoverUrlAndExtractPalette(vod.id, initialCoverUrl)
        } else {
            startCoverColorExtractionAnimation(FLIX_INITIAL_LEFT_COLOR, FLIX_INITIAL_RIGHT_COLOR)
        }

        if (cachedDistinctCover.isNullOrEmpty() && !hasDistinctBackdrop) {
            coverResolveJob = lifecycleScope.launch {
                val fetchedCover = withContext(Dispatchers.IO) {
                    fetchDistinctTmdbCoverUrl(vod.id, vod.isSeries, outsideFileName)
                }
                if (!fetchedCover.isNullOrEmpty() && currentVod?.id == vod.id) {
                    distinctCoverCache[vod.id] = fetchedCover
                    renderCoverUrlAndExtractPalette(vod.id, fetchedCover)
                }
            }
        }
    }

    private fun fetchDistinctTmdbCoverUrl(
        rawId: String,
        isSeries: Boolean,
        outsideFileName: String
    ): String? {
        val cleanId = rawId.filter { it.isDigit() }
        if (cleanId.isEmpty()) return null
        val typePath = if (isSeries) "tv" else "movie"
        val apiUrl = "https://api.themoviedb.org/3/$typePath/$cleanId?api_key=$TMDB_API_KEY&append_to_response=images"

        return try {
            val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)

            val backdropPath = json.optString("backdrop_path", "").trim()
            if (backdropPath.isNotEmpty() && backdropPath != "null" && !backdropPath.endsWith(outsideFileName)) {
                return "https://image.tmdb.org/t/p/w1280$backdropPath"
            }

            val imagesObj = json.optJSONObject("images")
            if (imagesObj != null) {
                val backdrops = imagesObj.optJSONArray("backdrops")
                if (backdrops != null) {
                    for (i in 0 until backdrops.length()) {
                        val filePath = backdrops.optJSONObject(i)?.optString("file_path").orEmpty()
                        if (filePath.isNotEmpty() && !filePath.endsWith(outsideFileName)) {
                            return "https://image.tmdb.org/t/p/w1280$filePath"
                        }
                    }
                }
                val posters = imagesObj.optJSONArray("posters")
                if (posters != null) {
                    for (i in 0 until posters.length()) {
                        val filePath = posters.optJSONObject(i)?.optString("file_path").orEmpty()
                        if (filePath.isNotEmpty() && !filePath.endsWith(outsideFileName)) {
                            return "https://image.tmdb.org/t/p/w780$filePath"
                        }
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun loadVodItemIntoScreen(
        vod: VodItem,
        resetScroll: Boolean = true,
        targetScrollY: Int = 0,
        animatePageEntry: Boolean = false
    ) {
        detailsFetchJob?.cancel()

        val previousVod = currentVod
        if (previousVod != null && previousVod.id != vod.id && isPlayerModeActive) {
            playerEngine.player?.let { exo ->
                if (exo.currentPosition > 1000L && exo.duration > 0L) {
                    SessionManager.saveWatchProgress(this, previousVod, exo.currentPosition, exo.duration)
                }
            }
        }

        isPlayerModeActive = false
        playerEngine.pauseAndReleaseSocket()
        moviePlayerController.playerView.player = null

        switchToPosterShowcaseMode(saveCurrentPlayerPos = false, animateTransition = false)

        currentVod = vod
        selectedSeason = 1
        selectedEpisode = 1
        isOverviewExpanded = false
        moviePlayerController.updateAvailableSubtitles(emptyList(), emptyList(), "")

        pendingResumePositionMs = if (vod.savedPositionMs > 15_000L) vod.savedPositionMs else 0L
        tvPlayNowBtnLabel.text = if (pendingResumePositionMs > 15_000L) "RESUME" else "PLAY"

        lifecycleScope.launch(Dispatchers.IO) {
            val savedPos = SessionManager.getSavedPositionForVod(this@ContentDetailActivity, vod.id)
                .coerceAtLeast(vod.savedPositionMs)
            if (savedPos > 15_000L && currentVod?.id == vod.id) {
                pendingResumePositionMs = savedPos
                withContext(Dispatchers.Main) {
                    tvPlayNowBtnLabel.text = "RESUME"
                }
            }
        }

        moviePlayerController.setTitle(vod.title)
        tvMovieTitle.text = vod.title

        val initialGenres = vod.category.ifEmpty { if (vod.isSeries) "TV Series • Drama" else "Movie • Action" }
        tvMovieGenresLine.text = initialGenres

        val initialPlot = vod.description.ifEmpty { "Loading synopsis..." }
        renderOverviewWithInlineMore(initialPlot, expanded = false)

        updateFavoriteIcon(vod.id)
        refreshDownloadButtonVisualState()
        loadPosterAndExtractPalette(vod)

        renderSmallLuxuryInfoCards(
            rating = vod.rating,
            year = vod.year,
            runtime = if (vod.isSeries) "1 Season" else "1h 54m",
            ageBadge = if (vod.isSeries) "Series" else "Film",
            qualityBadge = "FHD"
        )

        val cachedDetails = detailsCache[vod.id]
        if (cachedDetails != null) {
            bindMovieFullDetailsToUi(vod, cachedDetails)
        } else {
            crewMetadataContainer.visibility = View.GONE
            tvCastHeader.visibility = View.VISIBLE
            rvCast.visibility = View.VISIBLE
            rvCast.adapter = com.primeott.app.presentation.sections.PrimeSkeletonHelper.CastSkeletonAdapter(6)

            rvRecommended.adapter = com.primeott.app.presentation.sections.PrimeSkeletonHelper.VodSkeletonAdapter(
                itemCountToShow = 5,
                isGrid = false,
                isSeries = vod.isSeries
            )
            rvMoreLike.adapter = com.primeott.app.presentation.sections.PrimeSkeletonHelper.VodSkeletonAdapter(
                itemCountToShow = 5,
                isGrid = false,
                isSeries = vod.isSeries
            )
        }

        if (resetScroll) {
            detailsScrollView.post {
                detailsScrollView.scrollTo(0, 0)
                fullScreenAmbientDrawable.updateScrollOffset(0f)
            }
        } else if (targetScrollY > 0) {
            detailsScrollView.post {
                detailsScrollView.scrollTo(0, targetScrollY)
                fullScreenAmbientDrawable.updateScrollOffset(targetScrollY.toFloat())
            }
        }

        if (animatePageEntry) {
            ivHeroBackdrop.alpha = 0f
            ivHeroBackdrop.animate().alpha(1f).setDuration(280L).start()

            contentSheetColumn.alpha = 0f
            contentSheetColumn.translationY = dpF(22f)
            contentSheetColumn.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator(1.5f))
                .start()
        }

        // بدء استخراج البث وجلب الترجمات فوراً بالتوازي بدون انتظار تفاصيل TMDB
        startStreamExtractionForEpisodeOrMovie(vod, 1, 1, runWebViewNow = true)

        subtitlePrefetchJob?.cancel()
        subtitlePrefetchJob = lifecycleScope.launch(Dispatchers.IO) {
            val earlySubs = OttRepository.fetchRealSubtitlesForMovie(
                vod.id,
                cachedDetails?.imdbId.orEmpty(),
                vod.isSeries,
                selectedSeason,
                selectedEpisode
            )
            if (earlySubs.isNotEmpty() && currentVod?.id == vod.id) {
                val merged = com.primeott.app.presentation.player.SubtitleEngine.dedupeAndRankTracks(
                    moviePlayerController.getAvailableSubtitles() + earlySubs
                )
                withContext(Dispatchers.Main) {
                    moviePlayerController.updateAvailableSubtitles(merged)
                }
                autoSelectPreferredSubtitle(merged)
            }
        }

        detailsFetchJob = lifecycleScope.launch {
            val details = cachedDetails ?: withContext(Dispatchers.IO) {
                OttRepository.fetchMovieOrSeriesFullDetails(vod)
            }
            detailsCache[vod.id] = details
            fullDetails = details
            if (cachedDetails == null) {
                bindMovieFullDetailsToUi(vod, details)
                // إذا توفّر IMDb ID ولم يتم تفعيل ترجمة عربية بعد، نُعزّز الترجمات فوراً من OpenSubtitles/Wyzie
                if (details.imdbId.isNotBlank() && currentVod?.id == vod.id) {
                    val hasArabicNow = moviePlayerController.getAvailableSubtitles()
                        .any { it.languageCode.startsWith("ar", ignoreCase = true) }
                    if (!hasArabicNow) {
                        lifecycleScope.launch(Dispatchers.IO) {
                            val imdbSubs = OttRepository.fetchRealSubtitlesForMovie(
                                vod.id,
                                details.imdbId,
                                vod.isSeries,
                                selectedSeason,
                                selectedEpisode,
                                forceRefresh = true
                            )
                            if (imdbSubs.isNotEmpty() && currentVod?.id == vod.id) {
                                val merged = com.primeott.app.presentation.player.SubtitleEngine.dedupeAndRankTracks(
                                    moviePlayerController.getAvailableSubtitles() + imdbSubs
                                )
                                withContext(Dispatchers.Main) {
                                    moviePlayerController.updateAvailableSubtitles(merged)
                                }
                                autoSelectPreferredSubtitle(merged)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun bindMovieFullDetailsToUi(vod: VodItem, details: MovieFullDetails) {
        fullDetails = details
        val plot = details.overview.ifEmpty { vod.description }
        renderOverviewWithInlineMore(plot, isOverviewExpanded)

        val genresFormatted = if (details.genres.isNotEmpty()) {
            details.genres.joinToString(" • ")
        } else {
            vod.category.ifEmpty { if (vod.isSeries) "TV Series • Drama" else "Movie • Action" }
        }
        tvMovieGenresLine.text = genresFormatted

        if (details.cast.isNotEmpty()) {
            val directorName = details.cast.firstOrNull()?.name ?: "N/A"
            val writersNames = details.cast.drop(1).take(3).joinToString(", ") { it.name }.ifEmpty { directorName }
            tvDirectorValue.text = directorName
            tvWritersValue.text = writersNames
            crewMetadataContainer.visibility = View.VISIBLE
        } else {
            crewMetadataContainer.visibility = View.GONE
        }

        renderSmallLuxuryInfoCards(
            rating = details.rating.ifEmpty { vod.rating },
            year = details.year.ifEmpty { vod.year },
            runtime = if (vod.isSeries) "${details.numberOfSeasons} Seasons" else details.runtimeText,
            ageBadge = if (vod.isSeries) "Series" else "Film",
            qualityBadge = "FHD"
        )

        if (vod.isSeries) {
            seriesContainer.visibility = View.VISIBLE
            renderSeasonsAndEpisodes(vod.id, details.numberOfSeasons)
        } else {
            seriesContainer.visibility = View.GONE
        }

        if (details.cast.isNotEmpty()) {
            tvCastHeader.visibility = View.VISIBLE
            rvCast.visibility = View.VISIBLE
            rvCast.adapter = CastHorizontalAdapter(
                items = details.cast,
                boldFont = fontProductBold,
                regularFont = fontProductRegular
            ) { actor ->
                openFlixVisionActorPage(actor)
            }
        } else {
            tvCastHeader.visibility = View.GONE
            rvCast.visibility = View.GONE
        }

        rvRecommended.adapter = VodGridAdapter(details.recommended, isGrid = false) { clickedVod ->
            currentVod?.let { cur ->
                navigationBackStack.addLast(NavHistoryEntry.MovieState(cur, detailsScrollView.scrollY))
            }
            loadVodItemIntoScreen(clickedVod, resetScroll = true, animatePageEntry = true)
        }
        rvMoreLike.adapter = VodGridAdapter(details.similar, isGrid = false) { clickedVod ->
            currentVod?.let { cur ->
                navigationBackStack.addLast(NavHistoryEntry.MovieState(cur, detailsScrollView.scrollY))
            }
            loadVodItemIntoScreen(clickedVod, resetScroll = true, animatePageEntry = true)
        }
    }

    private fun renderSmallLuxuryInfoCards(
        rating: String,
        year: String,
        runtime: String,
        ageBadge: String,
        qualityBadge: String
    ) {
        metaPillsRow.removeAllViews()

        if (rating.isNotBlank()) {
            val ratingCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = makeRoundedBg("#2EFFC107".toColorInt(), 18f, "#85FFC107".toColorInt(), 0.9f)
                setPadding(dp(9), dp(3), dp(10), dp(3))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
            }
            val ivStar = ImageView(this).apply {
                setImageResource(R.drawable.ic_star_gold)
                layoutParams = LinearLayout.LayoutParams(dp(11), dp(11)).apply {
                    marginEnd = dp(4)
                }
            }
            val tvRatingVal = TextView(this).apply {
                text = rating
                setTextColor("#FFD700".toColorInt())
                textSize = 11f
                typeface = fontProductBold
            }
            ratingCard.addView(ivStar)
            ratingCard.addView(tvRatingVal)
            metaPillsRow.addView(ratingCard)
        }

        val extraCards = listOf(
            ageBadge to true,
            year to false,
            runtime to false,
            qualityBadge to false
        )

        extraCards.forEach { (label, isBlueAccent) ->
            if (label.isNotBlank()) {
                val pill = TextView(this).apply {
                    text = label
                    setTextColor(if (isBlueAccent) "#38BDF8".toColorInt() else "#F1F5F9".toColorInt())
                    textSize = 11f
                    typeface = fontProductBold
                    isSingleLine = true
                    background = makeRoundedBg(
                        fillColor = if (isBlueAccent) "#1C0284C7".toColorInt() else "#1FFFFFFF".toColorInt(),
                        radiusDp = 18f,
                        strokeColor = if (isBlueAccent) "#8038BDF8".toColorInt() else "#38FFFFFF".toColorInt(),
                        strokeWidthDp = 0.9f
                    )
                    setPadding(dp(10), dp(3), dp(10), dp(3))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(6) }
                }
                metaPillsRow.addView(pill)
            }
        }
    }

    private fun playSeriesEpisode(seasonNum: Int, ep: SeriesEpisode) {
        val vod = currentVod ?: return
        selectedSeason = seasonNum
        selectedEpisode = ep.episodeNumber
        pendingResumePositionMs = 0L
        val epTitle = "${vod.title}  •  S${seasonNum}:E${ep.episodeNumber}"
        moviePlayerController.setTitle(epTitle)
        updateNextEpisodeAvailability()
        startStreamExtractionForEpisodeOrMovie(vod, seasonNum, ep.episodeNumber, runWebViewNow = true)
        activateInlinePlayerSmoothly()

        // تسخين مسبق للحلقة التالية في الخلفية لفتحها فوراً
        val nextEp = currentSeasonEpisodes.firstOrNull { it.episodeNumber == ep.episodeNumber + 1 }
        if (nextEp != null) {
            PrimeVodExtractor.prefetchForVod(vod, seasonNum, nextEp.episodeNumber)
        }

        subtitlePrefetchJob?.cancel()
        subtitlePrefetchJob = lifecycleScope.launch(Dispatchers.IO) {
            val subs = OttRepository.fetchRealSubtitlesForMovie(
                vod.id,
                fullDetails?.imdbId.orEmpty(),
                true,
                seasonNum,
                ep.episodeNumber
            )
            withContext(Dispatchers.Main) {
                moviePlayerController.updateAvailableSubtitles(subs, emptyList(), "")
            }
            autoSelectPreferredSubtitle(subs)
        }
    }

    private fun updateNextEpisodeAvailability() {
        val hasNext = currentVod?.isSeries == true &&
                currentSeasonEpisodes.any { it.episodeNumber > selectedEpisode }
        moviePlayerController.setHasNextEpisode(hasNext)
    }

    private fun playNextEpisodeIfAvailable() {
        val nextEp = currentSeasonEpisodes.firstOrNull { it.episodeNumber > selectedEpisode } ?: return
        playSeriesEpisode(selectedSeason, nextEp)
        (rvEpisodes.adapter as? EpisodesHorizontalAdapter)?.let {
            rvEpisodes.adapter = EpisodesHorizontalAdapter(
                items = currentSeasonEpisodes,
                selectedEpNum = selectedEpisode,
                boldFont = fontProductBold
            ) { clicked -> playSeriesEpisode(selectedSeason, clicked) }
        }
    }

    private fun renderSeasonsAndEpisodes(seriesId: String, totalSeasons: Int) {
        seasonTabsRow.removeAllViews()
        val maxSeasons = totalSeasons.coerceIn(1, 15)

        fun loadSeason(seasonNum: Int) {
            selectedSeason = seasonNum
            for (i in 0 until seasonTabsRow.childCount) {
                val child = seasonTabsRow.getChildAt(i) as? TextView ?: continue
                child.background = makeRoundedBg(
                    if (i + 1 == seasonNum) "#E50914".toColorInt() else "#22FFFFFF".toColorInt(),
                    16f,
                    if (i + 1 == seasonNum) "#FF6B72".toColorInt() else "#38FFFFFF".toColorInt()
                )
            }
            lifecycleScope.launch {
                val episodes = withContext(Dispatchers.IO) {
                    PrimeVodExtractor.fetchSeasonEpisodes(seriesId, seasonNum)
                }
                currentSeasonEpisodes = episodes
                updateNextEpisodeAvailability()
                rvEpisodes.adapter = EpisodesHorizontalAdapter(
                    items = episodes,
                    selectedEpNum = selectedEpisode,
                    boldFont = fontProductBold
                ) { ep ->
                    playSeriesEpisode(seasonNum, ep)
                }
            }
        }

        for (s in 1..maxSeasons) {
            val tab = TextView(this).apply {
                text = "Season $s"
                textSize = 12f
                typeface = fontProductBold
                setTextColor(Color.WHITE)
                background = makeRoundedBg(
                    if (s == selectedSeason) "#E50914".toColorInt() else "#22FFFFFF".toColorInt(),
                    16f,
                    if (s == selectedSeason) "#FF6B72".toColorInt() else "#38FFFFFF".toColorInt()
                )
                setPadding(dp(14), dp(6), dp(14), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(8) }
                setOnClickListener { loadSeason(s) }
            }
            seasonTabsRow.addView(tab)
        }
        loadSeason(1)
    }

    private suspend fun autoSelectPreferredSubtitle(subs: List<SubtitleTrack>) {
        if (subs.isEmpty()) return
        if (moviePlayerController.getSelectedSubtitleId() == "NONE") return
        val appLang = SessionManager.getLanguage(this)
        val primaryLangTracks = subs.filter { it.languageCode.startsWith(appLang, true) }
        val arabicTracks = subs.filter { it.languageCode.startsWith("ar", true) }
        val candidates = when {
            primaryLangTracks.isNotEmpty() -> primaryLangTracks
            arabicTracks.isNotEmpty() -> arabicTracks
            else -> subs
        }
        if (moviePlayerController.getSelectedSubtitleId().isEmpty() ||
            moviePlayerController.getActiveSubtitleCues().isEmpty()
        ) {
            for (track in candidates.take(4)) {
                val hdrs = if (track.id.startsWith("hls_sub_") || track.id.startsWith("stream_sync_")) {
                    playerEngine.getActiveStreamHeaders()
                } else emptyMap()
                val parsed = OttRepository.downloadAndParseSubtitles(track, hdrs)
                if (parsed.size > 10) {
                    withContext(Dispatchers.Main) {
                        moviePlayerController.updateAvailableSubtitles(subs, parsed, track.id)
                    }
                    break
                }
            }
        }
    }

    private fun updateFavoriteIcon(id: String) {
        OttRepository.initFavorites(this)
        val isFav = OttRepository.isChannelFavorite(id) || SessionManager.getFavoriteIds(this).contains(id)
        val resId = if (isFav) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        btnFavBox.setImageResource(resId)
        btnFavBox.setColorFilter(if (isFav) "#FF2E3B".toColorInt() else Color.WHITE)
    }

    private fun scheduleAiButtonAutoPeek() {
        cancelAiButtonAutoPeek()
        val label = tvAiPeekLabel
        val density = resources.displayMetrics.density
        val startPad = (5 * density).toInt()

        val expandRunnable = Runnable {
            if (isFinishing || isDestroyed) return@Runnable
            val textWidth = label.paint.measureText(label.text?.toString().orEmpty()).toInt()
            val maxTarget = (resources.displayMetrics.widthPixels * 0.46f).toInt()
            val targetWidth = (textWidth + startPad + (8 * density).toInt()).coerceAtMost(maxTarget)
            if (targetWidth <= 0) return@Runnable

            aiPeekAnimator?.cancel()
            aiPeekAnimator = ValueAnimator.ofInt(0, targetWidth).apply {
                duration = 380L
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { anim ->
                    val w = anim.animatedValue as Int
                    val frac = anim.animatedFraction
                    label.layoutParams = label.layoutParams.apply { width = w }
                    label.setPaddingRelative((startPad * frac).toInt(), 0, (4 * density * frac).toInt(), 0)
                    label.alpha = frac
                    label.requestLayout()
                }
                start()
            }

            val collapseRunnable = Runnable {
                if (isFinishing || isDestroyed) return@Runnable
                val currentW = label.width.coerceAtLeast(targetWidth)
                aiPeekAnimator?.cancel()
                aiPeekAnimator = ValueAnimator.ofInt(currentW, 0).apply {
                    duration = 360L
                    interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                    addUpdateListener { anim ->
                        val w = anim.animatedValue as Int
                        val inv = 1f - anim.animatedFraction
                        label.layoutParams = label.layoutParams.apply { width = w }
                        label.setPaddingRelative((startPad * inv).toInt(), 0, (4 * density * inv).toInt(), 0)
                        label.alpha = inv
                        label.requestLayout()
                    }
                    start()
                }
            }
            aiPeekCollapseRunnable = collapseRunnable
            btnAiDetailSummary.postDelayed(collapseRunnable, 3400L)
        }
        aiPeekExpandRunnable = expandRunnable
        btnAiDetailSummary.postDelayed(expandRunnable, 750L)
    }

    private fun cancelAiButtonAutoPeek() {
        aiPeekExpandRunnable?.let { btnAiDetailSummary.removeCallbacks(it) }
        aiPeekCollapseRunnable?.let { btnAiDetailSummary.removeCallbacks(it) }
        aiPeekExpandRunnable = null
        aiPeekCollapseRunnable = null
        aiPeekAnimator?.cancel()
        aiPeekAnimator = null
        if (::tvAiPeekLabel.isInitialized) {
            tvAiPeekLabel.layoutParams = tvAiPeekLabel.layoutParams.apply { width = 0 }
            tvAiPeekLabel.setPaddingRelative(0, 0, 0, 0)
            tvAiPeekLabel.alpha = 0f
            tvAiPeekLabel.requestLayout()
        }
    }

    private fun showAiDetailSummarySheet() {
        val vod = currentVod ?: return
        if (!SessionManager.AI_ENABLED) {
            Toast.makeText(this, getString(R.string.ai_disabled_msg), Toast.LENGTH_SHORT).show()
            return
        }

        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this).apply {
            setOnShowListener {
                findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                    ?.setBackgroundColor(Color.TRANSPARENT)
            }
        }
        val layoutDir = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(this)
        val fontBold = runCatching { androidx.core.content.res.ResourcesCompat.getFont(this, R.font.product_sans_bold) }.getOrNull()
        val fontReg = runCatching { androidx.core.content.res.ResourcesCompat.getFont(this, R.font.product_sans_egular) }.getOrNull()

        val scroll = android.widget.ScrollView(this).apply {
            layoutDirection = layoutDir
            isVerticalScrollBarEnabled = false
            setBackgroundResource(R.drawable.wt_bg_dialog_card)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = layoutDir
            setPadding(dp(18), dp(14), dp(18), dp(24))
        }
        scroll.addView(root)

        // Drag handle
        root.addView(View(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#475569"))
                cornerRadius = dp(4).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        })

        // Header
        root.addView(TextView(this).apply {
            text = getString(R.string.ai_detail_sheet_title)
            setTextColor(Color.WHITE)
            textSize = 17.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(this).apply {
            text = vod.title
            setTextColor(Color.parseColor("#F5D0FE"))
            textSize = 13f
            typeface = fontReg ?: Typeface.DEFAULT
            setPadding(0, dp(2), 0, dp(14))
        })

        // Dynamic body container (starts with spinner)
        val bodyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val loadingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_ai_card_oled)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        loadingRow.addView(ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#E50914"))
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(12) }
        })
        loadingRow.addView(TextView(this).apply {
            text = getString(R.string.ai_detail_loading)
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13.5f
            typeface = fontReg ?: Typeface.DEFAULT
        })
        bodyBox.addView(loadingRow)
        root.addView(bodyBox)

        sheet.setContentView(scroll)
        sheet.show()

        val details = fullDetails
        val genresText = details?.genres?.joinToString(", ").orEmpty()
        val overviewText = details?.overview?.ifBlank { vod.description } ?: vod.description
        val yearText = details?.year?.ifBlank { vod.year } ?: vod.year

        lifecycleScope.launch {
            val res = com.primeott.app.data.repository.ReyzoAiRepository.fetchDetailSummary(
                context = this@ContentDetailActivity,
                tmdbId = vod.id,
                mediaType = if (vod.isSeries) "tv" else "movie",
                title = vod.title,
                overview = overviewText,
                genres = genresText,
                year = yearText
            )
            if (isFinishing || isDestroyed || !sheet.isShowing) return@launch
            bodyBox.removeAllViews()

            if (!res.success) {
                bodyBox.addView(TextView(this@ContentDetailActivity).apply {
                    text = res.errorMessage.ifBlank { getString(R.string.ai_error_generic) }
                    setTextColor(Color.parseColor("#FCA5A5"))
                    textSize = 13.5f
                    typeface = fontReg ?: Typeface.DEFAULT
                    setBackgroundResource(R.drawable.bg_ai_card_oled)
                    setPadding(dp(14), dp(14), dp(14), dp(14))
                })
                return@launch
            }

            // 1. Family-Friendly Badge Card
            val (famLabel, famBg, famTextColor) = when (res.familyFriendly) {
                "yes" -> Triple(getString(R.string.ai_family_yes), "#2210B981", "#6EE7B7")
                "no" -> Triple(getString(R.string.ai_family_no), "#26EF4444", "#FCA5A5")
                else -> Triple(getString(R.string.ai_family_moderate), "#26F59E0B", "#FDE68A")
            }
            val famCard = LinearLayout(this@ContentDetailActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(Color.parseColor(famBg))
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), Color.parseColor(famTextColor))
                }
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12)
                }
            }
            famCard.addView(TextView(this@ContentDetailActivity).apply {
                text = famLabel
                setTextColor(Color.parseColor(famTextColor))
                textSize = 13.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
            })
            if (res.familyNote.isNotBlank()) {
                famCard.addView(TextView(this@ContentDetailActivity).apply {
                    text = res.familyNote
                    setTextColor(Color.parseColor("#F1F5F9"))
                    textSize = 12.5f
                    typeface = fontReg ?: Typeface.DEFAULT
                    setPadding(0, dp(3), 0, 0)
                })
            }
            bodyBox.addView(famCard)

            // 2. Spoiler-Free Summary
            if (res.summaryNoSpoiler.isNotBlank()) {
                bodyBox.addView(TextView(this@ContentDetailActivity).apply {
                    text = getString(R.string.ai_detail_summary_label)
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 12f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    setPadding(0, 0, 0, dp(6))
                })
                bodyBox.addView(TextView(this@ContentDetailActivity).apply {
                    text = res.summaryNoSpoiler
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    typeface = fontReg ?: Typeface.DEFAULT
                    setLineSpacing(dp(3).toFloat(), 1f)
                    setBackgroundResource(R.drawable.bg_ai_card_oled)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(12)
                    }
                })
            }

            // 3. Vibe Tags
            if (res.vibeTags.isNotEmpty()) {
                val tagsScroll = android.widget.HorizontalScrollView(this@ContentDetailActivity).apply {
                    isHorizontalScrollBarEnabled = false
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(14)
                    }
                }
                val tagsRow = LinearLayout(this@ContentDetailActivity).apply { orientation = LinearLayout.HORIZONTAL }
                res.vibeTags.forEach { tag ->
                    tagsRow.addView(TextView(this@ContentDetailActivity).apply {
                        text = "✦ $tag"
                        setTextColor(Color.parseColor("#E9D5FF"))
                        textSize = 11.5f
                        typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#249333EA"))
                            cornerRadius = dp(999).toFloat()
                            setStroke(dp(1), Color.parseColor("#55C084FC"))
                        }
                        setPadding(dp(11), dp(5), dp(11), dp(5))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginEnd = dp(8)
                        }
                    })
                }
                tagsScroll.addView(tagsRow)
                bodyBox.addView(tagsScroll)
            }

            // 4. 3 Similar Playable TMDB Titles
            if (res.similar.isNotEmpty()) {
                bodyBox.addView(TextView(this@ContentDetailActivity).apply {
                    text = getString(R.string.ai_detail_similar_label)
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    setPadding(0, dp(2), 0, dp(10))
                })
                res.similar.take(3).forEach { sim ->
                    val simCard = LinearLayout(this@ContentDetailActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setBackgroundResource(R.drawable.bg_ai_card_oled)
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = dp(8)
                        }
                        com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(this, 1.03f, 14f, true)
                    }
                    val iv = ImageView(this@ContentDetailActivity).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(Color.parseColor("#181A24"))
                        layoutParams = LinearLayout.LayoutParams(dp(54), dp(78)).apply { marginEnd = dp(10) }
                    }
                    if (sim.posterUrl.isNotBlank()) {
                        Glide.with(this@ContentDetailActivity).load(sim.posterUrl).centerCrop().into(iv)
                    }
                    simCard.addView(iv)

                    val col = LinearLayout(this@ContentDetailActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    val rateStr = if (sim.rating > 0.0) " ★ ${String.format(java.util.Locale.US, "%.1f", sim.rating)}" else ""
                    col.addView(TextView(this@ContentDetailActivity).apply {
                        text = "${sim.title}${if (sim.year.isNotBlank()) " (${sim.year})" else ""}$rateStr"
                        setTextColor(Color.WHITE)
                        textSize = 14f
                        typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    if (sim.reason.isNotBlank()) {
                        col.addView(TextView(this@ContentDetailActivity).apply {
                            text = sim.reason
                            setTextColor(Color.parseColor("#CBD5E1"))
                            textSize = 12f
                            typeface = fontReg ?: Typeface.DEFAULT
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(0, dp(2), 0, 0)
                        })
                    }
                    simCard.addView(col)

                    simCard.addView(TextView(this@ContentDetailActivity).apply {
                        text = getString(R.string.ai_btn_watch_now)
                        setTextColor(Color.WHITE)
                        textSize = 11.5f
                        typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                        setPadding(dp(10), dp(7), dp(10), dp(7))
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginStart = dp(8)
                        }
                    })

                    simCard.setOnClickListener {
                        sheet.dismiss()
                        val targetVod = sim.toVodItem()
                        PrimeVodExtractor.prefetchForVod(targetVod)
                        startActivity(Intent(this@ContentDetailActivity, ContentDetailActivity::class.java).apply {
                            putExtra(EXTRA_VOD, targetVod)
                        })
                    }
                    bodyBox.addView(simCard)
                }
            }
        }
    }

    private fun createWatchTogetherRoom() {
        if (com.primeott.app.presentation.watch.WatchRoomUtils.isGuestUser(this)) {
            startActivity(Intent(this, WatchRoomActivity::class.java))
            return
        }
        val vod = currentVod ?: return

        val resolvedStream = resolvedDirectStreams.firstOrNull()
        val providerStream = providerTargets.firstOrNull { it.isDirectStream }
        val directStream = resolvedStream?.url ?: providerStream?.url ?: ""

        val refererUrl = providerTargets.getOrNull(currentProviderIndex)?.url ?: directStream
        val customUa = SessionManager.CUSTOM_USER_AGENT

        val displayName = com.primeott.app.presentation.friends.FriendsManager.getCurrentDisplayName(this)
            .ifBlank { SessionManager.getUserName(this) }
        val userHandle = com.primeott.app.presentation.friends.FriendsManager.getCurrentUserKey(this)
        val userRoomName = getString(R.string.wt_default_room_name, displayName)

        lifecycleScope.launch {
            val (ok, codeOrErr) = OttRepository.createWatchRoom(
                deviceId = SessionManager.getDeviceId(this@ContentDetailActivity),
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
                streamUrl = directStream,
                userHandle = userHandle
            )

            playerEngine.pauseAndReleaseSocket()

            startActivity(Intent(this@ContentDetailActivity, WatchRoomActivity::class.java).apply {
                putExtra(WatchRoomActivity.EXTRA_ROOM_CODE, if (ok) codeOrErr else "")
                putExtra(WatchRoomActivity.EXTRA_ROOM_NAME, userRoomName)
                putExtra(WatchRoomActivity.EXTRA_STREAM_URL, directStream)
                putExtra(WatchRoomActivity.EXTRA_STREAM_TITLE, vod.title)
                putExtra(WatchRoomActivity.EXTRA_IS_HOST, true)
                putExtra("direct_movie_launch", true)
                putExtra("stream_id", vod.id)
                putExtra("stream_referer", refererUrl)
                putExtra("stream_ua", customUa)
            })
        }
    }

    override fun onPause() {
        super.onPause()
        val p = playerEngine.player
        val vod = currentVod
        if (isPlayerModeActive && p != null && vod != null && p.currentPosition > 1000L && p.duration > 0L) {
            pendingResumePositionMs = p.currentPosition
            SessionManager.saveWatchProgress(this, vod, p.currentPosition, p.duration)
        }
        if (!isChangingConfigurations && !isInPictureInPictureMode) {
            playerEngine.pause()
            moviePlayerController.updatePlayPauseVectorIcon(false)
        }
    }

    private var detailMaintenanceOverlay: com.primeott.app.presentation.common.SectionMaintenanceOverlay? = null

    override fun onResume() {
        super.onResume()
        detailMaintenanceOverlay?.refresh()
        val isPlayingNow = playerEngine.player?.isPlaying == true
        moviePlayerController.updatePlayPauseVectorIcon(isPlayingNow)
    }

    override fun onDestroy() {
        detailMaintenanceOverlay?.detach()
        detailMaintenanceOverlay = null
        if (::btnAiDetailSummary.isInitialized) {
            cancelAiButtonAutoPeek()
        }
        detailsFetchJob?.cancel()
        streamFetchJob?.cancel()
        snifferTimeoutJob?.cancel()
        snifferGraceLaunchJob?.cancel()
        subtitlePrefetchJob?.cancel()
        coverResolveJob?.cancel()
        colorExtractionAnimator?.cancel()
        moviePlayerController.release()
        parallelBackupSnifferWebView?.destroy()
        parallelBackupSnifferWebView = null
        if (isSnifferInitialized) {
            headlessSnifferWebView.destroy()
        }
        playerEngine.release()
        super.onDestroy()
    }
}

class FlixVisionFullScreenAmbientDrawable(
    private val coverHeightPx: Float,
    private val bottomFadeStartAtRestPx: Float,
    private val fullOpaqueYAtRestPx: Float,
    private val scrollToHideDistancePx: Float
) : Drawable() {

    private val mainThemePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val edgeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

    private var leftBrightColor: Int = "#233242".toColorInt()
    private var rightDarkColor: Int = "#000000".toColorInt()
    private var extractionFraction: Float = 0f
    private var currentScrollY: Float = 0f
    private var isPlayerMode: Boolean = false

    fun updateColors(
        leftBright: Int,
        rightDark: Int,
        extractionFraction: Float
    ) {
        this.leftBrightColor = leftBright
        this.rightDarkColor = rightDark
        this.extractionFraction = extractionFraction.coerceIn(0f, 1f)
        invalidateSelf()
    }

    fun updateScrollOffset(scrollY: Float) {
        if (abs(currentScrollY - scrollY) > 0.5f) {
            currentScrollY = scrollY.coerceAtLeast(0f)
            invalidateSelf()
        }
    }

    fun setPlayerModeActive(active: Boolean) {
        if (isPlayerMode != active) {
            isPlayerMode = active
            invalidateSelf()
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat().coerceAtLeast(1f)
        val h = b.height().toFloat().coerceAtLeast(1f)

        val scrollFraction = if (isPlayerMode) {
            1f
        } else {
            (currentScrollY / scrollToHideDistancePx).coerceIn(0f, 1f)
        }

        val midBlend1 = ColorUtils.blendARGB(leftBrightColor, rightDarkColor, 0.25f)
        val midBlend2 = ColorUtils.blendARGB(leftBrightColor, rightDarkColor, 0.54f)
        val midBlend3 = ColorUtils.blendARGB(leftBrightColor, rightDarkColor, 0.82f)

        val horizontalThemeShader = LinearGradient(
            0f,
            0f,
            w,
            0f,
            intArrayOf(
                leftBrightColor,
                midBlend1,
                midBlend2,
                midBlend3,
                rightDarkColor
            ),
            floatArrayOf(0f, 0.26f, 0.54f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )

        val dynamicFadeStart = bottomFadeStartAtRestPx * (1f - scrollFraction)
        val dynamicOpaqueY = (fullOpaqueYAtRestPx * (1f - scrollFraction * 0.90f))
            .coerceAtLeast(dynamicFadeStart + 16f)

        val topCoverAlpha = (255f * scrollFraction).toInt().coerceIn(0, 255)
        val fadeStep1Alpha = (255f * (0.18f + 0.82f * scrollFraction)).toInt().coerceIn(0, 255)
        val fadeStep2Alpha = (255f * (0.52f + 0.48f * scrollFraction)).toInt().coerceIn(0, 255)
        val fadeStep3Alpha = (255f * (0.85f + 0.15f * scrollFraction)).toInt().coerceIn(0, 255)

        val s0 = (dynamicFadeStart / h).coerceIn(0f, 0.90f)
        val sEnd = (dynamicOpaqueY / h).coerceIn(s0 + 0.03f, 0.98f)
        val span = sEnd - s0

        val verticalAlphaMaskShader = LinearGradient(
            0f,
            0f,
            0f,
            h,
            intArrayOf(
                Color.argb(topCoverAlpha, 255, 255, 255),
                Color.argb(topCoverAlpha, 255, 255, 255),
                Color.argb(fadeStep1Alpha, 255, 255, 255),
                Color.argb(fadeStep2Alpha, 255, 255, 255),
                Color.argb(fadeStep3Alpha, 255, 255, 255),
                Color.argb(255, 255, 255, 255),
                Color.argb(255, 255, 255, 255)
            ),
            floatArrayOf(
                0f,
                s0,
                s0 + span * 0.28f,
                s0 + span * 0.58f,
                s0 + span * 0.82f,
                sEnd,
                1f
            ),
            Shader.TileMode.CLAMP
        )

        mainThemePaint.shader = ComposeShader(
            horizontalThemeShader,
            verticalAlphaMaskShader,
            PorterDuff.Mode.DST_IN
        )
        canvas.drawRect(0f, 0f, w, h, mainThemePaint)

        if (!isPlayerMode && scrollFraction < 0.98f) {
            val fadeOutFactor = 1f - scrollFraction * 0.65f
            val coverBottom = min(h, coverHeightPx)

            val topEdgeH = coverHeightPx * 0.34f
            val topAlpha = (155 * fadeOutFactor).toInt().coerceIn(0, 255)
            edgeGlowPaint.shader = LinearGradient(
                0f,
                0f,
                0f,
                topEdgeH,
                intArrayOf(
                    ColorUtils.setAlphaComponent(leftBrightColor, topAlpha),
                    ColorUtils.setAlphaComponent(leftBrightColor, (topAlpha * 0.55f).toInt()),
                    ColorUtils.setAlphaComponent(leftBrightColor, (topAlpha * 0.18f).toInt()),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.38f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, topEdgeH, edgeGlowPaint)

            val leftEdgeW = w * 0.18f
            val leftAlpha = ((115 + 45 * extractionFraction) * fadeOutFactor).toInt().coerceIn(0, 255)
            edgeGlowPaint.shader = LinearGradient(
                0f,
                0f,
                leftEdgeW,
                0f,
                intArrayOf(
                    ColorUtils.setAlphaComponent(leftBrightColor, leftAlpha),
                    ColorUtils.setAlphaComponent(leftBrightColor, (leftAlpha * 0.48f).toInt()),
                    ColorUtils.setAlphaComponent(leftBrightColor, (leftAlpha * 0.14f).toInt()),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, leftEdgeW, coverBottom, edgeGlowPaint)

            val rightEdgeW = w * 0.20f
            val rightEdgeColor = ColorUtils.blendARGB(leftBrightColor, rightDarkColor, 0.55f)
            val rightAlpha = (135 * fadeOutFactor).toInt().coerceIn(0, 255)
            edgeGlowPaint.shader = LinearGradient(
                w,
                0f,
                w - rightEdgeW,
                0f,
                intArrayOf(
                    ColorUtils.setAlphaComponent(rightEdgeColor, rightAlpha),
                    ColorUtils.setAlphaComponent(rightEdgeColor, (rightAlpha * 0.48f).toInt()),
                    ColorUtils.setAlphaComponent(rightEdgeColor, (rightAlpha * 0.14f).toInt()),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(w - rightEdgeW, 0f, w, coverBottom, edgeGlowPaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        mainThemePaint.alpha = alpha
        edgeGlowPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        mainThemePaint.colorFilter = colorFilter
        edgeGlowPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

object VectorIcons {

    fun createPersonAvatarPlaceholder(context: Context): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (78 * d).toInt()
        return object : Drawable() {
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = "#1F2937".toColorInt()
                style = Paint.Style.FILL
            }
            private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = "#64748B".toColorInt()
                style = Paint.Style.FILL
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val cx = w / 2f
                val cy = h / 2f
                val r = min(w, h) / 2f
                canvas.drawCircle(cx, cy, r, bgPaint)
                canvas.drawCircle(cx, h * 0.38f, r * 0.30f, fgPaint)
                val shouldersRect = RectF(w * 0.20f, h * 0.58f, w * 0.80f, h * 1.05f)
                canvas.drawArc(shouldersRect, 180f, 180f, true, fgPaint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) {
                bgPaint.alpha = alpha
                fgPaint.alpha = alpha
            }
            override fun setColorFilter(colorFilter: ColorFilter?) {
                bgPaint.colorFilter = colorFilter
                fgPaint.colorFilter = colorFilter
            }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createPlayPauseIcon(context: Context, isPlaying: Boolean): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (36 * d).toInt()
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }

            override fun draw(canvas: Canvas) {
                val b = bounds
                val w = b.width().toFloat()
                val h = b.height().toFloat()
                if (isPlaying) {
                    val barW = w * 0.22f
                    val barH = h * 0.74f
                    val top = (h - barH) / 2f
                    val r = barW * 0.18f
                    val left1 = w * 0.20f
                    val left2 = w * 0.58f
                    canvas.drawRoundRect(RectF(left1, top, left1 + barW, top + barH), r, r, paint)
                    canvas.drawRoundRect(RectF(left2, top, left2 + barW, top + barH), r, r, paint)
                } else {
                    val path = Path().apply {
                        moveTo(w * 0.24f, h * 0.14f)
                        lineTo(w * 0.86f, h * 0.50f)
                        lineTo(w * 0.24f, h * 0.86f)
                        close()
                    }
                    canvas.drawPath(path, paint)
                }
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createCircularSeekArrowIcon(context: Context, isForward: Boolean): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (38 * d).toInt()
        return object : Drawable() {
            private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 2.2f * d
                strokeCap = Paint.Cap.ROUND
            }
            private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 2.2f * d
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 11.2f * d
                typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val pad = w * 0.12f
                val arcRect = RectF(pad, pad + h * 0.04f, w - pad, h - pad + h * 0.04f)

                if (isForward) {
                    canvas.drawArc(arcRect, -65f, 295f, false, ringPaint)
                    val cx = w * 0.56f
                    val cy = pad + h * 0.04f
                    val head = Path().apply {
                        moveTo(cx - w * 0.10f, cy - h * 0.09f)
                        lineTo(cx + w * 0.04f, cy)
                        lineTo(cx - w * 0.10f, cy + h * 0.09f)
                    }
                    canvas.drawPath(head, headPaint)
                } else {
                    canvas.drawArc(arcRect, -115f, -295f, false, ringPaint)
                    val cx = w * 0.44f
                    val cy = pad + h * 0.04f
                    val head = Path().apply {
                        moveTo(cx + w * 0.10f, cy - h * 0.09f)
                        lineTo(cx - w * 0.04f, cy)
                        lineTo(cx + w * 0.10f, cy + h * 0.09f)
                    }
                    canvas.drawPath(head, headPaint)
                }

                val textY = (h * 0.54f) - ((numPaint.descent() + numPaint.ascent()) / 2f)
                canvas.drawText("15", w / 2f, textY, numPaint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) {
                ringPaint.alpha = alpha
                headPaint.alpha = alpha
                numPaint.alpha = alpha
            }
            override fun setColorFilter(colorFilter: ColorFilter?) {
                ringPaint.colorFilter = colorFilter
                headPaint.colorFilter = colorFilter
                numPaint.colorFilter = colorFilter
            }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createFastForwardDoubleArrowIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (18 * d).toInt()
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.FILL
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val p1 = Path().apply {
                    moveTo(w * 0.08f, h * 0.20f)
                    lineTo(w * 0.50f, h * 0.50f)
                    lineTo(w * 0.08f, h * 0.80f)
                    close()
                }
                val p2 = Path().apply {
                    moveTo(w * 0.50f, h * 0.20f)
                    lineTo(w * 0.92f, h * 0.50f)
                    lineTo(w * 0.50f, h * 0.80f)
                    close()
                }
                canvas.drawPath(p1, paint)
                canvas.drawPath(p2, paint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createBrightnessSunIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (20 * d).toInt()
        return object : Drawable() {
            private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.FILL
            }
            private val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 1.6f * d
                strokeCap = Paint.Cap.ROUND
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val cx = w / 2f
                val cy = h / 2f
                val coreR = min(w, h) * 0.22f
                canvas.drawCircle(cx, cy, coreR, fillPaint)

                val innerR = min(w, h) * 0.31f
                val outerR = min(w, h) * 0.44f
                for (i in 0 until 8) {
                    val angle = Math.toRadians((i * 45).toDouble())
                    val x1 = cx + (innerR * cos(angle)).toFloat()
                    val y1 = cy + (innerR * sin(angle)).toFloat()
                    val x2 = cx + (outerR * cos(angle)).toFloat()
                    val y2 = cy + (outerR * sin(angle)).toFloat()
                    canvas.drawLine(x1, y1, x2, y2, rayPaint)
                }
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) {
                fillPaint.alpha = alpha
                rayPaint.alpha = alpha
            }
            override fun setColorFilter(colorFilter: ColorFilter?) {
                fillPaint.colorFilter = colorFilter
                rayPaint.colorFilter = colorFilter
            }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createCheckMarkIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (16 * d).toInt()
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 2.0f * d
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val path = Path().apply {
                    moveTo(w * 0.18f, h * 0.52f)
                    lineTo(w * 0.42f, h * 0.76f)
                    lineTo(w * 0.84f, h * 0.24f)
                }
                canvas.drawPath(path, paint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createSkipNextIcon(context: Context, tintColor: Int): Drawable {
        val sizePx = (18 * context.resources.displayMetrics.density).toInt()
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.FILL
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val path = Path().apply {
                    moveTo(w * 0.15f, h * 0.18f)
                    lineTo(w * 0.65f, h * 0.50f)
                    lineTo(w * 0.15f, h * 0.82f)
                    close()
                }
                canvas.drawPath(path, paint)
                canvas.drawRoundRect(
                    RectF(w * 0.72f, h * 0.18f, w * 0.86f, h * 0.82f),
                    w * 0.04f,
                    w * 0.04f,
                    paint
                )
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createLockIcon(context: Context, tintColor: Int, locked: Boolean): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (20 * d).toInt()
        return object : Drawable() {
            private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 1.8f * d
                strokeCap = Paint.Cap.ROUND
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val bodyRect = RectF(w * 0.22f, h * 0.45f, w * 0.78f, h * 0.86f)
                canvas.drawRoundRect(bodyRect, w * 0.10f, w * 0.10f, strokePaint)
                val shackleRect = RectF(w * 0.32f, h * 0.16f, w * 0.68f, h * 0.55f)
                canvas.drawArc(shackleRect, 180f, if (locked) 180f else 135f, false, strokePaint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) { strokePaint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { strokePaint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createSubtitlesCcIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (20 * d).toInt()
        return object : Drawable() {
            private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 1.6f * d
            }
            private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                textSize = 7.8f * d
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val rect = RectF(w * 0.10f, h * 0.18f, w * 0.90f, h * 0.82f)
                canvas.drawRoundRect(rect, w * 0.14f, w * 0.14f, strokePaint)
                val ty = (h / 2f) - ((textPaint.descent() + textPaint.ascent()) / 2f)
                canvas.drawText("CC", w / 2f, ty, textPaint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) {
                strokePaint.alpha = alpha
                textPaint.alpha = alpha
            }
            override fun setColorFilter(colorFilter: ColorFilter?) {
                strokePaint.colorFilter = colorFilter
                textPaint.colorFilter = colorFilter
            }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createAudioSpeakerIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (20 * d).toInt()
        return object : Drawable() {
            private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.FILL
            }
            private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 1.6f * d
                strokeCap = Paint.Cap.ROUND
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val speaker = Path().apply {
                    moveTo(w * 0.14f, h * 0.38f)
                    lineTo(w * 0.30f, h * 0.38f)
                    lineTo(w * 0.52f, h * 0.20f)
                    lineTo(w * 0.52f, h * 0.80f)
                    lineTo(w * 0.30f, h * 0.62f)
                    lineTo(w * 0.14f, h * 0.62f)
                    close()
                }
                canvas.drawPath(speaker, fillPaint)
                canvas.drawArc(RectF(w * 0.45f, h * 0.30f, w * 0.72f, h * 0.70f), -45f, 90f, false, wavePaint)
                canvas.drawArc(RectF(w * 0.38f, h * 0.16f, w * 0.88f, h * 0.84f), -45f, 90f, false, wavePaint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) {
                fillPaint.alpha = alpha
                wavePaint.alpha = alpha
            }
            override fun setColorFilter(colorFilter: ColorFilter?) {
                fillPaint.colorFilter = colorFilter
                wavePaint.colorFilter = colorFilter
            }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createPipMiniPlayerIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (20 * d).toInt()
        return object : Drawable() {
            private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 1.6f * d
            }
            private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.FILL
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                canvas.drawRoundRect(RectF(w * 0.10f, h * 0.18f, w * 0.90f, h * 0.82f), w * 0.10f, w * 0.10f, outerPaint)
                canvas.drawRoundRect(RectF(w * 0.48f, h * 0.46f, w * 0.82f, h * 0.74f), w * 0.06f, w * 0.06f, innerPaint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) {
                outerPaint.alpha = alpha
                innerPaint.alpha = alpha
            }
            override fun setColorFilter(colorFilter: ColorFilter?) {
                outerPaint.colorFilter = colorFilter
                innerPaint.colorFilter = colorFilter
            }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createAspectRatioIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (20 * d).toInt()
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 1.7f * d
                strokeCap = Paint.Cap.ROUND
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                canvas.drawRoundRect(RectF(w * 0.10f, h * 0.18f, w * 0.90f, h * 0.82f), w * 0.12f, w * 0.12f, paint)
                canvas.drawLine(w * 0.24f, h * 0.34f, w * 0.42f, h * 0.34f, paint)
                canvas.drawLine(w * 0.24f, h * 0.34f, w * 0.24f, h * 0.52f, paint)
                canvas.drawLine(w * 0.76f, h * 0.66f, w * 0.58f, h * 0.66f, paint)
                canvas.drawLine(w * 0.76f, h * 0.66f, w * 0.76f, h * 0.48f, paint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createFullscreenIcon(context: Context, isFullscreen: Boolean): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (20 * d).toInt()
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 1.8f * d
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val p = w * 0.16f
                val l = w * 0.36f
                if (!isFullscreen) {
                    canvas.drawLine(p, p, l, p, paint)
                    canvas.drawLine(p, p, p, l, paint)
                    canvas.drawLine(w - p, p, w - l, p, paint)
                    canvas.drawLine(w - p, p, w - p, l, paint)
                    canvas.drawLine(p, h - p, l, h - p, paint)
                    canvas.drawLine(p, h - p, p, h - l, paint)
                    canvas.drawLine(w - p, h - p, w - l, h - p, paint)
                    canvas.drawLine(w - p, h - p, w - p, h - l, paint)
                } else {
                    canvas.drawLine(p, l, l, l, paint)
                    canvas.drawLine(l, p, l, l, paint)
                    canvas.drawLine(w - p, l, w - l, l, paint)
                    canvas.drawLine(w - l, p, w - l, l, paint)
                    canvas.drawLine(p, h - l, l, h - l, paint)
                    canvas.drawLine(l, h - p, l, h - l, paint)
                    canvas.drawLine(w - p, h - l, w - l, h - l, paint)
                    canvas.drawLine(w - l, h - p, w - l, h - l, paint)
                }
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createSmallServerStackIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (18 * d).toInt()
        return object : Drawable() {
            private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 1.6f * d
            }
            private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.FILL
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                val r = w * 0.12f
                canvas.drawRoundRect(RectF(w * 0.10f, h * 0.15f, w * 0.90f, h * 0.45f), r, r, strokePaint)
                canvas.drawCircle(w * 0.28f, h * 0.30f, w * 0.06f, dotPaint)
                canvas.drawRoundRect(RectF(w * 0.10f, h * 0.55f, w * 0.90f, h * 0.85f), r, r, strokePaint)
                canvas.drawCircle(w * 0.28f, h * 0.70f, w * 0.06f, dotPaint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) {
                strokePaint.alpha = alpha
                dotPaint.alpha = alpha
            }
            override fun setColorFilter(colorFilter: ColorFilter?) {
                strokePaint.colorFilter = colorFilter
                dotPaint.colorFilter = colorFilter
            }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createSmallQualitySparkIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (13 * d).toInt()
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * d
                strokeCap = Paint.Cap.ROUND
            }
            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                canvas.drawLine(w * 0.15f, h * 0.30f, w * 0.85f, h * 0.30f, paint)
                canvas.drawLine(w * 0.15f, h * 0.70f, w * 0.85f, h * 0.70f, paint)
                canvas.drawCircle(w * 0.38f, h * 0.30f, w * 0.12f, paint)
                canvas.drawCircle(w * 0.65f, h * 0.70f, w * 0.12f, paint)
            }
            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }

    fun createSortBarsIcon(context: Context, tintColor: Int): Drawable {
        val d = context.resources.displayMetrics.density
        val sizePx = (20 * d).toInt()
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = tintColor
                style = Paint.Style.STROKE
                strokeWidth = 2.0f * d
                strokeCap = Paint.Cap.ROUND
            }

            override fun draw(canvas: Canvas) {
                val w = bounds.width().toFloat()
                val h = bounds.height().toFloat()
                canvas.drawLine(w * 0.18f, h * 0.30f, w * 0.82f, h * 0.30f, paint)
                canvas.drawLine(w * 0.18f, h * 0.50f, w * 0.62f, h * 0.50f, paint)
                canvas.drawLine(w * 0.18f, h * 0.70f, w * 0.42f, h * 0.70f, paint)
            }

            override fun getIntrinsicWidth(): Int = sizePx
            override fun getIntrinsicHeight(): Int = sizePx
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Java")
            override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        }
    }
}

class EpisodesHorizontalAdapter(
    private val items: List<SeriesEpisode>,
    private var selectedEpNum: Int,
    private val boldFont: Typeface,
    private val onEpisodeClick: (SeriesEpisode) -> Unit
) : RecyclerView.Adapter<EpisodesHorizontalAdapter.VH>() {

    class VH(
        val root: LinearLayout,
        val cardWrap: FrameLayout,
        val ivStill: ImageView,
        val tvEpTitle: TextView
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.MarginLayoutParams((148 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (10 * d).toInt()
            }
        }
        val cardWrap = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (82 * d).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * d
                setColor("#161822".toColorInt())
            }
            clipToOutline = true
        }
        val iv = ImageView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        cardWrap.addView(iv)
        val tv = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 11.5f
            typeface = boldFont
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding((4 * d).toInt(), (5 * d).toInt(), (4 * d).toInt(), 0)
        }
        root.addView(cardWrap)
        root.addView(tv)
        return VH(root, cardWrap, iv, tv)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val ep = items[position]
        val isSel = ep.episodeNumber == selectedEpNum
        val d = holder.itemView.context.resources.displayMetrics.density
        holder.tvEpTitle.text = "E${ep.episodeNumber}: ${ep.name}"
        holder.tvEpTitle.setTextColor(if (isSel) "#FF1E27".toColorInt() else Color.WHITE)
        holder.cardWrap.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 12f * d
            setColor("#161822".toColorInt())
            if (isSel) setStroke((1.5f * d).toInt(), "#E50914".toColorInt())
        }
        if (ep.stillUrl.isNotEmpty()) {
            Glide.with(holder.itemView.context).load(ep.stillUrl).centerCrop().into(holder.ivStill)
        }
        holder.root.setOnClickListener {
            selectedEpNum = ep.episodeNumber
            notifyDataSetChanged()
            onEpisodeClick(ep)
        }
    }
}

class CastHorizontalAdapter(
    private val items: List<CastMember>,
    private val boldFont: Typeface,
    private val regularFont: Typeface,
    private val onActorClick: (CastMember) -> Unit = {}
) : RecyclerView.Adapter<CastHorizontalAdapter.VH>() {

    class VH(
        val root: LinearLayout,
        val avatarContainer: FrameLayout,
        val ivPhoto: ImageView,
        val tvName: TextView,
        val tvRole: TextView
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = ViewGroup.MarginLayoutParams((96 * d).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (12 * d).toInt()
            }
        }

        val avatarFrame = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((78 * d).toInt(), (78 * d).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor("#18FFFFFF".toColorInt())
                setStroke((1.2f * d).toInt(), "#38FFFFFF".toColorInt())
            }
            setPadding((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
        }

        val iv = ImageView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        avatarFrame.addView(iv)

        val tvName = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = boldFont
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(0, (7 * d).toInt(), 0, 0)
        }

        val tvRole = TextView(ctx).apply {
            setTextColor("#CBD5E1".toColorInt())
            textSize = 10.5f
            typeface = regularFont
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(0, (1 * d).toInt(), 0, 0)
        }

        root.addView(avatarFrame)
        root.addView(tvName)
        root.addView(tvRole)
        AnimUtils.attachPressBounce(root)
        return VH(root, avatarFrame, iv, tvName, tvRole)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        val ctx = holder.itemView.context
        val placeholderDrawable = VectorIcons.createPersonAvatarPlaceholder(ctx)
        holder.tvName.text = c.name
        holder.tvRole.text = c.character
        if (c.profileUrl.isNotEmpty()) {
            Glide.with(ctx)
                .load(c.profileUrl)
                .diskCacheStrategy(DiskCacheStrategy.ALL)
                .circleCrop()
                .placeholder(placeholderDrawable)
                .error(placeholderDrawable)
                .into(holder.ivPhoto)
        } else {
            holder.ivPhoto.setImageDrawable(placeholderDrawable)
        }
        holder.root.setOnClickListener { onActorClick(c) }
    }
}

class ActorCreditsGridAdapter(
    private val items: List<VodItem>,
    private val boldFont: Typeface,
    private val regularFont: Typeface,
    private val onVodClick: (VodItem) -> Unit
) : RecyclerView.Adapter<ActorCreditsGridAdapter.VH>() {

    class VH(
        val root: LinearLayout,
        val ivPoster: ImageView,
        val tvTitle: TextView,
        val tvYear: TextView
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins((5 * d).toInt(), (6 * d).toInt(), (5 * d).toInt(), (10 * d).toInt())
            }
        }

        val card = CardView(ctx).apply {
            radius = 10f * d
            cardElevation = 4f * d
            setCardBackgroundColor("#141720".toColorInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (158 * d).toInt()
            )
        }

        val ivPoster = ImageView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        card.addView(ivPoster)

        val tvTitle = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = boldFont
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding((2 * d).toInt(), (6 * d).toInt(), (2 * d).toInt(), 0)
        }

        val tvYear = TextView(ctx).apply {
            setTextColor("#94A3B8".toColorInt())
            textSize = 11f
            typeface = regularFont
            maxLines = 1
            gravity = Gravity.CENTER
            setPadding(0, (1 * d).toInt(), 0, 0)
        }

        root.addView(card)
        root.addView(tvTitle)
        root.addView(tvYear)
        AnimUtils.attachPressBounce(root)
        return VH(root, ivPoster, tvTitle, tvYear)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvTitle.text = item.title
        holder.tvYear.text = item.year.ifEmpty { "2025" }
        val skeletonDrawable = com.primeott.app.presentation.sections.PrimeSkeletonHelper.createCardPlaceholderDrawable(
            holder.itemView.context,
            if (item.isSeries) com.primeott.app.presentation.sections.PrimeSkeletonHelper.MediaSkeletonType.SERIES
            else com.primeott.app.presentation.sections.PrimeSkeletonHelper.MediaSkeletonType.MOVIE
        )
        val img = item.posterUrl.ifEmpty { item.backdropUrl }
        if (img.isNotEmpty()) {
            Glide.with(holder.itemView.context)
                .load(img)
                .placeholder(skeletonDrawable)
                .error(skeletonDrawable)
                .diskCacheStrategy(DiskCacheStrategy.ALL)
                .centerCrop()
                .into(holder.ivPoster)
        } else {
            holder.ivPoster.setImageDrawable(skeletonDrawable)
        }
        holder.root.setOnClickListener { onVodClick(item) }
    }
}