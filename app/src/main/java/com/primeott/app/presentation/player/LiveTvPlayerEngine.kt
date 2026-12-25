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
import androidx.media3.ui.PlayerView
import com.primeott.app.domain.model.AudioTrackOption
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.domain.model.VideoQualityTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit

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
        private val RETRY_BACKOFF_DELAYS_MS = longArrayOf(1_500L, 3_000L, 5_500L)
        private const val INITIAL_STALL_TIMEOUT_MS = 9_500L
        private const val REBUFFER_STALL_TIMEOUT_MS = 14_000L
        private const val TS_FLAGS =
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS

        private val liveOkHttpClient: OkHttpClient = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = 48
                maxRequestsPerHost = 12
            })
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(14, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    var player: ExoPlayer? = null
        private set

    private var trackSelector: DefaultTrackSelector? = null
    private var httpFactory: OkHttpDataSource.Factory? = null
    private var attachedPlayerView: PlayerView? = null
    private var sourcesList: List<StreamSource> = emptyList()
    private var currentSourceIndex: Int = 0
    private var currentLink: StreamSource? = null
    private var activePlayingUrl: String = ""
    private var selectedQualityKey: String = "AUTO"
    private var retryCount: Int = 0
    private var hasRenderedFirstFrameForLink: Boolean = false
    private val failedLinkUrls = LinkedHashSet<String>()

    private var detectedHlsQualities: List<VideoQualityTrack> = emptyList()
    private var detectedAudioTracks: List<AudioTrackOption> = emptyList()
    private var currentQualityBadge: String = "HD"
    private var currentVideoBitrateBps: Int = 0

    private var retryJob: Job? = null
    private var stallJob: Job? = null

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    onBufferingChanged(true)
                    startStallTimer()
                }
                Player.STATE_READY -> {
                    cancelStallTimer()
                    retryCount = 0
                    onBufferingChanged(false)
                    onReconnectStateChanged(0, MAX_RETRIES, false)
                }
                Player.STATE_ENDED -> {
                    cancelStallTimer()
                    handleFailure(skipSameLinkRetry = false)
                }
                Player.STATE_IDLE -> {
                    cancelStallTimer()
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            attachedPlayerView?.keepScreenOn = isPlaying
        }

        override fun onRenderedFirstFrame() {
            hasRenderedFirstFrameForLink = true
            cancelStallTimer()
            retryCount = 0
            onBufferingChanged(false)
            onReconnectStateChanged(0, MAX_RETRIES, false)
            onFirstFrameRendered()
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
                        val isSel = group.isTrackSelected(tIdx)
                        audioList.add(
                            AudioTrackOption(
                                label = rawLabel,
                                language = lang,
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                isSelected = isSel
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
            val skipSame = httpCode != null && (httpCode in listOf(401, 403, 404, 410, 429, 500, 502, 503, 504))
            handleFailure(skipSameLinkRetry = skipSame)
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
        initOrSwitchLink(target, target.url)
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
        initOrSwitchLink(newLink, newLink.url)
        onSourceSwitched(currentSourceIndex, newLink)
    }

    fun retryCurrentSource() {
        val srv = currentLink ?: sourcesList.getOrNull(currentSourceIndex) ?: return
        retryJob?.cancel()
        cancelStallTimer()
        failedLinkUrls.clear()
        retryCount = 0
        onReconnectStateChanged(0, MAX_RETRIES, false)
        onBufferingChanged(true)
        initOrSwitchLink(srv, activePlayingUrl.ifBlank { srv.url })
    }

    fun jumpToLiveEdge() {
        val p = player ?: return
        p.seekToDefaultPosition()
        if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) {
            p.prepare()
        }
        p.playWhenReady = true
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
                    initOrSwitchLink(srv, srv.url)
                }
            }
            !customQualityUrl.isNullOrEmpty() -> {
                clearVideoTrackOverrides()
                if (activePlayingUrl != customQualityUrl) {
                    initOrSwitchLink(srv, customQualityUrl)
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

    private fun initOrSwitchLink(link: StreamSource, targetPlayUrl: String) {
        retryJob?.cancel()
        cancelStallTimer()
        currentLink = link
        activePlayingUrl = targetPlayUrl.trim()
        hasRenderedFirstFrameForLink = false
        currentVideoBitrateBps = 0
        detectedHlsQualities = emptyList()
        detectedAudioTracks = emptyList()
        onBufferingChanged(true)

        val appCtx = context.applicationContext
        val headers = HashMap<String, String>()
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
        httpFactory = okFactory

        val dataSourceFactory = DefaultDataSource.Factory(appCtx, okFactory)
        val mediaSource = createLiveMediaSource(dataSourceFactory, activePlayingUrl)

        val existingPlayer = player
        if (existingPlayer == null) {
            val renderersFactory = DefaultRenderersFactory(appCtx)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

            val bandwidthMeter = DefaultBandwidthMeter.Builder(appCtx)
                .setInitialBitrateEstimate(5_000_000L)
                .build()

            val adaptiveFactory = AdaptiveTrackSelection.Factory(
                3_000,
                10_000,
                12_000,
                AdaptiveTrackSelection.DEFAULT_BANDWIDTH_FRACTION
            )
            val selector = DefaultTrackSelector(appCtx, adaptiveFactory)
            val params = selector.buildUponParameters()
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .build()
            selector.setParameters(params)
            trackSelector = selector

            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()

            val liveSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
                .setFallbackMaxPlaybackSpeed(1.04f)
                .setFallbackMinPlaybackSpeed(0.97f)
                .build()

            val newExo = ExoPlayer.Builder(appCtx, renderersFactory)
                .setTrackSelector(selector)
                .setBandwidthMeter(bandwidthMeter)
                .setLoadControl(buildLoadControl(appCtx))
                .setLivePlaybackSpeedControl(liveSpeedControl)
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .build()

            newExo.addListener(playerListener)
            newExo.setMediaSource(mediaSource)
            newExo.prepare()
            newExo.playWhenReady = true

            player = newExo
            attachedPlayerView?.player = newExo
        } else {
            if (attachedPlayerView?.player !== existingPlayer) {
                attachedPlayerView?.player = existingPlayer
            }
            existingPlayer.setMediaSource(mediaSource)
            existingPlayer.prepare()
            existingPlayer.playWhenReady = true
        }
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
        val errorPolicy = DefaultLoadErrorHandlingPolicy(3)

        return when {
            isHls -> {
                val hlsExtractor = DefaultHlsExtractorFactory(TS_FLAGS, true)
                HlsMediaSource.Factory(dataSourceFactory)
                    .setExtractorFactory(hlsExtractor)
                    .setAllowChunklessPreparation(true)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(mediaItem)
            }
            isDash -> {
                DashMediaSource.Factory(dataSourceFactory)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(mediaItem)
            }
            else -> {
                val extractors = DefaultExtractorsFactory()
                    .setTsExtractorFlags(TS_FLAGS)
                DefaultMediaSourceFactory(dataSourceFactory, extractors)
                    .setLoadErrorHandlingPolicy(errorPolicy)
                    .createMediaSource(mediaItem)
            }
        }
    }

    /**
     * إعدادات Buffer فائقة السرعة لتقليب القنوات المباشرة (Zapping في أقل من ثانية)
     */
    private fun buildLoadControl(ctx: Context): DefaultLoadControl {
        val defaultMaxBuffer = 30_000
        val defaultTargetBytes = 20 * 1024 * 1024

        val (maxBufferMs, targetBytes) = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            val totalMb = memInfo.totalMem / (1024 * 1024)
            when {
                totalMb < 2048L -> Pair(18_000, 12 * 1024 * 1024)
                totalMb < 3584L -> Pair(30_000, 20 * 1024 * 1024)
                else -> Pair(45_000, C.LENGTH_UNSET)
            }
        }.getOrDefault(Pair(defaultMaxBuffer, defaultTargetBytes))

        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(4_000, maxBufferMs, 400, 1_500)
            .setPrioritizeTimeOverSizeThresholds(true)
            .setTargetBufferBytes(targetBytes)
            .build()
    }

    private fun handleFailure(skipSameLinkRetry: Boolean) {
        val link = currentLink ?: return

        if (!skipSameLinkRetry && retryCount < MAX_RETRIES) {
            retryCount++
            val attemptNow = retryCount
            val backoffMs = RETRY_BACKOFF_DELAYS_MS[(attemptNow - 1).coerceIn(0, RETRY_BACKOFF_DELAYS_MS.lastIndex)]
            onReconnectStateChanged(attemptNow, MAX_RETRIES, false)
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(backoffMs)
                val p = player
                if (p != null) {
                    p.seekToDefaultPosition()
                    p.prepare()
                    p.playWhenReady = true
                } else {
                    initOrSwitchLink(link, activePlayingUrl.ifEmpty { link.url })
                }
            }
            return
        }

        failedLinkUrls.add(link.url)
        val nextIndex = sourcesList.indexOfFirst { !failedLinkUrls.contains(it.url) }
        if (nextIndex != -1) {
            retryCount = 0
            onReconnectStateChanged(0, MAX_RETRIES, false)
            switchSource(nextIndex)
        } else {
            failedLinkUrls.clear()
            retryCount = 0
            onBufferingChanged(false)
            onReconnectStateChanged(MAX_RETRIES, MAX_RETRIES, true)
            onPlaybackExhausted()
        }
    }

    private fun startStallTimer() {
        cancelStallTimer()
        val initialBufferedPos = player?.bufferedPosition ?: 0L
        val timeout = if (hasRenderedFirstFrameForLink) REBUFFER_STALL_TIMEOUT_MS else INITIAL_STALL_TIMEOUT_MS
        stallJob = scope.launch {
            delay(timeout)
            val p = player ?: return@launch
            val stillStuck = p.playbackState == Player.STATE_BUFFERING &&
                    !p.isPlaying &&
                    (p.bufferedPosition - initialBufferedPos) < 1200L
            if (stillStuck) {
                p.stop()
                handleFailure(skipSameLinkRetry = false)
            }
        }
    }

    private fun cancelStallTimer() {
        stallJob?.cancel()
        stallJob = null
    }

    fun pauseAndReleaseSocket() {
        retryJob?.cancel()
        cancelStallTimer()
        onBufferingChanged(false)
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
            currentLink?.let { initOrSwitchLink(it, activePlayingUrl.ifEmpty { it.url }) }
            return
        }
        if (p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED) {
            p.seekToDefaultPosition()
            p.prepare()
        }
        p.playWhenReady = true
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
        retryJob?.cancel()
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