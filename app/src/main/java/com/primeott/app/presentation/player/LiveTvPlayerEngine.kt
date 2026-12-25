package com.primeott.app.presentation.player

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.util.Log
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
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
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
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.ui.PlayerView
import com.primeott.app.domain.model.AudioTrackOption
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.domain.model.VideoQualityTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * LiveTvPlayerEngine — محرك بث مباشر مخصّص ومستقل 100% ومضاد للتجمّد والبلوكاج:
 * - مقابس TCP نظيفة HTTP/1.1 بدون إعادة استخدام مقابس .ts ميتة (صفر تعليق عند تبديل القنوات)
 * - عزل كامل بإشارة تسلسل (playSeq) لتقليب القنوات السريع دون تداخل
 * - إزالة FLAG_ALLOW_NON_IDR_KEYFRAMES وتفعيل MODE_SINGLE_PMT و DecoderFallback لمنع تجمّد الصورة
 * - Buffer متوازن لبث IPTV الحقيقي (.ts / .m3u8 / .mpd) + مراقب تجمّد تلقائي (Freeze Watchdog)
 * - إعادة إنشاء نظيفة لـ ExoPlayer عند تعطل MediaCodec + تبديل تلقائي للسيرفر الاحتياطي
 */
@OptIn(UnstableApi::class)
class LiveTvPlayerEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onSourceSwitched: (Int, StreamSource) -> Unit = { _, _ -> },
    private val onTracksUpdated: (String, List<VideoQualityTrack>, List<AudioTrackOption>) -> Unit = { _, _, _ -> },
    private val onBufferingChanged: (Boolean) -> Unit = {},
    private val onFirstFrameRendered: () -> Unit = {},
    private val onPlaybackExhausted: () -> Unit = {},
    private val onReconnectStateChanged: (attempt: Int, maxAttempts: Int, failed: Boolean) -> Unit = { _, _, _ -> }
) {
    companion object {
        private const val TAG = "LiveTvPlayerEngine"
        private const val MAX_RETRIES = 3
        private val RETRY_BACKOFF_DELAYS_MS = longArrayOf(1_000L, 2_200L, 4_000L)
        private const val INITIAL_STALL_TIMEOUT_MS = 10_000L
        private const val REBUFFER_STALL_TIMEOUT_MS = 12_000L
        private const val FREEZE_WATCHDOG_INTERVAL_MS = 3_000L
        private const val FREEZE_STUCK_LIMIT_MS = 8_500L

        // فقط FLAG_DETECT_ACCESS_UNITS بدون FLAG_ALLOW_NON_IDR_KEYFRAMES الذي يسبب تجمّد MediaCodec
        private const val TS_FLAGS = DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS

        // HTTP/1.1 + ConnectionPool(0) يضمن إغلاق مقابس .ts فور تبديل القناة بدون أي بلوكاج أو تعليق!
        private val liveOkHttpClient: OkHttpClient = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .dispatcher(Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 12
            })
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    var player: ExoPlayer? = null
        private set

    private var trackSelector: DefaultTrackSelector? = null
    private var attachedPlayerView: PlayerView? = null
    private var sourcesList: List<StreamSource> = emptyList()
    private var currentSourceIndex: Int = 0
    private var currentLink: StreamSource? = null
    private var activePlayingUrl: String = ""
    private var selectedQualityKey: String = "AUTO"
    private var retryCount: Int = 0
    private var hasRenderedFirstFrameForLink: Boolean = false
    private val failedLinkUrls = LinkedHashSet<String>()
    private val playSeq = AtomicLong(0L)

    private var detectedHlsQualities: List<VideoQualityTrack> = emptyList()
    private var detectedAudioTracks: List<AudioTrackOption> = emptyList()
    private var currentQualityBadge: String = "HD"
    private var currentVideoBitrateBps: Int = 0

    private var retryJob: Job? = null
    private var stallJob: Job? = null
    private var watchdogJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val seq = playSeq.get()
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    onBufferingChanged(true)
                    startStallTimer(seq)
                }
                Player.STATE_READY -> {
                    cancelStallTimer()
                    retryCount = 0
                    onBufferingChanged(false)
                    onReconnectStateChanged(0, MAX_RETRIES, false)
                    startFreezeWatchdog(seq)
                }
                Player.STATE_ENDED -> {
                    cancelStallTimer()
                    cancelFreezeWatchdog()
                    handleFailure(skipSameLinkRetry = false, forceRecreatePlayer = false, expectedSeq = seq)
                }
                Player.STATE_IDLE -> {
                    cancelStallTimer()
                    cancelFreezeWatchdog()
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            attachedPlayerView?.keepScreenOn = isPlaying
            if (!isPlaying) {
                cancelFreezeWatchdog()
            } else {
                startFreezeWatchdog(playSeq.get())
            }
        }

        override fun onRenderedFirstFrame() {
            hasRenderedFirstFrameForLink = true
            cancelStallTimer()
            retryCount = 0
            onBufferingChanged(false)
            onReconnectStateChanged(0, MAX_RETRIES, false)
            onFirstFrameRendered()
            startFreezeWatchdog(playSeq.get())
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.height > 0) {
                currentQualityBadge = when {
                    videoSize.height >= 2160 -> "4K"
                    videoSize.height >= 1080 -> "FHD"
                    videoSize.height >= 720 -> "HD"
                    else -> "SD"
                }
                onTracksUpdated(currentQualityBadge, detectedHlsQualities, detectedAudioTracks)
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val videoList = ArrayList<VideoQualityTrack>()
            val audioList = ArrayList<AudioTrackOption>()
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
                        if (group.isTrackSelected(tIdx) && br > 0) {
                            currentVideoBitrateBps = br
                        }
                        if (h > 0) {
                            val mbpsText = if (br > 0) {
                                String.format(Locale.US, " (%.1f Mb/s)", br / 1_000_000f)
                            } else ""
                            val label = "${h}p$mbpsText"
                            if (videoList.none { it.label == label }) {
                                videoList.add(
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
                        val lang = format.language ?: "und"
                        val rawLabel = format.label?.takeIf { it.isNotBlank() } ?: when {
                            lang.startsWith("ar", true) -> "العربية (معلق ${audioList.size + 1})"
                            lang.startsWith("en", true) -> "English Audio"
                            lang.startsWith("fr", true) -> "Français Audio"
                            lang.startsWith("es", true) -> "Español Audio"
                            else -> "Audio Track ${audioList.size + 1}"
                        }
                        audioList.add(
                            AudioTrackOption(
                                label = rawLabel,
                                language = lang,
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                isSelected = group.isTrackSelected(tIdx)
                            )
                        )
                    }
                }
            }

            detectedHlsQualities = videoList.sortedWith(
                compareByDescending<VideoQualityTrack> { it.height }.thenByDescending { it.bitrate }
            )
            detectedAudioTracks = audioList
            onTracksUpdated(currentQualityBadge, detectedHlsQualities, detectedAudioTracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            val seq = playSeq.get()
            cancelStallTimer()
            cancelFreezeWatchdog()

            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                currentLink?.let { link ->
                    initOrSwitchLink(link, activePlayingUrl.ifBlank { link.url }, forceRecreatePlayer = false)
                }
                return
            }

            val isDecoderIssue = error.errorCode in setOf(
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED,
                PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
                PlaybackException.ERROR_CODE_TIMEOUT
            )

            val httpCode = httpResponseCodeOf(error)
            Log.w(TAG, "LiveError code=${error.errorCodeName}, http=$httpCode, decoderIssue=$isDecoderIssue")
            val skipSame = httpCode != null && httpCode in listOf(401, 403, 404, 410, 429, 500, 502, 503, 504)
            handleFailure(
                skipSameLinkRetry = skipSame,
                forceRecreatePlayer = isDecoderIssue,
                expectedSeq = seq
            )
        }
    }

    fun playSources(
        playerView: PlayerView,
        sources: List<StreamSource>,
        startIndex: Int = 0
    ) {
        if (sources.isEmpty()) return
        attachedPlayerView = playerView
        sourcesList = sources
        currentSourceIndex = startIndex.coerceIn(0, sources.lastIndex)
        val target = sourcesList[currentSourceIndex]

        retryCount = 0
        selectedQualityKey = "AUTO"
        failedLinkUrls.clear()
        clearVideoTrackOverrides()
        onReconnectStateChanged(0, MAX_RETRIES, false)
        initOrSwitchLink(target, target.url, forceRecreatePlayer = false)
        onSourceSwitched(currentSourceIndex, target)
    }

    fun switchSource(index: Int) {
        if (sourcesList.isEmpty()) return
        val newIdx = index.coerceIn(0, sourcesList.lastIndex)
        val newLink = sourcesList[newIdx]
        currentSourceIndex = newIdx
        currentLink = newLink
        retryCount = 0
        selectedQualityKey = "AUTO"
        clearVideoTrackOverrides()
        onReconnectStateChanged(0, MAX_RETRIES, false)
        initOrSwitchLink(newLink, newLink.url, forceRecreatePlayer = false)
        onSourceSwitched(currentSourceIndex, newLink)
    }

    fun retryCurrentSource() {
        val srv = currentLink ?: sourcesList.getOrNull(currentSourceIndex) ?: return
        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()
        failedLinkUrls.clear()
        retryCount = 0
        onReconnectStateChanged(0, MAX_RETRIES, false)
        onBufferingChanged(true)
        // إعادة إنشاء نظيفة عند الضغط اليدوي على إعادة المحاولة لضمان فك أي تجمّد في MediaCodec
        initOrSwitchLink(srv, activePlayingUrl.ifBlank { srv.url }, forceRecreatePlayer = true)
    }

    fun jumpToLiveEdge() {
        val srv = currentLink ?: return
        val p = player
        if (p == null || p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED || !p.isCurrentMediaItemSeekable) {
            initOrSwitchLink(srv, activePlayingUrl.ifBlank { srv.url }, forceRecreatePlayer = false)
        } else {
            p.seekToDefaultPosition()
            p.playWhenReady = true
        }
    }

    fun selectQualityForCurrentServer(
        qualityKey: String,
        customQualityUrl: String? = null,
        hlsTrack: VideoQualityTrack? = null
    ) {
        val srv = currentLink ?: return
        selectedQualityKey = qualityKey

        when {
            qualityKey == "AUTO" -> {
                clearVideoTrackOverrides()
                if (activePlayingUrl != srv.url) {
                    initOrSwitchLink(srv, srv.url, forceRecreatePlayer = false)
                }
            }
            !customQualityUrl.isNullOrEmpty() -> {
                clearVideoTrackOverrides()
                if (activePlayingUrl != customQualityUrl) {
                    initOrSwitchLink(srv, customQualityUrl, forceRecreatePlayer = false)
                }
            }
            hlsTrack != null -> {
                val p = player ?: return
                val selector = trackSelector ?: return
                if (hlsTrack.groupIndex < p.currentTracks.groups.size) {
                    val mediaTrackGroup = p.currentTracks.groups[hlsTrack.groupIndex].mediaTrackGroup
                    val params = selector.buildUponParameters()
                        .setOverrideForType(TrackSelectionOverride(mediaTrackGroup, listOf(hlsTrack.trackIndex)))
                        .build()
                    selector.setParameters(params)
                }
            }
        }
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

    private fun clearVideoTrackOverrides() {
        val selector = trackSelector ?: return
        val params = selector.buildUponParameters()
            .clearVideoSizeConstraints()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .build()
        selector.setParameters(params)
    }

    fun getSelectedQualityKey(): String = selectedQualityKey
    fun getDetectedHlsQualities(): List<VideoQualityTrack> = detectedHlsQualities
    fun getDetectedAudioTracks(): List<AudioTrackOption> = detectedAudioTracks
    fun getCurrentQualityBadge(): String = currentQualityBadge
    fun getCurrentBitrateMbpsText(): String {
        return if (currentVideoBitrateBps > 0) {
            String.format(Locale.US, "%.1f Mb/s", currentVideoBitrateBps / 1_000_000f)
        } else ""
    }

    private fun destroyPlayerInstanceOnly() {
        attachedPlayerView?.player = null
        player?.let { p ->
            runCatching {
                p.removeListener(playerListener)
                p.stop()
                p.clearMediaItems()
                p.release()
            }
        }
        player = null
        trackSelector = null
    }

    private fun initOrSwitchLink(
        link: StreamSource,
        targetPlayUrl: String,
        forceRecreatePlayer: Boolean
    ) {
        val seq = playSeq.incrementAndGet()
        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()

        currentLink = link
        activePlayingUrl = targetPlayUrl.trim()
        hasRenderedFirstFrameForLink = false
        currentVideoBitrateBps = 0
        detectedHlsQualities = emptyList()
        detectedAudioTracks = emptyList()
        onBufferingChanged(true)

        val appCtx = context.applicationContext
        val headers = HashMap<String, String>()
        headers["Connection"] = "close"
        headers["Accept"] = "*/*"
        if (link.referer.isNotEmpty()) {
            headers["Referer"] = link.referer
            val orig = link.origin.ifEmpty {
                runCatching {
                    val u = Uri.parse(link.referer)
                    if (!u.scheme.isNullOrEmpty() && !u.host.isNullOrEmpty()) "${u.scheme}://${u.host}" else ""
                }.getOrDefault("")
            }
            if (orig.isNotEmpty()) headers["Origin"] = orig
        }

        val ua = link.userAgent.ifEmpty { "IPTVSmartersPlayer" }
        val okFactory = OkHttpDataSource.Factory(liveOkHttpClient)
            .setUserAgent(ua)
            .setDefaultRequestProperties(headers)

        val dataSourceFactory = DefaultDataSource.Factory(appCtx, okFactory)
        val mediaSource = createLiveMediaSource(dataSourceFactory, activePlayingUrl)

        if (forceRecreatePlayer) {
            destroyPlayerInstanceOnly()
        }

        val existingPlayer = player
        if (existingPlayer == null) {
            val renderersFactory = DefaultRenderersFactory(appCtx)
                .setEnableDecoderFallback(true)
                .setAllowedVideoJoiningTimeMs(5_000L)

            val bandwidthMeter = DefaultBandwidthMeter.Builder(appCtx)
                .setInitialBitrateEstimate(4_500_000L)
                .build()

            val adaptiveFactory = AdaptiveTrackSelection.Factory(
                4_000,
                12_000,
                15_000,
                AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION
            )
            val selector = DefaultTrackSelector(appCtx, adaptiveFactory)
            val params = selector.buildUponParameters()
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .setExceedRendererCapabilitiesIfNecessary(true)
                .build()
            selector.setParameters(params)
            trackSelector = selector

            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()

            // سرعة طبيعية بدون شد أو تسريع عنيف لساعة البث يسبب تقطيع الصوت أو تجمّد الصورة
            val liveSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
                .setFallbackMaxPlaybackSpeed(1.01f)
                .setFallbackMinPlaybackSpeed(0.99f)
                .setMaxLiveOffsetErrorMsForUnitSpeed(4_000L)
                .build()

            val newExo = ExoPlayer.Builder(appCtx, renderersFactory)
                .setTrackSelector(selector)
                .setBandwidthMeter(bandwidthMeter)
                .setLoadControl(buildLoadControl(appCtx))
                .setLivePlaybackSpeedControl(liveSpeedControl)
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                .build()

            newExo.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            newExo.addListener(playerListener)
            player = newExo
            attachedPlayerView?.player = newExo

            newExo.setMediaSource(mediaSource, true)
            newExo.prepare()
            newExo.playWhenReady = true
        } else {
            if (attachedPlayerView?.player !== existingPlayer) {
                attachedPlayerView?.player = existingPlayer
            }
            // إيقاف وتفريغ نظيف قبل فتح القناة التالية لمنع أي تجمّد أو اختلاط مقابس
            existingPlayer.stop()
            existingPlayer.clearMediaItems()
            existingPlayer.setMediaSource(mediaSource, true)
            existingPlayer.prepare()
            existingPlayer.playWhenReady = true
        }

        startStallTimer(seq)
    }

    private fun createLiveMediaSource(
        dataSourceFactory: DefaultDataSource.Factory,
        url: String
    ): MediaSource {
        val lower = url.lowercase(Locale.ROOT)
        val isHls = lower.contains(".m3u8") || lower.contains("/playlist/") || lower.contains("/hls/")
        val isDash = lower.contains(".mpd")

        val mediaItemBuilder = MediaItem.Builder().setUri(url)
        when {
            isHls -> mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            isDash -> mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
        }
        val mediaItem = mediaItemBuilder.build()
        val errorPolicy = DefaultLoadErrorHandlingPolicy(2)

        return when {
            isHls -> {
                val hlsExtractor = DefaultHlsExtractorFactory(TS_FLAGS, true)
                HlsMediaSource.Factory(dataSourceFactory)
                    .setExtractorFactory(hlsExtractor)
                    .setAllowChunklessPreparation(false)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(mediaItem)
            }
            isDash -> {
                DashMediaSource.Factory(dataSourceFactory)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(mediaItem)
            }
            else -> {
                // بث IPTV مباشر .ts (Xtream / MPEG-TS): بحث سريع ودقيق عن PMT وإطار IDR حقيقي
                val extractors = DefaultExtractorsFactory()
                    .setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT)
                    .setTsExtractorFlags(TS_FLAGS)
                    .setTsExtractorTimestampSearchBytes(600 * 188)
                    .setConstantBitrateSeekingEnabled(false)
                DefaultMediaSourceFactory(dataSourceFactory, extractors)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(mediaItem)
            }
        }
    }

    /**
     * إعدادات Buffer مستقرة لبث IPTV المباشر (.ts / .m3u8):
     * تمنع المجاعة المتكررة (Starvation Freeze) مع الحفاظ على سرعة فتح القنوات.
     */
    private fun buildLoadControl(ctx: Context): DefaultLoadControl {
        val (maxBufferMs, targetBytes) = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val totalMb = memInfo.totalMem / (1024 * 1024)
            when {
                totalMb < 2048L -> Pair(20_000, 16 * 1024 * 1024)
                totalMb < 3584L -> Pair(30_000, 24 * 1024 * 1024)
                else -> Pair(36_000, 32 * 1024 * 1024)
            }
        }.getOrDefault(Pair(30_000, 24 * 1024 * 1024))

        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                10_000,        // minBufferMs
                maxBufferMs,   // maxBufferMs
                1_400,         // bufferForPlaybackMs (ثابت ومضاد لتجمّد .ts)
                3_000          // bufferForPlaybackAfterRebufferMs (استقرار بعد أي ضعف شبكة)
            )
            .setPrioritizeTimeOverSizeThresholds(false)
            .setTargetBufferBytes(targetBytes)
            .build()
    }

    private fun handleFailure(
        skipSameLinkRetry: Boolean,
        forceRecreatePlayer: Boolean,
        expectedSeq: Long
    ) {
        if (playSeq.get() != expectedSeq) return
        val link = currentLink ?: return

        // إذا توفّر أكثر من سيرفر للقناة، نجرب محاولتين سريعتين ثم ننتقل فوراً للسيرفر الاحتياطي
        val maxRetriesForThisSource = if (sourcesList.size > 1) 2 else MAX_RETRIES

        if (!skipSameLinkRetry && retryCount < maxRetriesForThisSource) {
            retryCount++
            val attemptNow = retryCount
            val backoffMs = RETRY_BACKOFF_DELAYS_MS[(attemptNow - 1).coerceIn(0, RETRY_BACKOFF_DELAYS_MS.lastIndex)]
            onReconnectStateChanged(attemptNow, maxRetriesForThisSource, false)
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(backoffMs)
                if (playSeq.get() != expectedSeq) return@launch
                initOrSwitchLink(
                    link = link,
                    targetPlayUrl = activePlayingUrl.ifBlank { link.url },
                    forceRecreatePlayer = forceRecreatePlayer || attemptNow >= 2
                )
            }
            return
        }

        failedLinkUrls.add(link.url)
        val nextIndex = sourcesList.indexOfFirst { !failedLinkUrls.contains(it.url) }
        if (nextIndex != -1) {
            retryCount = 0
            onReconnectStateChanged(0, MAX_RETRIES, false)
            val nextLink = sourcesList[nextIndex]
            currentSourceIndex = nextIndex
            currentLink = nextLink
            selectedQualityKey = "AUTO"
            clearVideoTrackOverrides()
            initOrSwitchLink(nextLink, nextLink.url, forceRecreatePlayer = forceRecreatePlayer)
            onSourceSwitched(currentSourceIndex, nextLink)
        } else {
            failedLinkUrls.clear()
            retryCount = 0
            onBufferingChanged(false)
            onReconnectStateChanged(MAX_RETRIES, MAX_RETRIES, true)
            onPlaybackExhausted()
        }
    }

    private fun startStallTimer(expectedSeq: Long) {
        cancelStallTimer()
        val timeout = if (hasRenderedFirstFrameForLink) REBUFFER_STALL_TIMEOUT_MS else INITIAL_STALL_TIMEOUT_MS
        stallJob = scope.launch {
            delay(timeout)
            if (playSeq.get() != expectedSeq) return@launch
            val p = player ?: return@launch
            val stillStuck = p.playbackState == Player.STATE_BUFFERING && !p.isPlaying
            if (stillStuck) {
                Log.w(TAG, "Live stall timeout (${timeout}ms) — clean reconnect")
                p.stop()
                handleFailure(
                    skipSameLinkRetry = false,
                    forceRecreatePlayer = true,
                    expectedSeq = expectedSeq
                )
            }
        }
    }

    /**
     * مراقب تجمّد الصورة (Freeze Watchdog):
     * يكتشف حالة تجمّد بث .ts الصامت (عندما يبقى STATE_READY لكن موضع التشغيل متوقف فعلياً)
     * ويعيد الاتصال أو يبدّل للسيرفر الاحتياطي تلقائياً!
     */
    private fun startFreezeWatchdog(expectedSeq: Long) {
        cancelFreezeWatchdog()
        watchdogJob = scope.launch {
            var lastPos = player?.currentPosition ?: -1L
            var stuckAccumulatedMs = 0L
            while (isActive && playSeq.get() == expectedSeq) {
                delay(FREEZE_WATCHDOG_INTERVAL_MS)
                val p = player ?: break
                if (!p.playWhenReady || p.playbackState != Player.STATE_READY) {
                    stuckAccumulatedMs = 0L
                    lastPos = p.currentPosition
                    continue
                }
                val curPos = p.currentPosition
                if (curPos == lastPos && curPos >= 0L) {
                    stuckAccumulatedMs += FREEZE_WATCHDOG_INTERVAL_MS
                    if (stuckAccumulatedMs >= FREEZE_STUCK_LIMIT_MS) {
                        Log.w(TAG, "Freeze watchdog detected frozen live frame at pos=$curPos — recovering")
                        p.stop()
                        handleFailure(
                            skipSameLinkRetry = false,
                            forceRecreatePlayer = true,
                            expectedSeq = expectedSeq
                        )
                        break
                    }
                } else {
                    stuckAccumulatedMs = 0L
                    lastPos = curPos
                }
            }
        }
    }

    private fun cancelStallTimer() {
        stallJob?.cancel()
        stallJob = null
    }

    private fun cancelFreezeWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }

    fun pauseAndReleaseSocket() {
        playSeq.incrementAndGet()
        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()
        onBufferingChanged(false)
        onReconnectStateChanged(0, MAX_RETRIES, false)
        player?.let { p ->
            p.playWhenReady = false
            p.stop()
            p.clearMediaItems()
        }
    }

    fun pause() {
        cancelStallTimer()
        cancelFreezeWatchdog()
        player?.playWhenReady = false
    }

    fun resume() {
        val p = player
        if (p == null) {
            currentLink?.let { initOrSwitchLink(it, activePlayingUrl.ifBlank { it.url }, forceRecreatePlayer = false) }
            return
        }
        if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) {
            currentLink?.let { initOrSwitchLink(it, activePlayingUrl.ifBlank { it.url }, forceRecreatePlayer = false) }
            return
        }
        p.playWhenReady = true
        startFreezeWatchdog(playSeq.get())
    }

    fun isPlaying(): Boolean = player?.playWhenReady == true && player?.playbackState != Player.STATE_IDLE

    fun getCurrentIndex(): Int = currentSourceIndex

    fun getSources(): List<StreamSource> = sourcesList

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
        playSeq.incrementAndGet()
        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()
        destroyPlayerInstanceOnly()
        attachedPlayerView = null
    }
}