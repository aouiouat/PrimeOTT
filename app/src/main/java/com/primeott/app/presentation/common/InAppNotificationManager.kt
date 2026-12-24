package com.primeott.app.presentation.common

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.primeott.app.R
import com.primeott.app.core.AppConfig
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.presentation.friends.FriendsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

data class InAppNotificationItem(
    val id: Int,
    val title: String,
    val body: String,
    val type: String,
    val actionUrl: String,
    val createdAt: Long
)

/**
 * InAppNotificationManager — جلب وعرض الإشعارات الفورية والإعلانات العامة من لوحة تحكم REYZO
 * مع دعم اللغات الثلاث (AR/EN/FR) والعرض اللحظي عبر النبضة الحية وإيصال القراءة (/api/notifications/read).
 */
object InAppNotificationManager {

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val shownNotifIds = HashSet<Int>()
    private var dialogOpen = false

    private fun resolveUserKey(context: Context): String {
        val u = FriendsManager.getCurrentUserKey(context).trim()
        return if (u.isNotEmpty()) u else SessionManager.getDeviceId(context)
    }

    fun parseNotificationsArray(arr: JSONArray?): List<InAppNotificationItem> {
        if (arr == null) return emptyList()
        val list = ArrayList<InAppNotificationItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optInt("id", 0)
            val title = o.optString("title", "").trim()
            val body = o.optString("body", "").trim()
            if (id > 0 && title.isNotEmpty() && body.isNotEmpty()) {
                list.add(
                    InAppNotificationItem(
                        id = id,
                        title = title,
                        body = body,
                        type = o.optString("type", "INFO").uppercase(),
                        actionUrl = o.optString("actionUrl", "").trim(),
                        createdAt = o.optLong("createdAt", 0L)
                    )
                )
            }
        }
        return list
    }

    suspend fun fetchUnread(context: Context): List<InAppNotificationItem> = withContext(Dispatchers.IO) {
        try {
            val base = AppConfig.REYZO_API_URL.trimEnd('/')
            val user = URLEncoder.encode(resolveUserKey(context), "UTF-8")
            val email = URLEncoder.encode(FriendsManager.getCurrentEmail(context), "UTF-8")
            val dev = URLEncoder.encode(SessionManager.getDeviceId(context), "UTF-8")
            val lang = URLEncoder.encode(SessionManager.getLanguage(context), "UTF-8")
            val jwt = context.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
                .getString("auth_jwt_token", "").orEmpty()

            val reqBuilder = Request.Builder()
                .url("$base/api/notifications/inbox?user=$user&email=$email&device_id=$dev&lang=$lang")
                .get()
            if (jwt.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $jwt")
            }

            OttRepository.okHttpClient.newCall(reqBuilder.build()).execute().use { res ->
                if (!res.isSuccessful) return@withContext emptyList()
                val raw = res.body?.string().orEmpty()
                if (!raw.trim().startsWith("{")) return@withContext emptyList()
                val root = JSONObject(raw)
                parseNotificationsArray(root.optJSONArray("notifications"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun markAsReadAsync(context: Context, notificationId: Int) {
        val appCtx = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val base = AppConfig.REYZO_API_URL.trimEnd('/')
                val payload = JSONObject().apply {
                    put("notificationId", notificationId)
                    put("userKey", resolveUserKey(appCtx))
                }
                val jwt = appCtx.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
                    .getString("auth_jwt_token", "").orEmpty()
                val reqBuilder = Request.Builder()
                    .url("$base/api/notifications/read")
                    .post(payload.toString().toRequestBody(jsonMedia))
                if (jwt.isNotBlank()) reqBuilder.header("Authorization", "Bearer $jwt")
                OttRepository.okHttpClient.newCall(reqBuilder.build()).execute().close()
            } catch (_: Exception) {}
        }
    }

    private fun tryShowAnnouncement(activity: Activity, onDone: () -> Unit): Boolean {
        val announcement = SessionManager.ANNOUNCEMENT_TEXT.trim()
        if (announcement.isEmpty()) return false
        val prefs = activity.getSharedPreferences("prime_ott_secure_prefs", Context.MODE_PRIVATE)
        val lastSeen = prefs.getString("last_seen_announcement", "").orEmpty()
        if (announcement == lastSeen) return false

        prefs.edit().putString("last_seen_announcement", announcement).apply()
        ReyzoNotificationCenter.markAnnouncementSeen(activity, announcement)
        showCenteredDialog(
            activity = activity,
            iconRes = R.drawable.ic_auth_bell,
            accentHex = "#F59E0B",
            badgeText = activity.getString(R.string.notif_badge_announcement),
            title = activity.getString(R.string.notif_announcement_title),
            body = announcement,
            actionUrl = "",
            onDismissed = onDone
        )
        return true
    }

    private fun presentNotificationItem(activity: Activity, item: InAppNotificationItem, onAfter: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed || dialogOpen) return
        shownNotifIds.add(item.id)
        ReyzoNotificationCenter.markAdminNotifSeen(activity, item.id)
        val (badge, accentHex, iconRes) = when (item.type) {
            "URGENT" -> Triple(activity.getString(R.string.notif_badge_urgent), "#FF4D57", R.drawable.ic_auth_shield)
            "WARNING" -> Triple(activity.getString(R.string.notif_badge_warning), "#F59E0B", R.drawable.ic_auth_shield)
            "PROMO" -> Triple(activity.getString(R.string.notif_badge_promo), "#10B981", R.drawable.ic_star_gold)
            else -> Triple(activity.getString(R.string.notif_badge_info), "#38BDF8", R.drawable.ic_auth_bell)
        }
        showCenteredDialog(
            activity = activity,
            iconRes = iconRes,
            accentHex = accentHex,
            badgeText = badge,
            title = item.title,
            body = item.body,
            actionUrl = item.actionUrl,
            onDismissed = {
                markAsReadAsync(activity, item.id)
                onAfter()
            }
        )
    }

    /**
     * Immediate real-time display using notifications already returned by the 6s live pulse.
     */
    fun showFromPulse(activity: Activity, pulseNotifications: List<InAppNotificationItem>) {
        if (activity.isFinishing || activity.isDestroyed || dialogOpen) return
        if (tryShowAnnouncement(activity) { showFromPulse(activity, pulseNotifications) }) return
        val next = pulseNotifications.firstOrNull { !shownNotifIds.contains(it.id) } ?: return
        presentNotificationItem(activity, next) {
            showFromPulse(activity, pulseNotifications)
        }
    }

    fun checkAndShowNext(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || dialogOpen) return
        if (tryShowAnnouncement(activity) { checkAndShowNext(activity) }) return

        CoroutineScope(Dispatchers.Main).launch {
            val items = fetchUnread(activity)
            val next = items.firstOrNull { !shownNotifIds.contains(it.id) } ?: return@launch
            presentNotificationItem(activity, next) {
                checkAndShowNext(activity)
            }
        }
    }

    private fun showCenteredDialog(
        activity: Activity,
        iconRes: Int,
        accentHex: String,
        badgeText: String,
        title: String,
        body: String,
        actionUrl: String,
        onDismissed: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed || dialogOpen) return
        dialogOpen = true
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fontBold = runCatching { ResourcesCompat.getFont(activity, R.font.product_sans_bold) }.getOrNull()
        val fontReg = runCatching { ResourcesCompat.getFont(activity, R.font.product_sans_egular) }.getOrNull()
        val accentColor = Color.parseColor(accentHex)

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        var handled = false
        fun finishOnce() {
            if (!handled) {
                handled = true
                dialogOpen = false
                onDismissed()
            }
        }

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = LocaleHelper.layoutDirection(activity)
            setBackgroundResource(R.drawable.wt_bg_dialog_card)
            setPadding(dp(24), dp(26), dp(24), dp(22))
            gravity = Gravity.CENTER_HORIZONTAL
        }

        // Circular Tinted Icon Badge (clean vector icon, no raw emoji)
        val iconCircle = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(42, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
                setStroke(dp(1), Color.argb(115, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
            }
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(58)).apply { bottomMargin = dp(14) }
        }
        iconCircle.addView(ImageView(activity).apply {
            setImageResource(iconRes)
            setColorFilter(accentColor)
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
        })
        card.addView(iconCircle)

        // Category Pill
        card.addView(TextView(activity).apply {
            text = badgeText
            setTextColor(accentColor)
            textSize = 11.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.argb(32, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
                setStroke(dp(1), Color.argb(85, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
            }
            setPadding(dp(14), dp(5), dp(14), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        })

        // Title
        card.addView(TextView(activity).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 18.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        })

        // Body
        card.addView(TextView(activity).apply {
            text = body
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            typeface = fontReg ?: Typeface.DEFAULT
            setLineSpacing(dp(3).toFloat(), 1.0f)
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(4), dp(22))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        val hasActionUrl = actionUrl.startsWith("http://") || actionUrl.startsWith("https://")
        if (hasActionUrl) {
            card.addView(TextView(activity).apply {
                text = activity.getString(R.string.notif_open_link)
                setTextColor(Color.WHITE)
                textSize = 14.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
                ).apply { bottomMargin = dp(10) }
                setOnClickListener {
                    runCatching {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(actionUrl)))
                    }
                    dialog.dismiss()
                }
            })
        }

        // Dismiss Button
        card.addView(TextView(activity).apply {
            text = activity.getString(R.string.common_close)
            setTextColor(if (!hasActionUrl) Color.WHITE else Color.parseColor("#CBD5E1"))
            textSize = 14f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundResource(if (!hasActionUrl) R.drawable.wt_bg_btn_crimson else R.drawable.wt_bg_btn_glass)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
            )
            setOnClickListener { dialog.dismiss() }
        })

        dialog.setContentView(card)
        dialog.window?.setLayout(
            (activity.resources.displayMetrics.widthPixels * 0.88).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.setOnDismissListener { finishOnce() }
        dialog.show()
    }
}
