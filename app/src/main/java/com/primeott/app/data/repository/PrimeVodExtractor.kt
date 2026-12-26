package com.primeott.app.data.repository

import android.net.Uri
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.domain.model.VodItem
import com.primeott.app.presentation.player.PrimePlayerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class SeriesEpisode(
    val episodeNumber: Int,
    val name: String,
    val overview: String,
    val stillUrl: String,
    val runtime: Int
)

object PrimeVodExtractor {

    private const val TMDB_API_KEY = com.primeott.app.core.AppConfig.TMDB_API_KEY_ALT
    private const val TMDB_POSTER_BASE = "https://image.tmdb.org/t/p/w500"
    private const val TMDB_STILL_BASE = "https://image.tmdb.org/t/p/w300"
    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private const val SELECTION_CACHE_TTL_MS = 10 * 60 * 1000L
    private const val DIRECT_STREAM_CACHE_TTL_MS = 12 * 60 * 1000L

    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private enum class ContentProfile {
        TURKISH,
        KOREAN_ASIAN,
        ANIME,
        WESTERN_GLOBAL
    }

    private data class TmdbContentMeta(
        val imdbId: String,
        val originalLang: String,
        val originCountries: Set<String>,
        val profile: ContentProfile
    )

    data class SmartServerSelection(
        val servers: List<StreamSource>,
        val bestStartIndex: Int,
        val secondBestIndex: Int,
        val rankedWorkingIndices: List<Int>
    )

    private enum class ServerEngine {
        DIRECT_STREAM,
        VIXSRC,
        VIDEASY,
        VIDLINK,
        VIDFAST,
        AUTOEMBED,
        VIDSRC_CC,
        VIDSRC_ICU,
        MULTIEMBED,
        EMBEDSU,
        RIVESTREAM,
        GENERIC_EMBED
    }

    private data class ProbedServerResult(
        val originalIndex: Int,
        val source: StreamSource,
        val engine: ServerEngine,
        val isAlive: Boolean,
        val latencyMs: Long,
        val smartScore: Int
    )

    private val tmdbMetaCache = ConcurrentHashMap<String, TmdbContentMeta>()
    private val selectionCache = ConcurrentHashMap<String, Pair<Long, SmartServerSelection>>()
    private val fastDirectStreamCache = ConcurrentHashMap<String, Pair<Long, StreamSource>>()
    private val inFlightPrefetches = ConcurrentHashMap<String, Deferred<SmartServerSelection>>()

    // مشاركة نفس CookieJar و ConnectionPool الموسّع مع المشغل لتفادي 403 وتسريع استخراج الروابط
    private val fastClient: OkHttpClient = PrimePlayerEngine.vodOkHttpClient.newBuilder()
        .connectTimeout(2200, TimeUnit.MILLISECONDS)
        .readTimeout(2600, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun clearCaches() {
        selectionCache.clear()
        fastDirectStreamCache.clear()
    }

    private fun cleanId(tmdbId: String): String =
        tmdbId.replace("tmdb_movie_", "")
            .replace("tmdb_tv_", "")
            .replace("tmdb_", "")
            .trim()

    private fun buildCacheKey(tmdbId: String, isSeries: Boolean, season: Int, episode: Int): String =
        "${if (isSeries) "tv" else "m"}_${cleanId(tmdbId)}_${season}_$episode"

    private val fastDirectStreamQualityCache = ConcurrentHashMap<String, Int>()

    fun getCachedDirectStream(
        tmdbId: String,
        isSeries: Boolean = false,
        season: Int = 1,
        episode: Int = 1
    ): StreamSource? {
        val key = buildCacheKey(tmdbId, isSeries, season, episode)
        val entry = fastDirectStreamCache[key] ?: return null
        return if (System.currentTimeMillis() - entry.first < DIRECT_STREAM_CACHE_TTL_MS) {
            entry.second
        } else {
            fastDirectStreamCache.remove(key)
            fastDirectStreamQualityCache.remove(key)
            null
        }
    }

    fun cacheDirectStream(
        tmdbId: String,
        isSeries: Boolean,
        season: Int,
        episode: Int,
        source: StreamSource,
        knownMaxHeight: Int = 0
    ) {
        val key = buildCacheKey(tmdbId, isSeries, season, episode)
        val existingHeight = fastDirectStreamQualityCache[key] ?: 0
        // لا نستبدل رابط HD/FHD مخزّن في الكاش برابط SD أقل جودة
        if (existingHeight >= 720 && knownMaxHeight in 1..480) return
        fastDirectStreamCache[key] = System.currentTimeMillis() to source.copy(isDirectStream = true)
        if (knownMaxHeight > 0) {
            fastDirectStreamQualityCache[key] = knownMaxHeight
        }
    }

    fun evictCachedDirectStream(tmdbId: String, isSeries: Boolean, season: Int = 1, episode: Int = 1) {
        val key = buildCacheKey(tmdbId, isSeries, season, episode)
        fastDirectStreamCache.remove(key)
        fastDirectStreamQualityCache.remove(key)
    }

    /**
     * التسخين المسبق (Pre-Warm) فور الضغط على بطاقة الفيلم قبل اكتمال فتح صفحة التفاصيل
     * يوفّر 400ms–1200ms فيفتح الفيلم في جزء من الثانية!
     */
    fun prefetchForVod(vod: VodItem, season: Int = 1, episode: Int = 1) {
        val clean = cleanId(vod.id)
        if (clean.isEmpty() || clean == "0") return
        val key = buildCacheKey(clean, vod.isSeries, season, episode)
        selectionCache[key]?.let { (ts, _) ->
            if (System.currentTimeMillis() - ts < SELECTION_CACHE_TTL_MS) return
        }
        if (inFlightPrefetches[key]?.isActive == true) return

        val deferred = prefetchScope.async {
            runCatching {
                fetchSmartPanelSelectionInternal(
                    cleanTmdbId = clean,
                    imdbId = "",
                    title = vod.title,
                    isSeries = vod.isSeries,
                    season = season,
                    episode = episode,
                    onFastestDirectReady = { _, src ->
                        fastDirectStreamCache[key] = System.currentTimeMillis() to src.copy(isDirectStream = true)
                    },
                    onServersListReady = { _, _, _ -> }
                )
            }.getOrElse {
                SmartServerSelection(emptyList(), 0, 0, emptyList())
            }
        }
        inFlightPrefetches[key] = deferred
        prefetchScope.launch {
            deferred.invokeOnCompletion { inFlightPrefetches.remove(key, deferred) }
        }
    }

    private fun httpGetFast(url: String, referer: String = "", customHeaders: Map<String, String> = emptyMap()): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "*/*")
        if (referer.isNotEmpty()) {
            builder.header("Referer", referer)
            runCatching {
                val u = Uri.parse(referer)
                if (!u.scheme.isNullOrEmpty() && !u.host.isNullOrEmpty()) {
                    builder.header("Origin", "${u.scheme}://${u.host}")
                }
            }
        }
        customHeaders.forEach { (k, v) -> builder.header(k, v) }
        fastClient.newCall(builder.build()).execute().use { res ->
            if (!res.isSuccessful) return ""
            return res.body?.string() ?: ""
        }
    }

    private fun verifyDirectStreamAlive(source: StreamSource): Boolean {
        return try {
            val isM3u8 = source.url.contains(".m3u8", true) ||
                    source.url.contains("/playlist/", true) ||
                    source.url.contains("master.txt", true)
            val reqBuilder = Request.Builder()
                .url(source.url)
                .header("User-Agent", source.userAgent.ifBlank { BROWSER_UA })
            if (!isM3u8) {
                reqBuilder.header("Range", "bytes=0-1024")
            }
            if (source.referer.isNotBlank()) {
                reqBuilder.header("Referer", source.referer)
            }
            if (source.origin.isNotBlank()) {
                reqBuilder.header("Origin", source.origin)
            }
            fastClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code !in 200..299 && resp.code != 206) return false
                val ct = (resp.header("Content-Type") ?: "").lowercase(Locale.ROOT)
                if (ct.contains("text/html")) return false
                val peek = resp.body?.source()?.let { src ->
                    src.request(512)
                    src.buffer.clone().readUtf8(minOf(512L, src.buffer.size))
                }.orEmpty().trimStart()
                if (peek.startsWith("<!DOCTYPE", true) || peek.startsWith("<html", true)) {
                    return false
                }
                if (isM3u8) {
                    return peek.contains("#EXTM3U", ignoreCase = true)
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun resolveTmdbContentMeta(cleanTmdbId: String, passedImdbId: String, isSeries: Boolean): TmdbContentMeta {
        val cacheKey = "${if (isSeries) "tv" else "movie"}_$cleanTmdbId"
        tmdbMetaCache[cacheKey]?.let { cached ->
            if (passedImdbId.isNotBlank() && cached.imdbId.isBlank()) {
                return cached.copy(imdbId = passedImdbId)
            }
            return cached
        }

        var resolvedImdb = passedImdbId.trim()
        var origLang = "en"
        val countries = mutableSetOf<String>()

        try {
            val typePath = if (isSeries) "tv" else "movie"
            val apiUrl = "https://api.themoviedb.org/3/$typePath/$cleanTmdbId?api_key=$TMDB_API_KEY&append_to_response=external_ids"
            val raw = httpGetFast(apiUrl)
            if (raw.isNotEmpty()) {
                val json = JSONObject(raw)
                origLang = json.optString("original_language", "en").lowercase(Locale.ROOT)
                if (resolvedImdb.isBlank()) {
                    resolvedImdb = json.optString("imdb_id", "").takeIf { it.startsWith("tt") }.orEmpty()
                }
                val extObj = json.optJSONObject("external_ids")
                if (resolvedImdb.isBlank() && extObj != null) {
                    resolvedImdb = extObj.optString("imdb_id", "").takeIf { it.startsWith("tt") }.orEmpty()
                }
                val cArr = json.optJSONArray("origin_country")
                if (cArr != null) {
                    for (i in 0 until cArr.length()) {
                        countries.add(cArr.optString(i, "").uppercase(Locale.ROOT))
                    }
                }
            }
        } catch (_: Exception) {}

        val profile = when {
            origLang == "tr" || "TR" in countries -> ContentProfile.TURKISH
            origLang in setOf("ko", "zh", "cn", "th", "vi", "tl", "id") ||
                    countries.any { it in setOf("KR", "CN", "TW", "HK", "TH") } -> ContentProfile.KOREAN_ASIAN
            origLang == "ja" || "JP" in countries -> ContentProfile.ANIME
            else -> ContentProfile.WESTERN_GLOBAL
        }

        return TmdbContentMeta(
            imdbId = resolvedImdb,
            originalLang = origLang,
            originCountries = countries,
            profile = profile
        ).also { tmdbMetaCache[cacheKey] = it }
    }

    private fun detectServerEngine(url: String, isDirect: Boolean): ServerEngine {
        if (isDirect) return ServerEngine.DIRECT_STREAM
        val lower = url.lowercase(Locale.ROOT)
        return when {
            lower.contains("vixsrc") -> ServerEngine.VIXSRC
            lower.contains("videasy") -> ServerEngine.VIDEASY
            lower.contains("vidlink") -> ServerEngine.VIDLINK
            lower.contains("vidfast") -> ServerEngine.VIDFAST
            lower.contains("autoembed") -> ServerEngine.AUTOEMBED
            lower.contains("vidsrc.cc") -> ServerEngine.VIDSRC_CC
            lower.contains("vidsrc") -> ServerEngine.VIDSRC_ICU
            lower.contains("multiembed") || lower.contains("superembed") -> ServerEngine.MULTIEMBED
            lower.contains("embed.su") -> ServerEngine.EMBEDSU
            lower.contains("rivestream") -> ServerEngine.RIVESTREAM
            else -> ServerEngine.GENERIC_EMBED
        }
    }

    private fun computeEngineAffinityForProfile(engine: ServerEngine, profile: ContentProfile): Int {
        if (engine == ServerEngine.DIRECT_STREAM) return 1200
        return when (profile) {
            ContentProfile.WESTERN_GLOBAL -> when (engine) {
                ServerEngine.VIDFAST -> 1020
                ServerEngine.VIDLINK -> 990
                ServerEngine.VIXSRC -> 970
                ServerEngine.VIDEASY -> 930
                ServerEngine.VIDSRC_CC -> 880
                ServerEngine.AUTOEMBED -> 840
                ServerEngine.EMBEDSU -> 800
                ServerEngine.VIDSRC_ICU -> 760
                ServerEngine.MULTIEMBED -> 720
                ServerEngine.RIVESTREAM -> 700
                else -> 620
            }
            ContentProfile.KOREAN_ASIAN -> when (engine) {
                ServerEngine.VIDEASY -> 990
                ServerEngine.VIDLINK -> 970
                ServerEngine.VIDFAST -> 940
                ServerEngine.VIDSRC_CC -> 910
                ServerEngine.EMBEDSU -> 870
                ServerEngine.RIVESTREAM -> 830
                ServerEngine.AUTOEMBED -> 800
                ServerEngine.MULTIEMBED -> 770
                ServerEngine.VIDSRC_ICU -> 740
                ServerEngine.VIXSRC -> 600
                else -> 620
            }
            ContentProfile.TURKISH -> when (engine) {
                ServerEngine.AUTOEMBED -> 990
                ServerEngine.VIDEASY -> 960
                ServerEngine.VIDLINK -> 930
                ServerEngine.VIDFAST -> 910
                ServerEngine.MULTIEMBED -> 880
                ServerEngine.VIDSRC_ICU -> 840
                ServerEngine.VIDSRC_CC -> 810
                ServerEngine.RIVESTREAM -> 780
                ServerEngine.EMBEDSU -> 750
                ServerEngine.VIXSRC -> 600
                else -> 620
            }
            ContentProfile.ANIME -> when (engine) {
                ServerEngine.VIDLINK -> 990
                ServerEngine.VIDEASY -> 970
                ServerEngine.VIDFAST -> 940
                ServerEngine.VIDSRC_CC -> 910
                ServerEngine.EMBEDSU -> 880
                ServerEngine.AUTOEMBED -> 830
                ServerEngine.VIXSRC -> 620
                else -> 620
            }
        }
    }

    private fun enrichPanelServersPreservingOrder(
        panelServers: List<StreamSource>,
        cleanTmdbId: String,
        meta: TmdbContentMeta,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): List<StreamSource> {
        val imdb = meta.imdbId
        val targetId = imdb.ifBlank { cleanTmdbId }

        val fallbackEnginePool = listOf(
            "https://vidfast.pro".let { host ->
                if (isSeries) "$host/tv/$targetId/$season/$episode?autoPlay=true&theme=E50914&sub=ar" else "$host/movie/$targetId?autoPlay=true&theme=E50914&sub=ar"
            },
            "https://vidlink.pro".let { host ->
                if (isSeries) "$host/tv/$cleanTmdbId/$season/$episode?autoplay=true" else "$host/movie/$cleanTmdbId?autoplay=true"
            },
            "https://vixsrc.to".let { host ->
                if (isSeries) "$host/tv/$cleanTmdbId/$season/$episode" else "$host/movie/$cleanTmdbId"
            },
            "https://player.videasy.net".let { host ->
                if (isSeries) "$host/tv/$cleanTmdbId/$season/$episode?autoPlay=true" else "$host/movie/$cleanTmdbId?autoPlay=true"
            },
            "https://vidsrc.cc".let { host ->
                if (isSeries) "$host/v2/embed/tv/$cleanTmdbId/$season/$episode?autoPlay=true" else "$host/v2/embed/movie/$cleanTmdbId?autoPlay=true"
            },
            "https://player.autoembed.cc".let { host ->
                if (isSeries) "$host/embed/tv/$cleanTmdbId/$season/$episode?autoplay=true" else "$host/embed/movie/$cleanTmdbId?autoplay=true"
            },
            "https://embed.su".let { host ->
                if (isSeries) "$host/embed/tv/$cleanTmdbId/$season/$episode" else "$host/embed/movie/$cleanTmdbId"
            },
            "https://multiembed.mov".let { host ->
                if (isSeries) {
                    if (imdb.isNotBlank()) "$host/directstream.php?video_id=$imdb&s=$season&e=$episode"
                    else "$host/directstream.php?video_id=$cleanTmdbId&tmdb=1&s=$season&e=$episode"
                } else {
                    if (imdb.isNotBlank()) "$host/directstream.php?video_id=$imdb"
                    else "$host/directstream.php?video_id=$cleanTmdbId&tmdb=1"
                }
            }
        )

        if (panelServers.isEmpty()) {
            return fallbackEnginePool.mapIndexed { idx, u ->
                val origin = runCatching { val p = Uri.parse(u); "${p.scheme}://${p.host}" }.getOrDefault("https://vidfast.pro")
                StreamSource(
                    label = "REYZO ${idx + 1}",
                    url = u,
                    referer = "$origin/",
                    origin = origin,
                    userAgent = BROWSER_UA,
                    isDirectStream = false
                )
            }
        }

        // حجز جميع الروابط السليمة القادمة من البانل أولاً حتى لا يسرق سيرفر معطّل (مثل netnaija في REYZO 3) رابط REYZO 4 (vidlink)!
        val reservedUrls = HashSet<String>()
        panelServers.forEach { srv ->
            if (srv.url.isNotBlank() && !srv.url.contains("netnaija", ignoreCase = true)) {
                reservedUrls.add(srv.url)
            }
        }

        val seenUrls = HashSet<String>()
        var poolCursor = 0

        fun nextUnusedFallbackUrl(): String {
            while (poolCursor < fallbackEnginePool.size) {
                val candidate = fallbackEnginePool[poolCursor++]
                if (candidate !in reservedUrls && seenUrls.add(candidate)) {
                    reservedUrls.add(candidate)
                    return candidate
                }
            }
            return fallbackEnginePool.first()
        }

        return panelServers.mapIndexed { idx, srv ->
            val cleanLabel = srv.label.trim().ifEmpty { "REYZO ${idx + 1}" }
            val isBrokenOrPromo = srv.url.isBlank() ||
                    srv.url.contains("netnaija", ignoreCase = true) ||
                    !seenUrls.add(srv.url)

            if (srv.isDirectStream && !isBrokenOrPromo) {
                srv.copy(label = cleanLabel)
            } else if (isBrokenOrPromo) {
                val replacementUrl = nextUnusedFallbackUrl()
                val origin = runCatching {
                    val p = Uri.parse(replacementUrl)
                    "${p.scheme}://${p.host}"
                }.getOrDefault("https://player.videasy.net")
                srv.copy(
                    label = cleanLabel,
                    url = replacementUrl,
                    referer = "$origin/",
                    origin = origin,
                    userAgent = BROWSER_UA,
                    isDirectStream = false
                )
            } else {
                val origin = srv.origin.ifBlank {
                    runCatching {
                        val p = Uri.parse(srv.url)
                        "${p.scheme}://${p.host}"
                    }.getOrDefault("")
                }
                srv.copy(
                    label = cleanLabel,
                    referer = srv.referer.ifBlank { if (origin.isNotEmpty()) "$origin/" else "" },
                    origin = origin,
                    userAgent = srv.userAgent.ifBlank { BROWSER_UA }
                )
            }
        }
    }

    private fun quickProbeEmbedAliveAndLatency(source: StreamSource): Pair<Boolean, Long> {
        val t0 = System.currentTimeMillis()
        return try {
            val reqBuilder = Request.Builder()
                .url(source.url)
                .header("User-Agent", source.userAgent.ifBlank { BROWSER_UA })
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            if (source.referer.isNotBlank()) {
                reqBuilder.header("Referer", source.referer)
            }
            fastClient.newCall(reqBuilder.build()).execute().use { resp ->
                val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                if (resp.code in listOf(404, 410, 500, 502, 503, 520, 521, 522)) {
                    return false to elapsed
                }
                val sample = resp.body?.source()?.let { src ->
                    src.request(1024)
                    src.buffer.clone().readUtf8(minOf(1024L, src.buffer.size))
                }.orEmpty().lowercase(Locale.ROOT)

                val isDeadMsg = sample.length in 1..600 && (
                        sample.contains("404 not found") ||
                                sample.contains("video not found") ||
                                sample.contains("media is unavailable") ||
                                sample.contains("no sources found") ||
                                sample.contains("file was deleted")
                        )
                (!isDeadMsg) to elapsed
            }
        } catch (_: Exception) {
            false to 2200L
        }
    }

    suspend fun fetchActorCredits(actorId: String): List<VodItem> = withContext(Dispatchers.IO) {
        val list = ArrayList<VodItem>()
        try {
            val url = "https://api.themoviedb.org/3/person/$actorId/combined_credits?api_key=$TMDB_API_KEY&language=en-US"
            val root = JSONObject(httpGetFast(url))
            val castArr = root.optJSONArray("cast") ?: JSONArray()
            val seen = HashSet<String>()

            for (i in 0 until castArr.length()) {
                val obj = castArr.optJSONObject(i) ?: continue
                val id = obj.optInt("id", 0).toString()
                if (id == "0" || seen.contains(id)) continue
                val posterPath = obj.optString("poster_path", "")
                if (posterPath.isEmpty() || posterPath == "null") continue
                if (obj.optInt("vote_count", 0) < 25) continue

                val isTv = obj.optString("media_type", "movie") == "tv"
                val date = if (isTv) obj.optString("first_air_date", "") else obj.optString("release_date", "")
                if (date.isEmpty() || date > "2026-12-31") continue

                seen.add(id)
                val title = if (isTv) {
                    obj.optString("name").ifEmpty { obj.optString("original_name", "Series") }
                } else {
                    obj.optString("title").ifEmpty { obj.optString("original_title", "Movie") }
                }
                val rating = String.format(Locale.US, "%.1f", obj.optDouble("vote_average", 7.4))
                val year = if (date.length >= 4) date.take(4) else "2024"
                val overview = obj.optString("overview", "")

                list.add(
                    VodItem(
                        id = id,
                        title = title,
                        category = if (isTv) "Series" else "Movie",
                        rating = rating,
                        year = year,
                        posterUrl = "$TMDB_POSTER_BASE$posterPath",
                        streamUrls = emptyList(),
                        isSeries = isTv,
                        description = overview
                    )
                )
                if (list.size >= 35) break
            }
        } catch (_: Exception) {}
        return@withContext list
    }

    suspend fun fetchSeasonEpisodes(seriesTmdbId: String, seasonNumber: Int): List<SeriesEpisode> = withContext(Dispatchers.IO) {
        val list = ArrayList<SeriesEpisode>()
        try {
            val cleanId = seriesTmdbId.filter { it.isDigit() }.ifEmpty { seriesTmdbId }
            val url = "https://api.themoviedb.org/3/tv/$cleanId/season/$seasonNumber?api_key=$TMDB_API_KEY&language=en-US"
            val root = JSONObject(httpGetFast(url))
            val epArr = root.optJSONArray("episodes") ?: JSONArray()
            for (i in 0 until epArr.length()) {
                val e = epArr.optJSONObject(i) ?: continue
                val epNum = e.optInt("episode_number", i + 1)
                val name = e.optString("name", "Episode $epNum")
                val overview = e.optString("overview", "")
                val stillPath = e.optString("still_path", "")
                val stillUrl = if (stillPath.isNotEmpty() && stillPath != "null") "$TMDB_STILL_BASE$stillPath" else ""
                val runtime = e.optInt("runtime", 45)
                list.add(SeriesEpisode(epNum, name, overview, stillUrl, runtime))
            }
        } catch (_: Exception) {}
        return@withContext list
    }

    private fun normalizePanelServerUrl(
        rawUrl: String,
        cleanTmdbId: String,
        imdbId: String,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): String {
        var u = rawUrl.trim()
        if (u.isEmpty()) return u

        if (u.contains("vidfast.vc", ignoreCase = true) || u.contains("vidfast.to", ignoreCase = true)) {
            u = u.replace("vidfast.vc", "vidfast.pro", ignoreCase = true)
                .replace("vidfast.to", "vidfast.pro", ignoreCase = true)
        }

        val targetId = imdbId.ifBlank { cleanTmdbId }
        val lower = u.lowercase(Locale.ROOT)
        return when {
            lower.contains("vixsrc.to") -> {
                if (isSeries) "https://vixsrc.to/tv/$cleanTmdbId/$season/$episode"
                else "https://vixsrc.to/movie/$cleanTmdbId"
            }
            lower.contains("videasy.net") -> {
                if (isSeries) "https://player.videasy.net/tv/$cleanTmdbId/$season/$episode?autoPlay=true"
                else "https://player.videasy.net/movie/$cleanTmdbId?autoPlay=true"
            }
            lower.contains("vidlink.pro") -> {
                if (isSeries) "https://vidlink.pro/tv/$cleanTmdbId/$season/$episode?autoplay=true"
                else "https://vidlink.pro/movie/$cleanTmdbId?autoplay=true"
            }
            lower.contains("vidfast.pro") -> {
                if (isSeries) "https://vidfast.pro/tv/$targetId/$season/$episode?autoPlay=true&theme=E50914&sub=ar"
                else "https://vidfast.pro/movie/$targetId?autoPlay=true&theme=E50914&sub=ar"
            }
            lower.contains("vidsrc.cc") -> {
                if (isSeries) "https://vidsrc.cc/v2/embed/tv/$cleanTmdbId/$season/$episode?autoPlay=true"
                else "https://vidsrc.cc/v2/embed/movie/$cleanTmdbId?autoPlay=true"
            }
            (lower.contains("vidsrc.to") || lower.contains("vidsrc.icu") || lower.contains("vidsrc.pro") || lower.contains("vidsrc.xyz")) -> {
                val host = runCatching {
                    val parsed = Uri.parse(u)
                    "${parsed.scheme}://${parsed.host}"
                }.getOrDefault("https://vidsrc.icu")
                if (isSeries) "$host/embed/tv/$targetId/$season/$episode"
                else "$host/embed/movie/$targetId"
            }
            lower.contains("embed.su") -> {
                if (isSeries) "https://embed.su/embed/tv/$cleanTmdbId/$season/$episode"
                else "https://embed.su/embed/movie/$cleanTmdbId"
            }
            lower.contains("autoembed.cc") -> {
                if (isSeries) "https://player.autoembed.cc/embed/tv/$cleanTmdbId/$season/$episode?autoplay=true"
                else "https://player.autoembed.cc/embed/movie/$cleanTmdbId?autoplay=true"
            }
            lower.contains("multiembed.mov") || lower.contains("superembed") -> {
                if (isSeries) {
                    if (imdbId.isNotBlank()) "https://multiembed.mov/directstream.php?video_id=$imdbId&s=$season&e=$episode"
                    else "https://multiembed.mov/directstream.php?video_id=$cleanTmdbId&tmdb=1&s=$season&e=$episode"
                } else {
                    if (imdbId.isNotBlank()) "https://multiembed.mov/directstream.php?video_id=$imdbId"
                    else "https://multiembed.mov/directstream.php?video_id=$cleanTmdbId&tmdb=1"
                }
            }
            lower.contains("rivestream.org") -> {
                if (isSeries) "https://rivestream.org/embed?type=tv&id=$cleanTmdbId&season=$season&episode=$episode"
                else "https://rivestream.org/embed?type=movie&id=$cleanTmdbId"
            }
            else -> u
        }
    }

    /**
     * استخراج فائق السرعة مع:
     * 1) فحص الكاش أولاً (0ms)
     * 2) الانضمام للتسخين المسبق الجاري (in-flight prefetch)
     * 3) سباق فوري لـ VixSrc Direct M3U8 في اللحظة t=0 بالتوازي مع Cloudflare Panel بدون انتظار!
     * 4) إطلاق قائمة السيرفرات فوراً عبر onServersListReady بمجرد عودة الـ Panel دون حجز المشغل
     */
    suspend fun fetchSmartPanelSelection(
        tmdbId: String,
        imdbId: String = "",
        title: String = "",
        isSeries: Boolean = false,
        season: Int = 1,
        episode: Int = 1,
        onFastestDirectReady: (Int, StreamSource) -> Unit = { _, _ -> },
        onServersListReady: (List<StreamSource>, Int, Int) -> Unit = { _, _, _ -> }
    ): SmartServerSelection {
        val cleanTmdbId = cleanId(tmdbId)
        if (OttRepository.isVodHidden(cleanTmdbId, isSeries)) {
            return SmartServerSelection(emptyList(), 0, 0, emptyList())
        }
        val cacheKey = buildCacheKey(cleanTmdbId, isSeries, season, episode)

        // 0. فحص الكاش الفوري (0ms)
        getCachedDirectStream(cleanTmdbId, isSeries, season, episode)?.let { cachedDirect ->
            onFastestDirectReady(0, cachedDirect)
        }
        selectionCache[cacheKey]?.let { (ts, cachedSelection) ->
            if (System.currentTimeMillis() - ts < SELECTION_CACHE_TTL_MS && cachedSelection.servers.isNotEmpty()) {
                val directIdx = cachedSelection.servers.indexOfFirst { it.isDirectStream }
                if (directIdx != -1) {
                    onFastestDirectReady(directIdx, cachedSelection.servers[directIdx])
                }
                onServersListReady(
                    cachedSelection.servers,
                    cachedSelection.bestStartIndex,
                    cachedSelection.secondBestIndex
                )
                return cachedSelection
            }
        }

        // 1. إذا كان هناك Prefetch قيد التشغيل عند نقر الكرت، ننتظره بدلاً من تكرار الطلبات
        inFlightPrefetches[cacheKey]?.let { activeDeferred ->
            val prefetched = runCatching { activeDeferred.await() }.getOrNull()
            if (prefetched != null && prefetched.servers.isNotEmpty()) {
                val directIdx = prefetched.servers.indexOfFirst { it.isDirectStream }
                if (directIdx != -1) {
                    onFastestDirectReady(directIdx, prefetched.servers[directIdx])
                }
                onServersListReady(
                    prefetched.servers,
                    prefetched.bestStartIndex,
                    prefetched.secondBestIndex
                )
                return prefetched
            }
        }

        return fetchSmartPanelSelectionInternal(
            cleanTmdbId = cleanTmdbId,
            imdbId = imdbId,
            title = title,
            isSeries = isSeries,
            season = season,
            episode = episode,
            onFastestDirectReady = onFastestDirectReady,
            onServersListReady = onServersListReady
        )
    }

    private suspend fun fetchSmartPanelSelectionInternal(
        cleanTmdbId: String,
        imdbId: String,
        title: String,
        isSeries: Boolean,
        season: Int,
        episode: Int,
        onFastestDirectReady: (Int, StreamSource) -> Unit,
        onServersListReady: (List<StreamSource>, Int, Int) -> Unit
    ): SmartServerSelection = coroutineScope {
        if (OttRepository.isVodHidden(cleanTmdbId, isSeries)) {
            return@coroutineScope SmartServerSelection(emptyList(), 0, 0, emptyList())
        }
        val cacheKey = buildCacheKey(cleanTmdbId, isSeries, season, episode)
        val fastestDispatched = AtomicBoolean(false)
        val vodHiddenByServer = AtomicBoolean(false)

        // أ. سباق فوري t=0ms على VixSrc Direct M3U8 بدون انتظار Panel أو TMDB!
        val speculativeVixSrcDeferred = async(Dispatchers.IO) {
            val vixUrl = if (isSeries) "https://vixsrc.to/tv/$cleanTmdbId/$season/$episode"
            else "https://vixsrc.to/movie/$cleanTmdbId"
            val specSource = StreamSource(
                label = "REYZO 1",
                url = vixUrl,
                referer = "https://vixsrc.to/",
                origin = "https://vixsrc.to",
                userAgent = BROWSER_UA,
                isDirectStream = false
            )
            withTimeoutOrNull(1450L) {
                tryExtractM3u8FromAdminServer(specSource)
            }?.also { extracted ->
                if (!vodHiddenByServer.get()) {
                    fastDirectStreamCache[cacheKey] = System.currentTimeMillis() to extracted
                    if (fastestDispatched.compareAndSet(false, true)) {
                        onFastestDirectReady(-1, extracted)
                    }
                }
            }
        }

        val metaDeferred = async(Dispatchers.IO) {
            withTimeoutOrNull(1800L) {
                resolveTmdbContentMeta(cleanTmdbId, imdbId, isSeries)
            } ?: TmdbContentMeta(imdbId, "en", emptySet(), ContentProfile.WESTERN_GLOBAL)
        }

        val rawPanelDeferred = async(Dispatchers.IO) {
            withTimeoutOrNull(2400L) {
                val list = ArrayList<StreamSource>()
                try {
                    val typeStr = if (isSeries) "tv" else "movie"
                    val encTitle = URLEncoder.encode(title, "UTF-8")
                    val query = "/api/v2/vod-stream?tmdb_id=$cleanTmdbId&imdb_id=$imdbId&type=$typeStr&s=$season&e=$episode&title=$encTitle"
                    val primaryUrl = "${com.primeott.app.core.AppConfig.REYZO_API_URL.trimEnd('/')}$query"
                    val rawJson = runCatching { httpGetFast(primaryUrl) }.getOrDefault("")
                    if (rawJson.isNotEmpty()) {
                        val root = JSONObject(rawJson)
                        if (root.optBoolean("hidden", false) || root.optString("status") == "hidden") {
                            vodHiddenByServer.set(true)
                            return@withTimeoutOrNull list
                        }
                        val arr = root.optJSONArray("streams") ?: JSONArray()
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val rawUrl = o.optString("url", "").trim()
                            if (rawUrl.isEmpty()) continue
                            val srvName = o.optString("server_name", o.optString("label", "REYZO ${i + 1}"))
                            list.add(
                                StreamSource(
                                    label = srvName,
                                    url = rawUrl,
                                    referer = o.optString("referer", ""),
                                    origin = o.optString("origin", ""),
                                    userAgent = o.optString("user_agent", BROWSER_UA),
                                    isDirectStream = o.optBoolean("is_direct", false)
                                )
                            )
                        }
                    }
                } catch (_: Exception) {}
                list
            } ?: emptyList()
        }

        val meta = metaDeferred.await()
        val rawStreams = rawPanelDeferred.await()
        if (vodHiddenByServer.get()) {
            return@coroutineScope SmartServerSelection(emptyList(), 0, 0, emptyList())
        }
        val normalizedPanelList = rawStreams.map { srv ->
            srv.copy(
                url = normalizePanelServerUrl(
                    rawUrl = srv.url,
                    cleanTmdbId = cleanTmdbId,
                    imdbId = meta.imdbId,
                    isSeries = isSeries,
                    season = season,
                    episode = episode
                )
            )
        }

        val enrichedPanelServers = enrichPanelServersPreservingOrder(
            panelServers = normalizedPanelList,
            cleanTmdbId = cleanTmdbId,
            meta = meta,
            isSeries = isSeries,
            season = season,
            episode = episode
        )

        if (enrichedPanelServers.isEmpty()) {
            return@coroutineScope SmartServerSelection(emptyList(), 0, 0, emptyList())
        }

        // إطلاق أي رابط مباشر من الـ Panel فوراً بدون انتظار التحقق المزدوج
        enrichedPanelServers.forEachIndexed { idx, srv ->
            if (srv.isDirectStream && fastestDispatched.compareAndSet(false, true)) {
                fastDirectStreamCache[cacheKey] = System.currentTimeMillis() to srv
                onFastestDirectReady(idx, srv)
            }
        }

        // حساب الترتيب المبدئي بالـ Affinity لأفضل سيرفرات FHD + ترجمة (VidFast / VidLink / VixSrc / Videasy)
        val initialAffinityOrder = enrichedPanelServers.indices.sortedByDescending { idx ->
            val s = enrichedPanelServers[idx]
            computeEngineAffinityForProfile(detectServerEngine(s.url, s.isDirectStream), meta.profile)
        }
        val initialBest = initialAffinityOrder.firstOrNull() ?: 0
        val initialSecond = initialAffinityOrder.firstOrNull { it != initialBest } ?: initialBest

        // إبلاغ الواجهة بقائمة السيرفرات فوراً ليبدأ WebView Sniffer السريع بالتوازي إذا لم ينجح الاستخراج المباشر
        onServersListReady(enrichedPanelServers, initialBest, initialSecond)

        val specVixResult = speculativeVixSrcDeferred.await()

        // فحص واستخراج سريع بالتوازي مع سقف زمني ضيق جداً (850ms) حتى لا نؤخر المشغل أبداً
        val probedResults = enrichedPanelServers.mapIndexed { idx, srv ->
            async(Dispatchers.IO) {
                val initialEngine = detectServerEngine(srv.url, srv.isDirectStream)
                val t0 = System.currentTimeMillis()

                if (srv.isDirectStream) {
                    if (fastestDispatched.compareAndSet(false, true)) {
                        fastDirectStreamCache[cacheKey] = System.currentTimeMillis() to srv
                        onFastestDirectReady(idx, srv)
                    }
                    return@async ProbedServerResult(idx, srv, ServerEngine.DIRECT_STREAM, true, 10L, 2000)
                }

                // إعادة استخدام نتيجة VixSrc المستخرجة في اللحظة t=0 بدون طلب HTTP ثاني!
                if (initialEngine == ServerEngine.VIXSRC) {
                    if (specVixResult != null) {
                        val labeled = specVixResult.copy(label = srv.label)
                        fastDirectStreamCache[cacheKey] = System.currentTimeMillis() to labeled
                        if (fastestDispatched.compareAndSet(false, true)) {
                            onFastestDirectReady(idx, labeled)
                        }
                        return@async ProbedServerResult(idx, labeled, ServerEngine.DIRECT_STREAM, true, 120L, 1950)
                    }
                    // إذا حظر Cloudflare طلب OkHttp المباشر على VixSrc، يبقى السيرفر صالحاً بجودة FHD داخل WebView!
                    val vixAffinity = computeEngineAffinityForProfile(initialEngine, meta.profile)
                    return@async ProbedServerResult(idx, srv, initialEngine, true, 350L, vixAffinity)
                }

                val isFastHtmlExtractor = initialEngine == ServerEngine.VIDSRC_ICU ||
                        initialEngine == ServerEngine.MULTIEMBED

                if (isFastHtmlExtractor && !fastestDispatched.get()) {
                    val extracted = withTimeoutOrNull(1150L) {
                        tryExtractM3u8FromAdminServer(srv)
                    }
                    val latency = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                    if (extracted != null) {
                        fastDirectStreamCache[cacheKey] = System.currentTimeMillis() to extracted
                        if (fastestDispatched.compareAndSet(false, true)) {
                            onFastestDirectReady(idx, extracted)
                        }
                        val score = 1850 - (latency / 10).toInt()
                        return@async ProbedServerResult(idx, extracted, ServerEngine.DIRECT_STREAM, true, latency, score)
                    }
                }

                val baseAffinity = computeEngineAffinityForProfile(initialEngine, meta.profile)
                // إذا تم العثور على بث مباشر شغّال بالفعل، لا نضيع شبكة الجهاز في عمل probe لكل السيرفرات الأخرى
                if (fastestDispatched.get()) {
                    return@async ProbedServerResult(idx, srv, initialEngine, true, 300L, baseAffinity)
                }

                val (alive, latency) = withTimeoutOrNull(850L) {
                    quickProbeEmbedAliveAndLatency(srv)
                } ?: (true to 850L)

                val speedBonus = ((1000L - latency.coerceAtMost(1000L)) / 6L).toInt()
                val finalScore = if (alive) baseAffinity + speedBonus else -800
                ProbedServerResult(idx, srv, initialEngine, alive, latency, finalScore)
            }
        }.awaitAll()

        val finalServersInPanelOrder = probedResults
            .sortedBy { it.originalIndex }
            .map { it.source }

        val rankedAlive = probedResults
            .filter { it.isAlive && it.smartScore > 0 }
            .sortedByDescending { it.smartScore }
            .map { it.originalIndex }

        val finalRankedIndices = if (rankedAlive.isNotEmpty()) {
            rankedAlive + probedResults.map { it.originalIndex }.filter { it !in rankedAlive }
        } else {
            probedResults.sortedByDescending { it.smartScore }.map { it.originalIndex }
        }

        val bestIdx = finalRankedIndices.firstOrNull() ?: 0
        val secondIdx = finalRankedIndices.getOrNull(1) ?: bestIdx

        SmartServerSelection(
            servers = finalServersInPanelOrder,
            bestStartIndex = bestIdx,
            secondBestIndex = secondIdx,
            rankedWorkingIndices = finalRankedIndices
        ).also { result ->
            selectionCache[cacheKey] = System.currentTimeMillis() to result
        }
    }

    suspend fun fetchPanelConfiguredServers(
        tmdbId: String,
        imdbId: String = "",
        title: String = "",
        isSeries: Boolean = false,
        season: Int = 1,
        episode: Int = 1,
        onFastestDirectReady: (StreamSource) -> Unit = {}
    ): List<StreamSource> {
        val selection = fetchSmartPanelSelection(
            tmdbId = tmdbId,
            imdbId = imdbId,
            title = title,
            isSeries = isSeries,
            season = season,
            episode = episode,
            onFastestDirectReady = { _, src -> onFastestDirectReady(src) }
        )
        return selection.servers
    }

    private fun tryExtractM3u8FromAdminServer(srv: StreamSource): StreamSource? {
        if (srv.url.contains("netnaija", ignoreCase = true)) {
            return null
        }
        try {
            val html = httpGetFast(srv.url, srv.referer)
            if (html.isEmpty()) return null

            val lowerHtml = html.lowercase(Locale.ROOT)
            if ((lowerHtml.contains("not found") || lowerHtml.contains("404")) && lowerHtml.length < 1800) {
                return null
            }

            // 1. فحص VixSrc Master Playlist الفوري
            val urlMatch = Regex("""['"]?(https?://[^'"\s<>]+/playlist/\d+[^'"\s<>]*)['"]?""").find(html)
            val tokenMatch = Regex("""['"]?token['"]?\s*:\s*['"]([^'"]+)['"]""").find(html)
            val expiresMatch = Regex("""['"]?expires['"]?\s*:\s*['"]([^'"]+)['"]""").find(html)
            if (urlMatch != null && tokenMatch != null && expiresMatch != null) {
                val basePlaylist = urlMatch.groupValues[1]
                    .replace("\\/", "/")
                    .replace("?b=1&", "?")
                    .replace("&b=1", "")
                    .replace("?b=1", "")
                val sep = if (basePlaylist.contains("?")) "&" else "?"
                val finalM3u8 = "${basePlaylist}${sep}token=${tokenMatch.groupValues[1]}&expires=${expiresMatch.groupValues[1]}&h=1"
                return srv.copy(
                    url = finalM3u8,
                    referer = srv.url,
                    origin = "https://vixsrc.to",
                    userAgent = BROWSER_UA,
                    isDirectStream = true
                )
            }

            // 2. فحص روابط .m3u8 المباشرة الصالحة بدون placeholders
            val m3u8Regex = Regex("""https?://[^\s"'<>\\{}]+?\.m3u8[^\s"'<>\\{}]*""", RegexOption.IGNORE_CASE)
            m3u8Regex.findAll(html).forEach { m ->
                val link = m.value.replace("\\/", "/")
                if (!link.contains("promo", true) &&
                    !link.contains("trailer", true) &&
                    !link.contains("example.com", true)
                ) {
                    val hostOrigin = runCatching {
                        val u = Uri.parse(srv.url)
                        "${u.scheme}://${u.host}"
                    }.getOrDefault(srv.origin)
                    val candidate = srv.copy(
                        url = link,
                        referer = srv.referer.ifBlank { srv.url },
                        origin = srv.origin.ifBlank { hostOrigin },
                        userAgent = BROWSER_UA,
                        isDirectStream = true
                    )
                    if (verifyDirectStreamAlive(candidate)) {
                        return candidate
                    }
                }
            }

            // 3. فحص سلسلة VidSrc RCP -> ProRCP / SrcRCP
            val iframeRegex = Regex("""<iframe[^>]+src=['"]((?:https?:)?//[^'"]+/(?:rcp|embed)/[^'"]+)['"]""", RegexOption.IGNORE_CASE)
            val proRcpRegex = Regex("""['"](/(?:prorcp|srcrcp)/[A-Za-z0-9+/=_-]+)['"]""")
            val iframeMatch = iframeRegex.find(html)
            if (iframeMatch != null) {
                var rcpUrl = iframeMatch.groupValues[1]
                if (rcpUrl.startsWith("//")) rcpUrl = "https:$rcpUrl"
                val rcpHost = runCatching {
                    val u = Uri.parse(rcpUrl)
                    "${u.scheme}://${u.host}"
                }.getOrDefault("https://cloudnestra.com")
                val html2 = httpGetFast(rcpUrl, srv.url)
                m3u8Regex.find(html2)?.let { m ->
                    val candidate = srv.copy(
                        url = m.value.replace("\\/", "/"),
                        referer = "$rcpHost/",
                        origin = rcpHost,
                        userAgent = BROWSER_UA,
                        isDirectStream = true
                    )
                    if (verifyDirectStreamAlive(candidate)) return candidate
                }
                val proMatch = proRcpRegex.find(html2)
                if (proMatch != null) {
                    val html3 = httpGetFast("$rcpHost${proMatch.groupValues[1]}", rcpUrl)
                    m3u8Regex.find(html3)?.let { m ->
                        val link = m.value.replace("\\/", "/")
                        if (!link.contains("example.com")) {
                            val candidate = srv.copy(
                                url = link,
                                referer = "$rcpHost/",
                                origin = rcpHost,
                                userAgent = BROWSER_UA,
                                isDirectStream = true
                            )
                            if (verifyDirectStreamAlive(candidate)) return candidate
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }
}