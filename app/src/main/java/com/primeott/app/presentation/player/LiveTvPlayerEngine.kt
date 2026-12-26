package com.primeott.app.presentation.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import com.primeott.app.domain.model.AudioTrackOption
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
import org.videolan.libvlc.util.VLCVideoLayout
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * LiveTvPlayerEngine — محرك بث مباشر IPTV مستقل بالكامل مبني على LibVLC + FFmpeg الأصلي:
 * - نفس المحرك المعتمد في التطبيقات الكبرى (VLC / IPTV Smarters / TiviMate)
 * - تفعيل setUseOrientationFromBounds(true) وإعادة ضبط أبعاد سطح العرض لمنع تقلّص الفيديو في الوضع العمودي والأفقي نهائياً
 * - دعم أوضاع حجم الشاشة للهاتف (Fit / Fill Full-Phone / Zoom / 16:9 / 4:3) بدون شرائط سوداء
 * - فك تشفير هجين (HW MediaCodec + التحويل التلقائي لـ FFmpeg Software عند أي خلل) مع تبديل .ts/.m3u8 التلقائي
 * - تبديل قنوات فوري غير حاجز (إغلاق المقابس القديمة بالخلفية) + مراقب تجمّد وتبديل تلقائي للسيرفر الاحتياطي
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
    private val playSeq = AtomicLong(0L)

    private var currentScaleType: MediaPlayer.ScaleType = MediaPlayer.ScaleType.SURFACE_BEST_FIT
    private var fillExactContainerBounds: Boolean = false
    private var detectedAudioTracks: List<AudioTrackOption> = emptyList()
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
            "--network-caching=$NETWORK_CACHE_MS",
            "--live-caching=$NETWORK_CACHE_MS",
            "--file-caching=600",
            "--http-reconnect",
            "--http-user-agent=IPTVSmartersPlayer",
            "--http-forward-cookies",
            "--clock-jitter=0",
            "--clock-synchro=0",
            "--deinterlace=-1",
            "--deinterlace-mode=yadif",
            "--drop-late-frames",
            "--skip-frames",
            "--avcodec-fast",
            "--avcodec-threads=0",
            "--no-stats",
            "--no-sub-autodetect-file",
            "--no-spu",
            "--quiet"
        )
        return LibVLC(context.applicationContext, options).also {
            libVlc = it
        }
    }

    /**
     * إصلاح جذري لمشكلة تقلّص سطح الفيديو داخل VLCVideoLayout:
     * LibVLC VideoHelper يعدّل width/height لـ player_surface_frame إلى قيم بكسل ثابتة؛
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
        currentSourceIndex = startIndex.coerceIn(0, sources.lastIndex)
        val target = sourcesList[currentSourceIndex]

        isUserPaused = false
        retryCount = 0
        useSwForThisAttempt = forceSoftwareDecoder
        selectedQualityKey = "AUTO"
        failedLinkUrls.clear()
        onReconnectStateChanged(0, MAX_RETRIES, false)
        startStreamInternal(target, target.url, preferSoftware = useSwForThisAttempt)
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
        useSwForThisAttempt = forceSoftwareDecoder
        selectedQualityKey = "AUTO"
        onReconnectStateChanged(0, MAX_RETRIES, false)
        startStreamInternal(newLink, newLink.url, preferSoftware = useSwForThisAttempt)
        onSourceSwitched(currentSourceIndex, newLink)
    }

    fun retryCurrentSource() {
        val srv = currentLink ?: sourcesList.getOrNull(currentSourceIndex) ?: return
        if (isReleased) return
        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()
        failedLinkUrls.clear()
        retryCount = 0
        isUserPaused = false
        onReconnectStateChanged(0, MAX_RETRIES, false)
        onBufferingChanged(true)
        startStreamInternal(srv, activePlayingUrl.ifBlank { srv.url }, preferSoftware = forceSoftwareDecoder)
    }

    fun jumpToLiveEdge() {
        val srv = currentLink ?: return
        if (isReleased) return
        isUserPaused = false
        startStreamInternal(srv, activePlayingUrl.ifBlank { srv.url }, preferSoftware = useSwForThisAttempt)
    }

    fun setVideoScaleType(scaleType: MediaPlayer.ScaleType, fillToContainerBounds: Boolean = false) {
        currentScaleType = scaleType
        fillExactContainerBounds = fillToContainerBounds
        syncVideoSurfaceNow()
    }

    /**
     * مزامنة فورية لسطح العرض مع أبعاد الحاوية الفعلية (تُستدعى بعد التدوير أو Fullscreen أو Vout)
     * تمنع أي تقلّص أو تشوّه في عرض الفيديو 100%.
     */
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
            startStreamInternal(srv, activePlayingUrl.ifBlank { srv.url }, preferSoftware = forceSw)
        }
    }

    fun isSoftwareDecoderForced(): Boolean = forceSoftwareDecoder
    fun isCurrentlyUsingSoftwareDecoder(): Boolean = useSwForThisAttempt

    fun selectQualityForCurrentServer(
        qualityKey: String,
        customQualityUrl: String? = null
    ) {
        val srv = currentLink ?: return
        selectedQualityKey = qualityKey
        when {
            qualityKey == "AUTO" -> {
                if (activePlayingUrl != srv.url) {
                    startStreamInternal(srv, srv.url, preferSoftware = forceSoftwareDecoder)
                }
            }
            !customQualityUrl.isNullOrEmpty() -> {
                if (activePlayingUrl != customQualityUrl) {
                    startStreamInternal(srv, customQualityUrl, preferSoftware = forceSoftwareDecoder)
                }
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
    fun getCurrentQualityBadge(): String = currentQualityBadge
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
            runCatching {
                old.stop()
            }
            runCatching {
                old.media?.release()
                old.media = null
            }
            runCatching {
                old.release()
            }
        }
    }

    private fun startStreamInternal(
        link: StreamSource,
        targetPlayUrl: String,
        preferSoftware: Boolean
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
        currentVideoBitrateBps = 0
        detectedAudioTracks = emptyList()
        lastVlcTimeMs = -1L
        lastProgressWallMs = System.currentTimeMillis()
        currentQualityBadge = ""

        onBufferingChanged(true)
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
                if (pct >= 100f) {
                    lastProgressWallMs = System.currentTimeMillis()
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
                    }
                }
            }

            MediaPlayer.Event.Playing -> {
                lastProgressWallMs = System.currentTimeMillis()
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
                        }, 180L)
                        mainHandler.postDelayed({
                            if (!isReleased && playSeq.get() == seq && currentQualityBadge.isBlank()) {
                                refreshTracksFromPlayer(mp)
                            }
                        }, 900L)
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
            val vTrack = mp.currentVideoTrack
            if (vTrack != null && vTrack.height > 0) {
                currentQualityBadge = when {
                    vTrack.height >= 2160 -> "4K"
                    vTrack.height >= 1080 -> "FHD"
                    vTrack.height >= 720 -> "HD"
                    else -> "SD"
                }
                if (vTrack.bitrate > 0) {
                    currentVideoBitrateBps = vTrack.bitrate
                }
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
            onTracksUpdated(currentQualityBadge, emptyList(), detectedAudioTracks)
        }
    }

    private fun inferBadgeFromLabel(label: String): String {
        val u = label.uppercase(Locale.ROOT)
        return when {
            u.contains("4K") || u.contains("UHD") -> "4K"
            u.contains("FHD") || u.contains("1080") -> "FHD"
            u.contains("SD") || u.contains("LOW") -> "SD"
            else -> "HD"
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
                    preferSoftware = nextPreferSw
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
            startStreamInternal(nextLink, nextLink.url, preferSoftware = forceSoftwareDecoder)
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
        if (mp == null) {
            currentLink?.let {
                startStreamInternal(it, activePlayingUrl.ifBlank { it.url }, preferSoftware = useSwForThisAttempt)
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
                startStreamInternal(it, activePlayingUrl.ifBlank { it.url }, preferSoftware = useSwForThisAttempt)
            }
        }
    }

    fun isPlaying(): Boolean = !isUserPaused && (mediaPlayer?.isPlaying == true)

    fun getCurrentIndex(): Int = currentSourceIndex

    fun getSources(): List<StreamSource> = sourcesList

    fun release() {
        isReleased = true
        playSeq.incrementAndGet()
        retryJob?.cancel()
        cancelStallTimer()
        cancelFreezeWatchdog()
        attachedVideoLayout?.keepScreenOn = false
        val oldMp = mediaPlayer
        val oldVlc = libVlc
        mediaPlayer = null
        libVlc = null
        attachedVideoLayout = null

        runCatching {
            oldMp?.setEventListener(null)
            oldMp?.detachViews()
        }
        vlcCleanupExecutor.execute {
            runCatching { oldMp?.stop() }
            runCatching {
                oldMp?.media?.release()
                oldMp?.media = null
            }
            runCatching { oldMp?.release() }
            runCatching { oldVlc?.release() }
        }
    }
}