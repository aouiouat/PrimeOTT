package com.primeott.app.data.repository

import android.content.Context
import com.primeott.app.core.AppConfig
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.domain.model.Channel
import com.primeott.app.domain.model.StreamSource
import com.primeott.app.domain.model.VodItem
import com.primeott.app.presentation.common.LocaleHelper
import com.primeott.app.presentation.friends.FriendsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AiQuota(
    val enabled: Boolean = true,
    val used: Int = 0,
    val limit: Int = 20,
    val remaining: Int = 20,
    val engine: String = "cloudflare-workers-ai"
)

data class AiRecommendation(
    val tmdbId: String,
    val mediaType: String, // "movie" | "tv"
    val title: String,
    val year: String,
    val rating: Double,
    val posterUrl: String,
    val backdropUrl: String,
    val overview: String,
    val reason: String
) {
    fun toVodItem(): VodItem {
        val ratingStr = if (rating > 0.0) String.format(java.util.Locale.US, "%.1f", rating) else "7.5"
        return VodItem(
            id = tmdbId,
            title = title,
            category = if (mediaType == "tv") "Series" else "Movies",
            rating = ratingStr,
            year = year,
            posterUrl = posterUrl,
            streamUrls = emptyList(),
            isSeries = mediaType == "tv",
            description = overview.ifBlank { reason },
            backdropUrl = backdropUrl.ifBlank { posterUrl }
        )
    }
}

data class AiLiveChannel(
    val id: String,
    val categoryId: String,
    val categoryName: String,
    val name: String,
    val logoUrl: String,
    val streamUrl: String,
    val sources: List<StreamSource>
) {
    fun toChannel(): Channel = Channel(
        id = id,
        categoryId = categoryId,
        name = name,
        logoUrl = logoUrl,
        streamUrls = sources.map { it.url }.ifEmpty { listOfNotNull(streamUrl.takeIf { it.isNotBlank() }) },
        isFavorite = false,
        namedSources = sources
    )
}

data class AiChatTurn(
    val role: String, // "user" | "assistant"
    val text: String
)

data class AiChatResult(
    val success: Boolean,
    val errorType: String = "",
    val errorMessage: String = "",
    val engine: String = "",
    val cached: Boolean = false,
    val reply: String = "",
    val recommendations: List<AiRecommendation> = emptyList(),
    val liveChannels: List<AiLiveChannel> = emptyList(),
    val quota: AiQuota? = null
)

data class AiDetailSummaryResult(
    val success: Boolean,
    val errorType: String = "",
    val errorMessage: String = "",
    val summaryNoSpoiler: String = "",
    val familyFriendly: String = "moderate", // "yes" | "moderate" | "no"
    val familyNote: String = "",
    val vibeTags: List<String> = emptyList(),
    val similar: List<AiRecommendation> = emptyList(),
    val quota: AiQuota? = null
)

object ReyzoAiRepository {

    private const val PREF_AI_CACHE = "reyzo_ai_local_cache_v1"
    private const val FOR_YOU_TTL_MS = 2L * 60L * 60L * 1000L // 2h local cache for Home "AI Picked For You"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val aiHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(28, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private fun baseUrl(): String = AppConfig.REYZO_API_URL.trimEnd('/')

    private fun readJwt(context: Context): String {
        return context.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
            .getString("auth_jwt_token", "").orEmpty()
    }

    private fun parseRecommendations(arr: JSONArray?): List<AiRecommendation> {
        if (arr == null) return emptyList()
        val out = ArrayList<AiRecommendation>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tmdbId = o.optString("tmdb_id", "").trim()
            val title = o.optString("title", "").trim()
            if (tmdbId.isEmpty() || title.isEmpty()) continue
            out.add(
                AiRecommendation(
                    tmdbId = tmdbId,
                    mediaType = o.optString("media_type", "movie").lowercase(),
                    title = title,
                    year = o.optString("year", ""),
                    rating = o.optDouble("rating", 0.0),
                    posterUrl = o.optString("poster_url", ""),
                    backdropUrl = o.optString("backdrop_url", ""),
                    overview = o.optString("overview", ""),
                    reason = o.optString("reason", "")
                )
            )
        }
        return out
    }

    private fun parseLiveChannels(arr: JSONArray?): List<AiLiveChannel> {
        if (arr == null) return emptyList()
        val out = ArrayList<AiLiveChannel>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            val name = o.optString("name", "").trim()
            val streamUrl = o.optString("stream_url", "").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val srcsArr = o.optJSONArray("sources")
            val sources = ArrayList<StreamSource>()
            if (srcsArr != null) {
                for (j in 0 until srcsArr.length()) {
                    val s = srcsArr.optJSONObject(j) ?: continue
                    val u = s.optString("url", "").trim()
                    if (u.isNotEmpty()) {
                        sources.add(
                            StreamSource(
                                label = s.optString("label", "Server ${j + 1}").ifBlank { "Server ${j + 1}" },
                                url = u
                            )
                        )
                    }
                }
            }
            if (sources.isEmpty() && streamUrl.isNotEmpty()) {
                sources.add(StreamSource(label = "Live", url = streamUrl))
            }
            if (sources.isNotEmpty()) {
                out.add(
                    AiLiveChannel(
                        id = id,
                        categoryId = o.optString("category_id", ""),
                        categoryName = o.optString("category_name", ""),
                        name = name,
                        logoUrl = o.optString("logo_url", ""),
                        streamUrl = sources.first().url,
                        sources = sources
                    )
                )
            }
        }
        return out
    }

    private fun parseQuota(obj: JSONObject?): AiQuota? {
        if (obj == null) return null
        return AiQuota(
            enabled = obj.optBoolean("enabled", true),
            used = obj.optInt("used", 0),
            limit = obj.optInt("limit", SessionManager.AI_DAILY_LIMIT),
            remaining = obj.optInt("remaining", SessionManager.AI_DAILY_LIMIT),
            engine = obj.optString("engine", "cloudflare-workers-ai")
        )
    }

    suspend fun fetchQuota(context: Context): AiQuota = withContext(Dispatchers.IO) {
        try {
            val devId = SessionManager.getDeviceId(context)
            val userKey = FriendsManager.getCurrentUserKey(context)
            val url = "${baseUrl()}/api/ai/quota?device_id=${android.net.Uri.encode(devId)}&user=${android.net.Uri.encode(userKey)}"
            val reqBuilder = Request.Builder().url(url).get().header("User-Agent", "REYZO-App/3.4")
            val jwt = readJwt(context)
            if (jwt.isNotBlank()) reqBuilder.header("Authorization", "Bearer $jwt")
            aiHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (raw.trim().startsWith("{")) {
                    val json = JSONObject(raw)
                    return@withContext AiQuota(
                        enabled = json.optBoolean("enabled", SessionManager.AI_ENABLED),
                        used = json.optInt("used", 0),
                        limit = json.optInt("limit", SessionManager.AI_DAILY_LIMIT),
                        remaining = json.optInt("remaining", SessionManager.AI_DAILY_LIMIT),
                        engine = json.optString("engine", "cloudflare-workers-ai")
                    )
                }
            }
        } catch (_: Exception) {}
        return@withContext AiQuota(
            enabled = SessionManager.AI_ENABLED,
            used = 0,
            limit = SessionManager.AI_DAILY_LIMIT,
            remaining = SessionManager.AI_DAILY_LIMIT
        )
    }

    suspend fun sendChat(
        context: Context,
        mode: String = "chat",
        message: String,
        history: List<AiChatTurn> = emptyList(),
        favorites: List<String> = emptyList(),
        recent: List<String> = emptyList()
    ): AiChatResult = withContext(Dispatchers.IO) {
        try {
            val lang = SessionManager.getLanguage(context)
            val payload = JSONObject().apply {
                put("mode", mode)
                put("lang", lang)
                put("message", message)
                put("deviceId", SessionManager.getDeviceId(context))
                put("userKey", FriendsManager.getCurrentUserKey(context))
                if (history.isNotEmpty()) {
                    put("history", JSONArray().apply {
                        history.takeLast(4).forEach { h ->
                            put(JSONObject().apply {
                                put("role", h.role)
                                put("text", h.text)
                            })
                        }
                    })
                }
                if (favorites.isNotEmpty()) {
                    put("favorites", JSONArray().apply { favorites.take(12).forEach { put(it) } })
                }
                if (recent.isNotEmpty()) {
                    put("recent", JSONArray().apply { recent.take(10).forEach { put(it) } })
                }
            }

            val reqBuilder = Request.Builder()
                .url("${baseUrl()}/api/ai/chat")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .header("User-Agent", "REYZO-App/3.4")
            val jwt = readJwt(context)
            if (jwt.isNotBlank()) reqBuilder.header("Authorization", "Bearer $jwt")

            aiHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = if (raw.trim().startsWith("{")) JSONObject(raw) else JSONObject()
                val status = json.optString("status", "")
                if (resp.isSuccessful && status == "success") {
                    return@withContext AiChatResult(
                        success = true,
                        engine = json.optString("engine", ""),
                        cached = json.optBoolean("cached", false),
                        reply = json.optString("reply", ""),
                        recommendations = parseRecommendations(json.optJSONArray("recommendations")),
                        liveChannels = parseLiveChannels(json.optJSONArray("live_channels")),
                        quota = parseQuota(json.optJSONObject("quota"))
                    )
                }
                return@withContext AiChatResult(
                    success = false,
                    errorType = json.optString("errorType", status),
                    errorMessage = json.optString("message", ""),
                    quota = parseQuota(json.optJSONObject("quota"))
                )
            }
        } catch (e: Exception) {
            return@withContext AiChatResult(success = false, errorType = "NETWORK", errorMessage = e.message.orEmpty())
        }
    }

    suspend fun fetchDetailSummary(
        context: Context,
        tmdbId: String,
        mediaType: String,
        title: String,
        overview: String,
        genres: String,
        year: String
    ): AiDetailSummaryResult = withContext(Dispatchers.IO) {
        try {
            val lang = SessionManager.getLanguage(context)
            val payload = JSONObject().apply {
                put("tmdb_id", tmdbId)
                put("media_type", mediaType)
                put("title", title)
                put("overview", overview)
                put("genres", genres)
                put("year", year)
                put("lang", lang)
                put("deviceId", SessionManager.getDeviceId(context))
                put("userKey", FriendsManager.getCurrentUserKey(context))
            }

            val reqBuilder = Request.Builder()
                .url("${baseUrl()}/api/ai/detail-summary")
                .post(payload.toString().toRequestBody(JSON_MEDIA))
                .header("User-Agent", "REYZO-App/3.4")
            val jwt = readJwt(context)
            if (jwt.isNotBlank()) reqBuilder.header("Authorization", "Bearer $jwt")

            aiHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = if (raw.trim().startsWith("{")) JSONObject(raw) else JSONObject()
                if (resp.isSuccessful && json.optString("status") == "success") {
                    val tagsArr = json.optJSONArray("vibe_tags")
                    val tags = ArrayList<String>()
                    if (tagsArr != null) {
                        for (i in 0 until tagsArr.length()) {
                            val s = tagsArr.optString(i).trim()
                            if (s.isNotEmpty()) tags.add(s)
                        }
                    }
                    return@withContext AiDetailSummaryResult(
                        success = true,
                        summaryNoSpoiler = json.optString("summary_no_spoiler", ""),
                        familyFriendly = json.optString("family_friendly", "moderate"),
                        familyNote = json.optString("family_note", ""),
                        vibeTags = tags,
                        similar = parseRecommendations(json.optJSONArray("similar")),
                        quota = parseQuota(json.optJSONObject("quota"))
                    )
                }
                return@withContext AiDetailSummaryResult(
                    success = false,
                    errorType = json.optString("errorType", ""),
                    errorMessage = json.optString("message", ""),
                    quota = parseQuota(json.optJSONObject("quota"))
                )
            }
        } catch (e: Exception) {
            return@withContext AiDetailSummaryResult(success = false, errorType = "NETWORK", errorMessage = e.message.orEmpty())
        }
    }

    /**
     * Personalized "AI Picked For You" for Home screen:
     * Reads user's My List favorites + recent watch history locally, caches results for 2h per taste fingerprint.
     */
    suspend fun fetchPersonalizedForYou(
        context: Context,
        forceRefresh: Boolean = false
    ): List<AiRecommendation> = withContext(Dispatchers.IO) {
        if (!SessionManager.AI_ENABLED) return@withContext emptyList()
        val lang = SessionManager.getLanguage(context)
        val favTitles = SessionManager.getFavoriteVodList(context).map { it.title }.filter { it.isNotBlank() }.take(8)
        val recentTitles = SessionManager.getRecentEntries(context).map { it.second }.filter { it.isNotBlank() }.take(6)
        val fingerprint = "$lang|${favTitles.joinToString(",")}|${recentTitles.joinToString(",")}".hashCode().toString()

        val prefs = context.getSharedPreferences(PREF_AI_CACHE, Context.MODE_PRIVATE)
        if (!forceRefresh) {
            val savedFp = prefs.getString("for_you_fp", "")
            val savedTs = prefs.getLong("for_you_ts", 0L)
            val savedJson = prefs.getString("for_you_json", "")
            if (savedFp == fingerprint && !savedJson.isNullOrBlank() && (System.currentTimeMillis() - savedTs) < FOR_YOU_TTL_MS) {
                runCatching {
                    val arr = JSONArray(savedJson)
                    val parsed = parseRecommendations(arr)
                    if (parsed.isNotEmpty()) return@withContext parsed
                }
            }
        }

        val res = sendChat(
            context = context,
            mode = "for_you",
            message = "",
            favorites = favTitles,
            recent = recentTitles
        )
        if (res.success && res.recommendations.isNotEmpty()) {
            val arr = JSONArray()
            res.recommendations.forEach { r ->
                arr.put(JSONObject().apply {
                    put("tmdb_id", r.tmdbId)
                    put("media_type", r.mediaType)
                    put("title", r.title)
                    put("year", r.year)
                    put("rating", r.rating)
                    put("poster_url", r.posterUrl)
                    put("backdrop_url", r.backdropUrl)
                    put("overview", r.overview)
                    put("reason", r.reason)
                })
            }
            prefs.edit()
                .putString("for_you_fp", fingerprint)
                .putLong("for_you_ts", System.currentTimeMillis())
                .putString("for_you_json", arr.toString())
                .apply()
            return@withContext res.recommendations
        }
        return@withContext emptyList()
    }

    /** Universal cloud voice transcription fallback via Cloudflare Workers AI Whisper */
    suspend fun transcribeVoiceWav(
        context: Context,
        wavBytes: ByteArray
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (wavBytes.size < 512) return@withContext Pair(false, "")
        try {
            val lang = SessionManager.getLanguage(context)
            val b64 = android.util.Base64.encodeToString(wavBytes, android.util.Base64.NO_WRAP)
            val body = JSONObject().apply {
                put("audioBase64", b64)
                put("lang", lang)
            }
            val reqBuilder = Request.Builder()
                .url("${baseUrl()}/api/ai/transcribe")
                .post(body.toString().toRequestBody(JSON_MEDIA))
            val jwt = readJwt(context)
            if (jwt.isNotBlank()) reqBuilder.header("Authorization", "Bearer $jwt")
            val req = reqBuilder.build()
            aiHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (resp.isSuccessful && json?.optString("status") == "success") {
                    val text = json.optString("text", "").trim()
                    if (text.isNotEmpty()) return@withContext Pair(true, text)
                }
                val err = json?.optString("message", "").orEmpty()
                Pair(false, err)
            }
        } catch (e: Exception) {
            Pair(false, e.message.orEmpty())
        }
    }
}
