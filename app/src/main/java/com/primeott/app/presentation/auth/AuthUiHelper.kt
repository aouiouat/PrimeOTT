package com.primeott.app.presentation.auth

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.primeott.app.R
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.presentation.common.DeviceDisplayUtils
import com.primeott.app.presentation.common.LocaleHelper

/**
 * Shared responsive layout & clickable Support / Privacy sheets for LoginActivity & RegisterActivity.
 * Keeps both screens visually unified across small phones, large phones, tablets, and Android TV.
 */
object AuthUiHelper {

    private const val DEFAULT_TELEGRAM_HANDLE = "@REYZO_Support"
    private const val DEFAULT_TELEGRAM_URL = "https://t.me/REYZO_Support"
    private const val SUPPORT_EMAIL = "reyzonsupport@gmail.com"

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

    fun openTelegramSupport(activity: Activity) {
        val url = SessionManager.SUPPORT_URL.trim().let {
            if (it.startsWith("http://") || it.startsWith("https://")) it else DEFAULT_TELEGRAM_URL
        }
        val opened = runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            true
        }.getOrDefault(false)
        if (!opened) {
            Toast.makeText(activity, url, Toast.LENGTH_SHORT).show()
        }
    }

    fun openSupportEmail(activity: Activity) {
        val mailtoUri = Uri.parse("mailto:$SUPPORT_EMAIL?subject=${Uri.encode("REYZO Support")}")
        val sendTo = Intent(Intent.ACTION_SENDTO, mailtoUri)
        val opened = runCatching {
            activity.startActivity(sendTo)
            true
        }.getOrElse {
            runCatching {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("mailto:$SUPPORT_EMAIL")))
                true
            }.getOrDefault(false)
        }
        if (!opened) {
            Toast.makeText(activity, SUPPORT_EMAIL, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Interactive Support Bottom Sheet with clickable @REYZO_Support (Telegram) and
     * reyzonsupport@gmail.com (mailto:) links both inline and as clear focusable action cards.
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
            setPadding(dp(22), dp(14), dp(22), dp(26))
        }

        // Drag handle
        root.addView(View(activity).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        })

        // Title
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.auth_support)
            setTextColor(Color.WHITE)
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        // Rich clickable message text (inline ClickableSpans for @REYZO_Support & reyzonsupport@gmail.com)
        val rawMsg = activity.getString(R.string.auth_support_info)
        val spannable = SpannableString(rawMsg)

        fun applyLinkSpan(target: String, colorHex: String, onClick: () -> Unit) {
            val start = rawMsg.indexOf(target, ignoreCase = true)
            if (start >= 0) {
                val end = start + target.length
                spannable.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            onClick()
                        }

                        override fun updateDrawState(ds: TextPaint) {
                            super.updateDrawState(ds)
                            ds.color = Color.parseColor(colorHex)
                            ds.isUnderlineText = true
                            ds.isFakeBoldText = true
                        }
                    },
                    start,
                    end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }

        applyLinkSpan(DEFAULT_TELEGRAM_HANDLE, "#38BDF8") { openTelegramSupport(activity) }
        applyLinkSpan(SUPPORT_EMAIL, "#60A5FA") { openSupportEmail(activity) }

        root.addView(TextView(activity).apply {
            text = spannable
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            setLineSpacing(dp(4).toFloat(), 1.0f)
            setPadding(0, dp(10), 0, dp(16))
        })

        fun makeActionCard(
            label: String,
            value: String,
            accentHex: String,
            onClick: () -> Unit
        ): LinearLayout {
            val accent = Color.parseColor(accentHex)
            return LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.argb(30, Color.red(accent), Color.green(accent), Color.blue(accent)))
                    setStroke(dp(1), Color.argb(115, Color.red(accent), Color.green(accent), Color.blue(accent)))
                }
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
                DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.02f, cornerRadiusDp = 14f, makeFocusable = true)

                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(activity).apply {
                        text = label
                        setTextColor(Color.parseColor("#94A3B8"))
                        textSize = 11f
                        setTypeface(typeface, Typeface.BOLD)
                    })
                    addView(TextView(activity).apply {
                        text = value
                        setTextColor(accent)
                        textSize = 14f
                        setTypeface(typeface, Typeface.BOLD)
                        paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                        setPadding(0, dp(2), 0, 0)
                    })
                })

                addView(TextView(activity).apply {
                    text = "↗"
                    setTextColor(accent)
                    textSize = 17f
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(dp(8), 0, dp(2), 0)
                })

                setOnClickListener { onClick() }
            }
        }

        val tgDisplay = SessionManager.SUPPORT_URL.trim().let { u ->
            if (u.startsWith("https://t.me/") || u.startsWith("http://t.me/")) {
                "@" + u.substringAfter("t.me/").substringBefore("/").substringBefore("?").ifBlank { "REYZO_Support" }
            } else {
                DEFAULT_TELEGRAM_HANDLE
            }
        }

        root.addView(makeActionCard("Telegram", tgDisplay, "#38BDF8") {
            openTelegramSupport(activity)
        })
        root.addView(makeActionCard("Email", SUPPORT_EMAIL, "#60A5FA") {
            openSupportEmail(activity)
        })

        // Close button
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.common_close)
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply { topMargin = dp(6) }
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true)
            setOnClickListener { sheet.dismiss() }
        })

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
            setPadding(dp(22), dp(14), dp(22), dp(24))
        }
        root.addView(View(activity).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        })
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.auth_privacy)
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.auth_privacy_info)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            setLineSpacing(dp(3).toFloat(), 1.0f)
            setPadding(0, dp(10), 0, dp(18))
        })
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.common_close)
            setTextColor(Color.WHITE)
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true)
            setOnClickListener { sheet.dismiss() }
        })
        presentFullSheet(activity, sheet, root)
    }

    private fun presentFullSheet(activity: Activity, sheet: BottomSheetDialog, content: View) {
        val d = activity.resources.displayMetrics.density
        val maxW = minOf(activity.resources.displayMetrics.widthPixels, (540 * d).toInt())
        sheet.setContentView(content)
        sheet.setOnShowListener {
            val bs = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            bs?.setBackgroundColor(Color.TRANSPARENT)
            bs?.let {
                it.layoutParams = it.layoutParams.apply {
                    width = if (DeviceDisplayUtils.isLargeScreen(activity)) maxW else ViewGroup.LayoutParams.MATCH_PARENT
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
