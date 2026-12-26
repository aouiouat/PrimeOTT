package com.primeott.app.data.local

import android.content.Context
import android.content.SharedPreferences

/**
 * SmartCacheManager — التخزين المؤقت الذكي للكتالوج وإعدادات التطبيق وـ VOD Overrides.
 * يقلّل استهلاك طلبات reyzo-api على Cloudflare، يسرّع فتح التطبيق إلى ~0ms،
 * ويضمن عمل القوائم فوراً حتى مع ضعف أو انقطاع الإنترنت (Stale-While-Revalidate + Offline Fallback).
 */
object SmartCacheManager {

    private const val PREF_NAME = "reyzo_smart_cache_v1"

    private const val KEY_CATALOG_DATA = "catalog_v2_json"
    private const val KEY_CATALOG_TS = "catalog_v2_ts"
    private const val KEY_CATALOG_VERSION = "catalog_v2_version"

    private const val KEY_CONFIG_PREFIX = "app_config_json_"
    private const val KEY_CONFIG_TS_PREFIX = "app_config_ts_"

    private const val KEY_VOD_OV_DATA = "vod_overrides_json"
    private const val KEY_VOD_OV_TS = "vod_overrides_ts"

    /** Fresh window: 20s for Live Catalog (instant sync via catalog_version, offline fallback kept for 24h) */
    const val CATALOG_FRESH_TTL_MS = 20_000L

    /** Stale-while-revalidate / offline fallback window: 24 hours */
    const val CATALOG_STALE_TTL_MS = 24L * 60L * 60L * 1000L

    /** Fresh window: 60s for full App Config */
    const val CONFIG_FRESH_TTL_MS = 60_000L

    /** Fresh window: 20s for VOD Overrides */
    const val VOD_OV_FRESH_TTL_MS = 20_000L

    @Volatile
    private var appContext: Context? = null

    data class CacheEntry(
        val payload: String,
        val savedAtMs: Long,
        val ageMs: Long,
        val isFresh: Boolean,
        val isUsableStale: Boolean
    )

    private const val KEY_LAST_APP_VERSION_CODE = "last_app_version_code"

    fun init(context: Context) {
        appContext = context.applicationContext
        val p = prefs(appContext) ?: return
        val currentCode = com.primeott.app.BuildConfig.VERSION_CODE
        val savedCode = p.getInt(KEY_LAST_APP_VERSION_CODE, -1)
        if (savedCode != currentCode) {
            val editor = p.edit().putInt(KEY_LAST_APP_VERSION_CODE, currentCode)
            // After an app update, always fetch fresh /api/app/config so old force-update flags never linger.
            p.all.keys.forEach { k ->
                if (k.startsWith(KEY_CONFIG_PREFIX) || k.startsWith(KEY_CONFIG_TS_PREFIX)) {
                    editor.remove(k)
                }
            }
            editor.apply()
        }
    }

    private fun prefs(context: Context? = null): SharedPreferences? {
        val ctx = context?.applicationContext ?: appContext ?: return null
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    fun saveCatalogVersion(version: String, context: Context? = null) {
        if (version.isBlank()) return
        prefs(context)?.edit()?.putString(KEY_CATALOG_VERSION, version)?.apply()
    }

    fun getCatalogVersion(context: Context? = null): String {
        return prefs(context)?.getString(KEY_CATALOG_VERSION, "") ?: ""
    }

    fun invalidateCatalogAndVod(context: Context? = null) {
        prefs(context)?.edit()
            ?.putLong(KEY_CATALOG_TS, 0L)
            ?.putLong(KEY_VOD_OV_TS, 0L)
            ?.apply()
    }

    fun saveCatalog(json: String, context: Context? = null) {
        if (!json.trim().startsWith("{")) return
        prefs(context)?.edit()
            ?.putString(KEY_CATALOG_DATA, json)
            ?.putLong(KEY_CATALOG_TS, System.currentTimeMillis())
            ?.apply()
    }

    fun getCatalog(context: Context? = null): CacheEntry? {
        val p = prefs(context) ?: return null
        val data = p.getString(KEY_CATALOG_DATA, null) ?: return null
        if (!data.trim().startsWith("{")) return null
        val ts = p.getLong(KEY_CATALOG_TS, 0L)
        val age = (System.currentTimeMillis() - ts).coerceAtLeast(0L)
        return CacheEntry(
            payload = data,
            savedAtMs = ts,
            ageMs = age,
            isFresh = ts > 0L && age < CATALOG_FRESH_TTL_MS,
            isUsableStale = ts > 0L && age < CATALOG_STALE_TTL_MS
        )
    }

    fun saveConfig(lang: String, json: String, context: Context? = null) {
        if (!json.trim().startsWith("{")) return
        val cleanLang = lang.trim().lowercase().take(2).ifBlank { "ar" }
        prefs(context)?.edit()
            ?.putString(KEY_CONFIG_PREFIX + cleanLang, json)
            ?.putLong(KEY_CONFIG_TS_PREFIX + cleanLang, System.currentTimeMillis())
            ?.apply()
    }

    fun getConfig(lang: String, context: Context? = null): CacheEntry? {
        val p = prefs(context) ?: return null
        val cleanLang = lang.trim().lowercase().take(2).ifBlank { "ar" }
        val data = p.getString(KEY_CONFIG_PREFIX + cleanLang, null) ?: return null
        if (!data.trim().startsWith("{")) return null
        val ts = p.getLong(KEY_CONFIG_TS_PREFIX + cleanLang, 0L)
        val age = (System.currentTimeMillis() - ts).coerceAtLeast(0L)
        return CacheEntry(
            payload = data,
            savedAtMs = ts,
            ageMs = age,
            isFresh = ts > 0L && age < CONFIG_FRESH_TTL_MS,
            isUsableStale = ts > 0L && age < CATALOG_STALE_TTL_MS
        )
    }

    fun saveVodOverrides(json: String, context: Context? = null) {
        if (!json.trim().startsWith("{")) return
        prefs(context)?.edit()
            ?.putString(KEY_VOD_OV_DATA, json)
            ?.putLong(KEY_VOD_OV_TS, System.currentTimeMillis())
            ?.apply()
    }

    fun getVodOverrides(context: Context? = null): CacheEntry? {
        val p = prefs(context) ?: return null
        val data = p.getString(KEY_VOD_OV_DATA, null) ?: return null
        if (!data.trim().startsWith("{")) return null
        val ts = p.getLong(KEY_VOD_OV_TS, 0L)
        val age = (System.currentTimeMillis() - ts).coerceAtLeast(0L)
        return CacheEntry(
            payload = data,
            savedAtMs = ts,
            ageMs = age,
            isFresh = ts > 0L && age < VOD_OV_FRESH_TTL_MS,
            isUsableStale = ts > 0L && age < CATALOG_STALE_TTL_MS
        )
    }

    fun clearAll(context: Context? = null) {
        prefs(context)?.edit()?.clear()?.apply()
    }
}
