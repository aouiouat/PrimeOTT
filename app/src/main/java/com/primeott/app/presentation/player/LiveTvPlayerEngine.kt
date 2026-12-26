package com.primeott.app.presentation.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import com.primeott.app.domain.model.AudioTrackOption
import com.primeott.app.domain.model.QualityOption
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.domain.model.VideoQualityTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * LiveTvPlayerEngine — محرك بث مباشر IPTV مستقل بالكامل مبني على LibVLC + FFmpeg الأصلي:
 * - نفس المحرك المعتمد في التطبيقات الكبرى (VLC / IPTV Smarters / TiviMate)
 * - اختيار تلقائي ذكي للجودة (Auto) حسب سرعة الإنترنت الفعلية + خفض تلقائي سلس عند التقطيع أو البطء
 * - قراءة حقيقية لجودة البث من مسارات الفيديو الفعلية ومن جودات لوحة التحكم (4K / FHD / HD / SD / LOW)
 * - تفعيل setUseOrientationFromBounds(true) وإعادة ضبط أبعاد سطح العرض لمنع تقلّص الفيديو نهائياً
 * - فك تشفير ذكي تلقائي (HW MediaCodec + تحويل شفاف لـ FFmpeg Software عند الحاجة على جميع الأجهزة)
 */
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
        private val RETRY_BACKOFF_DELAYS_MS = longArrayOf(900L, 2_000L, 3_500L)
        private const val INITIAL_STALL_TIMEOUT_MS = 12_000L
        private const val FREEZE_WATCHDOG_INTERVAL_MS = 3_000L
        private const val FREEZE_STUCK_LIMIT_MS = 9_500L
        private const val AUTO_BUFFER_DOWNSHIFT_MS = 5_000L
        private const val NETWORK_CACHE_MS = 1500
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val vlcCleanupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "reyzo-vlc-cleanup").apply { isDaemon = true }
    }

    private var libVlc: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var attachedVideoLayout: VLCVideoLayout? = null

    private var sourcesList: List<StreamSource> = emptyList()
    private var currentSourceIndex: Int = 0
    private var currentLink: StreamSource? = null
    private var activePlayingUrl: String = ""
    private var selectedQualityKey: String = "AUTO"
    private var retryCount: Int = 0
    private var forceSoftwareDecoder: Boolean = false
    private var useSwForThisAttempt: Boolean = false
    private var isUserPaused: Boolean = false
    private var hasRenderedVout: Boolean = false
    private var isReleased: Boolean = false

    private val failedLinkUrls = LinkedHashSet<String>()
    private val failedQualityUrls = LinkedHashSet<String>()
    private val playSeq = AtomicLong(0L)

    // خفض ذكي للجودة في وضع Auto إذا عانى البث من التقطيع
    private var adaptiveTierPenalty: Int = 0
    private var continuousBufferingSinceMs: Long = 0L

    private var currentScaleType: MediaPlayer.ScaleType = MediaPlayer.ScaleType.SURFACE_BEST_FIT
    private var fillExactContainerBounds: Boolean = false
    private var detectedAudioTracks: List<AudioTrackOption> = emptyList()
    private var activePanelQualityBadge: String = ""
    private var currentQualityBadge: String = ""
    private var currentVideoBitrateBps: Int = 0

    @Volatile
    private var lastVlcTimeMs: Long = -1L

    @Volatile
    private var lastProgressWallMs: Long = 0L

    private var retryJob: Job? = null
    private var stallJob: Job? = null
    private var watchdogJob: Job? = null

    private fun ensureLibVlc(): LibVLC {
        libVlc?.let { return it }
        val options = arrayListOf(
            "--no-drop-late-frames",
            "--no-skip-frames",
            "--rtsp-tcp",
            "--network-caching=$NETWORK_CACHE_MS",
            "--live-caching=$NETWORK_CACHE_MS",
            "--http-reconnect",
            "--http-forward-cookies",
            "--http-user-agent=IPTVSmartersPlayer",
            "--aout=opensles",
            "--avcodec-fast",
            "--avcodec-skiploopfilter=0",
            "--avcodec-threads=0",
            "--no-stats",
            "--no-sub-autodetect-file"
        )
        return LibVLC(context.applicationContext, options).also {
            libVlc = it
        }
    }

    /**
     * تقدير درجة الجودة المناسبة لسرعة الإنترنت الحالية (0=LOW .. 4=4K) مع مراعاة أي تقطيع سابق.
     */
    private fun estimateTargetQualityTier(): Int {
        var tier = 2 // HD كقيمة آمنة افتراضية
        runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork
            val caps = if (network != null) cm.getNetworkCapabilities(network) else null
            if (caps != null) {
                val downMbps = caps.linkDownstreamBandwidthKbps / 1000f
                val isEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                val isCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                tier = when {
                    isEthernet && downMbps >= 35f -> 4 // 4K
                    isWifi && downMbps >= 45f -> 4 // 4K
                    (isWifi || isEthernet) && downMbps >= 18f -> 3 // FHD
                    isCellular && downMbps >= 30f -> 3 // 5G / 4G+ قوي -> FHD
                    downMbps >= 8f -> 2 // HD
                    downMbps >= 3f -> 1 // SD
                    downMbps > 0f -> 0 // LOW
                    isWifi || isEthernet -> 3 // Wi-Fi بدون قيمة سرعة -> FHD
                    else -> 2 // 4G افتراضي -> HD
                }
            }
        }
        return (tier - adaptiveTierPenalty).coerceIn(0, 4)
    }

    private fun qualityRank(rawLabel: String?): Int {
        val u = rawLabel.orEmpty().trim().uppercase(Locale.ROOT)
        if (u.isEmpty()) return -1
        return when {
            u.contains("4K") || u.contains("UHD") || u.contains("2160") -> 4
            u.contains("FHD") || u.contains("1080") || u.contains("FULL HD") -> 3
            u.contains("HD") || u.contains("720") -> 2
            u.contains("SD") || u.contains("480") || u.contains("576") -> 1
            u.contains("LOW") || u.contains("360") || u.contains("240") || u.contains("LQ") -> 0
            else -> -1
        }
    }

    private fun normalizeQualityBadge(rawLabel: String?): String {
        val u = rawLabel.orEmpty().trim().uppercase(Locale.ROOT)
        if (u.isEmpty()) return ""
        return when {
            u.contains("4K") || u.contains("UHD") || u.contains("2160") -> "4K"
            u.contains("FHD") || u.contains("1080") || u.contains("FULL HD") -> "FHD"
            u.contains("HD") || u.contains("720") -> "HD"
            u.contains("SD") || u.contains("480") || u.contains("576") -> "SD"
            u.contains("LOW") || u.contains("360") || u.contains("240") || u.contains("LQ") -> "LOW"
            else -> ""
        }
    }

    /**
     * اختيار ذكي لأفضل جودة داخل السيرفر الحالي حسب سرعة الاتصال الفعلية في وضع Auto.
     * يُرجع Pair(url, qualityBadge).
     */
    private fun resolveSmartAutoTarget(source: StreamSource): Pair<String, String> {
        val allQualities = source.qualities.filter { it.url.isNotBlank() }
        if (allQualities.isEmpty()) {
            return Pair(source.url, normalizeQualityBadge(source.label))
        }

        val candidates = allQualities.filterNot { failedQualityUrls.contains(it.url) }
            .ifEmpty { allQualities }

        val targetTier = estimateTargetQualityTier()
        val ranked = candidates.map { q -> q to qualityRank(q.label) }
        val knownRanked = ranked.filter { it.second >= 0 }

        val chosen: QualityOption = if (knownRanked.isNotEmpty()) {
            // نختار أعلى جودة لا تتجاوز قدرة الاتصال الحالية؛ وإن كانت كل الجودات أعلى نختار الأقل لتجنب التقطيع
            knownRanked
                .filter { it.second <= targetTier }
                .maxByOrNull { it.second }?.first
                ?: knownRanked.minByOrNull { it.second }?.first
                ?: candidates.first()
        } else {
            candidates.first()
        }

        val badge = normalizeQualityBadge(chosen.label).ifBlank { chosen.label.trim().uppercase(Locale.ROOT) }
        Log.d(TAG, "Smart Auto picked '${chosen.label}' (badge=$badge, targetTier=$targetTier, penalty=$adaptiveTierPenalty)")
        return Pair(chosen.url, badge)
    }

    /**
     * إذا كانت القناة تحتوي على عدة سيرفرات كل سيرفر يمثل جودة مختلفة بدون qualities فرعية،
     * يختار Smart Auto السيرفر الأنسب لسرعة الاتصال تلقائياً عند التشغيل الأول.
     */
    private fun pickSmartInitialSourceIndex(sources: List<StreamSource>): Int {
        if (sources.size <= 1) return 0
        if (sources.any { it.qualities.isNotEmpty() }) return 0
        val ranked = sources.mapIndexed { idx, s -> idx to qualityRank(s.label) }
        val distinctRanks = ranked.map { it.second }.filter { it >= 0 }.distinct()
        if (distinctRanks.size < 2) return 0

        val targetTier = estimateTargetQualityTier()
        val known = ranked.filter { it.second >= 0 }
        return known
            .filter { it.second <= targetTier }
            .maxByOrNull { it.second }?.first
            ?: known.minByOrNull { it.second }?.first
            ?: 0
    }

    /**
     * خفض تلقائي للجودة في وضع Auto إذا كانت الجودة الحالية ثقيلة وتسببت في تقطيع أو فشل.
     */
    private fun tryAutoStepDownQuality(link: StreamSource): Boolean {
        if (selectedQualityKey != "AUTO") return false
        val allQualities = link.qualities.filter { it.url.isNotBlank() }
        if (allQualities.size < 2) return false

        val currentUrl = activePlayingUrl.ifBlank { link.url }
        val currentQ = allQualities.firstOrNull { it.url == currentUrl }
        val currentRank = qualityRank(currentQ?.label ?: activePanelQualityBadge.ifBlank { currentQualityBadge })

        failedQualityUrls.add(currentUrl)
        val remaining = allQualities.filterNot { failedQualityUrls.contains(it.url) }
        if (remaining.isEmpty()) return false

        val nextLower = if (currentRank >= 0) {
            remaining
                .map { it to qualityRank(it.label) }
                .filter { it.second in 0 until currentRank }
                .maxByOrNull { it.second }?.first
                ?: remaining.minByOrNull { qualityRank(it.label).let { r -> if (r < 0) 99 else r } }
        } else {
            remaining.firstOrNull()
        } ?: return false

        adaptiveTierPenalty = (adaptiveTierPenalty + 1).coerceAtMost(4)
        retryCount = 0
        val badge = normalizeQualityBadge(nextLower.label).ifBlank { nextLower.label.trim().uppercase(Locale.ROOT) }
        Log.w(TAG, "Smart Auto stepping down to '${nextLower.label}' due to network stall/buffering")
        startStreamInternal(
            link = link,
            targetPlayUrl = nextLower.url,
            preferSoftware = forceSoftwareDecoder,
            panelQualityLabel = badge
        )
        return true
    }

    /**
     * إصلاح جذري لمشكلة تقلّص سطح الفيديو داخل VLCVideoLayout:
     * إعادة تعيين أبعاد الحاوية الداخلية إلى MATCH_PARENT تضمن قراءة العرض والارتفاع الحقيقيين دائماً.
     */
    private fun resetVlcInnerSurfaceBounds(layout: VLCVideoLayout) {
        runCatching {
            val lpSelf = layout.layoutParams
            if (lpSelf != null && (lpSelf.width != ViewGroup.LayoutParams.MATCH_PARENT || lpSelf.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
                lpSelf.width = ViewGroup.LayoutParams.MATCH_PARENT
                lpSelf.height = ViewGroup.LayoutParams.MATCH_PARENT
                layout.layoutParams = lpSelf
            }
            for (i in 0 until layout.childCount) {
                val child = layout.getChildAt(i)
                val clp = child.layoutParams
                if (clp != null && (clp.width != ViewGroup.LayoutParams.MATCH_PARENT || clp.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
                    clp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    clp.height = ViewGroup.LayoutParams.MATCH_PARENT
                    child.layoutParams = clp
                }
                if (child is ViewGroup) {
                    for (j in 0 until child.childCount) {
                        val grand = child.getChildAt(j)
                        val glp = grand.layoutParams
                        if (glp != null && (glp.width != ViewGroup.LayoutParams.MATCH_PARENT || glp.height != ViewGroup.LayoutParams.MATCH_PARENT)) {
                            glp.width = ViewGroup.LayoutParams.MATCH_PARENT
                            glp.height = ViewGroup.LayoutParams.MATCH_PARENT
                            grand.layoutParams = glp
                        }
                    }
                }
            }
        }
    }

    fun playSources(
        videoLayout: VLCVideoLayout,
        sources: List<StreamSource>,
        startIndex: Int = 0
    ) {
        if (sources.isEmpty() || isReleased) return
        attachedVideoLayout = videoLayout
        sourcesList = sources
        adaptiveTierPenalty = 0
        failedLinkUrls.clear()
        failedQualityUrls.clear()

        currentSourceIndex = if (startIndex == 0) {
            pickSmartInitialSourceIndex(sources)
        } else {
            startIndex.coerceIn(0, sources.lastIndex)
        }
        val target = sourcesList[currentSourceIndex]

        isUserPaused = false
        retryCount = 0
        useSwForThisAttempt = forceSoftwareDecoder
        selectedQualityKey = "AUTO"
        onReconnectStateChanged(0, MAX_RETRIES, false)

        val (autoUrl, autoBadge) = resolveSmartAutoTarget(target)
        startStreamInternal(
            link = target,
            targetPlayUrl = autoUrl,
            preferSoftware = useSwForThisAttempt,
            panelQualityLabel = autoBadge
        )
        onSourceSwitched(currentSourceIndex, target)
    }

    fun switchSource(index: Int) {
        if (sourcesList.isEmpty() || isReleased) return
        val newIdx = index.coerceIn(0, sourcesList.lastIndex)
        val newLink = sourcesList[newIdx]
        currentSourceIndex = newIdx
        currentLink = newLink
        isUserPaused = false
        retryCount = 0
        adaptiveTierPenalty = 0
        failedQualityUrls.clear()
        useSwForThisAttempt = forceSoftwareDecoder
        selectedQualityKey = "AUTO"
        onReconnectStateChanged(0, MAX_RETRIES, false)

        val (autoUrl, autoBadge) = resolveSmartAutoTarget(newLink)
        startStreamInternal(
            link = newLink,
            targetPlayUrl = autoUrl,
            preferSoftware = useSwForThisAttempt,
            panelQualityLabel = autoBadge
        )
        onSourceSwitched(currentSourceIndex, newLink)
    }

    fun retryCurrentSource() {
        val srv = currentLink ?: sourcesList.getOrNull(currentSourceIndex) ?: return
        if (isReleased) return
        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()
        failedLinkUrls.clear()
        failedQualityUrls.clear()
        retryCount = 0
        isUserPaused = false
        onReconnectStateChanged(0, MAX_RETRIES, false)
        onBufferingChanged(true)
        val (targetUrl, badge) = if (selectedQualityKey == "AUTO") {
            resolveSmartAutoTarget(srv)
        } else {
            Pair(activePlayingUrl.ifBlank { srv.url }, activePanelQualityBadge)
        }
        startStreamInternal(
            link = srv,
            targetPlayUrl = targetUrl,
            preferSoftware = forceSoftwareDecoder,
            panelQualityLabel = badge
        )
    }

    fun jumpToLiveEdge() {
        val srv = currentLink ?: return
        if (isReleased) return
        isUserPaused = false
        startStreamInternal(
            link = srv,
            targetPlayUrl = activePlayingUrl.ifBlank { srv.url },
            preferSoftware = useSwForThisAttempt,
            panelQualityLabel = activePanelQualityBadge
        )
    }

    fun setVideoScaleType(scaleType: MediaPlayer.ScaleType, fillToContainerBounds: Boolean = false) {
        currentScaleType = scaleType
        fillExactContainerBounds = fillToContainerBounds
        syncVideoSurfaceNow()
    }

    fun syncVideoSurfaceNow() {
        if (isReleased) return
        val layout = attachedVideoLayout ?: return
        val mp = mediaPlayer ?: return
        mainHandler.post {
            if (isReleased || mediaPlayer !== mp) return@post
            runCatching {
                mp.setUseOrientationFromBounds(true)
                resetVlcInnerSurfaceBounds(layout)
                val w = layout.width
                val h = layout.height
                if (w > 0 && h > 0) {
                    mp.vlcVout.setWindowSize(w, h)
                }
                if (fillExactContainerBounds && w > 0 && h > 0) {
                    mp.videoScale = MediaPlayer.ScaleType.SURFACE_FILL
                    mp.updateVideoSurfaces()
                    mp.aspectRatio = "$w:$h"
                    mp.scale = 0f
                } else {
                    mp.aspectRatio = null
                    mp.scale = 0f
                    mp.videoScale = currentScaleType
                    mp.updateVideoSurfaces()
                }
            }
        }
    }

    fun setSoftwareDecoderEnabled(forceSw: Boolean) {
        forceSoftwareDecoder = forceSw
        useSwForThisAttempt = forceSw
        val srv = currentLink ?: return
        if (!isReleased) {
            startStreamInternal(
                link = srv,
                targetPlayUrl = activePlayingUrl.ifBlank { srv.url },
                preferSoftware = forceSw,
                panelQualityLabel = activePanelQualityBadge
            )
        }
    }

    fun isSoftwareDecoderForced(): Boolean = forceSoftwareDecoder
    fun isCurrentlyUsingSoftwareDecoder(): Boolean = useSwForThisAttempt
    fun isAutoQualityMode(): Boolean = selectedQualityKey == "AUTO"

    fun selectQualityForCurrentServer(
        qualityKey: String,
        customQualityUrl: String? = null,
        qualityLabel: String? = null
    ) {
        val srv = currentLink ?: return
        selectedQualityKey = qualityKey
        when {
            qualityKey == "AUTO" -> {
                adaptiveTierPenalty = 0
                failedQualityUrls.clear()
                val (autoUrl, autoBadge) = resolveSmartAutoTarget(srv)
                startStreamInternal(
                    link = srv,
                    targetPlayUrl = autoUrl,
                    preferSoftware = forceSoftwareDecoder,
                    panelQualityLabel = autoBadge
                )
            }
            !customQualityUrl.isNullOrEmpty() -> {
                val badge = normalizeQualityBadge(qualityLabel)
                    .ifBlank { qualityLabel?.trim()?.uppercase(Locale.ROOT).orEmpty() }
                startStreamInternal(
                    link = srv,
                    targetPlayUrl = customQualityUrl,
                    preferSoftware = forceSoftwareDecoder,
                    panelQualityLabel = badge
                )
            }
        }
    }

    fun selectAudioTrack(option: AudioTrackOption) {
        val mp = mediaPlayer ?: return
        runCatching {
            mp.audioTrack = option.trackIndex
            refreshTracksFromPlayer(mp)
        }
    }

    fun getSelectedQualityKey(): String = selectedQualityKey
    fun getDetectedHlsQualities(): List<VideoQualityTrack> = emptyList()
    fun getDetectedAudioTracks(): List<AudioTrackOption> = detectedAudioTracks
    fun getCurrentQualityBadge(): String = currentQualityBadge.ifBlank { activePanelQualityBadge }
    fun getCurrentBitrateMbpsText(): String {
        return if (currentVideoBitrateBps > 0) {
            String.format(Locale.US, "%.1f Mb/s", currentVideoBitrateBps / 1_000_000f)
        } else {
            ""
        }
    }

    private fun detachAndDisposeOldPlayerAsync(old: MediaPlayer?) {
        if (old == null) return
        runCatching {
            old.setEventListener(null)
            old.detachViews()
        }
        vlcCleanupExecutor.execute {
            runCatching { old.stop() }
            runCatching { old.release() }
        }
    }

    private fun startStreamInternal(
        link: StreamSource,
        targetPlayUrl: String,
        preferSoftware: Boolean,
        panelQualityLabel: String = ""
    ) {
        if (isReleased) return
        val layout = attachedVideoLayout ?: return
        val seq = playSeq.incrementAndGet()

        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()

        currentLink = link
        activePlayingUrl = targetPlayUrl.trim()
        useSwForThisAttempt = preferSoftware
        hasRenderedVout = false
        continuousBufferingSinceMs = 0L
        currentVideoBitrateBps = 0
        detectedAudioTracks = emptyList()
        lastVlcTimeMs = -1L
        lastProgressWallMs = System.currentTimeMillis()

        val matchedPanelOpt = link.qualities.firstOrNull { it.url.trim() == activePlayingUrl }
        val resolvedPanelBadge = panelQualityLabel.trim().ifBlank {
            normalizeQualityBadge(matchedPanelOpt?.label)
                .ifBlank { matchedPanelOpt?.label?.trim()?.uppercase(Locale.ROOT).orEmpty() }
                .ifBlank { normalizeQualityBadge(link.label) }
        }
        activePanelQualityBadge = resolvedPanelBadge
        currentQualityBadge = resolvedPanelBadge

        onBufferingChanged(true)
        onTracksUpdated(currentQualityBadge, emptyList(), detectedAudioTracks)
        layout.keepScreenOn = true

        // فصل المشغّل القديم وإيقافه بالخلفية لمنع أي تعليق أو تداخل عند تقليب القنوات
        val previous = mediaPlayer
        mediaPlayer = null
        detachAndDisposeOldPlayerAsync(previous)

        try {
            val vlc = ensureLibVlc()
            val mp = MediaPlayer(vlc)
            mediaPlayer = mp

            // الحل الجذري لتقلّص الفيديو: اعتماد أبعاد الحاوية الفعلية وليس اتجاه الهاتف العام!
            mp.setUseOrientationFromBounds(true)
            resetVlcInnerSurfaceBounds(layout)

            // العرض على SurfaceView الأصلي (useTextureView = false)
            mp.attachViews(layout, null, false, false)
            mp.videoScale = currentScaleType

            mp.setEventListener { event ->
                handleVlcEvent(seq, mp, event)
            }

            val media = Media(vlc, Uri.parse(activePlayingUrl)).apply {
                setHWDecoderEnabled(!preferSoftware, false)
                addOption(":network-caching=$NETWORK_CACHE_MS")
                addOption(":live-caching=$NETWORK_CACHE_MS")
                addOption(":http-reconnect")
                addOption(":clock-jitter=0")
                addOption(":clock-synchro=0")
                addOption(":deinterlace=-1")
                addOption(":deinterlace-mode=yadif")
                addOption(":drop-late-frames")
                addOption(":skip-frames")
                val ua = link.userAgent.ifBlank { "IPTVSmartersPlayer" }
                addOption(":http-user-agent=$ua")
                if (link.referer.isNotBlank()) {
                    addOption(":http-referrer=${link.referer}")
                }
            }

            mp.media = media
            media.release()
            mp.play()
            syncVideoSurfaceNow()

            startStallTimer(seq)
        } catch (t: Throwable) {
            Log.e(TAG, "LibVLC start error", t)
            handleFailure(expectedSeq = seq)
        }
    }

    private fun handleVlcEvent(seq: Long, mp: MediaPlayer, event: MediaPlayer.Event) {
        when (event.type) {
            MediaPlayer.Event.Opening -> {
                mainHandler.post {
                    if (isReleased || playSeq.get() != seq) return@post
                    onBufferingChanged(true)
                }
            }

            MediaPlayer.Event.Buffering -> {
                val pct = event.buffering
                val now = System.currentTimeMillis()
                if (pct >= 100f) {
                    lastProgressWallMs = now
                    continuousBufferingSinceMs = 0L
                } else if (hasRenderedVout) {
                    if (continuousBufferingSinceMs == 0L) {
                        continuousBufferingSinceMs = now
                    }
                }
                mainHandler.post {
                    if (isReleased || playSeq.get() != seq) return@post
                    if (pct >= 100f) {
                        cancelStallTimer()
                        onBufferingChanged(false)
                        if (hasRenderedVout) {
                            onReconnectStateChanged(0, MAX_RETRIES, false)
                        }
                    } else if (!hasRenderedVout || pct < 35f) {
                        onBufferingChanged(true)
                        // في وضع Auto: إذا استمر التقطيع أكثر من 5 ثوانٍ مع وجود جودة أخف، ننتقل لها تلقائياً
                        if (hasRenderedVout && selectedQualityKey == "AUTO" &&
                            continuousBufferingSinceMs > 0L &&
                            (now - continuousBufferingSinceMs) >= AUTO_BUFFER_DOWNSHIFT_MS
                        ) {
                            val link = currentLink
                            if (link != null && tryAutoStepDownQuality(link)) {
                                return@post
                            }
                        }
                    }
                }
            }

            MediaPlayer.Event.Playing -> {
                lastProgressWallMs = System.currentTimeMillis()
                continuousBufferingSinceMs = 0L
                mainHandler.post {
                    if (isReleased || playSeq.get() != seq) return@post
                    attachedVideoLayout?.keepScreenOn = true
                    cancelStallTimer()
                    retryCount = 0
                    onBufferingChanged(false)
                    onReconnectStateChanged(0, MAX_RETRIES, false)
                    refreshTracksFromPlayer(mp)
                    syncVideoSurfaceNow()
                    startFreezeWatchdog(seq)
                }
            }

            MediaPlayer.Event.Vout -> {
                if (event.voutCount > 0) {
                    lastProgressWallMs = System.currentTimeMillis()
                    continuousBufferingSinceMs = 0L
                    mainHandler.post {
                        if (isReleased || playSeq.get() != seq) return@post
                        hasRenderedVout = true
                        cancelStallTimer()
                        retryCount = 0
                        onBufferingChanged(false)
                        onReconnectStateChanged(0, MAX_RETRIES, false)
                        refreshTracksFromPlayer(mp)
                        syncVideoSurfaceNow()
                        mainHandler.postDelayed({
                            if (!isReleased && playSeq.get() == seq) {
                                syncVideoSurfaceNow()
                                refreshTracksFromPlayer(mp)
                            }
                        }, 200L)
                        mainHandler.postDelayed({
                            if (!isReleased && playSeq.get() == seq) {
                                refreshTracksFromPlayer(mp)
                            }
                        }, 1100L)
                        onFirstFrameRendered()
                        startFreezeWatchdog(seq)
                    }
                }
            }

            MediaPlayer.Event.ESAdded,
            MediaPlayer.Event.ESSelected -> {
                mainHandler.post {
                    if (isReleased || playSeq.get() != seq) return@post
                    refreshTracksFromPlayer(mp)
                }
            }

            MediaPlayer.Event.TimeChanged -> {
                val curTime = event.timeChanged
                if (curTime > 0L && curTime != lastVlcTimeMs) {
                    lastVlcTimeMs = curTime
                    lastProgressWallMs = System.currentTimeMillis()
                    continuousBufferingSinceMs = 0L
                }
            }

            MediaPlayer.Event.Paused -> {
                mainHandler.post {
                    if (isReleased || playSeq.get() != seq) return@post
                    attachedVideoLayout?.keepScreenOn = false
                    cancelFreezeWatchdog()
                }
            }

            MediaPlayer.Event.EndReached,
            MediaPlayer.Event.EncounteredError -> {
                Log.w(TAG, "VLC stream event=${event.type} on $activePlayingUrl")
                mainHandler.post {
                    if (isReleased || playSeq.get() != seq || isUserPaused) return@post
                    cancelStallTimer()
                    cancelFreezeWatchdog()
                    handleFailure(expectedSeq = seq)
                }
            }
        }
    }

    private fun refreshTracksFromPlayer(mp: MediaPlayer) {
        runCatching {
            var detectedHeight = 0
            var detectedBitrate = 0

            val vTrack = mp.currentVideoTrack
            if (vTrack != null) {
                if (vTrack.height > 0) detectedHeight = vTrack.height
                if (vTrack.bitrate > 0) detectedBitrate = vTrack.bitrate
            }

            // فحص إضافي لمسارات IMedia.VideoTrack في حال لم يمتلئ currentVideoTrack بعد
            if (detectedHeight <= 0) {
                val m = mp.media
                if (m != null) {
                    val count = m.trackCount
                    for (i in 0 until count) {
                        val t = m.getTrack(i)
                        if (t is IMedia.VideoTrack && t.height > 0) {
                            detectedHeight = t.height
                            if (t.bitrate > 0 && detectedBitrate <= 0) detectedBitrate = t.bitrate
                            break
                        }
                    }
                }
            }

            if (detectedHeight > 0) {
                currentQualityBadge = when {
                    detectedHeight >= 2160 -> "4K"
                    detectedHeight >= 1080 -> "FHD"
                    detectedHeight >= 720 -> "HD"
                    detectedHeight >= 360 -> "SD"
                    else -> "LOW"
                }
            } else if (activePanelQualityBadge.isNotBlank()) {
                currentQualityBadge = activePanelQualityBadge
            }

            if (detectedBitrate > 0) {
                currentVideoBitrateBps = detectedBitrate
            }

            val selectedAudioId = mp.audioTrack
            val tracks = mp.audioTracks
            val audioList = ArrayList<AudioTrackOption>()
            tracks?.forEachIndexed { idx, desc ->
                if (desc.id >= 0) {
                    val cleanName = desc.name?.takeIf { it.isNotBlank() } ?: "Audio Track ${audioList.size + 1}"
                    audioList.add(
                        AudioTrackOption(
                            label = cleanName,
                            language = "und",
                            groupIndex = idx,
                            trackIndex = desc.id,
                            isSelected = (desc.id == selectedAudioId)
                        )
                    )
                }
            }
            detectedAudioTracks = audioList
            onTracksUpdated(getCurrentQualityBadge(), emptyList(), detectedAudioTracks)
        }
    }

    private fun buildAlternateStreamUrl(url: String): String {
        val clean = url.trim()
        val lower = clean.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".ts") -> clean.dropLast(3) + ".m3u8"
            lower.endsWith(".m3u8") -> clean.dropLast(5) + ".ts"
            else -> clean
        }
    }

    private fun handleFailure(expectedSeq: Long) {
        if (isReleased || playSeq.get() != expectedSeq) return
        val link = currentLink ?: return

        // أولاً في وضع Auto: إذا فشل البث أو تجمّد وتوجد جودة أخف لنفس السيرفر، ننزل لها مباشرة
        if (selectedQualityKey == "AUTO" && retryCount >= 1 && tryAutoStepDownQuality(link)) {
            return
        }

        val maxRetriesForThisSource = if (sourcesList.size > 1) 2 else MAX_RETRIES

        if (retryCount < maxRetriesForThisSource) {
            retryCount++
            val attemptNow = retryCount
            val backoffMs = RETRY_BACKOFF_DELAYS_MS[(attemptNow - 1).coerceIn(0, RETRY_BACKOFF_DELAYS_MS.lastIndex)]
            val nextPreferSw = forceSoftwareDecoder || (attemptNow >= 2)
            val basePlayUrl = activePlayingUrl.ifBlank { link.url }.trim()
            val retryUrl = if (attemptNow == 2) buildAlternateStreamUrl(basePlayUrl) else basePlayUrl
            onReconnectStateChanged(attemptNow, maxRetriesForThisSource, false)
            retryJob?.cancel()
            retryJob = scope.launch {
                delay(backoffMs)
                if (isReleased || playSeq.get() != expectedSeq) return@launch
                startStreamInternal(
                    link = link,
                    targetPlayUrl = retryUrl,
                    preferSoftware = nextPreferSw,
                    panelQualityLabel = activePanelQualityBadge
                )
            }
            return
        }

        failedLinkUrls.add(link.url)
        val nextIndex = sourcesList.indexOfFirst { !failedLinkUrls.contains(it.url) }
        if (nextIndex != -1) {
            retryCount = 0
            failedQualityUrls.clear()
            onReconnectStateChanged(0, MAX_RETRIES, false)
            val nextLink = sourcesList[nextIndex]
            currentSourceIndex = nextIndex
            currentLink = nextLink
            selectedQualityKey = "AUTO"
            val (autoUrl, autoBadge) = resolveSmartAutoTarget(nextLink)
            startStreamInternal(
                link = nextLink,
                targetPlayUrl = autoUrl,
                preferSoftware = forceSoftwareDecoder,
                panelQualityLabel = autoBadge
            )
            onSourceSwitched(currentSourceIndex, nextLink)
        } else {
            failedLinkUrls.clear()
            failedQualityUrls.clear()
            retryCount = 0
            onBufferingChanged(false)
            onReconnectStateChanged(MAX_RETRIES, MAX_RETRIES, true)
            onPlaybackExhausted()
        }
    }

    private fun startStallTimer(expectedSeq: Long) {
        cancelStallTimer()
        stallJob = scope.launch {
            delay(INITIAL_STALL_TIMEOUT_MS)
            if (isReleased || playSeq.get() != expectedSeq || isUserPaused) return@launch
            if (!hasRenderedVout) {
                Log.w(TAG, "LibVLC initial stall (${INITIAL_STALL_TIMEOUT_MS}ms) — reconnecting / fallback")
                handleFailure(expectedSeq = expectedSeq)
            }
        }
    }

    private fun startFreezeWatchdog(expectedSeq: Long) {
        cancelFreezeWatchdog()
        watchdogJob = scope.launch {
            while (isActive && !isReleased && playSeq.get() == expectedSeq) {
                delay(FREEZE_WATCHDOG_INTERVAL_MS)
                if (isUserPaused) continue
                if (mediaPlayer == null) break
                val elapsedSinceProgress = System.currentTimeMillis() - lastProgressWallMs
                if (hasRenderedVout && elapsedSinceProgress >= FREEZE_STUCK_LIMIT_MS) {
                    Log.w(TAG, "LibVLC watchdog detected frozen stream (${elapsedSinceProgress}ms) — recovering")
                    handleFailure(expectedSeq = expectedSeq)
                    break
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
        isUserPaused = true
        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()
        onBufferingChanged(false)
        onReconnectStateChanged(0, MAX_RETRIES, false)
        attachedVideoLayout?.keepScreenOn = false
        val old = mediaPlayer
        mediaPlayer = null
        detachAndDisposeOldPlayerAsync(old)
    }

    fun pause() {
        isUserPaused = true
        cancelStallTimer()
        cancelFreezeWatchdog()
        attachedVideoLayout?.keepScreenOn = false
        runCatching {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
            }
        }
    }

    fun resume() {
        if (isReleased) return
        isUserPaused = false
        val mp = mediaPlayer
        val idleMs = if (lastProgressWallMs > 0L) (System.currentTimeMillis() - lastProgressWallMs) else 0L
        if (mp == null || (!mp.isPlaying && idleMs > 5_000L)) {
            currentLink?.let {
                startStreamInternal(
                    link = it,
                    targetPlayUrl = activePlayingUrl.ifBlank { it.url },
                    preferSoftware = useSwForThisAttempt,
                    panelQualityLabel = activePanelQualityBadge
                )
            }
            return
        }
        runCatching {
            attachedVideoLayout?.keepScreenOn = true
            lastProgressWallMs = System.currentTimeMillis()
            mp.play()
            syncVideoSurfaceNow()
            startFreezeWatchdog(playSeq.get())
        }.onFailure {
            currentLink?.let {
                startStreamInternal(
                    link = it,
                    targetPlayUrl = activePlayingUrl.ifBlank { it.url },
                    preferSoftware = useSwForThisAttempt,
                    panelQualityLabel = activePanelQualityBadge
                )
            }
        }
    }

    fun isPlaying(): Boolean = !isUserPaused && (mediaPlayer?.isPlaying == true)

    fun isUserPaused(): Boolean = isUserPaused

    fun togglePlayPause(): Boolean {
        val mp = mediaPlayer ?: return false
        return if (isPlaying()) {
            pause()
            false
        } else {
            resume()
            true
        }
    }

    fun getCurrentIndex(): Int = currentSourceIndex

    fun getSources(): List<StreamSource> = sourcesList

    fun release() {
        isReleased = true
        playSeq.incrementAndGet()
        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()
        mainHandler.removeCallbacksAndMessages(null)
        attachedVideoLayout?.keepScreenOn = false
        attachedVideoLayout = null

        val oldMp = mediaPlayer
        val oldVlc = libVlc
        mediaPlayer = null
        libVlc = null

        runCatching {
            oldMp?.setEventListener(null)
            oldMp?.detachViews()
        }
        vlcCleanupExecutor.execute {
            runCatching { oldMp?.stop() }
            runCatching { oldMp?.release() }
            runCatching { oldVlc?.release() }
        }
        vlcCleanupExecutor.shutdown()
    }
}