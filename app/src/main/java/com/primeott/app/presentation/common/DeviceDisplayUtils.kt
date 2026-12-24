package com.primeott.app.presentation.common

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * DeviceDisplayUtils — كشف تلقائي لنوع الجهاز (هاتف / تابلت / Android TV / Fire TV)
 * وحساب أبعاد الشبكات المرنة والتركيز بالريموت (D-Pad) دون المساس بتصميم الهواتف.
 */
object DeviceDisplayUtils {

    fun isTv(context: Context): Boolean {
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        val pm = context.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
        if (!pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) return true
        return false
    }

    fun isTablet(context: Context): Boolean {
        if (isTv(context)) return false
        return context.resources.configuration.smallestScreenWidthDp >= 600
    }

    fun isLargeScreen(context: Context): Boolean {
        return isTv(context) || context.resources.configuration.screenWidthDp >= 600
    }

    fun isLandscape(context: Context): Boolean {
        return context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    fun dp(context: Context, value: Int): Int {
        return (value * context.resources.displayMetrics.density).toInt()
    }

    /**
     * عدد الأعمدة المرن لشبكات الأفلام والمسلسلات حسب عرض الشاشة:
     * - هاتف عمودي: 3 أعمدة (بدون أي تغيير على الهواتف)
     * - هاتف أفقي / تابلت صغير: 4 أعمدة
     * - تابلت 10 بوصة: 5 أعمدة
     * - تابلت كبير / تلفاز Android TV: 6 أعمدة
     */
    fun vodGridSpanCount(context: Context): Int {
        val widthDp = context.resources.configuration.screenWidthDp
        return when {
            widthDp >= 960 -> 6
            widthDp >= 720 -> 5
            widthDp >= 560 -> 4
            else -> 3
        }
    }

    fun matchGridSpanCount(context: Context): Int {
        val widthDp = context.resources.configuration.screenWidthDp
        return when {
            widthDp >= 960 -> 4
            widthDp >= 600 -> 3
            else -> 2
        }
    }

    fun adaptivePlayerHeightPx(context: Context, phoneHeightDp: Int = 220): Int {
        if (!isLargeScreen(context)) return dp(context, phoneHeightDp)
        val screenH = context.resources.displayMetrics.heightPixels
        val target = if (isLandscape(context)) (screenH * 0.48f).toInt() else (screenH * 0.34f).toInt()
        return target.coerceIn(dp(context, 260), dp(context, 460))
    }

    /**
     * توسيط المحتوى على التابلت والتلفاز بحد عرض أقصى أنيق، دون أي تغيير على الهواتف
     */
    fun applyCenteredMaxWidthPadding(view: View, maxContentWidthDp: Int = 560, baseHorizontalDp: Int = 16) {
        val ctx = view.context
        val screenWidthDp = ctx.resources.configuration.screenWidthDp
        val horizDp = if (screenWidthDp > maxContentWidthDp + baseHorizontalDp * 2) {
            (screenWidthDp - maxContentWidthDp) / 2
        } else {
            baseHorizontalDp
        }
        val hPx = dp(ctx, horizDp)
        view.setPadding(hPx, view.paddingTop, hPx, view.paddingBottom)
    }

    /**
     * إضافة تأثير تركيز واضح واحترافي لأجهزة التلفاز والريموت كنترول (D-Pad):
     * إطار متوهج واضح + تكبير خفيف 1.05x عند التركيز بالريموت (لا يؤثر على تجربة اللمس في الهواتف).
     */
    fun attachTvFocusEffect(
        view: View,
        scaleOnFocus: Float = 1.05f,
        cornerRadiusDp: Float = 14f,
        makeFocusable: Boolean = true
    ) {
        if (makeFocusable) {
            view.isFocusable = true
            view.isFocusableInTouchMode = false
        }
        val prevListener = view.onFocusChangeListener
        val focusDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusDp * view.resources.displayMetrics.density
            setColor(Color.TRANSPARENT)
            setStroke(dp(view.context, 2).coerceAtLeast(3), Color.parseColor("#FF2A36"))
        }

        view.setOnFocusChangeListener { v, hasFocus ->
            prevListener?.onFocusChange(v, hasFocus)
            v.animate().cancel()
            if (hasFocus) {
                v.animate()
                    .scaleX(scaleOnFocus)
                    .scaleY(scaleOnFocus)
                    .setDuration(120L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
                v.elevation = dp(v.context, 10).toFloat()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    v.foreground = focusDrawable
                }
            } else {
                v.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setDuration(120L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
                v.elevation = 0f
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && v.foreground === focusDrawable) {
                    v.foreground = null
                }
            }
        }
    }
}
