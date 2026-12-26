@file:Suppress("SpellCheckingInspection")

package com.primeott.app.data.repository

import android.content.Context
import androidx.core.text.HtmlCompat
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.domain.model.*
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class HomeCatalogSections(
    val heroItems: List<VodItem>,
    val trendingToday: List<VodItem>,
    val popularMovies: List<VodItem>,
    val popularTvShows: List<VodItem>,
    val topRatedMovies: List<VodItem>,
    val topRatedTv: List<VodItem>,
    val turkishDrama: List<VodItem>,
    val koreanDrama: List<VodItem>,
    val actionMovies: List<VodItem>,
    val animeShows: List<VodItem>,
    val sciFiMovies: List<VodItem>,
    val documentaries: List<VodItem>
)

data class RoomSyncResult(
    val status: String,
    val room: WatchRoom?,
    val participants: List<RoomParticipant>,
    val messages: List<RoomChatMessage>,
    val errorMessage: String = "",
    val requirePassword: Boolean = false
)

object OttRepository {

    private const val TMDB_API_KEY = com.primeott.app.core.AppConfig.TMDB_API_KEY
    private const val TMDB_POSTER_BASE = "https://image.tmdb.org/t/p/w500"
    private const val TMDB_BACKDROP_BASE = "https://image.tmdb.org/t/p/w780"

    // فلاتر "الأعمال الصادرة فعلاً" تُحسب بتاريخ اليوم بدل تاريخ ثابت
    private val RELEASED_MOVIE_FILTER: String
        get() = "primary_release_date.lte=${com.primeott.app.core.AppConfig.todayIso()}&with_release_type=4|5|6&vote_count.gte=30"
    private val RELEASED_TV_FILTER: String
        get() = "first_air_date.lte=${com.primeott.app.core.AppConfig.todayIso()}&vote_count.gte=20"

    private val favoriteChannelIds = mutableSetOf<String>()
    private val favoriteMatchIds = mutableSetOf<String>()
    private val hiddenVodKeys = java.util.Collections.synchronizedSet(HashSet<String>())
    private var cachedCategories = listOf<Category>()
    private var cachedCustomChannels = listOf<Channel>()
    private val channelCategoryNameMap = HashMap<String, String>()
    private var cachedMatches = listOf<MatchFixture>()
    private var cachedHomeSections: HomeCatalogSections? = null

    fun isVodHidden(tmdbId: String, isSeries: Boolean): Boolean {
        val clean = tmdbId.replace("tmdb_movie_", "").replace("tmdb_tv_", "").replace("tmdb_", "").trim()
        if (clean.isEmpty()) return false
        val type = if (isSeries) "tv" else "movie"
        return hiddenVodKeys.contains("$type:$clean")
    }

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun clearHomeCache() {
        cachedHomeSections = null
    }

    fun initFavorites(context: Context) {
        if (favoriteChannelIds.isEmpty()) {
            favoriteChannelIds.addAll(SessionManager.getFavoriteIds(context))
        }
    }

    private fun cleanHtmlText(raw: String): String {
        return HtmlCompat.fromHtml(raw, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()
    }

    private fun fastGet(url: String, customHeaders: Map<String, String> = emptyMap()): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
        customHeaders.forEach { (k, v) -> builder.header(k, v) }
        okHttpClient.newCall(builder.build()).execute().use { response ->
            return response.body?.string() ?: ""
        }
    }

    private fun fastPostJson(url: String, payload: JSONObject): Pair<Int, JSONObject> {
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder().url(url).post(body).build()
        okHttpClient.newCall(req).execute().use { res ->
            val str = res.body?.string() ?: "{}"
            val json = try { JSONObject(str) } catch (_: Exception) { JSONObject() }
            return Pair(res.code, json)
        }
    }

    private fun mapTmdbGenreIdsToText(genreIds: JSONArray?, defaultCategory: String): String {
        if (genreIds == null || genreIds.length() == 0) return defaultCategory
        val names = ArrayList<String>()
        for (i in 0 until genreIds.length()) {
            val name = when (genreIds.optInt(i)) {
                28 -> "Action"
                12 -> "Adventure"
                16 -> "Animation"
                35 -> "Comedy"
                80 -> "Crime"
                99 -> "Documentary"
                18 -> "Drama"
                10751 -> "Family"
                14 -> "Fantasy"
                36 -> "History"
                27 -> "Horror"
                9648 -> "Mystery"
                10749 -> "Romance"
                878 -> "Sci-Fi"
                53 -> "Thriller"
                10752 -> "War"
                37 -> "Western"
                10759 -> "Action & Adventure"
                10765 -> "Sci-Fi & Fantasy"
                else -> ""
            }
            if (name.isNotEmpty() && !names.contains(name)) {
                names.add(name)
            }
            if (names.size >= 3) break
        }
        return if (names.isNotEmpty()) names.joinToString("  •  ") else defaultCategory
    }

    private fun parseTmdbArrayToVodList(arr: JSONArray?, defaultCategory: String, forceSeries: Boolean? = null): List<VodItem> {
        if (arr == null) return emptyList()
        val releaseCutoff = com.primeott.app.core.AppConfig.isoDatePlusDays(7)
        val list = ArrayList<VodItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val tmdbId = "${obj.optInt("id", 0)}"
            if (tmdbId == "0") continue
            val posterPath = obj.optString("poster_path", "")
            if (posterPath.isEmpty() || posterPath == "null") continue
            val backdropPath = obj.optString("backdrop_path", "")
            val mediaType = obj.optString("media_type", "")
            val isTv = forceSeries ?: (mediaType == "tv" || obj.has("first_air_date") || obj.has("name"))
            if (isVodHidden(tmdbId, isTv)) continue
            val rawDate = if (isTv) obj.optString("first_air_date", "") else obj.optString("release_date", "")
            if (rawDate.isEmpty() || rawDate > releaseCutoff) continue
            val voteCount = obj.optInt("vote_count", 0)
            if (voteCount < 10) continue

            val title = if (isTv) {
                obj.optString("name").ifEmpty { obj.optString("original_name", "Series") }
            } else {
                obj.optString("title").ifEmpty { obj.optString("original_title", "Movie") }
            }
            val vote = obj.optDouble("vote_average", 7.2)
            val rating = String.format(Locale.US, "%.1f", if (vote > 0.1) vote else 7.2)
            val year = if (rawDate.length >= 4) rawDate.take(4) else "2026"
            val overview = obj.optString("overview", "")
            val posterUrl = "$TMDB_POSTER_BASE$posterPath"
            val backdropUrl = if (backdropPath.isNotEmpty() && backdropPath != "null") "$TMDB_BACKDROP_BASE$backdropPath" else posterUrl
            val genresText = mapTmdbGenreIdsToText(obj.optJSONArray("genre_ids"), defaultCategory)

            list.add(
                VodItem(
                    id = tmdbId,
                    title = title,
                    category = genresText,
                    rating = rating,
                    year = year,
                    posterUrl = posterUrl,
                    streamUrls = emptyList(),
                    isSeries = isTv,
                    description = overview,
                    backdropUrl = backdropUrl
                )
            )
        }
        return list
    }

    suspend fun fetchHomeSections(): HomeCatalogSections = coroutineScope {
        cachedHomeSections?.let { return@coroutineScope it }

        val dTrending: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/trending/all/day?api_key=$TMDB_API_KEY&language=en-US&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Trending")
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dPopMovies: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/movie?api_key=$TMDB_API_KEY&sort_by=popularity.desc&$RELEASED_MOVIE_FILTER&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Movie", false)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dPopTv: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/tv?api_key=$TMDB_API_KEY&sort_by=popularity.desc&$RELEASED_TV_FILTER&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "TV Show", true)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dTopMovies: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/movie?api_key=$TMDB_API_KEY&sort_by=vote_average.desc&vote_count.gte=1500&$RELEASED_MOVIE_FILTER&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Top Rated", false)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dTopTv: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/tv?api_key=$TMDB_API_KEY&sort_by=vote_average.desc&vote_count.gte=800&$RELEASED_TV_FILTER&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Top Rated TV", true)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dTurkish: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/tv?api_key=$TMDB_API_KEY&with_origin_country=TR&sort_by=popularity.desc&$RELEASED_TV_FILTER&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Turkish Drama", true)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dKorean: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/tv?api_key=$TMDB_API_KEY&with_origin_country=KR&sort_by=popularity.desc&$RELEASED_TV_FILTER&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Korean Drama", true)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dAction: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/movie?api_key=$TMDB_API_KEY&with_genres=28,53&sort_by=popularity.desc&$RELEASED_MOVIE_FILTER&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Action & Thriller", false)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dAnime: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/tv?api_key=$TMDB_API_KEY&with_genres=16&with_origin_country=JP&sort_by=popularity.desc&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Anime", true)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dSciFi: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/movie?api_key=$TMDB_API_KEY&with_genres=878,14&sort_by=popularity.desc&$RELEASED_MOVIE_FILTER&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Sci-Fi & Fantasy", false)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val dDocs: Deferred<List<VodItem>> = async(Dispatchers.IO) {
            try {
                val raw = fastGet("https://api.themoviedb.org/3/discover/movie?api_key=$TMDB_API_KEY&with_genres=99&sort_by=popularity.desc&$RELEASED_MOVIE_FILTER&page=1")
                val json = JSONObject(raw)
                parseTmdbArrayToVodList(json.optJSONArray("results"), "Documentary", false)
            } catch (_: Exception) {
                emptyList()
            }
        }

        val trendingToday: List<VodItem> = dTrending.await()
        val popularMovies: List<VodItem> = dPopMovies.await()
        val popularTv: List<VodItem> = dPopTv.await()
        val topRatedMovies: List<VodItem> = dTopMovies.await()
        val topRatedTv: List<VodItem> = dTopTv.await()
        val turkishDrama: List<VodItem> = dTurkish.await()
        val koreanDrama: List<VodItem> = dKorean.await()
        val actionMovies: List<VodItem> = dAction.await()
        val animeShows: List<VodItem> = dAnime.await()
        val sciFiMovies: List<VodItem> = dSciFi.await()
        val documentaries: List<VodItem> = dDocs.await()

        val finalTrending: List<VodItem> = trendingToday.ifEmpty { popularMovies }
        val heroList: List<VodItem> = (finalTrending.take(7) + popularMovies.take(5)).distinctBy { it.id }

        val result = HomeCatalogSections(
            heroItems = heroList,
            trendingToday = finalTrending,
            popularMovies = popularMovies,
            popularTvShows = popularTv,
            topRatedMovies = topRatedMovies,
            topRatedTv = topRatedTv,
            turkishDrama = turkishDrama,
            koreanDrama = koreanDrama,
            actionMovies = actionMovies,
            animeShows = animeShows,
            sciFiMovies = sciFiMovies,
            documentaries = documentaries
        )
        if (heroList.isNotEmpty()) {
            cachedHomeSections = result
        }
        result
    }

    suspend fun fetchVodCatalogPage(
        isSeries: Boolean,
        page: Int,
        filterCode: String = "",
        sortMode: String = "POPULAR"
    ): List<VodItem> = withContext(Dispatchers.IO) {
        try {
            val safePage = page.coerceIn(1, 500)
            val media = if (isSeries) "tv" else "movie"
            val baseReleaseFilter = if (isSeries) RELEASED_TV_FILTER else RELEASED_MOVIE_FILTER

            // إذا كان التصنيف ALL وماكانش فلتر خاص، نستعملو مسارات TMDB المباشرة حسب الـ SortMode
            val url = if (filterCode.isEmpty() || filterCode == "ALL") {
                when (sortMode) {
                    "TOP_RATED" -> "https://api.themoviedb.org/3/$media/top_rated?api_key=$TMDB_API_KEY&page=$safePage"
                    "UPCOMING" -> if (isSeries) {
                        "https://api.themoviedb.org/3/tv/on_the_air?api_key=$TMDB_API_KEY&page=$safePage"
                    } else {
                        "https://api.themoviedb.org/3/movie/upcoming?api_key=$TMDB_API_KEY&page=$safePage"
                    }
                    "NOW_PLAYING" -> if (isSeries) {
                        "https://api.themoviedb.org/3/tv/airing_today?api_key=$TMDB_API_KEY&page=$safePage"
                    } else {
                        "https://api.themoviedb.org/3/movie/now_playing?api_key=$TMDB_API_KEY&page=$safePage"
                    }
                    else -> "https://api.themoviedb.org/3/$media/popular?api_key=$TMDB_API_KEY&page=$safePage"
                }
            } else {
                val sortParam = when (sortMode) {
                    "TOP_RATED" -> "vote_average.desc&vote_count.gte=120"
                    "UPCOMING" -> if (isSeries) "first_air_date.desc" else "primary_release_date.desc"
                    "NOW_PLAYING" -> "popularity.desc"
                    else -> "popularity.desc"
                }
                val extraGenreOrLang = when (filterCode) {
                    "TOP_MOVIE", "TOP_TV" -> "&vote_count.gte=200"
                    "TR" -> "&with_original_language=tr"
                    "KR" -> "&with_original_language=ko"
                    "ACTION" -> if (isSeries) "&with_genres=10759" else "&with_genres=28"
                    "ANIME" -> "&with_genres=16"
                    "SCIFI" -> if (isSeries) "&with_genres=10765" else "&with_genres=878"
                    "DOC" -> "&with_genres=99"
                    else -> "&with_genres=$filterCode"
                }
                "https://api.themoviedb.org/3/discover/$media?api_key=$TMDB_API_KEY&sort_by=$sortParam&$baseReleaseFilter$extraGenreOrLang&page=$safePage"
            }

            val raw = fastGet(url)
            val arr = JSONObject(raw).optJSONArray("results")
            parseTmdbArrayToVodList(arr, if (isSeries) "Series" else "Movie", isSeries)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun searchTmdbCatalog(query: String, filterType: String = "ALL"): List<VodItem> = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val endpoint = when (filterType) {
                "MOVIES" -> "search/movie"
                "SERIES" -> "search/tv"
                else -> "search/multi"
            }
            val forceSeriesFlag: Boolean? = when (filterType) {
                "MOVIES" -> false
                "SERIES" -> true
                else -> null
            }
            val url = "https://api.themoviedb.org/3/$endpoint?api_key=$TMDB_API_KEY&query=$encoded&page=1"
            val raw = fastGet(url)
            val arr = JSONObject(raw).optJSONArray("results")
            parseTmdbArrayToVodList(arr, "Search", forceSeriesFlag)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private val platformCatalogCache = java.util.concurrent.ConcurrentHashMap<String, List<VodItem>>()

    /**
     * جلب أفلام ومسلسلات كل منصة بث بدقة عالية (Netflix / HBO Max / Disney+ / Prime / Apple TV+ / ...)
     * مع كاش فوري بالذاكرة لمنع إعادة التحميل وتأكيد انتماء كل عمل للمنصة بدقة.
     */
    suspend fun fetchPlatformCatalogPage(
        platformId: String,
        isSeries: Boolean,
        page: Int,
        networkIds: String,
        providerIds: String,
        watchRegion: String = "US",
        useProviderOnlyForTv: Boolean = false,
        excludeTalkAndKids: Boolean = true,
        minVoteCount: Int = 15
    ): List<VodItem> = withContext(Dispatchers.IO) {
        val safePage = page.coerceIn(1, 50)
        val cacheKey = "${platformId}_${if (isSeries) "tv" else "mov"}_$safePage"
        platformCatalogCache[cacheKey]?.let { if (it.isNotEmpty()) return@withContext it }

        val todayIso = com.primeott.app.core.AppConfig.todayIso()
        val encNetworks = URLEncoder.encode(networkIds, "UTF-8")
        val encProviders = URLEncoder.encode(providerIds, "UTF-8")
        val withoutGenres = if (excludeTalkAndKids) "&without_genres=10767,10763,10762,10764" else ""
        val voteFilter = if (minVoteCount > 0) "&vote_count.gte=$minVoteCount" else ""

        fun parseDiscover(url: String, catLabel: String): List<VodItem> {
            return runCatching {
                val raw = fastGet(url)
                if (raw.isBlank()) return emptyList()
                val arr = JSONObject(raw).optJSONArray("results")
                parseTmdbArrayToVodList(arr, catLabel, isSeries)
                    .filter { it.posterUrl.isNotBlank() }
            }.getOrDefault(emptyList())
        }

        val results: List<VodItem> = if (isSeries) {
            val primaryUrl = if (useProviderOnlyForTv || networkIds.isBlank()) {
                "https://api.themoviedb.org/3/discover/tv?api_key=$TMDB_API_KEY" +
                    "&with_watch_providers=$encProviders&watch_region=$watchRegion&with_watch_monetization_types=flatrate" +
                    "$withoutGenres$voteFilter&first_air_date.lte=$todayIso&sort_by=popularity.desc&page=$safePage"
            } else {
                "https://api.themoviedb.org/3/discover/tv?api_key=$TMDB_API_KEY" +
                    "&with_networks=$encNetworks&with_type=4%7C2$withoutGenres$voteFilter" +
                    "&first_air_date.lte=$todayIso&sort_by=popularity.desc&page=$safePage"
            }
            var list = parseDiscover(primaryUrl, "Series")
            if (list.size < 4 && providerIds.isNotBlank()) {
                val fallbackUrl = "https://api.themoviedb.org/3/discover/tv?api_key=$TMDB_API_KEY" +
                    "&with_watch_providers=$encProviders&watch_region=$watchRegion&with_watch_monetization_types=flatrate" +
                    "$withoutGenres&first_air_date.lte=$todayIso&sort_by=popularity.desc&page=$safePage"
                val extra = parseDiscover(fallbackUrl, "Series")
                list = (list + extra).distinctBy { it.id }
            }
            list
        } else {
            val regionsToTry = if (watchRegion == "SA") listOf("SA", "AE", "EG") else listOf(watchRegion)
            var list = emptyList<VodItem>()
            for (reg in regionsToTry) {
                val url = "https://api.themoviedb.org/3/discover/movie?api_key=$TMDB_API_KEY" +
                    "&with_watch_providers=$encProviders&watch_region=$reg&with_watch_monetization_types=flatrate" +
                    "$voteFilter&primary_release_date.lte=$todayIso&sort_by=popularity.desc&page=$safePage"
                val found = parseDiscover(url, "Movie")
                if (found.isNotEmpty()) {
                    list = found
                    break
                }
            }
            if (list.isEmpty() && minVoteCount > 0) {
                val relaxedUrl = "https://api.themoviedb.org/3/discover/movie?api_key=$TMDB_API_KEY" +
                    "&with_watch_providers=$encProviders&watch_region=$watchRegion" +
                    "&primary_release_date.lte=$todayIso&sort_by=popularity.desc&page=$safePage"
                list = parseDiscover(relaxedUrl, "Movie")
            }
            list
        }

        if (results.isNotEmpty()) {
            platformCatalogCache[cacheKey] = results
        }
        return@withContext results
    }

    /**
     * بحث دقيق داخل محتوى المنصة المختارة فقط (يطابق المحمّل + يتحقق من انتماء نتائج TMDB للمنصة).
     */
    suspend fun searchPlatformCatalog(
        query: String,
        platformId: String,
        isSeries: Boolean,
        networkIds: String,
        providerIds: String,
        watchRegion: String,
        alreadyLoaded: List<VodItem>
    ): List<VodItem> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()

        // 1. مطابقة فورية في الكتالوج المحمّل حالياً + صفحات الكاش
        val pool = LinkedHashMap<String, VodItem>()
        alreadyLoaded.forEach { pool[it.id] = it }
        for (p in 1..6) {
            platformCatalogCache["${platformId}_${if (isSeries) "tv" else "mov"}_$p"]?.forEach {
                pool[it.id] = it
            }
        }
        val localMatches = pool.values.filter { it.title.contains(q, ignoreCase = true) }

        // 2. بحث في TMDB مع التحقق الفعلي من أن العمل ينتمي للمنصة عبر watch/providers أو networks
        val netIdSet = networkIds.split("|", ",").mapNotNull { it.trim().toIntOrNull() }.toSet()
        val provIdSet = providerIds.split("|", ",").mapNotNull { it.trim().toIntOrNull() }.toSet()

        val verifiedRemote = runCatching {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val endpoint = if (isSeries) "search/tv" else "search/movie"
            val raw = fastGet("https://api.themoviedb.org/3/$endpoint?api_key=$TMDB_API_KEY&query=$encoded&page=1")
            val candidates = parseTmdbArrayToVodList(JSONObject(raw).optJSONArray("results"), if (isSeries) "Series" else "Movie", isSeries)
                .filter { it.posterUrl.isNotBlank() }
                .take(10)

            kotlinx.coroutines.coroutineScope {
                candidates.map { candidate ->
                    async(Dispatchers.IO) {
                        if (pool.containsKey(candidate.id)) return@async candidate
                        val belongs = runCatching {
                            val type = if (isSeries) "tv" else "movie"
                            val detailRaw = fastGet(
                                "https://api.themoviedb.org/3/$type/${candidate.id}?api_key=$TMDB_API_KEY&append_to_response=watch/providers"
                            )
                            val root = JSONObject(detailRaw)
                            var matched = false
                            if (isSeries && netIdSet.isNotEmpty()) {
                                val nets = root.optJSONArray("networks")
                                if (nets != null) {
                                    for (i in 0 until nets.length()) {
                                        if (netIdSet.contains(nets.optJSONObject(i)?.optInt("id", -1))) {
                                            matched = true
                                            break
                                        }
                                    }
                                }
                            }
                            if (!matched && provIdSet.isNotEmpty()) {
                                val wpResults = root.optJSONObject("watch/providers")?.optJSONObject("results")
                                val regionsToCheck = listOf(watchRegion, "US", "GB", "FR", "SA", "AE", "DZ")
                                for (reg in regionsToCheck) {
                                    val regObj = wpResults?.optJSONObject(reg) ?: continue
                                    val flatrate = regObj.optJSONArray("flatrate") ?: continue
                                    for (i in 0 until flatrate.length()) {
                                        if (provIdSet.contains(flatrate.optJSONObject(i)?.optInt("provider_id", -1))) {
                                            matched = true
                                            break
                                        }
                                    }
                                    if (matched) break
                                }
                            }
                            matched
                        }.getOrDefault(false)
                        if (belongs) candidate else null
                    }
                }.mapNotNull { it.await() }
            }
        }.getOrDefault(emptyList())

        return@withContext (localMatches + verifiedRemote).distinctBy { it.id }
    }

    suspend fun fetchMovieOrSeriesFullDetails(vod: VodItem): MovieFullDetails = withContext(Dispatchers.IO) {
        try {
            val type = if (vod.isSeries) "tv" else "movie"
            val url = "https://api.themoviedb.org/3/$type/${vod.id}?api_key=$TMDB_API_KEY&language=en-US&append_to_response=credits,recommendations,similar,videos,external_ids"
            val root = JSONObject(fastGet(url))

            val imdbId = root.optString("imdb_id").ifEmpty {
                root.optJSONObject("external_ids")?.optString("imdb_id", "") ?: ""
            }

            val numSeasons = if (vod.isSeries) {
                root.optInt("number_of_seasons", 1).coerceAtLeast(1)
            } else 1

            val runtimeMins = if (vod.isSeries) {
                root.optJSONArray("episode_run_time")?.optInt(0, 45) ?: 45
            } else {
                root.optInt("runtime", 115)
            }
            val hours = runtimeMins / 60
            val mins = runtimeMins % 60
            val runtimeText = if (hours > 0) "${hours}h ${mins}m" else "${mins}m"

            val genresArr = root.optJSONArray("genres") ?: JSONArray()
            val genres = ArrayList<String>()
            for (i in 0 until minOf(genresArr.length(), 3)) {
                val gName = genresArr.optJSONObject(i)?.optString("name", "") ?: ""
                if (gName.isNotEmpty()) genres.add(gName)
            }
            if (genres.isEmpty()) genres.add(vod.category.ifEmpty { "Drama" })

            val castArr = root.optJSONObject("credits")?.optJSONArray("cast") ?: JSONArray()
            val castList = ArrayList<CastMember>()
            for (i in 0 until minOf(castArr.length(), 20)) {
                val c = castArr.optJSONObject(i) ?: continue
                val profilePath = c.optString("profile_path", "")
                val profileUrl = if (profilePath.isNotEmpty() && profilePath != "null") {
                    "https://image.tmdb.org/t/p/w185$profilePath"
                } else ""
                castList.add(
                    CastMember(
                        id = "${c.optInt("id", 0)}",
                        name = c.optString("name", "Actor"),
                        character = c.optString("character", ""),
                        profileUrl = profileUrl
                    )
                )
            }

            val videosArr = root.optJSONObject("videos")?.optJSONArray("results") ?: JSONArray()
            var trailerKey = ""
            for (i in 0 until videosArr.length()) {
                val v = videosArr.optJSONObject(i) ?: continue
                if (v.optString("site").equals("YouTube", true) &&
                    (v.optString("type").equals("Trailer", true) || trailerKey.isEmpty())
                ) {
                    trailerKey = v.optString("key", "")
                    if (v.optString("type").equals("Trailer", true)) break
                }
            }

            val recArr = root.optJSONObject("recommendations")?.optJSONArray("results")
            val simArr = root.optJSONObject("similar")?.optJSONArray("results")
            val recommendedList = parseTmdbArrayToVodList(recArr, vod.category, vod.isSeries)
            val similarList = parseTmdbArrayToVodList(simArr, vod.category, vod.isSeries)

            val overview = root.optString("overview", vod.description).ifEmpty { vod.description }
            val backdropPath = root.optString("backdrop_path", "")
            val backdropUrl = if (backdropPath.isNotEmpty() && backdropPath != "null") "$TMDB_BACKDROP_BASE$backdropPath" else vod.posterUrl

            return@withContext MovieFullDetails(
                id = vod.id,
                imdbId = imdbId,
                title = vod.title,
                rating = vod.rating,
                year = vod.year,
                runtimeText = runtimeText,
                genres = genres,
                overview = overview,
                posterUrl = vod.posterUrl,
                backdropUrl = backdropUrl,
                trailerYoutubeKey = trailerKey,
                cast = castList,
                recommended = recommendedList.ifEmpty { similarList },
                similar = similarList.ifEmpty { recommendedList },
                providerEmbedUrls = emptyList(),
                numberOfSeasons = numSeasons
            )
        } catch (_: Exception) {
            return@withContext MovieFullDetails(
                id = vod.id,
                imdbId = "",
                title = vod.title,
                rating = vod.rating,
                year = vod.year,
                runtimeText = "1h 45m",
                genres = listOf(vod.category.ifEmpty { "Movie" }),
                overview = vod.description,
                posterUrl = vod.posterUrl,
                backdropUrl = vod.posterUrl,
                trailerYoutubeKey = "",
                cast = emptyList(),
                recommended = emptyList(),
                similar = emptyList(),
                providerEmbedUrls = emptyList(),
                numberOfSeasons = 1
            )
        }
    }

    suspend fun fetchRealSubtitlesForMovie(
        tmdbId: String,
        imdbId: String,
        isSeries: Boolean = false,
        season: Int = 1,
        episode: Int = 1,
        forceRefresh: Boolean = false
    ): List<SubtitleTrack> = com.primeott.app.presentation.player.SubtitleEngine.fetchSubtitlesParallel(
        tmdbId = tmdbId,
        imdbId = imdbId,
        isSeries = isSeries,
        season = season,
        episode = episode,
        forceRefresh = forceRefresh
    )

    suspend fun downloadAndParseSubtitles(
        track: SubtitleTrack,
        headers: Map<String, String> = emptyMap()
    ): List<SubtitleCue> = com.primeott.app.presentation.player.SubtitleEngine.downloadAndParseSubtitle(
        track = track,
        headers = headers
    )

    fun parseSrtOrVttContent(raw: String): List<SubtitleCue> =
        com.primeott.app.presentation.player.SubtitleEngine.parseSubtitleContent(raw)

    private val bgRefreshInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private val configRefreshInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * تحميل فوري من الكاش المحلي عند بدء التطبيق (0ms) بدون انتظار الشبكة
     */
    fun hydrateFromSmartCache(lang: String = SessionManager.CURRENT_APP_LANG) {
        runCatching {
            val cleanLang = lang.trim().lowercase(Locale.US).take(2).ifBlank { "ar" }
            com.primeott.app.data.local.SmartCacheManager.getConfig(cleanLang)?.let { entry ->
                applyConfigJsonString(entry.payload)
            }
            com.primeott.app.data.local.SmartCacheManager.getVodOverrides()?.let { entry ->
                applyVodOverridesJsonString(entry.payload)
            }
            com.primeott.app.data.local.SmartCacheManager.getCatalog()?.let { entry ->
                applyCatalogJsonString(entry.payload)
            }
        }
    }

    private fun applyConfigJsonString(jsonStr: String): Boolean {
        if (!jsonStr.trim().startsWith("{")) return false
        val root = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return false
        if (root.optString("status") != "success") return false

        root.optJSONObject("server")?.let { srv ->
            val host = srv.optString("host", "")
            val user = srv.optString("username", "")
            val pass = srv.optString("password", "")
            if (host.isNotBlank()) SessionManager.XTREAM_BASE_URL = host
            if (user.isNotBlank()) SessionManager.XTREAM_USER = user
            if (pass.isNotBlank()) SessionManager.XTREAM_PASS = pass
        }
        val adUrl = root.optString("ad_url", "")
        if (adUrl.isNotBlank()) SessionManager.AD_URL = adUrl
        root.optJSONObject("remote_config")?.let { rc ->
            SessionManager.ADS_ENABLED = rc.optBoolean("ads_enabled", true)
            SessionManager.AD_SECONDS = rc.optInt("ad_seconds", 10)
            SessionManager.BANNER_BADGE = rc.optString("banner_badge", SessionManager.BANNER_BADGE)
            SessionManager.BANNER_TITLE = rc.optString("banner_title", SessionManager.BANNER_TITLE)
            SessionManager.BANNER_STREAM_ID = rc.optString("banner_stream_id", "6171")
        }

        // Remote Maintenance, Force Update, Announcement, Telegram/Support & Feature Flags
        SessionManager.applyLiveConfigJson(root)

        val matchesArr = root.optJSONArray("matches")
        if (matchesArr != null) {
            val list = mutableListOf<MatchFixture>()
            for (i in 0 until matchesArr.length()) {
                val m = matchesArr.getJSONObject(i)
                val matchId = m.optString("id", "m_$i")
                val streamId = m.optString("stream_id", "6171")
                val altId = m.optString("alt_stream_id", "6172")
                val chanName = m.optString("channel_name", "beIN SPORTS 1 FHD")
                val hlsMain = "${SessionManager.XTREAM_BASE_URL}/live/${SessionManager.XTREAM_USER}/${SessionManager.XTREAM_PASS}/$streamId.m3u8"
                val tsMain = "${SessionManager.XTREAM_BASE_URL}/live/${SessionManager.XTREAM_USER}/${SessionManager.XTREAM_PASS}/$streamId.ts"
                val hlsAlt = "${SessionManager.XTREAM_BASE_URL}/live/${SessionManager.XTREAM_USER}/${SessionManager.XTREAM_PASS}/$altId.m3u8"
                list.add(
                    MatchFixture(
                        id = matchId,
                        homeTeam = m.optString("home_team"),
                        awayTeam = m.optString("away_team"),
                        matchTime = m.optString("match_time"),
                        league = m.optString("league", "League"),
                        commentator = m.optString("commentator", "Live"),
                        status = m.optString("status", "UPCOMING"),
                        channel = Channel(streamId, "sport", chanName, "", listOf(hlsMain, tsMain, hlsAlt)),
                        homeLogo = m.optString("home_logo", ""),
                        awayLogo = m.optString("away_logo", ""),
                        homeScore = m.optString("home_score", "-"),
                        awayScore = m.optString("away_score", "-"),
                        liveMinute = m.optString("live_minute", ""),
                        stadium = m.optString("stadium", "Stadium"),
                        dayTab = m.optString("day_tab", "TODAY"),
                        leagueLogo = m.optString("league_logo", ""),
                        isFavoriteMatch = favoriteMatchIds.contains(matchId)
                    )
                )
            }
            cachedMatches = list
        }
        return true
    }

    private fun applyVodOverridesJsonString(ovJson: String): Boolean {
        if (!ovJson.trim().startsWith("{")) return false
        val ovRoot = runCatching { JSONObject(ovJson) }.getOrNull() ?: return false
        val hiddenArr = ovRoot.optJSONArray("hidden") ?: return false
        val freshHidden = HashSet<String>()
        for (i in 0 until hiddenArr.length()) {
            val h = hiddenArr.optJSONObject(i) ?: continue
            val tid = h.optString("tmdb_id", "").trim()
            val mType = h.optString("media_type", "movie").trim().lowercase(Locale.US)
            if (tid.isNotEmpty()) freshHidden.add("$mType:$tid")
        }
        if (freshHidden != hiddenVodKeys) {
            hiddenVodKeys.clear()
            hiddenVodKeys.addAll(freshHidden)
            cachedHomeSections = null
        }
        return true
    }

    private fun applyCatalogJsonString(jsonStr: String): List<Category>? {
        if (!jsonStr.trim().startsWith("{")) return null
        val root = runCatching { JSONObject(jsonStr) }.getOrNull() ?: return null
        if (root.optString("status") != "success") return null

        val catsArr = root.optJSONArray("categories") ?: JSONArray()
        val catList = ArrayList<Category>(catsArr.length())
        for (i in 0 until catsArr.length()) {
            val c = catsArr.optJSONObject(i) ?: continue
            val catIcon = c.optString("icon_url", "")
                .ifBlank { c.optString("iconUrl", "") }
                .ifBlank { c.optString("logo", "") }
                .trim()
            catList.add(
                Category(
                    id = c.optString("id").trim(),
                    name = c.optString("name").trim(),
                    iconUrl = catIcon
                )
            )
        }

        val chArr = root.optJSONArray("channels") ?: JSONArray()
        val chList = ArrayList<Channel>(chArr.length())
        channelCategoryNameMap.clear()

        for (i in 0 until chArr.length()) {
            val ch = chArr.optJSONObject(i) ?: continue
            val srcArr = ch.optJSONArray("sources") ?: JSONArray()
            val sources = ArrayList<StreamSource>()

            for (j in 0 until srcArr.length()) {
                val s = srcArr.optJSONObject(j) ?: continue
                val lbl = s.optString("label", "Server ${j + 1}").trim().ifEmpty { "Server ${j + 1}" }
                var u = s.optString("url", "").trim()
                val qArr = s.optJSONArray("qualities")
                val qList = ArrayList<QualityOption>()
                if (qArr != null) {
                    for (k in 0 until qArr.length()) {
                        val qo = qArr.optJSONObject(k) ?: continue
                        val ql = qo.optString("label", "").trim()
                        val qu = qo.optString("url", "").trim()
                        if (ql.isNotEmpty() && qu.isNotEmpty()) {
                            qList.add(QualityOption(ql, qu))
                        }
                    }
                }
                if (u.isEmpty() && qList.isNotEmpty()) {
                    u = qList.first().url
                }
                if (u.isNotEmpty()) {
                    sources.add(StreamSource(label = lbl, url = u, qualities = qList))
                }
            }

            val chId = ch.optString("id", "ch_$i").trim()
            val catId = ch.optString("category_id", "").trim()
            val catName = ch.optString("category_name", "").trim()
            channelCategoryNameMap[chId] = catName

            val chLogo = ch.optString("logo_url", "")
                .ifBlank { ch.optString("logoUrl", "") }
                .ifBlank { ch.optString("logo", "") }
                .trim()

            if (sources.isNotEmpty()) {
                chList.add(
                    Channel(
                        id = chId,
                        categoryId = catId,
                        name = ch.optString("name", "Channel"),
                        logoUrl = chLogo,
                        streamUrls = sources.map { it.url },
                        isFavorite = favoriteChannelIds.contains(chId),
                        namedSources = sources
                    )
                )
            }
        }

        val ver = root.optString("catalog_version", "").trim()
        if (ver.isNotEmpty()) {
            SessionManager.REMOTE_CATALOG_VERSION = ver
            com.primeott.app.data.local.SmartCacheManager.saveCatalogVersion(ver)
        }
        cachedCustomChannels = chList
        cachedCategories = catList
        return catList
    }

    /**
     * Ultra-lightweight Instant Sync probe against GET /api/v2/catalog-version.
     * Returns true if catalog_version changed (and catalog + VOD overrides were force-refreshed).
     */
    suspend fun checkCatalogVersionAndRefreshIfNeeded(): Boolean = withContext(Dispatchers.IO) {
        try {
            val verUrl = "${com.primeott.app.core.AppConfig.REYZO_API_URL.trimEnd('/')}/api/v2/catalog-version"
            val jsonStr = runCatching { fastGet(verUrl) }.getOrDefault("")
            if (!jsonStr.trim().startsWith("{")) return@withContext false
            val obj = JSONObject(jsonStr)
            val remoteVer = obj.optString("catalog_version", "").trim()
            if (remoteVer.isEmpty()) return@withContext false
            val localVer = com.primeott.app.data.local.SmartCacheManager.getCatalogVersion()
                .ifBlank { SessionManager.REMOTE_CATALOG_VERSION }
            if (localVer.isNotEmpty() && localVer == remoteVer) {
                return@withContext false
            }
            com.primeott.app.data.local.SmartCacheManager.invalidateCatalogAndVod()
            fetchLiveCategories(forceRefresh = true)
            val ovUrl = "${com.primeott.app.core.AppConfig.REYZO_API_URL.trimEnd('/')}/api/v2/vod-overrides"
            val ovJson = runCatching { fastGet(ovUrl) }.getOrDefault("")
            if (applyVodOverridesJsonString(ovJson)) {
                com.primeott.app.data.local.SmartCacheManager.saveVodOverrides(ovJson)
            }
            SessionManager.REMOTE_CATALOG_VERSION = remoteVer
            com.primeott.app.data.local.SmartCacheManager.saveCatalogVersion(remoteVer)
            return@withContext true
        } catch (_: Exception) {
            return@withContext false
        }
    }

    suspend fun syncWithCloudflare(
        lang: String = SessionManager.CURRENT_APP_LANG,
        forceRefresh: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val cleanLang = lang.trim().lowercase(Locale.US).take(2).ifBlank { "ar" }
        val cacheMgr = com.primeott.app.data.local.SmartCacheManager

        // 1. App Config — Smart Cache (60s fresh, instant hydrate + silent background refresh if stale)
        val cachedCfg = cacheMgr.getConfig(cleanLang)
        if (cachedCfg != null) {
            applyConfigJsonString(cachedCfg.payload)
        }
        val shouldFetchConfigNow = forceRefresh || cachedCfg == null
        val shouldBgRefreshConfig = !shouldFetchConfigNow && cachedCfg != null && !cachedCfg.isFresh

        if (shouldFetchConfigNow) {
            try {
                val primaryUrl = "${com.primeott.app.core.AppConfig.REYZO_API_URL.trimEnd('/')}/api/app/config?lang=$cleanLang"
                val jsonStr = runCatching { fastGet(primaryUrl) }.getOrDefault("")
                if (applyConfigJsonString(jsonStr)) {
                    cacheMgr.saveConfig(cleanLang, jsonStr)
                }
            } catch (_: Exception) {}
        } else if (shouldBgRefreshConfig && configRefreshInFlight.compareAndSet(false, true)) {
            kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
                try {
                    val primaryUrl = "${com.primeott.app.core.AppConfig.REYZO_API_URL.trimEnd('/')}/api/app/config?lang=$cleanLang"
                    val jsonStr = runCatching { fastGet(primaryUrl) }.getOrDefault("")
                    if (applyConfigJsonString(jsonStr)) {
                        cacheMgr.saveConfig(cleanLang, jsonStr)
                    }
                } catch (_: Exception) {
                } finally {
                    configRefreshInFlight.set(false)
                }
            }
        }

        // 2. Hidden VOD Overrides — Smart Cache (20s fresh, version-invalidated)
        val cachedOv = cacheMgr.getVodOverrides()
        if (cachedOv != null) {
            applyVodOverridesJsonString(cachedOv.payload)
        }
        if (forceRefresh || cachedOv == null || !cachedOv.isFresh) {
            try {
                val ovUrl = "${com.primeott.app.core.AppConfig.REYZO_API_URL.trimEnd('/')}/api/v2/vod-overrides"
                val ovJson = runCatching { fastGet(ovUrl) }.getOrDefault("")
                if (applyVodOverridesJsonString(ovJson)) {
                    cacheMgr.saveVodOverrides(ovJson)
                }
            } catch (_: Exception) {}
        }
    }

    suspend fun activateSubscription(code: String, deviceId: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("code", code)
                put("device_id", deviceId)
            }
            val (httpCode, json) = fastPostJson("${com.primeott.app.core.AppConfig.REYZO_API_URL.trimEnd('/')}/api/app/activate", payload)
            if (httpCode in 200..299 && json.optString("status") == "success") {
                return@withContext Pair(true, json.optString("expire_date", "2028-12-31"))
            }
            return@withContext Pair(false, json.optString("message", "Invalid Code"))
        } catch (_: Exception) {
            return@withContext Pair(false, "Network Error")
        }
    }

    suspend fun fetchLiveCategories(forceRefresh: Boolean = false): List<Category> = withContext(Dispatchers.IO) {
        val cacheMgr = com.primeott.app.data.local.SmartCacheManager
        val cached = cacheMgr.getCatalog()

        // Instant hydration from disk if memory cache is empty
        if (cachedCategories.isEmpty() && cached != null && !forceRefresh) {
            applyCatalogJsonString(cached.payload)
        }

        // Fresh cache (< 20s and version unchanged): return immediately
        if (!forceRefresh && cached != null && cached.isFresh) {
            return@withContext cachedCategories
        }

        // Network fetch (instant sync or cold start), with offline fallback to cachedCategories
        try {
            val primaryUrl = "${com.primeott.app.core.AppConfig.REYZO_API_URL.trimEnd('/')}/api/v2/catalog"
            val jsonStr = runCatching { fastGet(primaryUrl) }.getOrDefault("")
            val parsed = applyCatalogJsonString(jsonStr)
            if (parsed != null) {
                cacheMgr.saveCatalog(jsonStr)
                return@withContext parsed
            }
        } catch (_: Exception) {}
        return@withContext cachedCategories
    }

    suspend fun fetchChannelsByCategory(categoryId: String): List<Channel> = withContext(Dispatchers.IO) {
        if (cachedCustomChannels.isEmpty()) {
            fetchLiveCategories()
        }
        if (categoryId.isEmpty() || categoryId == "ALL") {
            return@withContext cachedCustomChannels
        }

        val byId = cachedCustomChannels.filter { it.categoryId == categoryId }
        if (byId.isNotEmpty()) return@withContext byId

        val catName = cachedCategories.firstOrNull { it.id == categoryId }?.name ?: ""
        if (catName.isNotEmpty()) {
            val byName = cachedCustomChannels.filter {
                channelCategoryNameMap[it.id].equals(catName, ignoreCase = true)
            }
            if (byName.isNotEmpty()) return@withContext byName
        }

        return@withContext byId
    }

    suspend fun fetchMatchesFromCloudflare(): List<MatchFixture> = withContext(Dispatchers.IO) {
        syncWithCloudflare()
        return@withContext cachedMatches.map { it.copy(isFavoriteMatch = favoriteMatchIds.contains(it.id)) }
    }

    fun toggleFavorite(channelId: String, context: Context? = null) {
        context?.let { initFavorites(it) }
        if (favoriteChannelIds.contains(channelId)) {
            favoriteChannelIds.remove(channelId)
            context?.let { SessionManager.removeFavoriteVod(it, channelId) }
        } else {
            favoriteChannelIds.add(channelId)
        }
        context?.let { SessionManager.saveFavoriteIds(it, favoriteChannelIds) }
    }

    fun toggleFavoriteVod(vod: VodItem, context: Context): Boolean {
        initFavorites(context)
        val nowFav = if (favoriteChannelIds.contains(vod.id)) {
            favoriteChannelIds.remove(vod.id)
            SessionManager.removeFavoriteVod(context, vod.id)
            false
        } else {
            favoriteChannelIds.add(vod.id)
            SessionManager.saveFavoriteVod(context, vod)
            true
        }
        SessionManager.saveFavoriteIds(context, favoriteChannelIds)
        return nowFav
    }

    fun isChannelFavorite(channelId: String): Boolean = favoriteChannelIds.contains(channelId)

    fun toggleFavoriteMatch(matchId: String) {
        if (favoriteMatchIds.contains(matchId)) favoriteMatchIds.remove(matchId)
        else favoriteMatchIds.add(matchId)
    }

    suspend fun fetchActiveWatchRooms(): List<WatchRoom> = withContext(Dispatchers.IO) {
        try {
            val str = fastGet("${com.primeott.app.core.AppConfig.SOCIAL_API_URL}/api/watch/rooms")
            val json = JSONObject(str)
            val arr = json.optJSONArray("rooms") ?: return@withContext emptyList()
            val list = ArrayList<WatchRoom>(arr.length())
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                list.add(
                    WatchRoom(
                        roomId = r.optString("room_id"),
                        roomCode = r.optString("room_code"),
                        roomName = r.optString("room_name"),
                        roomIcon = r.optString("room_icon", "⚽"),
                        hostName = r.optString("host_name"),
                        isPrivate = r.optBoolean("is_private", false),
                        isLocked = r.optBoolean("is_locked", false),
                        contentType = r.optString("content_type", "LIVE"),
                        streamId = r.optString("stream_id", "6171"),
                        contentTitle = r.optString("content_title"),
                        contentPoster = r.optString("content_poster"),
                        participantCount = r.optInt("participant_count", 1),
                        inviteUrl = r.optString("invite_url"),
                        hostHandle = r.optString("host_handle"),
                        hostAvatarBase64 = r.optString("host_avatar")
                    )
                )
            }
            return@withContext list
        } catch (_: Exception) {
            return@withContext emptyList()
        }
    }

    suspend fun createWatchRoom(
        deviceId: String,
        userName: String,
        roomName: String,
        roomIcon: String,
        isPrivate: Boolean,
        password: String,
        allowGuestsControl: Boolean,
        contentType: String,
        streamId: String,
        contentTitle: String,
        contentPoster: String,
        streamUrl: String,
        userHandle: String = ""
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("device_id", deviceId)
                put("user_name", userName)
                put("user_handle", userHandle)
                put("room_name", roomName)
                put("room_icon", roomIcon)
                put("is_private", isPrivate)
                put("password", password)
                put("allow_guests_control", allowGuestsControl)
                put("content_type", contentType)
                put("stream_id", streamId)
                put("content_title", contentTitle)
                put("content_poster", contentPoster)
                put("stream_url", streamUrl)
            }
            val (code, json) = fastPostJson("${com.primeott.app.core.AppConfig.SOCIAL_API_URL}/api/watch/create", payload)
            if (code in 200..299 && json.optString("status") == "success") {
                return@withContext Pair(true, json.optString("room_code"))
            }
            return@withContext Pair(false, json.optString("message", "Error creating room"))
        } catch (_: Exception) {
            return@withContext Pair(false, "Network Error")
        }
    }

    suspend fun joinWatchRoom(
        codeOrId: String,
        deviceId: String,
        userName: String,
        password: String = "",
        userHandle: String = ""
    ): RoomSyncResult = withContext(Dispatchers.IO) {
        try {
            val cleanCode = codeOrId
                .substringAfterLast("/join/")
                .substringAfterLast("code=")
                .substringBefore("&")
                .trim()
                .uppercase()
            val payload = JSONObject().apply {
                put("room_code", cleanCode)
                put("room_id", cleanCode)
                put("device_id", deviceId)
                put("user_name", userName)
                put("user_handle", userHandle)
                put("password", password)
            }
            val (_, json) = fastPostJson("${com.primeott.app.core.AppConfig.SOCIAL_API_URL}/api/watch/join", payload)
            return@withContext parseRoomStateJson(json)
        } catch (_: Exception) {
            return@withContext RoomSyncResult("error", null, emptyList(), emptyList(), "Connection Error")
        }
    }

    suspend fun syncWatchRoom(
        roomId: String,
        deviceId: String,
        lastMessageId: Long,
        isMuted: Boolean,
        inVoice: Boolean,
        playbackUpdate: JSONObject? = null
    ): RoomSyncResult = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("room_id", roomId)
                put("device_id", deviceId)
                put("last_message_id", lastMessageId)
                put("is_muted", isMuted)
                put("in_voice", inVoice)
                if (playbackUpdate != null) put("playback_update", playbackUpdate)
            }
            val (_, json) = fastPostJson("${com.primeott.app.core.AppConfig.SOCIAL_API_URL}/api/watch/sync", payload)
            return@withContext parseRoomStateJson(json)
        } catch (_: Exception) {
            return@withContext RoomSyncResult("network_error", null, emptyList(), emptyList())
        }
    }

    suspend fun sendRoomMessage(
        roomId: String,
        deviceId: String,
        content: String,
        messageType: String = "TEXT"
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("room_id", roomId)
                put("device_id", deviceId)
                put("message_type", messageType)
                put("content", content)
            }
            val (code, _) = fastPostJson("${com.primeott.app.core.AppConfig.SOCIAL_API_URL}/api/watch/message", payload)
            return@withContext code in 200..299
        } catch (_: Exception) {
            return@withContext false
        }
    }

    suspend fun manageWatchRoom(
        roomId: String,
        deviceId: String,
        action: String,
        targetDeviceId: String = "",
        isPrivate: Boolean? = null,
        isLocked: Boolean? = null,
        password: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = JSONObject().apply {
                put("room_id", roomId)
                put("device_id", deviceId)
                put("action", action)
                if (targetDeviceId.isNotEmpty()) put("target_device_id", targetDeviceId)
                if (isPrivate != null) put("is_private", isPrivate)
                if (isLocked != null) put("is_locked", isLocked)
                if (password != null) put("password", password)
            }
            val (code, _) = fastPostJson("${com.primeott.app.core.AppConfig.SOCIAL_API_URL}/api/watch/manage", payload)
            return@withContext code in 200..299
        } catch (_: Exception) {
            return@withContext false
        }
    }

    private fun parseRoomStateJson(json: JSONObject): RoomSyncResult {
        val status = json.optString("status", "error")
        if (status != "success") {
            return RoomSyncResult(
                status = status,
                room = null,
                participants = emptyList(),
                messages = emptyList(),
                errorMessage = json.optString("message", "Error"),
                requirePassword = json.optBoolean("require_password", false)
            )
        }
        val r = json.optJSONObject("room") ?: return RoomSyncResult("error", null, emptyList(), emptyList())
        val roomObj = WatchRoom(
            roomId = r.optString("room_id"),
            roomCode = r.optString("room_code"),
            roomName = r.optString("room_name"),
            roomIcon = r.optString("room_icon", "⚽"),
            hostName = r.optString("host_name"),
            isHost = r.optBoolean("is_host", false),
            isPrivate = r.optBoolean("is_private", false),
            isLocked = r.optBoolean("is_locked", false),
            allowGuestsControl = r.optBoolean("allow_guests_control", false),
            contentType = r.optString("content_type", "LIVE"),
            streamId = r.optString("stream_id", "6171"),
            contentTitle = r.optString("content_title"),
            contentPoster = r.optString("content_poster"),
            streamUrl = r.optString("stream_url"),
            isPlaying = r.optBoolean("is_playing", true),
            playbackPositionMs = r.optLong("playback_position_ms", 0L),
            syncSeq = r.optInt("sync_seq", 1),
            inviteUrl = r.optString("invite_url"),
            hostHandle = r.optString("host_handle"),
            hostAvatarBase64 = r.optString("host_avatar")
        )
        val partsArr = json.optJSONArray("participants")
        val parts = mutableListOf<RoomParticipant>()
        if (partsArr != null) {
            for (i in 0 until partsArr.length()) {
                val p = partsArr.getJSONObject(i)
                parts.add(
                    RoomParticipant(
                        deviceId = p.optString("device_id"),
                        userName = p.optString("user_name"),
                        role = p.optString("role", "MEMBER"),
                        isMuted = p.optInt("is_muted", 1) == 1,
                        inVoice = p.optInt("in_voice", 0) == 1,
                        userHandle = p.optString("user_handle"),
                        avatarBase64 = p.optString("avatar_base64")
                    )
                )
            }
        }
        val messagesArray = json.optJSONArray("messages")
        val messagesList = mutableListOf<RoomChatMessage>()
        if (messagesArray != null) {
            for (i in 0 until messagesArray.length()) {
                val m = messagesArray.getJSONObject(i)
                messagesList.add(
                    RoomChatMessage(
                        id = m.optLong("id"),
                        senderId = m.optString("sender_id"),
                        senderName = m.optString("sender_name"),
                        messageType = m.optString("message_type", "TEXT"),
                        content = m.optString("content"),
                        createdAt = m.optLong("created_at")
                    )
                )
            }
        }
        return RoomSyncResult("success", roomObj, parts, messagesList)
    }
}