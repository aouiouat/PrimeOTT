package com.primeott.app.presentation.player

import android.content.Context
import android.net.Uri
import android.text.Html
import com.primeott.app.core.AppConfig
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.domain.model.SubtitleCue
import com.primeott.app.domain.model.SubtitleTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * محرك ترجمة احترافي عالي السرعة:
 * - جلب متوازي من عدة مصادر (Panel + Wyzie + OpenSubtitles v3 + ترجمات HLS المدمجة)
 * - كشف تلقائي لترميز اللغة العربية (UTF-8 / UTF-16 / Windows-1256) وفك ضغط GZIP و ZIP
 * - دعم كامل لصيغ SRT / WebVTT / ASS / SSA وملفات HLS VTT المجزأة
 * - بحث ثنائي O(log N) مع دعم التداخل (Overlapping Cues) وضبط اتجاه العربية (RTL BiDi)
 */
object SubtitleEngine {

    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
    private const val CACHE_TTL_MS = 15 * 60 * 1000L

    private val subClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 48
            maxRequestsPerHost = 12
        })
        .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val trackListCache = ConcurrentHashMap<String, Pair<Long, List<SubtitleTrack>>>()
    private val parsedCuesCache = ConcurrentHashMap<String, List<SubtitleCue>>()
    private val imdbIdCache = ConcurrentHashMap<String, String>()

    private val srtVttTimeRegex = Regex(
        """(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[.,](\d{1,3})\s*-->\s*(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[.,](\d{1,3})"""
    )
    private val assDialogueRegex = Regex(
        """^Dialogue:\s*\d+,(\d+:\d{2}:\d{2}\.\d{1,3}),(\d+:\d{2}:\d{2}\.\d{1,3}),[^,]*,[^,]*,\d*,\d*,\d*,[^,]*,(.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val assTagRegex = Regex("""\{[^}]*\}""")
    private val htmlTagRegex = Regex("""<[^>]*>""")
    private val assHexGarbageRegex = Regex("""[0-9a-zA-Z]*&H[0-9A-Fa-f]+&\\?[a-zA-Z0-9\\&]*\}?""")
    private val hlsAttrRegex = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")

    fun clearCache() {
        trackListCache.clear()
        parsedCuesCache.clear()
    }

    private fun cleanTmdbId(raw: String): String =
        raw.replace("tmdb_movie_", "")
            .replace("tmdb_tv_", "")
            .replace("tmdb_", "")
            .trim()

    fun normalizeLangCode(raw: String): String {
        val r = raw.lowercase(Locale.ROOT).trim()
        return when {
            r == "ara" || r == "arb" || r.startsWith("ar") || r.contains("arab") || r.contains("عرب") -> "ar"
            r == "eng" || r.startsWith("en") || r.contains("engl") -> "en"
            r == "fre" || r == "fra" || r.startsWith("fr") || r.contains("fren") || r.contains("fran") -> "fr"
            r == "spa" || r.startsWith("es") || r.contains("span") -> "es"
            r == "tur" || r.startsWith("tr") || r.contains("turk") -> "tr"
            r == "ger" || r == "deu" || r.startsWith("de") || r.contains("germ") -> "de"
            r == "ita" || r.startsWith("it") || r.contains("ital") -> "it"
            r == "por" || r.startsWith("pt") || r.contains("port") -> "pt"
            r == "rus" || r.startsWith("ru") || r.contains("russ") -> "ru"
            r == "kor" || r.startsWith("ko") || r.contains("kore") -> "ko"
            r == "jpn" || r.startsWith("ja") || r.contains("japa") -> "ja"
            r.length >= 2 -> r.take(2)
            else -> "en"
        }
    }

    fun formatLangDisplayName(code: String, fallback: String = ""): String {
        return when (normalizeLangCode(code)) {
            "ar" -> "العربية (Arabic)"
            "en" -> "English"
            "fr" -> "Français"
            "es" -> "Español"
            "tr" -> "Türkçe"
            "de" -> "Deutsch"
            "it" -> "Italiano"
            "pt" -> "Português"
            "ru" -> "Русский"
            "ko" -> "한국어"
            "ja" -> "日本語"
            else -> fallback.ifBlank { code.uppercase(Locale.ROOT) }
        }
    }

    fun getCleanShortLangName(codeRaw: String, fallbackLabel: String = ""): String {
        return when (normalizeLangCode(codeRaw)) {
            "ar" -> "العربية"
            "en" -> "English"
            "fr" -> "Français"
            "es" -> "Español"
            "tr" -> "Türkçe"
            "de" -> "Deutsch"
            "it" -> "Italiano"
            "pt" -> "Português"
            "ru" -> "Русский"
            "ko" -> "한국어"
            "ja" -> "日本語"
            else -> fallbackLabel.substringBefore("(").substringBefore("-").trim().ifEmpty { "Subtitle" }
        }
    }

    /**
     * جلب جميع الترجمات المتاحة بالتوازي الفائق مع التخزين المؤقت
     */
    suspend fun fetchSubtitlesParallel(
        tmdbId: String,
        imdbId: String = "",
        isSeries: Boolean = false,
        season: Int = 1,
        episode: Int = 1,
        forceRefresh: Boolean = false
    ): List<SubtitleTrack> = withContext(Dispatchers.IO) {
        val cleanId = cleanTmdbId(tmdbId)
        if (cleanId.isEmpty() || cleanId == "0") return@withContext emptyList()

        val cacheKey = "${if (isSeries) "tv" else "m"}_${cleanId}_${season}_$episode"
        if (!forceRefresh) {
            trackListCache[cacheKey]?.let { (ts, cached) ->
                if (System.currentTimeMillis() - ts < CACHE_TTL_MS && cached.isNotEmpty()) {
                    return@withContext cached
                }
            }
        }

        val merged = coroutineScope {
            val resolvedImdbDeferred = async {
                val trimmed = imdbId.trim()
                if (trimmed.startsWith("tt")) {
                    imdbIdCache[cacheKey] = trimmed
                    trimmed
                } else {
                    imdbIdCache[cacheKey] ?: resolveImdbIdFast(cleanId, isSeries).also {
                        if (it.isNotEmpty()) imdbIdCache[cacheKey] = it
                    }
                }
            }

            // 1. Panel API
            val panelDeferred = async {
                withTimeoutOrNull(3500L) {
                    fetchFromPanel(cleanId, imdbId.trim(), isSeries, season, episode)
                }.orEmpty()
            }

            // 2. Wyzie by TMDB ID (لا ينتظر IMDb!)
            val wyzieTmdbDeferred = async {
                withTimeoutOrNull(4200L) {
                    fetchFromWyzie(cleanId, isSeries, season, episode)
                }.orEmpty()
            }

            // 3. مصادر IMDb (Wyzie IMDb + Stremio OpenSubtitles v3) بالتوازي فور جاهزية IMDb
            val imdbSourcesDeferred = async {
                val resolvedImdb = withTimeoutOrNull(2500L) { resolvedImdbDeferred.await() }.orEmpty()
                if (resolvedImdb.isEmpty()) return@async emptyList<SubtitleTrack>()
                val cleanImdb = if (resolvedImdb.startsWith("tt")) resolvedImdb else "tt$resolvedImdb"
                val osDeferred = async {
                    withTimeoutOrNull(4200L) {
                        fetchFromStremioOpenSubtitles(cleanImdb, isSeries, season, episode)
                    }.orEmpty()
                }
                val wyzieImdbDeferred = async {
                    withTimeoutOrNull(4200L) {
                        fetchFromWyzie(cleanImdb, isSeries, season, episode)
                    }.orEmpty()
                }
                osDeferred.await() + wyzieImdbDeferred.await()
            }

            val allLists = awaitAll(panelDeferred, wyzieTmdbDeferred, imdbSourcesDeferred)
            dedupeAndRankTracks(allLists.flatten())
        }

        if (merged.isNotEmpty()) {
            trackListCache[cacheKey] = System.currentTimeMillis() to merged
        }
        merged
    }

    /**
     * استخراج الترجمات المدمجة داخل ملف HLS Master Playlist (.m3u8) بدون التأثير على ExoPlayer
     */
    suspend fun extractHlsSubtitlesFromMasterPlaylist(
        m3u8Url: String,
        headers: Map<String, String> = emptyMap()
    ): List<SubtitleTrack> = withContext(Dispatchers.IO) {
        if (m3u8Url.isBlank()) return@withContext emptyList()
        val lower = m3u8Url.lowercase(Locale.ROOT)
        if (!lower.contains(".m3u8") && !lower.contains("/playlist/") && !lower.contains("master.txt") && !lower.contains("/hls/")) {
            return@withContext emptyList()
        }
        try {
            val body = httpGetString(m3u8Url, headers)
            if (!body.contains("#EXT-X-MEDIA", ignoreCase = true)) return@withContext emptyList()

            val tracks = ArrayList<SubtitleTrack>()
            body.lineSequence().forEachIndexed { lineIdx, rawLine ->
                val line = rawLine.trim()
                if (line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) &&
                    line.contains("TYPE=SUBTITLES", ignoreCase = true)
                ) {
                    val attrs = parseHlsAttributes(line.substringAfter(":"))
                    val rawUri = attrs["URI"]?.trim().orEmpty()
                    if (rawUri.isEmpty()) return@forEachIndexed
                    val resolvedUri = resolveRelativeUrl(m3u8Url, rawUri)
                    val rawLang = attrs["LANGUAGE"] ?: attrs["NAME"] ?: "en"
                    val langCode = normalizeLangCode(rawLang)
                    val rawName = attrs["NAME"]?.trim().orEmpty()
                    val displayLabel = if (rawName.isNotEmpty()) {
                        "${getCleanShortLangName(langCode, rawName)} • ⚡"
                    } else {
                        "${formatLangDisplayName(langCode)} • ⚡"
                    }
                    tracks.add(
                        SubtitleTrack(
                            id = "hls_sub_${resolvedUri.hashCode()}_$lineIdx",
                            languageCode = langCode,
                            languageLabel = displayLabel,
                            releaseName = "Stream Synced",
                            url = resolvedUri
                        )
                    )
                }
            }
            dedupeAndRankTracks(tracks)
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * تحميل وتحليل ملف ترجمة من الإنترنت مع دعم GZIP / ZIP / Windows-1256 / HLS WebVTT Playlist
     */
    suspend fun downloadAndParseSubtitle(
        track: SubtitleTrack,
        headers: Map<String, String> = emptyMap()
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        parsedCuesCache[track.url]?.let { cached ->
            if (cached.isNotEmpty()) return@withContext cached
        }

        try {
            val rawBytes = httpGetBytes(track.url, headers) ?: return@withContext emptyList()
            val decodedText = decodeSubtitleBytes(rawBytes, track.url, track.languageCode)
            if (decodedText.isBlank()) return@withContext emptyList()

            val cues = if (decodedText.trimStart().startsWith("#EXTM3U", ignoreCase = true)) {
                parseHlsSubtitlePlaylist(track.url, decodedText, headers, track.languageCode)
            } else {
                parseSubtitleContent(decodedText)
            }

            if (cues.isNotEmpty()) {
                if (parsedCuesCache.size > 24) {
                    parsedCuesCache.keys.firstOrNull()?.let { parsedCuesCache.remove(it) }
                }
                parsedCuesCache[track.url] = cues
            }
            cues
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * قراءة وتحليل ملف ترجمة محلي (SRT / VTT / ASS / ZIP / Windows-1256)
     */
    suspend fun parseLocalSubtitleUri(context: Context, uri: Uri): List<SubtitleCue> =
        withContext(Dispatchers.IO) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext emptyList()
                val text = decodeSubtitleBytes(bytes, uri.toString(), languageHint = "ar")
                parseSubtitleContent(text)
            } catch (_: Exception) {
                emptyList()
            }
        }

    /**
     * تحليل شامل لصيغ SRT و WebVTT و ASS/SSA مع تنظيف كامل للوسوم وترتيب زمني للبحث الثنائي
     */
    fun parseSubtitleContent(raw: String): List<SubtitleCue> {
        if (raw.isBlank()) return emptyList()
        val normalized = raw
            .replace("\uFEFF", "")
            .replace("\r\n", "\n")
            .replace("\r", "\n")

        // كشف صيغة ASS / SSA
        if (normalized.contains("[Events]", ignoreCase = true) ||
            normalized.contains("\nDialogue:", ignoreCase = true)
        ) {
            val assCues = parseAssContent(normalized)
            if (assCues.isNotEmpty()) return assCues
        }

        val cues = ArrayList<SubtitleCue>(512)
        val lines = normalized.split("\n")
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            val match = srtVttTimeRegex.find(line)
            if (match != null) {
                val startMs = parseRegexTime(
                    match.groupValues[1],
                    match.groupValues[2],
                    match.groupValues[3],
                    match.groupValues[4]
                )
                val endMs = parseRegexTime(
                    match.groupValues[5],
                    match.groupValues[6],
                    match.groupValues[7],
                    match.groupValues[8]
                )
                i++
                val textBuilder = StringBuilder()
                while (i < lines.size) {
                    val cur = lines[i].trim()
                    if (cur.isEmpty()) break
                    // تجنب ابتلاع التوقيت التالي إذا لم يوجد سطر فارغ فاصل في بعض ملفات SRT الرديئة
                    if (srtVttTimeRegex.containsMatchIn(cur)) {
                        i--
                        break
                    }
                    if (textBuilder.isNotEmpty()) textBuilder.append("\n")
                    textBuilder.append(cur)
                    i++
                }
                val cleaned = sanitizeCueText(textBuilder.toString())
                if (cleaned.isNotEmpty() && endMs > startMs) {
                    cues.add(SubtitleCue(startMs, endMs, cleaned))
                }
            }
            i++
        }

        if (cues.size > 1) {
            cues.sortBy { it.startMs }
        }
        return cues
    }

    /**
     * بحث ثنائي فائق السرعة O(log N) مع دعم الجمل المتداخلة وضبط BiDi للغة العربية
     */
    fun findActiveSubtitleText(cues: List<SubtitleCue>, positionMs: Long): String {
        if (cues.isEmpty()) return ""
        val pos = positionMs.coerceAtLeast(0L)

        // Binary search لأكبر فهرس فيه startMs <= pos
        var low = 0
        var high = cues.lastIndex
        var upperBound = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (cues[mid].startMs <= pos) {
                upperBound = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        if (upperBound < 0) return ""

        // فحص نافذة صغيرة للخلف لالتقاط الترجمات المتداخلة (Overlapping cues)
        val windowStart = (upperBound - 8).coerceAtLeast(0)
        var singleMatch: String? = null
        var multiMatches: ArrayList<String>? = null

        for (idx in windowStart..upperBound) {
            val c = cues[idx]
            if (pos in c.startMs..c.endMs) {
                if (singleMatch == null) {
                    singleMatch = c.text
                } else if (singleMatch != c.text) {
                    if (multiMatches == null) {
                        multiMatches = ArrayList<String>(3).apply { add(singleMatch) }
                    }
                    if (!multiMatches.contains(c.text)) {
                        multiMatches.add(c.text)
                    }
                }
            }
        }

        val combined = when {
            multiMatches != null -> multiMatches.joinToString("\n")
            singleMatch != null -> singleMatch
            else -> return ""
        }
        return applyBidiFormatting(combined)
    }

    /**
     * إضافة علامة الاتجاه RTL لأسطر العربية حتى لا تقفز علامات الترقيم (.,!?) للجهة الخطأ
     */
    fun applyBidiFormatting(text: String): String {
        if (!containsArabic(text)) return text
        val lines = text.split("\n")
        return lines.joinToString("\n") { line ->
            val trimmed = line.trim()
            if (trimmed.isNotEmpty() && containsArabic(trimmed)) "\u200F$trimmed" else trimmed
        }
    }

    fun containsArabic(text: String): Boolean {
        for (ch in text) {
            if (ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' || ch in '\uFB50'..'\uFDFF' || ch in '\uFE70'..'\uFEFF') {
                return true
            }
        }
        return false
    }

    fun sanitizeCueText(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
            .replace("\\N", "\n")
            .replace("\\n", "\n")
            .replace("\\h", " ")
            .replace(assTagRegex, "")
            .replace(assHexGarbageRegex, "")
            .replace(htmlTagRegex, "")

        if (text.contains('&')) {
            text = runCatching {
                Html.fromHtml(text.replace("\n", "<br/>"), Html.FROM_HTML_MODE_LEGACY).toString()
            }.getOrDefault(text)
        }

        return text
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
    }

    fun decodeSubtitleBytes(bytes: ByteArray, urlHint: String = "", languageHint: String = ""): String {
        if (bytes.isEmpty()) return ""

        // 1. فك ضغط GZIP إن وجد
        val payload: ByteArray = when {
            bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte() -> {
                runCatching {
                    GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
                }.getOrDefault(bytes)
            }
            // 2. فك ضغط ZIP إن وجد (شائع في ملفات OpenSubtitles / SubDL)
            bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
                    bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte() -> {
                extractSubtitleFromZip(bytes) ?: bytes
            }
            urlHint.endsWith(".gz", ignoreCase = true) -> {
                runCatching {
                    GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }
                }.getOrDefault(bytes)
            }
            else -> bytes
        }

        if (payload.isEmpty()) return ""

        // 3. فحص BOM
        if (payload.size >= 3 &&
            payload[0] == 0xEF.toByte() &&
            payload[1] == 0xBB.toByte() &&
            payload[2] == 0xBF.toByte()
        ) {
            return String(payload, 3, payload.size - 3, Charsets.UTF_8)
        }
        if (payload.size >= 2 && payload[0] == 0xFF.toByte() && payload[1] == 0xFE.toByte()) {
            return String(payload, 2, payload.size - 2, Charsets.UTF_16LE)
        }
        if (payload.size >= 2 && payload[0] == 0xFE.toByte() && payload[1] == 0xFF.toByte()) {
            return String(payload, 2, payload.size - 2, Charsets.UTF_16BE)
        }

        // 4. فحص UTF-8 الصارم (يرفض أي بايت Windows-1256 غير صالح في UTF-8)
        val strictUtf8 = runCatching {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(payload)).toString()
        }.getOrNull()
        if (strictUtf8 != null) return strictUtf8

        // 5. Fallback ذكي لترميز العربية Windows-1256 (يحل مشكلة رموز الاستفهام في الترجمة العربية 100%)
        val normLang = normalizeLangCode(languageHint)
        if (normLang == "ar" || looksLikeWindows1256Arabic(payload)) {
            return runCatching {
                String(payload, Charset.forName("windows-1256"))
            }.getOrElse { String(payload, Charsets.UTF_8) }
        }

        // 6. Fallback للغات الأوروبية (الفرنسية/الإسبانية/التركية)
        val fallbackCharset = when (normLang) {
            "tr" -> "windows-1254"
            "ru" -> "windows-1251"
            else -> "windows-1252"
        }
        return runCatching {
            String(payload, Charset.forName(fallbackCharset))
        }.getOrElse { String(payload, Charsets.ISO_8859_1) }
    }

    private fun looksLikeWindows1256Arabic(bytes: ByteArray): Boolean {
        var arabicByteHits = 0
        val limit = minOf(bytes.size, 4096)
        for (i in 0 until limit) {
            val b = bytes[i].toInt() and 0xFF
            // في CP1256 تقع حروف العربية الأساسية بين 0xC1 و 0xED (أ، ب، ت، ل، م، ن، ي...)
            if (b in 0xC1..0xDA || b in 0xDD..0xED) {
                arabicByteHits++
            }
        }
        return arabicByteHits >= 18
    }

    private fun extractSubtitleFromZip(zipBytes: ByteArray): ByteArray? {
        return runCatching {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name.lowercase(Locale.ROOT)
                    if (!entry.isDirectory &&
                        (name.endsWith(".srt") || name.endsWith(".vtt") || name.endsWith(".ass") || name.endsWith(".ssa"))
                    ) {
                        return@use zis.readBytes()
                    }
                    entry = zis.nextEntry
                }
                null
            }
        }.getOrNull()
    }

    private fun parseAssContent(normalized: String): List<SubtitleCue> {
        val cues = ArrayList<SubtitleCue>(512)
        normalized.lineSequence().forEach { rawLine ->
            val m = assDialogueRegex.find(rawLine.trim()) ?: return@forEach
            val startMs = parseAssTimeMs(m.groupValues[1])
            val endMs = parseAssTimeMs(m.groupValues[2])
            val text = sanitizeCueText(m.groupValues[3])
            if (text.isNotEmpty() && endMs > startMs) {
                cues.add(SubtitleCue(startMs, endMs, text))
            }
        }
        if (cues.size > 1) cues.sortBy { it.startMs }
        return cues
    }

    private fun parseAssTimeMs(raw: String): Long {
        val parts = raw.trim().split(":")
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: 0L
        val m = parts[1].toLongOrNull() ?: 0L
        val secParts = parts[2].split(".")
        val s = secParts[0].toLongOrNull() ?: 0L
        val frac = secParts.getOrNull(1)?.padEnd(3, '0')?.take(3)?.toLongOrNull() ?: 0L
        return (h * 3600_000L) + (m * 60_000L) + (s * 1000L) + frac
    }

    private fun parseRegexTime(hStr: String, mStr: String, sStr: String, msStr: String): Long {
        val h = hStr.toLongOrNull() ?: 0L
        val m = mStr.toLongOrNull() ?: 0L
        val s = sStr.toLongOrNull() ?: 0L
        val ms = msStr.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return (h * 3600_000L) + (m * 60_000L) + (s * 1000L) + ms
    }

    private suspend fun parseHlsSubtitlePlaylist(
        playlistUrl: String,
        playlistBody: String,
        headers: Map<String, String>,
        languageHint: String
    ): List<SubtitleCue> = coroutineScope {
        val segmentUrls = playlistBody.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { resolveRelativeUrl(playlistUrl, it) }
            .distinct()
            .take(80)
            .toList()

        if (segmentUrls.isEmpty()) return@coroutineScope emptyList()

        val allCues = ArrayList<SubtitleCue>(512)
        // تحميل على دفعات متوازية (8 مقاطع في نفس الوقت) لسرعة فائقة
        segmentUrls.chunked(8).forEach { batch ->
            val batchResults = batch.map { segUrl ->
                async(Dispatchers.IO) {
                    val bytes = httpGetBytes(segUrl, headers) ?: return@async emptyList<SubtitleCue>()
                    val txt = decodeSubtitleBytes(bytes, segUrl, languageHint)
                    parseSubtitleContent(txt)
                }
            }.awaitAll()
            batchResults.forEach { allCues.addAll(it) }
        }
        val unique = allCues.distinctBy { "${it.startMs}_${it.endMs}_${it.text}" }
            .sortedBy { it.startMs }
        unique
    }

    private fun resolveImdbIdFast(cleanTmdbId: String, isSeries: Boolean): String {
        return try {
            val type = if (isSeries) "tv" else "movie"
            val url = "${AppConfig.TMDB_API_BASE}/$type/$cleanTmdbId/external_ids?api_key=${AppConfig.TMDB_API_KEY}"
            val raw = httpGetString(url)
            if (raw.isBlank()) return ""
            JSONObject(raw).optString("imdb_id", "").takeIf { it.startsWith("tt") }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun fetchFromPanel(
        cleanTmdbId: String,
        imdbId: String,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): List<SubtitleTrack> {
        return try {
            val typeParam = if (isSeries) "tv" else "movie"
            val query = buildString {
                append("tmdb_id=").append(URLEncoder.encode(cleanTmdbId, "UTF-8"))
                append("&imdb_id=").append(URLEncoder.encode(imdbId, "UTF-8"))
                append("&type=").append(typeParam)
                append("&s=").append(season)
                append("&e=").append(episode)
            }
            val apiUrl = "${AppConfig.REYZO_API_URL.trimEnd('/')}/api/v2/subtitles?$query"
            val raw = httpGetString(apiUrl)
            if (!raw.trimStart().startsWith("{")) return emptyList()
            val arr = JSONObject(raw).optJSONArray("subtitles") ?: return emptyList()
            val list = ArrayList<SubtitleTrack>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val subUrl = obj.optString("url").trim()
                if (subUrl.isEmpty()) continue
                val langCode = normalizeLangCode(obj.optString("lang", "ar"))
                list.add(
                    SubtitleTrack(
                        id = obj.optString("id", "panel_sub_$i"),
                        languageCode = langCode,
                        languageLabel = obj.optString("label", formatLangDisplayName(langCode)),
                        releaseName = obj.optString("release", "REYZO Cloud"),
                        url = subUrl
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchFromWyzie(
        queryId: String,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): List<SubtitleTrack> {
        return try {
            val wyzieUrl = if (isSeries) {
                "https://sub.wyzie.ru/search?id=$queryId&season=$season&episode=$episode"
            } else {
                "https://sub.wyzie.ru/search?id=$queryId"
            }
            val raw = httpGetString(wyzieUrl)
            if (!raw.trimStart().startsWith("[")) return emptyList()
            val arr = JSONArray(raw)
            val list = ArrayList<SubtitleTrack>(minOf(arr.length(), 60))
            for (i in 0 until minOf(arr.length(), 60)) {
                val o = arr.optJSONObject(i) ?: continue
                val subUrl = o.optString("url", "").trim()
                if (subUrl.isEmpty()) continue
                val langCode = normalizeLangCode(o.optString("language", "en"))
                val display = formatLangDisplayName(langCode, o.optString("display", ""))
                val release = o.optString("release", "").ifBlank {
                    o.optString("source", "WEB-DL.1080p")
                }
                list.add(
                    SubtitleTrack(
                        id = o.optString("id", "wyzie_${queryId}_$i"),
                        languageCode = langCode,
                        languageLabel = display,
                        releaseName = release,
                        url = subUrl
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchFromStremioOpenSubtitles(
        cleanImdb: String,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): List<SubtitleTrack> {
        return try {
            val url = if (isSeries) {
                "https://opensubtitles-v3.strem.io/subtitles/series/$cleanImdb:$season:$episode.json"
            } else {
                "https://opensubtitles-v3.strem.io/subtitles/movie/$cleanImdb.json"
            }
            val raw = httpGetString(url)
            if (!raw.trimStart().startsWith("{")) return emptyList()
            val subsArr = JSONObject(raw).optJSONArray("subtitles") ?: return emptyList()
            val list = ArrayList<SubtitleTrack>(minOf(subsArr.length(), 60))
            for (i in 0 until minOf(subsArr.length(), 60)) {
                val o = subsArr.optJSONObject(i) ?: continue
                val subUrl = o.optString("url", "").trim()
                if (subUrl.isEmpty()) continue
                val langCode = normalizeLangCode(o.optString("lang", "eng"))
                if (langCode !in listOf("ar", "en", "fr", "es", "tr", "de", "it", "pt")) continue
                list.add(
                    SubtitleTrack(
                        id = o.optString("id", "osv3_$i"),
                        languageCode = langCode,
                        languageLabel = formatLangDisplayName(langCode),
                        releaseName = "OpenSubtitles.WEB-DL.${langCode.uppercase(Locale.ROOT)}",
                        url = subUrl
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun dedupeAndRankTracks(tracks: List<SubtitleTrack>): List<SubtitleTrack> {
        val seenUrls = HashSet<String>(tracks.size)
        val unique = ArrayList<SubtitleTrack>(tracks.size)
        for (t in tracks) {
            if (t.url.isNotBlank() && seenUrls.add(t.url)) {
                unique.add(t)
            }
        }
        return unique.sortedWith(
            compareBy(
                {
                    when (normalizeLangCode(it.languageCode)) {
                        "ar" -> 0
                        "en" -> 1
                        "fr" -> 2
                        "es" -> 3
                        "tr" -> 4
                        "de" -> 5
                        else -> 6
                    }
                },
                {
                    val r = it.releaseName.lowercase(Locale.ROOT)
                    when {
                        it.id.startsWith("local_") -> -1
                        it.id.startsWith("hls_sub_") || it.id.startsWith("stream_sync_") || r.contains("stream") -> 0
                        r.contains("reyzo") || r.contains("web-dl") || r.contains("webdl") || r.contains("webrip") || r.contains("nf") || r.contains("amzn") -> 1
                        r.contains("bluray") || r.contains("brrip") -> 3
                        else -> 2
                    }
                }
            )
        )
    }

    private fun parseHlsAttributes(attrStr: String): Map<String, String> {
        val map = HashMap<String, String>()
        hlsAttrRegex.findAll(attrStr).forEach { m ->
            val key = m.groupValues[1].uppercase(Locale.ROOT)
            val valStr = m.groupValues[3].ifEmpty { m.groupValues[4] }
            map[key] = valStr
        }
        return map
    }

    private fun resolveRelativeUrl(baseUrl: String, relative: String): String {
        val rel = relative.trim()
        if (rel.startsWith("http://", true) || rel.startsWith("https://", true)) return rel
        if (rel.startsWith("//")) return "https:$rel"
        return runCatching {
            val base = Uri.parse(baseUrl)
            val origin = "${base.scheme}://${base.authority}"
            if (rel.startsWith("/")) {
                "$origin$rel"
            } else {
                val baseNoQuery = baseUrl.substringBefore("?").substringBefore("#")
                val dir = baseNoQuery.substringBeforeLast("/", origin)
                "$dir/$rel"
            }
        }.getOrDefault(rel)
    }

    private fun httpGetString(url: String, headers: Map<String, String> = emptyMap()): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "*/*")
        headers.forEach { (k, v) -> if (v.isNotBlank()) builder.header(k, v) }
        subClient.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return ""
            return resp.body?.string().orEmpty()
        }
    }

    private fun httpGetBytes(url: String, headers: Map<String, String> = emptyMap()): ByteArray? {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("X-User-Agent", "TemporaryUserAgent")
            .header("Accept", "*/*")
        headers.forEach { (k, v) -> if (v.isNotBlank()) builder.header(k, v) }
        subClient.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return resp.body?.bytes()
        }
    }
}
