package com.primeott.app.presentation.player

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import com.primeott.app.domain.model.AudioTrackOption
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.domain.model.SubtitleTrack
import com.primeott.app.domain.model.VideoQualityTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class PrimePlayerEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onSourceSwitched: (Int, StreamSource) -> Unit = { _, _ -> },
    private val onRealQualityDetected: (String, List<VideoQualityTrack>) -> Unit = { _, _ -> },
    private val onFirstFrameRendered: () -> Unit = {},
    private val onPlaybackExhausted: () -> Unit = {},
    private val onEmbeddedSubtitlesFound: (List<SubtitleTrack>) -> Unit = {},
    private val onStreamQualityAnalyzed: (maxAvailableHeight: Int, variantCount: Int) -> Unit = { _, _ -> },
    private val onReconnectStateChanged: (attempt: Int, maxAttempts: Int, failed: Boolean) -> Unit = { _, _, _ -> }
) {
    companion object {
        private const val TAG = "PrimePlayerEngine"
        private const val MAX_RETRIES = 3
        private val RETRY_BACKOFF_DELAYS_MS = longArrayOf(1_200L, 2_800L, 5_000L)
        const val INITIAL_STALL_TIMEOUT_MS = 8_500L
        const val STALL_TIMEOUT_MS = 13_500L
        private const val VOD_CACHE_MAX_BYTES = 120L * 1024L * 1024L
        private const val TS_FLAGS =
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS

        private val cookieStore = ConcurrentHashMap<String, ConcurrentHashMap<String, Cookie>>()

        private val sessionCookieJar = object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                val hostMap = cookieStore.getOrPut(url.host) { ConcurrentHashMap() }
                for (c in cookies) {
                    hostMap[c.name] = c
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                return cookieStore[url.host]?.values?.toList() ?: emptyList()
            }
        }

        // محرك OkHttp عالي الأداء مع Dispatcher موسّع و ConnectionPool لإقلاع الفيديو في جزء من الثانية
        val vodOkHttpClient: OkHttpClient = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 16
            })
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(16, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
            .cookieJar(sessionCookieJar)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()

        @Volatile
        private var sharedVodCache: SimpleCache? = null

        fun getOrCreateVodCache(context: Context): SimpleCache? {
            sharedVodCache?.let { return it }
            return synchronized(this) {
                sharedVodCache ?: runCatching {
                    val cacheDir = File(context.applicationContext.cacheDir, "reyzo_vod_media_cache")
                    if (!cacheDir.exists()) cacheDir.mkdirs()
                    SimpleCache(
                        cacheDir,
                        LeastRecentlyUsedCacheEvictor(VOD_CACHE_MAX_BYTES),
                        StandaloneDatabaseProvider(context.applicationContext)
                    )
                }.onFailure {
                    Log.w(TAG, "SimpleCache init skipped: ${it.message}")
                }.getOrNull().also {
                    sharedVodCache = it
                }
            }
        }

        fun sanitizeImageUrl(url: String?): String {
            if (url.isNullOrBlank()) return ""
            return url.trim()
                .replace("https://github.com/", "https://raw.githubusercontent.com/")
                .replace("http://github.com/", "https://raw.githubusercontent.com/")
                .replace("/blob/", "/")
        }
    }

    var player: ExoPlayer? = null
        private set

    private var trackSelector: DefaultTrackSelector? = null
    private var httpFactory: OkHttpDataSource.Factory? = null
    private var attachedPlayerView: PlayerView? = null
    private var sourcesList: List<StreamSource> = emptyList()
    private var currentSourceIndex: Int = 0
    private var currentLink: StreamSource? = null
    private var activeRequestHeaders: Map<String, String> = emptyMap()
    private var retryCount: Int = 0
    private var userLockedQualityHeight: Int? = null
    private var hasRenderedFirstFrameForLink: Boolean = false
    private var hasReportedQualityAnalysisForLink: Boolean = false
    private val failedLinkUrls = LinkedHashSet<String>()
    private var availableQualityTracks: List<VideoQualityTrack> = emptyList()
    private var availableAudioTracks: List<AudioTrackOption> = emptyList()
    private var currentDetectedQualityLabel: String = "FHD"
    private var retryJob: Job? = null
    private var stallJob: Job? = null
    private var hlsSubtitleProbeJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> startStallTimer()
                Player.STATE_READY -> {
                    cancelStallTimer()
                    if (retryCount > 0) {
                        retryCount = 0
                        onReconnectStateChanged(0, MAX_RETRIES, false)
                    }
                    val p = player ?: return
                    val url = currentLink?.url ?: ""
                    if (url.contains("netnaija", ignoreCase = true) && p.duration in 1_000L..90_000L) {
                        Log.w(TAG, "Rejected short NetNaija promo clip (duration=${p.duration}ms) — switching server")
                        handleFailure(skipSameLinkRetry = true)
                        return
                    }
                }
                Player.STATE_ENDED -> {
                    cancelStallTimer()
                    val url = currentLink?.url ?: ""
                    if (isLiveStreamUrl(url)) {
                        handleFailure(skipSameLinkRetry = false)
                    }
                }
                Player.STATE_IDLE -> cancelStallTimer()
            }
        }

        override fun onRenderedFirstFrame() {
            hasRenderedFirstFrameForLink = true
            cancelStallTimer()
            retryCount = 0
            onReconnectStateChanged(0, MAX_RETRIES, false)
            onFirstFrameRendered()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            attachedPlayerView?.keepScreenOn = isPlaying
            if (isPlaying) {
                cancelStallTimer()
                if (retryCount > 0) {
                    retryCount = 0
                    onReconnectStateChanged(0, MAX_RETRIES, false)
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.height > 0) {
                currentDetectedQualityLabel = formatHeightToQualityLabel(videoSize.height)
                onRealQualityDetected(currentDetectedQualityLabel, availableQualityTracks)
                if (!hasReportedQualityAnalysisForLink && availableQualityTracks.isEmpty()) {
                    hasReportedQualityAnalysisForLink = true
                    onStreamQualityAnalyzed(videoSize.height, 1)
                }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val parsedVideo = ArrayList<VideoQualityTrack>()
            val parsedAudio = ArrayList<AudioTrackOption>()
            val groups = tracks.groups
            for (gIdx in 0 until groups.size) {
                val group = groups[gIdx]
                if (group.type == C.TRACK_TYPE_VIDEO) {
                    for (tIdx in 0 until group.length) {
                        if (!group.isTrackSupported(tIdx)) continue
                        val format = group.getTrackFormat(tIdx)
                        val h = format.height
                        val w = format.width
                        val br = format.bitrate
                        if (h > 0) {
                            val mbps = if (br > 0) String.format(Locale.US, " • %.1f Mbps", br / 1_000_000f) else ""
                            val label = "${h}p (${formatHeightBadge(h)})$mbps"
                            if (parsedVideo.none { it.height == h }) {
                                parsedVideo.add(
                                    VideoQualityTrack(
                                        label = label,
                                        width = w,
                                        height = h,
                                        bitrate = br,
                                        groupIndex = gIdx,
                                        trackIndex = tIdx
                                    )
                                )
                            }
                        }
                    }
                } else if (group.type == C.TRACK_TYPE_AUDIO) {
                    for (tIdx in 0 until group.length) {
                        if (!group.isTrackSupported(tIdx)) continue
                        val format = group.getTrackFormat(tIdx)
                        val lang = format.language.orEmpty()
                        val channelsTag = when {
                            format.channelCount >= 6 -> " • 5.1"
                            format.channelCount == 2 -> " • Stereo"
                            else -> ""
                        }
                        val baseName = format.label?.takeIf { it.isNotBlank() }
                            ?: when {
                                lang.startsWith("ar", true) -> "العربية (Arabic)"
                                lang.startsWith("en", true) -> "English"
                                lang.startsWith("fr", true) -> "Français"
                                lang.startsWith("es", true) -> "Español"
                                lang.startsWith("tr", true) -> "Türkçe"
                                lang.startsWith("de", true) -> "Deutsch"
                                lang.startsWith("ko", true) -> "한국어 (Korean)"
                                lang.startsWith("ja", true) -> "日本語 (Japanese)"
                                lang.isNotBlank() -> Locale(lang).displayLanguage
                                else -> "Audio Track ${parsedAudio.size + 1}"
                            }
                        parsedAudio.add(
                            AudioTrackOption(
                                label = "$baseName$channelsTag",
                                language = lang.ifBlank { "und" },
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                isSelected = group.isTrackSelected(tIdx)
                            )
                        )
                    }
                }
            }
            availableQualityTracks = parsedVideo.sortedWith(
                compareByDescending<VideoQualityTrack> { it.height }.thenByDescending { it.bitrate }
            )
            availableAudioTracks = parsedAudio

            val activeHeight = player?.videoSize?.height ?: availableQualityTracks.firstOrNull()?.height ?: 0
            if (activeHeight > 0 && userLockedQualityHeight == null) {
                currentDetectedQualityLabel = formatHeightToQualityLabel(activeHeight)
            }
            onRealQualityDetected(currentDetectedQualityLabel, availableQualityTracks)

            val maxAvailableHeight = availableQualityTracks.firstOrNull()?.height ?: activeHeight
            if (!hasReportedQualityAnalysisForLink && maxAvailableHeight > 0) {
                hasReportedQualityAnalysisForLink = true
                onStreamQualityAnalyzed(maxAvailableHeight, availableQualityTracks.size.coerceAtLeast(1))
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            cancelStallTimer()
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                player?.let { p ->
                    p.seekToDefaultPosition()
                    p.prepare()
                    p.playWhenReady = true
                }
                return
            }
            val httpCode = httpResponseCodeOf(error)
            Log.w(TAG, "PlayerError code=${error.errorCodeName}, httpCode=$httpCode")
            val skipSame = httpCode != null && (httpCode in listOf(401, 403, 404, 410, 451))
            handleFailure(skipSameLinkRetry = skipSame)
        }
    }

    private fun formatHeightToQualityLabel(height: Int): String {
        return when {
            height >= 2160 -> "4K"
            height >= 1080 -> "1080p"
            height >= 720 -> "720p"
            height >= 480 -> "480p"
            height > 0 -> "${height}p"
            else -> "FHD"
        }
    }

    private fun formatHeightBadge(height: Int): String {
        return when {
            height >= 2160 -> "4K UHD"
            height >= 1080 -> "FHD"
            height >= 720 -> "HD"
            else -> "SD"
        }
    }

    fun selectVideoQualityHeight(maxHeight: Int?) {
        userLockedQualityHeight = maxHeight
        val selector = trackSelector ?: return
        val paramsBuilder = selector.buildUponParameters()
        if (maxHeight == null || maxHeight <= 0) {
            paramsBuilder.clearVideoSizeConstraints()
            paramsBuilder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            val liveHeight = player?.videoSize?.height ?: 0
            currentDetectedQualityLabel = if (liveHeight > 0) formatHeightToQualityLabel(liveHeight) else "Auto"
        } else {
            // لا نضع setMinVideoSize لأنه قد يعطّل الفيديو عند اختلاف الأبعاد (مثل 1072 مقابل 1080)
            paramsBuilder.clearVideoSizeConstraints()
            paramsBuilder.setMaxVideoSize(Int.MAX_VALUE, maxHeight)
            val p = player
            if (p != null) {
                val matchingTrack = availableQualityTracks.firstOrNull { it.height == maxHeight }
                if (matchingTrack != null && matchingTrack.groupIndex < p.currentTracks.groups.size) {
                    val mediaTrackGroup = p.currentTracks.groups[matchingTrack.groupIndex].mediaTrackGroup
                    paramsBuilder.setOverrideForType(
                        TrackSelectionOverride(mediaTrackGroup, listOf(matchingTrack.trackIndex))
                    )
                }
            }
            currentDetectedQualityLabel = formatHeightToQualityLabel(maxHeight)
        }
        selector.setParameters(paramsBuilder.build())
        onRealQualityDetected(currentDetectedQualityLabel, availableQualityTracks)
    }

    fun selectAudioTrack(option: AudioTrackOption) {
        val p = player ?: return
        val selector = trackSelector ?: return
        if (option.groupIndex < p.currentTracks.groups.size) {
            val mediaTrackGroup = p.currentTracks.groups[option.groupIndex].mediaTrackGroup
            val params = selector.buildUponParameters()
                .setOverrideForType(TrackSelectionOverride(mediaTrackGroup, listOf(option.trackIndex)))
                .build()
            selector.setParameters(params)
        }
    }

    fun getAvailableQualityTracks(): List<VideoQualityTrack> = availableQualityTracks
    fun getAvailableAudioTracks(): List<AudioTrackOption> = availableAudioTracks
    fun getCurrentDetectedQualityLabel(): String = currentDetectedQualityLabel
    fun getActiveStreamHeaders(): Map<String, String> = activeRequestHeaders

    /**
     * ربط الـ PlayerView بالمشغل الجاهز مسبقاً في الخلفية بدون إعادة التحميل (تشغيل في < 100ms)
     */
    fun attachPlayerViewAndResume(playerView: PlayerView): Boolean {
        val p = player ?: return false
        attachedPlayerView = playerView
        if (playerView.player !== p) {
            playerView.player = p
        }
        if (p.playbackState == Player.STATE_IDLE) {
            p.prepare()
        }
        p.playWhenReady = true
        return p.playbackState == Player.STATE_READY
    }

    fun playSources(
        playerView: PlayerView,
        sources: List<StreamSource>,
        startIndex: Int = 0,
        startPositionMs: Long = 0L,
        autoPlay: Boolean = true
    ) {
        if (sources.isEmpty()) return
        attachedPlayerView = playerView
        sourcesList = sources
        currentSourceIndex = startIndex.coerceIn(0, sources.lastIndex)
        val target = sourcesList[currentSourceIndex]

        if (player != null && currentLink?.url == target.url && player?.playbackState != Player.STATE_IDLE) {
            if (attachedPlayerView?.player !== player) {
                attachedPlayerView?.player = player
            }
            player?.playWhenReady = autoPlay
            return
        }

        retryCount = 0
        userLockedQualityHeight = null
        failedLinkUrls.clear()
        prepareOrSwitchPlayer(target, startPositionMs, autoPlay)
        onSourceSwitched(currentSourceIndex, target)
    }

    fun appendBackupSourcesSilently(extraSources: List<StreamSource>) {
        if (extraSources.isEmpty()) return
        val updated = sourcesList.toMutableList()
        extraSources.forEach { src ->
            if (updated.none { it.url == src.url }) {
                updated.add(src)
            }
        }
        sourcesList = updated
    }

    fun switchSource(index: Int, seekToMs: Long = 0L) {
        if (sourcesList.isEmpty()) return
        val newIdx = index.coerceIn(0, sourcesList.lastIndex)
        val newLink = sourcesList[newIdx]
        currentSourceIndex = newIdx
        currentLink = newLink
        retryCount = 0
        userLockedQualityHeight = null
        trackSelector?.let { sel ->
            sel.setParameters(
                sel.buildUponParameters()
                    .clearVideoSizeConstraints()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .build()
            )
        }
        prepareOrSwitchPlayer(newLink, seekToMs, autoPlay = true)
        onSourceSwitched(currentSourceIndex, newLink)
    }

    fun pauseAndReleaseSocket() {
        retryJob?.cancel()
        hlsSubtitleProbeJob?.cancel()
        cancelStallTimer()
        player?.let { p ->
            p.playWhenReady = false
            p.stop()
        }
    }

    fun pause() {
        cancelStallTimer()
        player?.playWhenReady = false
    }

    fun resume() {
        val p = player
        if (p == null) {
            currentLink?.let { prepareOrSwitchPlayer(it, 0L) }
            return
        }
        if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) {
            p.prepare()
        }
        p.playWhenReady = true
    }

    fun isPlaying(): Boolean = player?.playWhenReady == true && player?.playbackState != Player.STATE_IDLE

    fun isReadyForInstantPlay(): Boolean =
        player != null && player?.playbackState == Player.STATE_READY

    fun getCurrentIndex(): Int = currentSourceIndex

    fun getSources(): List<StreamSource> = sourcesList

    fun getActiveStreamSource(): StreamSource? = currentLink

    /**
     * ترقية صامتة وسلسة من سيرفر SD إلى سيرفر FHD/1080p في نفس اللحظة الزمنية بدون شعور المستخدم
     */
    fun seamlesslyUpgradeSource(upgradedSource: StreamSource) {
        val p = player
        val resumePos = p?.currentPosition?.takeIf { it > 1500L } ?: 0L
        val keepPlaying = p?.playWhenReady ?: true
        val newList = ArrayList<StreamSource>().apply {
            add(upgradedSource)
            sourcesList.filter { it.url != upgradedSource.url }.forEach { add(it) }
        }
        sourcesList = newList
        currentSourceIndex = 0
        retryCount = 0
        userLockedQualityHeight = null
        prepareOrSwitchPlayer(upgradedSource, resumePos, keepPlaying)
        onSourceSwitched(0, upgradedSource)
    }

    private fun prepareOrSwitchPlayer(
        link: StreamSource,
        seekToMs: Long,
        autoPlay: Boolean = true
    ) {
        retryJob?.cancel()
        hlsSubtitleProbeJob?.cancel()
        cancelStallTimer()
        hasRenderedFirstFrameForLink = false
        hasReportedQualityAnalysisForLink = false

        val appCtx = context.applicationContext
        val rawUrl = link.url.trim()
        val cleanUrl = rawUrl.substringBefore("|Referer=").trim()
        val inlineRef = if (rawUrl.contains("|Referer=")) rawUrl.substringAfter("|Referer=").trim() else ""
        val effectiveReferer = when {
            inlineRef.startsWith("http", ignoreCase = true) -> inlineRef
            link.referer.startsWith("http", ignoreCase = true) -> link.referer.trim()
            else -> ""
        }

        val sanitizedLink = link.copy(url = cleanUrl, referer = effectiveReferer)
        currentLink = sanitizedLink

        val isVixSrc = cleanUrl.contains("vixsrc.to", ignoreCase = true)
        val ua = when {
            sanitizedLink.userAgent.isNotBlank() -> sanitizedLink.userAgent
            isVixSrc -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
            effectiveReferer.isNotBlank() -> "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
            else -> "AndroidXMedia3/1.4.1"
        }

        val defaultHeaders = HashMap<String, String>()
        if (effectiveReferer.isNotBlank()) {
            defaultHeaders["Referer"] = effectiveReferer
            val orig = if (sanitizedLink.origin.startsWith("http", ignoreCase = true)) {
                sanitizedLink.origin.trim()
            } else {
                runCatching {
                    val uri = Uri.parse(effectiveReferer)
                    if (!uri.scheme.isNullOrEmpty() && !uri.host.isNullOrEmpty()) {
                        "${uri.scheme}://${uri.host}"
                    } else ""
                }.getOrDefault("")
            }
            if (orig.isNotBlank()) {
                defaultHeaders["Origin"] = orig
            }
        }

        val mergedCookies = buildList {
            runCatching { CookieManager.getInstance().getCookie(cleanUrl) }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { add(it) }
            if (effectiveReferer.isNotBlank()) {
                runCatching { CookieManager.getInstance().getCookie(effectiveReferer) }
                    .getOrNull()?.takeIf { it.isNotBlank() && !contains(it) }?.let { add(it) }
            }
        }.joinToString("; ")
        if (mergedCookies.isNotBlank()) {
            defaultHeaders["Cookie"] = mergedCookies
        }

        activeRequestHeaders = defaultHeaders + ("User-Agent" to ua)

        val okHttpDataSourceFactory = OkHttpDataSource.Factory(vodOkHttpClient)
            .setUserAgent(ua)
            .setDefaultRequestProperties(defaultHeaders)
        httpFactory = okHttpDataSourceFactory

        val baseDataSourceFactory: DataSource.Factory = DefaultDataSource.Factory(appCtx, okHttpDataSourceFactory)
        val effectiveDataSourceFactory: DataSource.Factory =
            if (!isLiveStreamUrl(cleanUrl)) {
                val cache = getOrCreateVodCache(appCtx)
                if (cache != null) {
                    CacheDataSource.Factory()
                        .setCache(cache)
                        .setUpstreamDataSourceFactory(baseDataSourceFactory)
                        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                } else {
                    baseDataSourceFactory
                }
            } else {
                baseDataSourceFactory
            }

        val mediaSource = createMediaSourceForUrl(effectiveDataSourceFactory, cleanUrl)

        val existingExo = player
        if (existingExo == null) {
            val newExo = createExoPlayerInstance(appCtx, effectiveDataSourceFactory)
            player = newExo
            attachedPlayerView?.player = newExo
            val startPos = if (seekToMs > 0L && !isLiveStreamUrl(cleanUrl)) seekToMs else C.TIME_UNSET
            newExo.setMediaSource(mediaSource, startPos)
            newExo.prepare()
            newExo.playWhenReady = autoPlay
        } else {
            if (attachedPlayerView?.player !== existingExo) {
                attachedPlayerView?.player = existingExo
            }
            val startPos = if (seekToMs > 0L && !isLiveStreamUrl(cleanUrl)) seekToMs else C.TIME_UNSET
            existingExo.setMediaSource(mediaSource, startPos)
            existingExo.prepare()
            existingExo.playWhenReady = autoPlay
        }

        // استخراج ترجمات HLS المدمجة (#EXT-X-MEDIA:TYPE=SUBTITLES) في الخلفية بدون التأثير على المشغل
        if (isHlsUrl(cleanUrl) && !isLiveStreamUrl(cleanUrl)) {
            val headersCopy = activeRequestHeaders
            hlsSubtitleProbeJob = scope.launch(Dispatchers.IO) {
                val embeddedSubs = SubtitleEngine.extractHlsSubtitlesFromMasterPlaylist(cleanUrl, headersCopy)
                if (embeddedSubs.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        onEmbeddedSubtitlesFound(embeddedSubs)
                    }
                }
            }
        }
    }

    private fun readPreferredMaxVideoHeight(ctx: Context): Int? {
        return runCatching {
            val prefs = ctx.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
            val user = prefs.getString("current_user", null) ?: return null
            val rawJson = prefs.getString("accounts_db_json", null) ?: return null
            val db = org.json.JSONObject(rawJson)
            val acc = db.optJSONObject(user) ?: return null
            when (acc.optInt("prefQualityIdx", 0)) {
                1 -> 1080
                2 -> 720
                3 -> 480
                else -> null
            }
        }.getOrNull()
    }

    private fun createExoPlayerInstance(appCtx: Context, dataSourceFactory: DataSource.Factory): ExoPlayer {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val renderersFactory = DefaultRenderersFactory(appCtx)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        // تقدير سرعة مبدئي 6.5 Mbps حتى يبدأ الفيديو فوراً بجودة 1080p/720p HD من الإطار الأول بدلاً من البدء بـ SD!
        val bandwidthMeter = DefaultBandwidthMeter.Builder(appCtx)
            .setInitialBitrateEstimate(6_500_000L)
            .build()

        val adaptiveFactory = AdaptiveTrackSelection.Factory(
            2_500,   // minDurationForQualityIncreaseMs: ترقية سريعة جداً للجودة العالية
            12_000,  // maxDurationForQualityDecreaseMs
            15_000,  // minDurationToRetainAfterDiscardMs
            AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION
        )
        val selector = DefaultTrackSelector(appCtx, adaptiveFactory)
        // تعطيل TRACK_TYPE_TEXT المدمج في ExoPlayer لمنع توقف البث بسبب 404 VTT، مع استخراج الترجمات المدمجة عبر SubtitleEngine
        val paramsBuilder = selector.buildUponParameters()
            .setAllowVideoMixedMimeTypeAdaptiveness(true)
            .setAllowAudioMixedMimeTypeAdaptiveness(true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setTunnelingEnabled(false)

        readPreferredMaxVideoHeight(appCtx)?.let { maxH ->
            paramsBuilder.setMaxVideoSize(Int.MAX_VALUE, maxH)
        }

        selector.setParameters(paramsBuilder.build())
        trackSelector = selector

        return ExoPlayer.Builder(appCtx, renderersFactory)
            .setTrackSelector(selector)
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(buildLoadControl(appCtx))
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            .build()
            .also { it.addListener(playerListener) }
    }

    private fun createMediaSourceForUrl(
        dataSourceFactory: DataSource.Factory,
        url: String
    ): MediaSource {
        val mimeType: String? = when {
            isHlsUrl(url) -> MimeTypes.APPLICATION_M3U8
            url.contains(".mpd", ignoreCase = true) -> MimeTypes.APPLICATION_MPD
            else -> null
        }

        val itemBuilder = MediaItem.Builder().setUri(url)
        if (mimeType != null) {
            itemBuilder.setMimeType(mimeType)
        }
        val mediaItem = itemBuilder.build()
        val errorPolicy = DefaultLoadErrorHandlingPolicy(3)

        return when {
            isHlsUrl(url) -> {
                val hlsExtractor = DefaultHlsExtractorFactory(TS_FLAGS, true)
                HlsMediaSource.Factory(dataSourceFactory)
                    .setExtractorFactory(hlsExtractor)
                    .setAllowChunklessPreparation(true)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(mediaItem)
            }
            url.contains(".mpd", ignoreCase = true) -> {
                DashMediaSource.Factory(dataSourceFactory)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(mediaItem)
            }
            else -> {
                val extractors = DefaultExtractorsFactory()
                    .setTsExtractorFlags(TS_FLAGS)
                    .setConstantBitrateSeekingEnabled(true)
                    .setConstantBitrateSeekingAlwaysEnabled(true)
                DefaultMediaSourceFactory(dataSourceFactory, extractors)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(mediaItem)
            }
        }
    }

    /**
     * إعدادات Buffer احترافية مثل Netflix/Stremio:
     * - إقلاع فوري في 0.25 ثانية (250ms) فور وصول أول قطعة فيديو
     * - تخزين خلفي 20 ثانية للرجوع للخلف فوراً بدون تحميل
     * - تخزين أمامي ذكي (35-65 ثانية) حسب ذاكرة الجهاز لمنع التقطيع
     */
    private fun buildLoadControl(ctx: Context): DefaultLoadControl {
        val maxBufferMs = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val totalMb = memInfo.totalMem / (1024 * 1024)
            when {
                totalMb < 2048L -> 35_000
                totalMb < 3584L -> 50_000
                else -> 65_000
            }
        }.getOrDefault(50_000)

        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                15_000,        // minBufferMs
                maxBufferMs,   // maxBufferMs
                250,           // bufferForPlaybackMs (إقلاع في ربع ثانية!)
                1_200          // bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .setTargetBufferBytes(C.LENGTH_UNSET)
            .setBackBuffer(20_000, true)
            .build()
    }

    private fun isHlsUrl(url: String): Boolean {
        return url.contains(".m3u8", ignoreCase = true) ||
                url.contains("/playlist/", ignoreCase = true) ||
                url.contains("/playlist", ignoreCase = true) ||
                url.contains("master.txt", ignoreCase = true) ||
                url.contains("index.txt", ignoreCase = true) ||
                url.contains("/hls/", ignoreCase = true) ||
                url.contains("m3u8", ignoreCase = true)
    }

    private fun isLiveStreamUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return lower.contains("/live/") || lower.endsWith(".ts")
    }

    fun retryCurrentSource() {
        val link = currentLink ?: sourcesList.getOrNull(currentSourceIndex) ?: return
        retryJob?.cancel()
        cancelStallTimer()
        failedLinkUrls.remove(link.url)
        retryCount = 0
        onReconnectStateChanged(0, MAX_RETRIES, false)
        val savedPos = (player?.currentPosition ?: 0L).coerceAtLeast(0L)
        prepareOrSwitchPlayer(link, if (isLiveStreamUrl(link.url)) 0L else savedPos)
    }

    private fun handleFailure(skipSameLinkRetry: Boolean) {
        val link = currentLink ?: return

        if (!skipSameLinkRetry && retryCount < MAX_RETRIES) {
            retryCount++
            val attemptNow = retryCount
            val backoffMs = RETRY_BACKOFF_DELAYS_MS[(attemptNow - 1).coerceIn(0, RETRY_BACKOFF_DELAYS_MS.lastIndex)]
            onReconnectStateChanged(attemptNow, MAX_RETRIES, false)
            val savedPos = (player?.currentPosition ?: 0L).coerceAtLeast(0L)
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(backoffMs)
                prepareOrSwitchPlayer(link, if (isLiveStreamUrl(link.url)) 0L else savedPos)
            }
            return
        }

        failedLinkUrls.add(link.url)
        val nextIndex = sourcesList.indexOfFirst { !failedLinkUrls.contains(it.url) }
        if (nextIndex != -1) {
            retryCount = 0
            onReconnectStateChanged(0, MAX_RETRIES, false)
            val savedPos = (player?.currentPosition ?: 0L).coerceAtLeast(0L)
            switchSource(nextIndex, if (isLiveStreamUrl(link.url)) 0L else savedPos)
        } else {
            onReconnectStateChanged(MAX_RETRIES, MAX_RETRIES, true)
            onPlaybackExhausted()
        }
    }

    private fun startStallTimer() {
        cancelStallTimer()
        val initialBufferedPos = player?.bufferedPosition ?: 0L
        val timeoutMs = if (hasRenderedFirstFrameForLink) STALL_TIMEOUT_MS else INITIAL_STALL_TIMEOUT_MS
        stallJob = scope.launch {
            delay(timeoutMs)
            val p = player ?: return@launch
            val stillStuck = p.playbackState == Player.STATE_BUFFERING &&
                    !p.isPlaying &&
                    p.totalBufferedDuration < 1200L &&
                    (p.bufferedPosition - initialBufferedPos) < 1500L
            if (stillStuck) {
                p.stop()
                handleFailure(skipSameLinkRetry = true)
            }
        }
    }

    private fun cancelStallTimer() {
        stallJob?.cancel()
        stallJob = null
    }

    private fun httpResponseCodeOf(error: Throwable?): Int? {
        var cur = error
        while (cur != null) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                return cur.responseCode
            }
            cur = cur.cause
        }
        return null
    }

    fun release() {
        retryJob?.cancel()
        hlsSubtitleProbeJob?.cancel()
        cancelStallTimer()
        attachedPlayerView?.player = null
        player?.let {
            it.removeListener(playerListener)
            it.stop()
            it.release()
        }
        player = null
        attachedPlayerView = null
    }
}