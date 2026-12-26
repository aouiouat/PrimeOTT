package com.primeott.app.presentation.auth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.primeott.app.R
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.presentation.common.DeviceDisplayUtils
import com.primeott.app.presentation.common.LocaleHelper

/**
 * Shared responsive layout & modern Support / Privacy sheets for LoginActivity, RegisterActivity,
 * and ProfileSettingsActivity ("Support & About").
 */
object AuthUiHelper {

    private const val DEFAULT_TELEGRAM_CHANNEL_URL = "https://t.me/reyzo_official"
    private const val DEFAULT_TELEGRAM_SUPPORT_URL = "https://t.me/REYZO_Support"
    private const val DEFAULT_SUPPORT_EMAIL = "reyzonsupport@gmail.com"

    val SUPPORT_EMAIL: String
        get() = SessionManager.SUPPORT_EMAIL.trim().ifBlank { DEFAULT_SUPPORT_EMAIL }

    /**
     * Dynamically adapts horizontal padding, centered max width (480dp on tablets/TV),
     * and card inner padding so both Connexion and Créer un compte share the exact same width
     * and never clip text on compact screens or stretch awkwardly on large screens.
     */
    fun applyResponsiveAuthLayout(activity: Activity, scrollContent: View?, cardView: View?) {
        if (scrollContent == null) return
        val dm = activity.resources.displayMetrics
        val density = dm.density
        val screenWdp = dm.widthPixels / density
        fun dp(v: Int) = (v * density).toInt()

        val baseHorizontalDp = when {
            screenWdp < 360f -> 12
            screenWdp < 420f -> 16
            else -> 20
        }
        val cardPadDp = when {
            screenWdp < 360f -> 12
            screenWdp >= 600f -> 22
            else -> 16
        }

        val maxContentWidthDp = 480
        val extraEachSideDp = if (screenWdp > maxContentWidthDp + baseHorizontalDp * 2) {
            ((screenWdp - maxContentWidthDp) / 2f).toInt().coerceAtLeast(baseHorizontalDp)
        } else {
            baseHorizontalDp
        }

        val hPadPx = dp(extraEachSideDp)
        scrollContent.setPadding(hPadPx, scrollContent.paddingTop, hPadPx, scrollContent.paddingBottom)

        if (cardView != null) {
            val cp = dp(cardPadDp)
            cardView.setPadding(cp, cp, cp, cp)
        }
    }

    fun telegramChannelHandle(): String {
        val u = SessionManager.TELEGRAM_CHANNEL_URL.trim()
        return if (u.contains("t.me/")) {
            "@" + u.substringAfter("t.me/").substringBefore("/").substringBefore("?").ifBlank { "reyzo_official" }
        } else {
            "@reyzo_official"
        }
    }

    fun telegramSupportHandle(): String {
        val u = SessionManager.SUPPORT_URL.trim()
        return if (u.contains("t.me/")) {
            "@" + u.substringAfter("t.me/").substringBefore("/").substringBefore("?").ifBlank { "REYZO_Support" }
        } else {
            "@REYZO_Support"
        }
    }

    fun openTelegramChannel(context: Context) {
        val url = SessionManager.TELEGRAM_CHANNEL_URL.trim().let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else DEFAULT_TELEGRAM_CHANNEL_URL
        }
        val opened = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            true
        }.getOrDefault(false)
        if (!opened) {
            Toast.makeText(context, url, Toast.LENGTH_SHORT).show()
        }
    }

    fun openTelegramSupport(context: Context) {
        val url = SessionManager.SUPPORT_URL.trim().let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else DEFAULT_TELEGRAM_SUPPORT_URL
        }
        val opened = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            true
        }.getOrDefault(false)
        if (!opened) {
            Toast.makeText(context, url, Toast.LENGTH_SHORT).show()
        }
    }

    fun openSupportEmail(context: Context) {
        val mailtoUri = Uri.parse("mailto:$SUPPORT_EMAIL?subject=${Uri.encode("REYZO Support")}")
        val sendTo = Intent(Intent.ACTION_SENDTO, mailtoUri)
        val opened = runCatching {
            context.startActivity(sendTo)
            true
        }.getOrElse {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("mailto:$SUPPORT_EMAIL")))
                true
            }.getOrDefault(false)
        }
        if (!opened) {
            Toast.makeText(context, SUPPORT_EMAIL, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Reusable sleek top header row with title, subtle subtitle, and compact top-end ✕ close icon.
     */
    fun buildSheetHeaderWithClose(
        context: Context,
        title: String,
        subtitle: String,
        showCloseButton: Boolean = true,
        onClose: () -> Unit = {}
    ): LinearLayout {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val dir = LocaleHelper.layoutDirection(context)
        val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
        val fontReg = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()

        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = dir
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(18) }

            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = dir
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (showCloseButton) marginEnd = dp(10)
                }
                addView(TextView(context).apply {
                    text = title
                    setTextColor(Color.WHITE)
                    textSize = 19.5f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (subtitle.isNotBlank()) {
                    addView(TextView(context).apply {
                        text = subtitle
                        setTextColor(Color.parseColor("#94A3B8"))
                        textSize = 12.5f
                        typeface = fontReg ?: Typeface.DEFAULT
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(3), 0, 0)
                    })
                }
            })

            if (showCloseButton) {
                // Compact circular ✕ close button in top-end corner
                val btnClose = FrameLayout(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#1AFFFFFF"))
                        setStroke(dp(1), Color.parseColor("#2EFFFFFF"))
                    }
                    layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                    contentDescription = context.getString(R.string.common_close)
                    DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.1f, cornerRadiusDp = 17f, makeFocusable = true)
                    addView(ImageView(context).apply {
                        setImageResource(R.drawable.ic_wt_close)
                        setColorFilter(Color.parseColor("#CBD5E1"))
                        layoutParams = FrameLayout.LayoutParams(dp(15), dp(15), Gravity.CENTER)
                    })
                    setOnClickListener { onClose() }
                }
                addView(btnClose)
            }
        }
    }

    /**
     * Reusable interactive support/action card with leading tinted icon badge, 1-line title,
     * 1-line subtitle (handle/email/version, never mid-word wrapped), trailing arrow (↗ / ›),
     * and Android TV D-Pad focus highlight.
     */
    fun buildSupportActionCard(
        context: Context,
        iconRes: Int,
        title: String,
        subtitle: String,
        accentHex: String,
        trailingSymbol: String = "↗",
        subtitleIsLtr: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val dir = LocaleHelper.layoutDirection(context)
        val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
        val fontReg = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()
        val accent = Color.parseColor(accentHex)

        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = dir
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(15).toFloat()
                setColor(Color.argb(26, Color.red(accent), Color.green(accent), Color.blue(accent)))
                setStroke(dp(1), Color.argb(95, Color.red(accent), Color.green(accent), Color.blue(accent)))
            }
            setPadding(dp(14), dp(13), dp(14), dp(13))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.02f, cornerRadiusDp = 15f, makeFocusable = true)

            // Leading Icon Circle Badge
            val iconWrap = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(46, Color.red(accent), Color.green(accent), Color.blue(accent)))
                    setStroke(dp(1), Color.argb(110, Color.red(accent), Color.green(accent), Color.blue(accent)))
                }
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply {
                    marginEnd = dp(12)
                }
                addView(ImageView(context).apply {
                    setImageResource(iconRes)
                    setColorFilter(accent)
                    layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
                })
            }
            addView(iconWrap)

            // Title + Single-Line Subtitle Column
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = dir
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

                addView(TextView(context).apply {
                    text = title
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    typeface = fontBold ?: Typeface.DEFAULT_BOLD
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })

                if (subtitle.isNotBlank()) {
                    addView(TextView(context).apply {
                        text = subtitle
                        setTextColor(accent)
                        textSize = 12.5f
                        typeface = fontReg ?: Typeface.DEFAULT
                        maxLines = 1
                        isSingleLine = true
                        ellipsize = TextUtils.TruncateAt.END
                        if (subtitleIsLtr) {
                            textDirection = View.TEXT_DIRECTION_LTR
                        }
                        textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                        gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        setPadding(0, dp(2), 0, 0)
                    })
                }
            })

            // Trailing Arrow
            addView(TextView(context).apply {
                text = trailingSymbol
                setTextColor(accent)
                textSize = if (trailingSymbol == "›") 20f else 16f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                setPadding(dp(10), 0, dp(2), 0)
            })

            setOnClickListener { onClick() }
        }
    }

    /**
     * Clean, modern Support Bottom Sheet for Login & Register screens:
     * - Title: "Besoin d'aide ?" (localized) + Subtitle: "Notre équipe vous répond sous 24 h"
     * - Top-end ✕ close button (no big red bottom Close button)
     * - Only the 2 icon-equipped clickable cards (Telegram + Email)
     */
    fun showSupportBottomSheet(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val dir = LocaleHelper.layoutDirection(activity)
        val sheet = BottomSheetDialog(activity)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = dir
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(22), dp(12), dp(22), dp(26))
        }

        // Drag handle
        root.addView(View(activity).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        })

        // Header with title, 24h subtitle, and compact top-end ✕ button
        root.addView(
            buildSheetHeaderWithClose(
                context = activity,
                title = activity.getString(R.string.support_sheet_title),
                subtitle = activity.getString(R.string.support_sheet_subtitle),
                onClose = { sheet.dismiss() }
            )
        )

        // Card 1: Telegram Support
        root.addView(
            buildSupportActionCard(
                context = activity,
                iconRes = R.drawable.ic_telegram_channel,
                title = activity.getString(R.string.support_card_telegram_support),
                subtitle = telegramSupportHandle(),
                accentHex = "#38BDF8",
                trailingSymbol = "↗",
                subtitleIsLtr = true
            ) {
                sheet.dismiss()
                openTelegramSupport(activity)
            }
        )

        // Card 2: Email Support
        root.addView(
            buildSupportActionCard(
                context = activity,
                iconRes = R.drawable.ic_auth_mail,
                title = activity.getString(R.string.support_card_email),
                subtitle = SUPPORT_EMAIL,
                accentHex = "#60A5FA",
                trailingSymbol = "↗",
                subtitleIsLtr = true
            ) {
                sheet.dismiss()
                openSupportEmail(activity)
            }
        )

        presentFullSheet(activity, sheet, root)
    }

    fun showPrivacyBottomSheet(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val sheet = BottomSheetDialog(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = LocaleHelper.layoutDirection(activity)
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(22), dp(12), dp(22), dp(26))
        }
        root.addView(View(activity).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        })
        root.addView(
            buildSheetHeaderWithClose(
                context = activity,
                title = activity.getString(R.string.auth_privacy),
                subtitle = "",
                onClose = { sheet.dismiss() }
            )
        )
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.auth_privacy_info)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            setLineSpacing(dp(4).toFloat(), 1.0f)
            setPadding(0, 0, 0, dp(8))
        })
        presentFullSheet(activity, sheet, root)
    }

    fun presentFullSheet(context: Context, sheet: BottomSheetDialog, content: View) {
        val d = context.resources.displayMetrics.density
        val maxW = minOf(context.resources.displayMetrics.widthPixels, (540 * d).toInt())
        sheet.setContentView(content)
        sheet.setOnShowListener {
            val bs = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            bs?.setBackgroundColor(Color.TRANSPARENT)
            bs?.let {
                it.layoutParams = it.layoutParams.apply {
                    width = if (DeviceDisplayUtils.isLargeScreen(context)) maxW else ViewGroup.LayoutParams.MATCH_PARENT
                }
                BottomSheetBehavior.from(it).apply {
                    skipCollapsed = true
                    state = BottomSheetBehavior.STATE_EXPANDED
                }
            }
        }
        sheet.show()
    }
}
