package com.primeott.app.core

import com.primeott.app.BuildConfig
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * مصدر واحد لكل الإعدادات الثابتة (روابط السيرفر ومفاتيح API).
 * القيم تُحقن وقت البناء عبر BuildConfig (من secrets.properties أو القيم الافتراضية في app/build.gradle.kts).
 */
object AppConfig {
    /** رابط خادم الكتالوج والقنوات المؤقت (app/config, v2/catalog, v2/subtitles) */
    const val API_BASE_URL: String = BuildConfig.API_BASE_URL

    /** رابط الخادم الموحد الجديد reyzo-api (المصادقة، الأصدقاء، الغرف، الصوت، الصور، واستعادة كلمة السر) */
    const val SOCIAL_API_URL: String = BuildConfig.SOCIAL_API_URL
    const val REYZO_API_URL: String = BuildConfig.SOCIAL_API_URL

    /** مفتاح TMDB الأساسي (الكتالوج، البحث، التفاصيل) */
    const val TMDB_API_KEY: String = BuildConfig.TMDB_API_KEY

    /** مفتاح TMDB الثانوي (استخراج السيرفرات وصفحة التفاصيل) */
    const val TMDB_API_KEY_ALT: String = BuildConfig.TMDB_API_KEY_ALT

    /** معرّف Web Client ID من Google Cloud / Firebase لتسجيل الدخول عبر Credential Manager */
    const val GOOGLE_WEB_CLIENT_ID: String = BuildConfig.GOOGLE_WEB_CLIENT_ID

    const val TMDB_API_BASE = "https://api.themoviedb.org/3"
    const val TMDB_IMAGE_BASE = "https://image.tmdb.org/t/p"

    /** تاريخ اليوم بصيغة yyyy-MM-dd (بدل التواريخ الثابتة القديمة في فلاتر TMDB) */
    fun todayIso(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    /** تاريخ بعد عدد أيام من اليوم (للسماح بالأعمال التي تصدر قريباً جداً) */
    fun isoDatePlusDays(days: Int): String {
        val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, days) }
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
    }
}
