package com.primeott.app.presentation.common

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.primeott.app.R
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * SectionMaintenanceOverlay — واجهة صيانة REYZO OLED أنيقة قابلة لإعادة الاستخدام لقفل قسم معين فقط
 * مع السماح للمستخدم بالتنقل بشكل طبيعي واستخدام باقي أقسام التطبيق.
 */
class SectionMaintenanceOverlay(
    private val context: Context,
    private val sectionKey: String,
    private val bottomClearanceDp: Int = 92,
    private val showBackButton: Boolean = false,
    private val onBackClicked: (() -> Unit)? = null,
    private val onStateChanged: ((inMaintenance: Boolean) -> Unit)? = null
) {
    private val d = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val overlayRoot: FrameLayout
    private val tvMessage: TextView
    private val btnRetry: TextView
    private val retrySpinner: ProgressBar
    private var lastLocked: Boolean? = null

    private val liveListener: () -> Unit = {
        refresh()
    }

    init {
        val fontBold = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
        val fontReg = runCatching { ResourcesCompat.getFont(context, R.font.product_sans_egular) }.getOrNull()
        val amber = Color.parseColor("#F59E0B")

        overlayRoot = FrameLayout(context).apply {
            layoutDirection = LocaleHelper.layoutDirection(context)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            elevation = dp(18).toFloat()
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.parseColor("#FA120B08"),
                    Color.parseColor("#FC06080E"),
                    Color.parseColor("#FF04050A")
                )
            )
            setPadding(dp(20), dp(24), dp(20), dp(bottomClearanceDp))
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundResource(R.drawable.wt_bg_dialog_card)
            setPadding(dp(24), dp(28), dp(24), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                minOf((context.resources.displayMetrics.widthPixels * 0.90f).toInt(), dp(420)),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        // Amber glowing halo icon
        val iconHalo = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(38, Color.red(amber), Color.green(amber), Color.blue(amber)))
                setStroke(dp(1), Color.argb(128, Color.red(amber), Color.green(amber), Color.blue(amber)))
            }
            layoutParams = LinearLayout.LayoutParams(dp(66), dp(66)).apply {
                bottomMargin = dp(14)
            }
        }
        iconHalo.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_wt_settings)
            setColorFilter(amber)
            layoutParams = FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER)
        })
        card.addView(iconHalo)

        // Section chip badge
        val sectionLabel = resolveSectionLabel(context, sectionKey)
        val badgeChip = TextView(context).apply {
            text = sectionLabel
            setTextColor(Color.parseColor("#FCD34D"))
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#24F59E0B"))
                cornerRadius = dp(999).toFloat()
                setStroke(dp(1), Color.parseColor("#66F59E0B"))
            }
            setPadding(dp(12), dp(4), dp(12), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(12)
            }
        }
        card.addView(badgeChip)

        // Title
        card.addView(TextView(context).apply {
            text = context.getString(R.string.section_maint_title)
            setTextColor(Color.WHITE)
            textSize = 19f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        // Message (admin custom or localized default)
        tvMessage = TextView(context).apply {
            text = resolveMessage()
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            typeface = fontReg ?: Typeface.DEFAULT
            gravity = Gravity.CENTER
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(4), dp(12), dp(4), dp(22))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        card.addView(tvMessage)

        // Retry button container
        val retryFrame = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(48)
            )
        }
        btnRetry = TextView(context).apply {
            text = context.getString(R.string.section_maint_retry)
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true)
            setOnClickListener { triggerRefresh() }
        }
        retrySpinner = ProgressBar(context).apply {
            visibility = View.GONE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
        }
        retryFrame.addView(btnRetry)
        retryFrame.addView(retrySpinner)
        card.addView(retryFrame)

        if (showBackButton) {
            card.addView(TextView(context).apply {
                text = context.getString(R.string.section_maint_back)
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 13.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_btn_glass)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(44)
                ).apply { topMargin = dp(10) }
                DeviceDisplayUtils.attachTvFocusEffect(this, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true)
                setOnClickListener {
                    if (onBackClicked != null) {
                        onBackClicked.invoke()
                    } else {
                        (this@SectionMaintenanceOverlay.context as? Activity)?.finish()
                    }
                }
            })
        }

        overlayRoot.addView(card)
    }

    val view: View get() = overlayRoot

    fun attachTo(host: ViewGroup) {
        if (overlayRoot.parent === host) return
        (overlayRoot.parent as? ViewGroup)?.removeView(overlayRoot)
        host.addView(
            overlayRoot,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        SessionManager.addLiveConfigListener(liveListener)
        refresh()
    }

    fun detach() {
        SessionManager.removeLiveConfigListener(liveListener)
        (overlayRoot.parent as? ViewGroup)?.removeView(overlayRoot)
    }

    fun refresh(): Boolean {
        val state = SessionManager.getSectionMaintenance(sectionKey)
        val locked = state.enabled
        tvMessage.text = resolveMessage()
        overlayRoot.visibility = if (locked) View.VISIBLE else View.GONE
        if (locked) {
            overlayRoot.bringToFront()
        }
        if (lastLocked != locked) {
            lastLocked = locked
            onStateChanged?.invoke(locked)
        }
        return locked
    }

    private fun resolveMessage(): String {
        val custom = SessionManager.getSectionMaintenance(sectionKey).message.trim()
        if (custom.isNotEmpty()) return custom
        return context.getString(R.string.section_maint_default_msg, resolveSectionLabel(context, sectionKey))
    }

    private fun triggerRefresh() {
        btnRetry.isEnabled = false
        btnRetry.text = ""
        retrySpinner.visibility = View.VISIBLE
        CoroutineScope(Dispatchers.Main).launch {
            runCatching {
                OttRepository.syncWithCloudflare(SessionManager.getLanguage(context), forceRefresh = true)
            }
            btnRetry.isEnabled = true
            btnRetry.text = context.getString(R.string.section_maint_retry)
            retrySpinner.visibility = View.GONE
            refresh()
        }
    }

    companion object {
        fun resolveSectionLabel(context: Context, sectionKey: String): String = when (sectionKey) {
            SessionManager.SECTION_LIVE_TV -> context.getString(R.string.section_name_live_tv)
            SessionManager.SECTION_MOVIES -> context.getString(R.string.section_name_movies)
            SessionManager.SECTION_SERIES -> context.getString(R.string.section_name_series)
            SessionManager.SECTION_WATCH_TOGETHER -> context.getString(R.string.section_name_watch_together)
            SessionManager.SECTION_AI_ASSISTANT -> context.getString(R.string.section_name_ai)
            else -> sectionKey
        }
    }
}
