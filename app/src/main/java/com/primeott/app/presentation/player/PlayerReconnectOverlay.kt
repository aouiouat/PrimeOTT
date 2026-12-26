package com.primeott.app.presentation.player

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.primeott.app.R
import com.primeott.app.presentation.common.LocaleHelper

/**
 * PlayerReconnectOverlay — واجهة إعادة الاتصال التلقائي الأنيقة داخل أي مشغّل فيديو (ExoPlayer / Media3).
 * تعرض رسالة واضحة أثناء المحاولات التلقائية المتدرجة (1/3، 2/3، 3/3) وزر «إعادة المحاولة» القابل للتركيز بالريموت (TV D-Pad) عند الفشل.
 */
class PlayerReconnectOverlay(
    private val context: Context,
    private val onRetryClicked: () -> Unit
) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
    private val fontReg = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()

    private val overlayRoot: FrameLayout
    private val card: LinearLayout
    private val spinner: ProgressBar
    private val tvTitle: TextView
    private val tvSub: TextView
    private val btnRetry: TextView

    init {
        overlayRoot = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor("#B805070D"))
            visibility = View.GONE
            isClickable = true
            isFocusable = false
            elevation = dp(18).toFloat()
            layoutDirection = LocaleHelper.layoutDirection(context)
        }

        card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = dp(236)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#EC121622"))
                setStroke(dp(1), Color.parseColor("#38FFFFFF"))
            }
            setPadding(dp(22), dp(18), dp(22), dp(18))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply {
                marginStart = dp(20)
                marginEnd = dp(20)
            }
        }

        spinner = ProgressBar(context).apply {
            indeterminateTintList = ColorStateList.valueOf(Color.parseColor("#E50914"))
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                bottomMargin = dp(10)
            }
        }
        card.addView(spinner)

        tvTitle = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxWidth = dp(300)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(tvTitle)

        tvSub = TextView(context).apply {
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            typeface = fontReg ?: Typeface.DEFAULT
            gravity = Gravity.CENTER
            maxWidth = dp(300)
            setPadding(0, dp(4), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(tvSub)

        btnRetry = TextView(context).apply {
            text = context.getString(R.string.player_retry_btn)
            setTextColor(Color.WHITE)
            textSize = 13.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            setPadding(dp(22), dp(10), dp(22), dp(10))
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
            setOnClickListener {
                hide()
                onRetryClicked()
            }
        }
        card.addView(btnRetry)

        overlayRoot.addView(card)
    }

    fun attachTo(container: ViewGroup) {
        if (overlayRoot.parent === container) return
        (overlayRoot.parent as? ViewGroup)?.removeView(overlayRoot)
        container.addView(
            overlayRoot,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    fun updateState(attempt: Int, maxAttempts: Int, failed: Boolean) {
        overlayRoot.post {
            when {
                failed -> {
                    spinner.visibility = View.GONE
                    tvTitle.text = context.getString(R.string.player_reconnect_failed_title)
                    tvSub.text = context.getString(R.string.player_reconnect_failed_sub)
                    tvSub.visibility = View.VISIBLE
                    btnRetry.visibility = View.VISIBLE
                    overlayRoot.visibility = View.VISIBLE
                    card.requestLayout()
                    overlayRoot.requestLayout()
                    overlayRoot.bringToFront()
                    btnRetry.requestFocus()
                }
                attempt > 0 -> {
                    spinner.visibility = View.VISIBLE
                    tvTitle.text = context.getString(R.string.player_reconnecting_title)
                    tvSub.text = context.getString(R.string.player_reconnecting_attempt, attempt, maxAttempts)
                    tvSub.visibility = View.VISIBLE
                    btnRetry.visibility = View.GONE
                    overlayRoot.visibility = View.VISIBLE
                    card.requestLayout()
                    overlayRoot.requestLayout()
                    overlayRoot.bringToFront()
                }
                else -> {
                    hide()
                }
            }
        }
    }

    fun hide() {
        overlayRoot.post {
            overlayRoot.visibility = View.GONE
            btnRetry.visibility = View.GONE
        }
    }
}
