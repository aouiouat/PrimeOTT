package com.primeott.app.presentation.common

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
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
 * مع إرسال إيصال القراءة (/api/notifications/read) تلقائياً حتى لا تتكرر ويُحسب عدد القراءات بدقة.
 */
object InAppNotificationManager {

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val shownNotifIds = HashSet<Int>()
    private var dialogOpen = false

    private fun resolveUserKey(context: Context): String {
        val u = FriendsManager.getCurrentUserKey(context).trim()
        return if (u.isNotEmpty()) u else SessionManager.getDeviceId(context)
    }

    suspend fun fetchUnread(context: Context): List<InAppNotificationItem> = withContext(Dispatchers.IO) {
        val list = ArrayList<InAppNotificationItem>()
        try {
            val base = AppConfig.REYZO_API_URL.trimEnd('/')
            val user = URLEncoder.encode(resolveUserKey(context), "UTF-8")
            val email = URLEncoder.encode(FriendsManager.getCurrentEmail(context), "UTF-8")
            val dev = URLEncoder.encode(SessionManager.getDeviceId(context), "UTF-8")
            val jwt = context.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
                .getString("auth_jwt_token", "").orEmpty()

            val reqBuilder = Request.Builder()
                .url("$base/api/notifications/inbox?user=$user&email=$email&device_id=$dev")
                .get()
            if (jwt.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $jwt")
            }

            OttRepository.okHttpClient.newCall(reqBuilder.build()).execute().use { res ->
                if (!res.isSuccessful) return@withContext emptyList()
                val raw = res.body?.string().orEmpty()
                if (!raw.trim().startsWith("{")) return@withContext emptyList()
                val root = JSONObject(raw)
                val arr = root.optJSONArray("notifications") ?: return@withContext emptyList()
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
            }
        } catch (_: Exception) {}
        list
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

    fun checkAndShowNext(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || dialogOpen) return

        // 1. Check Global Announcement text from Remote App Config (shown once per unique message)
        val announcement = SessionManager.ANNOUNCEMENT_TEXT.trim()
        if (announcement.isNotEmpty()) {
            val prefs = activity.getSharedPreferences("prime_ott_secure_prefs", Context.MODE_PRIVATE)
            val lastSeen = prefs.getString("last_seen_announcement", "").orEmpty()
            if (announcement != lastSeen) {
                prefs.edit().putString("last_seen_announcement", announcement).apply()
                showSheet(
                    activity = activity,
                    badgeText = "📢 إعلان عام من REYZO",
                    badgeColorHex = "#F59E0B",
                    title = "إعلان هام",
                    body = announcement,
                    actionUrl = "",
                    onDismissed = { checkAndShowNext(activity) }
                )
                return
            }
        }

        // 2. Fetch unread admin notifications from /api/notifications/inbox
        CoroutineScope(Dispatchers.Main).launch {
            val items = fetchUnread(activity)
            val next = items.firstOrNull { !shownNotifIds.contains(it.id) } ?: return@launch
            if (activity.isFinishing || activity.isDestroyed || dialogOpen) return@launch
            shownNotifIds.add(next.id)

            val (badge, colorHex) = when (next.type) {
                "URGENT" -> "🚨 تنبيه عاجل" to "#FF4D57"
                "WARNING" -> "⚠️ تنبيه" to "#F59E0B"
                "PROMO" -> "🎁 عرض خاص" to "#10B981"
                else -> "ℹ️ إشعار من REYZO" to "#38BDF8"
            }

            showSheet(
                activity = activity,
                badgeText = badge,
                badgeColorHex = colorHex,
                title = next.title,
                body = next.body,
                actionUrl = next.actionUrl,
                onDismissed = { markAsReadAsync(activity, next.id) }
            )
        }
    }

    private fun showSheet(
        activity: Activity,
        badgeText: String,
        badgeColorHex: String,
        title: String,
        body: String,
        actionUrl: String,
        onDismissed: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed || dialogOpen) return
        dialogOpen = true
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val sheet = BottomSheetDialog(activity)
        var handled = false
        fun finishOnce() {
            if (!handled) {
                handled = true
                dialogOpen = false
                onDismissed()
            }
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = LocaleHelper.layoutDirection(activity)
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(22), dp(14), dp(22), dp(26))
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = activity.resources.displayMetrics.widthPixels
        }

        // Drag handle
        root.addView(View(activity).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply { bottomMargin = dp(16) }
        })

        // Colored Badge Pill
        root.addView(TextView(activity).apply {
            text = badgeText
            setTextColor(Color.parseColor(badgeColorHex))
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setBackgroundResource(R.drawable.wt_bg_glass_card)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        })

        // Title
        root.addView(TextView(activity).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 18.5f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        })

        // Body
        root.addView(TextView(activity).apply {
            text = body
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(4), 0, dp(4), dp(20))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        // Optional Action URL CTA
        if (actionUrl.startsWith("http://") || actionUrl.startsWith("https://")) {
            root.addView(TextView(activity).apply {
                text = "فتح الرابط"
                setTextColor(Color.WHITE)
                textSize = 14.5f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
                ).apply { bottomMargin = dp(10) }
                setOnClickListener {
                    runCatching {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(actionUrl)))
                    }
                    sheet.dismiss()
                }
            })
        }

        // Dismiss Button
        root.addView(TextView(activity).apply {
            text = activity.getString(R.string.common_close)
            setTextColor(if (actionUrl.isBlank()) Color.WHITE else Color.parseColor("#94A3B8"))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            if (actionUrl.isBlank()) {
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
            )
            setOnClickListener { sheet.dismiss() }
        })

        sheet.setContentView(root)
        sheet.setOnDismissListener { finishOnce() }
        sheet.setOnShowListener {
            val bs = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            bs?.setBackgroundColor(Color.TRANSPARENT)
            bs?.let {
                it.layoutParams = it.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
                BottomSheetBehavior.from(it).apply {
                    skipCollapsed = true
                    state = BottomSheetBehavior.STATE_EXPANDED
                }
            }
        }
        sheet.show()
    }
}
