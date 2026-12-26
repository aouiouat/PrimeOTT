package com.primeott.app.presentation.auth

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.res.ResourcesCompat
import androidx.fragment.app.Fragment
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.primeott.app.R
import com.primeott.app.core.AppConfig
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.PrimeVodExtractor
import com.primeott.app.domain.model.VodItem
import com.primeott.app.presentation.detail.ContentDetailActivity
import com.primeott.app.presentation.friends.FriendsBottomSheet
import com.primeott.app.presentation.friends.FriendsManager
import com.primeott.app.presentation.player.DownloadStatus
import com.primeott.app.presentation.player.MovieDownloadManager
import com.primeott.app.presentation.watch.WatchRoomUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

object ProfileSettingsBinder {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .build()

    private fun getCurrentAccountObject(prefs: android.content.SharedPreferences): JSONObject? {
        val currentEmail = (prefs.getString("current_account_email", null)
            ?: prefs.getString("current_email", null) ?: "").trim().lowercase(Locale.US)
        val currentUser = prefs.getString("current_user", "") ?: ""
        val arr = JSONArray(prefs.getString("registered_users", "[]"))
        for (i in 0 until arr.length()) {
            val u = arr.getJSONObject(i)
            val em = u.optString("email", "").trim().lowercase(Locale.US)
            val un = u.optString("username", "")
            if ((currentEmail.isNotEmpty() && em == currentEmail) ||
                (currentEmail.isEmpty() && un.equals(currentUser, ignoreCase = true))
            ) {
                return u
            }
        }
        return null
    }

    private fun updateCurrentAccountInStorage(
        context: Context,
        updater: (JSONObject) -> Unit
    ) {
        val prefs = context.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val currentEmail = (prefs.getString("current_account_email", null)
            ?: prefs.getString("current_email", null) ?: "").trim().lowercase(Locale.US)
        val currentUser = prefs.getString("current_user", "") ?: ""
        val arr = JSONArray(prefs.getString("registered_users", "[]"))

        var found = false
        for (i in 0 until arr.length()) {
            val u = arr.getJSONObject(i)
            val em = u.optString("email", "").trim().lowercase(Locale.US)
            val un = u.optString("username", "")
            if ((currentEmail.isNotEmpty() && em == currentEmail) ||
                (currentEmail.isEmpty() && un.equals(currentUser, ignoreCase = true))
            ) {
                updater(u)
                found = true

                val emailToSync = u.optString("email", currentEmail)
                val finalU = u.optString("username", currentUser)
                val finalDisplay = u.optString("fullName", "").ifBlank { finalU }
                prefs.edit()
                    .putString("current_user", finalU)
                    .putString("current_display_name", finalDisplay)
                    .putString("current_account_email", emailToSync)
                    .putString("current_email", emailToSync)
                    .putString("current_avatar", u.optString("avatar", "P"))
                    .putString("current_photo_uri", u.optString("photoUri", ""))
                    .putString("registered_users", arr.toString())
                    .apply()
                SessionManager.setUserName(context, finalDisplay)

                if (emailToSync.isNotEmpty() && !emailToSync.endsWith("@royaltv.local")) {
                    val syncPayload = JSONObject(u.toString())
                    val jwt = prefs.getString("auth_jwt_token", "") ?: ""
                    Thread {
                        try {
                            val reqBuilder = Request.Builder()
                                .url("${AppConfig.REYZO_API_URL}/user/profile")
                                .post(syncPayload.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                            if (jwt.isNotEmpty()) reqBuilder.header("Authorization", "Bearer $jwt")
                            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                                val raw = resp.body?.string() ?: ""
                                if (resp.isSuccessful && raw.contains("\"token\"")) {
                                    val newJwt = runCatching { JSONObject(raw).optString("token", "") }.getOrDefault("")
                                    if (newJwt.isNotEmpty()) {
                                        prefs.edit().putString("auth_jwt_token", newJwt).apply()
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                    }.start()
                }
                break
            }
        }

        if (!found && currentUser.isNotEmpty()) {
            val newAcc = JSONObject().apply {
                put("email", currentEmail.ifEmpty { "$currentUser@royaltv.local" })
                put("username", currentUser)
                put("fullName", prefs.getString("current_display_name", currentUser)?.ifBlank { currentUser } ?: currentUser)
                put("avatar", prefs.getString("current_avatar", "P") ?: "P")
                put("photoUri", prefs.getString("current_photo_uri", "") ?: "")
                put("hasPassword", false)
            }
            updater(newAcc)
            arr.put(newAcc)
            val finalU = newAcc.optString("username", currentUser)
            val finalDisplay = newAcc.optString("fullName", "").ifBlank { finalU }
            prefs.edit()
                .putString("current_user", finalU)
                .putString("current_display_name", finalDisplay)
                .putString("current_avatar", newAcc.optString("avatar", "P"))
                .putString("current_photo_uri", newAcc.optString("photoUri", ""))
                .putString("registered_users", arr.toString())
                .apply()
            SessionManager.setUserName(context, finalDisplay)
        }
    }

    private fun createStyledSheet(context: Context): Pair<BottomSheetDialog, LinearLayout> {
        fun dp(v: Int) = WatchRoomUtils.dp(context, v)
        val screenW = context.resources.displayMetrics.widthPixels
        val sheet = BottomSheetDialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(context)
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(22), dp(14), dp(22), dp(26))
            minimumWidth = screenW
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        root.addView(View(context).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(18)
            }
        })
        sheet.setContentView(root)
        com.primeott.app.presentation.common.KeyboardInsetsHelper.configureBottomSheetForKeyboard(sheet, root)
        sheet.behavior.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
        sheet.setOnShowListener {
            val bs = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            if (bs != null) {
                bs.setBackgroundColor(Color.TRANSPARENT)
                bs.layoutParams = bs.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
                bs.requestLayout()
                BottomSheetBehavior.from(bs).apply {
                    skipCollapsed = true
                    state = BottomSheetBehavior.STATE_EXPANDED
                }
            }
        }
        return sheet to root
    }

    fun bind(
        hostContext: Context,
        rootView: View,
        hostActivity: Activity?,
        isStandalone: Boolean,
        photoPickLauncher: ActivityResultLauncher<Intent>? = null
    ) {
        val prefs = hostContext.getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val fontBold = runCatching { ResourcesCompat.getFont(hostContext, R.font.product_sans_bold) }.getOrNull()
        val fontRegular = runCatching { ResourcesCompat.getFont(hostContext, R.font.product_sans_egular) }.getOrNull()
        fun dp(v: Int) = WatchRoomUtils.dp(hostContext, v)

        val btnBack = rootView.findViewById<View>(R.id.btnProfileBack)
        btnBack?.visibility = if (isStandalone) View.VISIBLE else View.GONE
        btnBack?.setOnClickListener { hostActivity?.finish() }

        val tvName = rootView.findViewById<TextView>(R.id.tvProfileDisplayName)
        val tvEmail = rootView.findViewById<TextView>(R.id.tvProfileEmailOrUsername)
        val tvAvatarEmoji = rootView.findViewById<TextView>(R.id.tvUserProfileAvatarEmoji)
        val ivPhoto = rootView.findViewById<ImageView>(R.id.ivUserProfilePhoto)
        val tvAccountPassAlertPill = rootView.findViewById<TextView>(R.id.tvAccountPassAlertPill)
        val tvSubAccountSecurity = rootView.findViewById<TextView>(R.id.tvSubAccountSecurity)
        val cardSectionReyzoAi = rootView.findViewById<View>(R.id.cardSectionReyzoAi)
        val tvSettingsAiQuotaBadge = rootView.findViewById<TextView>(R.id.tvSettingsAiQuotaBadge)
        val tvProfileFooterVersion = rootView.findViewById<TextView>(R.id.tvProfileFooterVersion)

        // Ensure floating bottom navigation bar never overlaps Logout on any phone / inset configuration
        rootView.findViewById<View>(R.id.profileSettingsContent)?.let { contentCol ->
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, insets ->
                val navBottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
                contentCol.setPadding(
                    contentCol.paddingLeft,
                    contentCol.paddingTop,
                    contentCol.paddingRight,
                    dp(156) + navBottom
                )
                insets
            }
        }

        // Attach Android TV D-Pad focus highlights across all OLED settings rows
        listOf(
            R.id.btnCopyFriendHandle,
            R.id.btnEditProfileInfo,
            R.id.tileQuickHistory,
            R.id.tileQuickFriends,
            R.id.cardSectionReyzoAi,
            R.id.cardSectionPlayback,
            R.id.cardSectionAudioNotif,
            R.id.cardSectionDownloads,
            R.id.cardSectionNotifPrefs,
            R.id.cardSectionLanguageApp,
            R.id.cardSectionFriends,
            R.id.cardSectionAccount,
            R.id.cardSectionTelegramChannel,
            R.id.cardSectionSupport,
            R.id.btnLogoutFromProfile
        ).forEach { id ->
            rootView.findViewById<View>(id)?.let { v ->
                com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                    view = v,
                    scaleOnFocus = 1.02f,
                    cornerRadiusDp = 14f,
                    makeFocusable = true
                )
            }
        }

        val tvStatFav = rootView.findViewById<TextView>(R.id.tvStatFavCount)
        val tvStatHistory = rootView.findViewById<TextView>(R.id.tvStatHistoryCount)
        val tvStatFriends = rootView.findViewById<TextView>(R.id.tvStatFriendsCount)
        val tvFriendsBadge = rootView.findViewById<TextView>(R.id.tvFriendsSummaryBadge)
        val tvFriendsReqPill = rootView.findViewById<TextView>(R.id.tvFriendsReqPill)
        val tvSubNotifPrefs = rootView.findViewById<TextView>(R.id.tvSubNotifPrefs)
        val tvSubPlayback = rootView.findViewById<TextView>(R.id.tvSubPlayback)
        val tvSubAudio = rootView.findViewById<TextView>(R.id.tvSubAudio)
        val tvSubDownloads = rootView.findViewById<TextView>(R.id.tvSubDownloads)
        val tvSubLang = rootView.findViewById<TextView>(R.id.tvSubLang)
        val tvSubSupport = rootView.findViewById<TextView>(R.id.tvSubSupport)

        fun addSheetHeader(root: LinearLayout, title: String, subtitle: String = "") {
            root.addView(TextView(hostContext).apply {
                text = title
                setTextColor(Color.WHITE)
                textSize = 18f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
            })
            if (subtitle.isNotEmpty()) {
                root.addView(TextView(hostContext).apply {
                    text = subtitle
                    setTextColor(Color.parseColor("#8D99AE"))
                    textSize = 12f
                    typeface = fontRegular ?: Typeface.DEFAULT
                    setPadding(0, dp(3), 0, dp(14))
                })
            } else {
                root.addView(View(hostContext).apply { layoutParams = LinearLayout.LayoutParams(1, dp(12)) })
            }
        }

        fun makeSheetOption(label: String, isActive: Boolean = false, textColor: Int = Color.WHITE, onClick: () -> Unit): TextView {
            return TextView(hostContext).apply {
                text = label
                setTextColor(textColor)
                textSize = 13.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setBackgroundResource(if (isActive) R.drawable.wt_bg_feature_crimson else R.drawable.wt_bg_glass_card)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener { onClick() }
            }
        }

        fun makeSheetInput(hintText: String, initial: String = "", isPassword: Boolean = false, enabled: Boolean = true): EditText {
            return EditText(hostContext).apply {
                hint = hintText
                setText(initial)
                isEnabled = enabled
                isFocusable = enabled
                setTextColor(if (enabled) Color.WHITE else Color.parseColor("#64748B"))
                setHintTextColor(Color.parseColor("#6E7B91"))
                textSize = 13.5f
                typeface = fontRegular ?: Typeface.DEFAULT
                setSingleLine(true)
                setBackgroundResource(R.drawable.wt_bg_pill_input)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                if (isPassword) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                    bottomMargin = dp(10)
                }
            }
        }

        fun makeSheetPrimaryBtn(label: String, onClick: () -> Unit): TextView {
            return TextView(hostContext).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 14f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(6) }
                setOnClickListener { onClick() }
            }
        }

        val refreshProfileHeader = {
            val acc = getCurrentAccountObject(prefs)
            val isGuest = prefs.getBoolean("is_guest", false)
            val displayName = acc?.optString("fullName")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("current_display_name", null)?.takeIf { it.isNotEmpty() }
                ?: acc?.optString("username")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("current_user", null)?.takeIf { it.isNotEmpty() }
                ?: hostContext.getString(R.string.common_guest_mode)
            val email = acc?.optString("email")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("current_email", "") ?: ""
            val avatar = acc?.optString("avatar")?.takeIf { it.isNotEmpty() }
                ?: displayName.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "P" }
            val hasPassword = acc?.optBoolean("hasPassword", true) ?: true

            tvName?.text = displayName
            val friendHandle = FriendsManager.getCurrentUserKey(hostContext)
            tvEmail?.text = if (isGuest) hostContext.getString(R.string.common_guest_mode) else "@$friendHandle"

            val fallbackInitial = if (avatar == "👑" || avatar.isBlank()) {
                displayName.trim().take(1).uppercase(Locale.getDefault()).ifEmpty { "R" }
            } else avatar
            AvatarStorageHelper.loadAvatarInto(
                context = hostContext,
                userKey = friendHandle,
                ivPhoto = ivPhoto,
                tvFallback = tvAvatarEmoji,
                fallbackText = fallbackInitial
            )

            val isGoogleNoPass = !isGuest && !hasPassword && email.contains("@") && !email.endsWith("@royaltv.local")
            tvAccountPassAlertPill?.visibility = if (isGoogleNoPass) View.VISIBLE else View.GONE
            tvSubAccountSecurity?.text = if (isGoogleNoPass) {
                hostContext.getString(R.string.profile_create_pass_google)
            } else {
                hostContext.getString(R.string.profile_sec_account_sub)
            }

            // REYZO AI VIP shortcut visibility & live daily quota
            cardSectionReyzoAi?.visibility = if (SessionManager.AI_ENABLED) View.VISIBLE else View.GONE
            if (SessionManager.AI_ENABLED) {
                tvSettingsAiQuotaBadge?.text = "${SessionManager.AI_DAILY_LIMIT}/${SessionManager.AI_DAILY_LIMIT}"
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                    val q = runCatching { com.primeott.app.data.repository.ReyzoAiRepository.fetchQuota(hostContext) }.getOrNull()
                    if (q != null) {
                        tvSettingsAiQuotaBadge?.text = "${q.remaining}/${q.limit}"
                    }
                }
            }

            // Refresh live stats & setting subtitles
            tvStatFav?.text = "${SessionManager.getFavoriteIds(hostContext).size}"
            tvStatHistory?.text = "${SessionManager.getWatchHistoryList(hostContext).size}"

            val dlRecords = SessionManager.getDownloadedMovies(hostContext)
                .filter { MovieDownloadManager.isRecordPlayable(hostContext, it) }
            val activeDlCount = MovieDownloadManager.activeDownloads.value.values.count {
                it.status == DownloadStatus.PREPARING || it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.MERGING
            }
            tvSubDownloads?.text = when {
                activeDlCount > 0 -> "${hostContext.getString(R.string.dl_in_progress_short)} ($activeDlCount) • ${dlRecords.size}"
                dlRecords.isNotEmpty() -> "${dlRecords.size} • ${hostContext.getString(R.string.dl_ready_offline)}"
                else -> hostContext.getString(R.string.profile_sec_downloads_sub)
            }

            val qIdx = acc?.optInt("prefQualityIdx", 0) ?: 0
            val qFull = when (qIdx) {
                1 -> hostContext.getString(R.string.profile_q_1080)
                2 -> hostContext.getString(R.string.profile_q_720)
                3 -> hostContext.getString(R.string.profile_q_480)
                else -> hostContext.getString(R.string.profile_q_auto)
            }
            tvSubPlayback?.text = qFull

            // Notification Preferences live subtitle
            val nc = com.primeott.app.presentation.common.ReyzoNotificationCenter
            tvSubNotifPrefs?.text = when {
                !nc.isMasterEnabled(hostContext) -> hostContext.getString(R.string.settings_notif_sub_off)
                !nc.hasSystemPermission(hostContext) -> hostContext.getString(R.string.settings_notif_sub_perm)
                else -> {
                    val enabledCats = listOf(
                        nc.isAdminAlertsEnabled(hostContext),
                        nc.isRoomInvitesEnabled(hostContext),
                        nc.isFriendRequestsEnabled(hostContext)
                    ).count { it }
                    hostContext.getString(R.string.settings_notif_sub_on, enabledCats)
                }
            }

            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                val snap = FriendsManager.fetchFriendsData(hostContext)
                tvStatFriends?.text = "${snap.friends.size}"
                val reqCount = snap.incomingRequests.size
                if (reqCount > 0) {
                    tvFriendsBadge?.text = hostContext.getString(R.string.profile_friends_summary, snap.friends.size, reqCount)
                    tvFriendsReqPill?.visibility = View.VISIBLE
                    tvFriendsReqPill?.text = "$reqCount"
                } else {
                    tvFriendsBadge?.text = if (snap.friends.isNotEmpty()) {
                        hostContext.getString(R.string.profile_friends_count_only, snap.friends.size)
                    } else {
                        hostContext.getString(R.string.profile_card_friends_sub)
                    }
                    tvFriendsReqPill?.visibility = View.GONE
                }
            }

            val voice = acc?.optBoolean("voiceClear", true) ?: true
            val autoAudio = acc?.optBoolean("autoAudio", true) ?: true
            tvSubAudio?.text = hostContext.getString(
                if (voice && autoAudio) R.string.profile_sec_audio_on else R.string.profile_sec_audio_custom
            )

            val lang = SessionManager.getLanguage(hostContext)
            tvSubLang?.text = when (lang) { "fr" -> "Français"; "en" -> "English"; else -> "العربية" }
            val vText = hostContext.getString(R.string.profile_version_label, com.primeott.app.BuildConfig.VERSION_NAME)
            tvSubSupport?.text = vText
            tvProfileFooterVersion?.text = vText
        }
        refreshProfileHeader()

        cardSectionReyzoAi?.setOnClickListener {
            hostContext.startActivity(com.primeott.app.presentation.ai.ReyzoAiActivity.createIntent(hostContext))
        }

        // Copy @handle pill
        rootView.findViewById<View>(R.id.btnCopyFriendHandle)?.setOnClickListener {
            val handle = FriendsManager.getCurrentUserKey(hostContext)
            val cb = hostContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("PrimeHandle", handle))
            Toast.makeText(hostContext, hostContext.getString(R.string.profile_handle_copied, handle), Toast.LENGTH_SHORT).show()
        }

        fun showCreateOrChangePasswordSheet(isCreatingFirstTime: Boolean) {
            val acc = getCurrentAccountObject(prefs)
            val currentEmail = acc?.optString("email") ?: prefs.getString("current_email", "") ?: ""
            val currentUsername = acc?.optString("username") ?: prefs.getString("current_user", "") ?: ""

            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(
                root,
                hostContext.getString(if (isCreatingFirstTime) R.string.profile_pass_set_title else R.string.profile_pass_change_title),
                hostContext.getString(R.string.profile_pass_sub, currentUsername)
            )
            val etPass1 = makeSheetInput(hostContext.getString(R.string.profile_pass_new_hint), isPassword = true)
            val etPass2 = makeSheetInput(hostContext.getString(R.string.profile_pass_confirm_hint), isPassword = true)
            root.addView(etPass1)
            root.addView(etPass2)

            root.addView(makeSheetPrimaryBtn(hostContext.getString(R.string.profile_pass_save_btn)) {
                val p1 = etPass1.text.toString()
                val p2 = etPass2.text.toString()
                if (p1.length < 6) {
                    Toast.makeText(hostContext, hostContext.getString(R.string.auth_forgot_pass_short), Toast.LENGTH_SHORT).show()
                    return@makeSheetPrimaryBtn
                }
                if (p1 != p2) {
                    Toast.makeText(hostContext, hostContext.getString(R.string.auth_forgot_pass_mismatch), Toast.LENGTH_SHORT).show()
                    return@makeSheetPrimaryBtn
                }

                updateCurrentAccountInStorage(hostContext) { accObj ->
                    accObj.put("password", p1)
                    accObj.put("hasPassword", true)
                }

                if (currentEmail.isNotEmpty() && !currentEmail.endsWith("@royaltv.local")) {
                    val jwt = prefs.getString("auth_jwt_token", "") ?: ""
                    Thread {
                        try {
                            val payload = JSONObject().apply {
                                put("email", currentEmail)
                                put("username", currentUsername)
                                put("password", p1)
                            }
                            val reqBuilder = Request.Builder()
                                .url("${AppConfig.REYZO_API_URL}/user/profile")
                                .post(payload.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                            if (jwt.isNotEmpty()) reqBuilder.header("Authorization", "Bearer $jwt")
                            httpClient.newCall(reqBuilder.build()).execute().close()
                        } catch (_: Exception) {}
                    }.start()
                }

                sheet.dismiss()
                refreshProfileHeader()
                Toast.makeText(hostContext, hostContext.getString(R.string.profile_pass_saved), Toast.LENGTH_SHORT).show()
            })
            sheet.show()
        }

        // Change Photo Sheet
        val openPhotoSheet = View.OnClickListener {
            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(root, hostContext.getString(R.string.profile_avatar_title), hostContext.getString(R.string.profile_avatar_sub))
            root.addView(makeSheetOption(hostContext.getString(R.string.profile_avatar_pick)) {
                sheet.dismiss()
                val pick = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                if (photoPickLauncher != null) photoPickLauncher.launch(pick)
                else hostActivity?.startActivityForResult(pick, 7701)
            })
            root.addView(makeSheetOption(hostContext.getString(R.string.profile_avatar_remove), textColor = Color.parseColor("#FF8A80")) {
                sheet.dismiss()
                AvatarStorageHelper.clearAvatar(hostContext, FriendsManager.getCurrentUserKey(hostContext))
                updateCurrentAccountInStorage(hostContext) { accObj ->
                    accObj.put("photoUri", "")
                    accObj.put("avatar", "")
                }
                refreshProfileHeader()
            })
            sheet.show()
        }
        rootView.findViewById<View>(R.id.flUserProfileAvatar)?.setOnClickListener(openPhotoSheet)
        rootView.findViewById<View>(R.id.btnChangeProfilePhoto)?.setOnClickListener(openPhotoSheet)

        // 1A. Edit Display Name Sheet
        val openEditDisplayNameSheet = {
            val acc = getCurrentAccountObject(prefs)
            val currentDisplay = acc?.optString("fullName")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("current_display_name", null)?.takeIf { it.isNotEmpty() }
                ?: acc?.optString("username")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("current_user", "") ?: ""

            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(
                root,
                hostContext.getString(R.string.profile_edit_display_name),
                hostContext.getString(R.string.profile_edit_display_name_sub)
            )
            val etDisplay = makeSheetInput(hostContext.getString(R.string.profile_edit_display_name_hint), currentDisplay)
            root.addView(etDisplay)
            root.addView(makeSheetPrimaryBtn(hostContext.getString(R.string.common_save)) {
                val newDisplay = etDisplay.text.toString().trim()
                if (newDisplay.length < 2) {
                    Toast.makeText(hostContext, hostContext.getString(R.string.profile_name_too_short), Toast.LENGTH_SHORT).show()
                    return@makeSheetPrimaryBtn
                }
                updateCurrentAccountInStorage(hostContext) { accObj ->
                    accObj.put("fullName", newDisplay)
                }
                sheet.dismiss()
                refreshProfileHeader()
                Toast.makeText(hostContext, hostContext.getString(R.string.profile_edit_display_name_saved), Toast.LENGTH_SHORT).show()
            })
            sheet.show()
        }

        // 1B. Edit Username (@handle) Sheet — locked to once every 15 days
        val openEditUsernameSheet = {
            val acc = getCurrentAccountObject(prefs)
            val currentUsername = acc?.optString("username") ?: prefs.getString("current_user", "") ?: ""
            val currentEmail = acc?.optString("email") ?: prefs.getString("current_email", "") ?: ""
            val lastChangedAt = acc?.optLong("usernameLastChangedAt", 0L)
                ?: prefs.getLong("username_last_changed_${currentEmail.ifEmpty { currentUsername }}", 0L)
            val cooldownMs = 15L * 24L * 60L * 60L * 1000L
            val elapsedMs = System.currentTimeMillis() - lastChangedAt
            val remainingMs = if (lastChangedAt > 0L) (cooldownMs - elapsedMs).coerceAtLeast(0L) else 0L
            val remainingDays = if (remainingMs > 0L) ((remainingMs + 86_399_999L) / 86_400_000L).toInt() else 0

            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(
                root,
                hostContext.getString(R.string.profile_edit_username),
                if (remainingDays > 0) hostContext.getString(R.string.profile_edit_username_cooldown, remainingDays)
                else hostContext.getString(R.string.profile_edit_username_sub)
            )

            val etNewHandle = makeSheetInput(
                hostContext.getString(R.string.profile_edit_username_hint),
                currentUsername,
                enabled = remainingDays == 0
            )
            root.addView(etNewHandle)

            if (remainingDays > 0) {
                root.addView(makeSheetOption(hostContext.getString(R.string.common_close)) { sheet.dismiss() })
            } else {
                root.addView(makeSheetPrimaryBtn(hostContext.getString(R.string.common_save)) {
                    val newHandle = etNewHandle.text.toString().trim().removePrefix("@").lowercase(Locale.US)
                    if (!Regex("^[a-z0-9_.]{3,24}$").matches(newHandle)) {
                        Toast.makeText(hostContext, hostContext.getString(R.string.profile_edit_username_invalid), Toast.LENGTH_SHORT).show()
                        return@makeSheetPrimaryBtn
                    }
                    if (newHandle.equals(currentUsername, ignoreCase = true)) {
                        sheet.dismiss()
                        return@makeSheetPrimaryBtn
                    }
                    val arr = JSONArray(prefs.getString("registered_users", "[]"))
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val em = o.optString("email", "")
                        val un = o.optString("username", "")
                        if (!em.equals(currentEmail, ignoreCase = true) && un.equals(newHandle, ignoreCase = true)) {
                            Toast.makeText(hostContext, hostContext.getString(R.string.profile_username_taken), Toast.LENGTH_SHORT).show()
                            return@makeSheetPrimaryBtn
                        }
                    }
                    val oldUserKey = FriendsManager.getCurrentUserKey(hostContext)
                    val now = System.currentTimeMillis()
                    updateCurrentAccountInStorage(hostContext) { accObj ->
                        accObj.put("username", newHandle)
                        accObj.put("usernameLastChangedAt", now)
                    }
                    prefs.edit().putLong("username_last_changed_${currentEmail.ifEmpty { newHandle }}", now).apply()
                    val newUserKey = FriendsManager.getCurrentUserKey(hostContext)
                    AvatarStorageHelper.migrateAvatar(hostContext, oldUserKey, newUserKey, currentEmail)
                    val migratedFile = AvatarStorageHelper.getLocalAvatarFile(hostContext, newUserKey)
                    if (migratedFile.exists() && migratedFile.length() > 100) {
                        updateCurrentAccountInStorage(hostContext) { accObj ->
                            accObj.put("photoUri", Uri.fromFile(migratedFile).toString())
                        }
                    }
                    sheet.dismiss()
                    refreshProfileHeader()
                    Toast.makeText(hostContext, hostContext.getString(R.string.profile_edit_username_saved), Toast.LENGTH_SHORT).show()
                })
            }
            sheet.show()
        }

        // Hub sheet for the compact "Edit" button in Profile Header
        val openEditProfileHub = View.OnClickListener {
            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(
                root,
                hostContext.getString(R.string.profile_edit_profile_title),
                hostContext.getString(R.string.profile_edit_profile_sub)
            )
            root.addView(makeSheetOption(hostContext.getString(R.string.profile_edit_display_name)) {
                sheet.dismiss(); openEditDisplayNameSheet()
            })
            root.addView(makeSheetOption(hostContext.getString(R.string.profile_edit_username)) {
                sheet.dismiss(); openEditUsernameSheet()
            })
            root.addView(makeSheetOption(hostContext.getString(R.string.profile_avatar_title)) {
                sheet.dismiss(); openPhotoSheet.onClick(it)
            })
            sheet.show()
        }
        rootView.findViewById<View>(R.id.btnEditProfileInfo)?.setOnClickListener(openEditProfileHub)

        // Dedicated External Notification Preferences Sheet
        rootView.findViewById<View>(R.id.cardSectionNotifPrefs)?.setOnClickListener {
            val nc = com.primeott.app.presentation.common.ReyzoNotificationCenter
            var master = nc.isMasterEnabled(hostContext)
            var admin = nc.isAdminAlertsEnabled(hostContext)
            var invites = nc.isRoomInvitesEnabled(hostContext)
            var friends = nc.isFriendRequestsEnabled(hostContext)
            var sound = nc.isSoundEnabled(hostContext)
            var vibrate = nc.isVibrateEnabled(hostContext)

            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(
                root,
                hostContext.getString(R.string.settings_notif_title),
                hostContext.getString(R.string.settings_notif_sheet_sub)
            )

            fun addNotifToggle(title: String, initial: Boolean, onChange: (Boolean) -> Unit): Switch {
                var swRef: Switch? = null
                val row = LinearLayout(hostContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.wt_bg_glass_card)
                    setPadding(dp(16), dp(11), dp(16), dp(11))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                    addView(TextView(hostContext).apply {
                        text = title
                        setTextColor(Color.WHITE)
                        textSize = 13.5f
                        typeface = fontRegular ?: Typeface.DEFAULT
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    val sw = Switch(hostContext).apply {
                        isChecked = initial
                        setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
                    }
                    swRef = sw
                    addView(sw)
                }
                root.addView(row)
                return swRef!!
            }

            addNotifToggle(hostContext.getString(R.string.settings_notif_master), master) { enabled ->
                master = enabled
                nc.setMasterEnabled(hostContext, enabled)
                if (enabled && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU && !nc.hasSystemPermission(hostContext)) {
                    hostActivity?.let {
                        androidx.core.app.ActivityCompat.requestPermissions(
                            it,
                            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                            912
                        )
                    }
                }
                refreshProfileHeader()
            }
            addNotifToggle(hostContext.getString(R.string.settings_notif_admin), admin) {
                admin = it; nc.setAdminAlertsEnabled(hostContext, it); refreshProfileHeader()
            }
            addNotifToggle(hostContext.getString(R.string.settings_notif_invites), invites) {
                invites = it; nc.setRoomInvitesEnabled(hostContext, it); refreshProfileHeader()
            }
            addNotifToggle(hostContext.getString(R.string.settings_notif_friends), friends) {
                friends = it; nc.setFriendRequestsEnabled(hostContext, it); refreshProfileHeader()
            }
            addNotifToggle(hostContext.getString(R.string.settings_notif_sound), sound) {
                sound = it; nc.setSoundEnabled(hostContext, it)
            }
            addNotifToggle(hostContext.getString(R.string.settings_notif_vibrate), vibrate) {
                vibrate = it; nc.setVibrateEnabled(hostContext, it)
            }

            root.addView(makeSheetPrimaryBtn(hostContext.getString(R.string.settings_notif_test_btn)) {
                if (nc.postTestNotification(hostContext)) {
                    Toast.makeText(hostContext, hostContext.getString(R.string.settings_notif_test_sent), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(hostContext, hostContext.getString(R.string.settings_notif_perm_needed), Toast.LENGTH_LONG).show()
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU && hostActivity != null) {
                        androidx.core.app.ActivityCompat.requestPermissions(
                            hostActivity,
                            arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                            912
                        )
                    }
                }
            })

            root.addView(makeSheetOption(hostContext.getString(R.string.settings_notif_system_btn), textColor = Color.parseColor("#93C5FD")) {
                runCatching {
                    val intent = Intent().apply {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                            action = android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
                            putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, hostContext.packageName)
                        } else {
                            action = android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                            data = Uri.parse("package:${hostContext.packageName}")
                        }
                    }
                    hostContext.startActivity(intent)
                }
            }.apply {
                (layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(8)
            })

            sheet.setOnDismissListener { refreshProfileHeader() }
            sheet.show()
        }

        // 1. Account & Security Sheet (with sleek inline Google password setup option when needed)
        rootView.findViewById<View>(R.id.cardSectionAccount)?.setOnClickListener {
            val acc = getCurrentAccountObject(prefs)
            val isGuest = prefs.getBoolean("is_guest", false)
            val email = acc?.optString("email")?.takeIf { it.isNotEmpty() }
                ?: prefs.getString("current_email", "") ?: ""
            val hasPass = acc?.optBoolean("hasPassword", true) ?: true
            val isGoogleNoPass = !isGuest && !hasPass && email.contains("@") && !email.endsWith("@royaltv.local")

            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(
                root,
                hostContext.getString(R.string.profile_sec_account),
                if (email.isNotBlank() && !email.endsWith("@royaltv.local")) email else hostContext.getString(R.string.profile_sec_account_sub)
            )
            if (isGoogleNoPass) {
                root.addView(
                    makeSheetOption(
                        label = "🔐  ${hostContext.getString(R.string.profile_create_pass_google)}",
                        isActive = true
                    ) {
                        sheet.dismiss()
                        showCreateOrChangePasswordSheet(isCreatingFirstTime = true)
                    }
                )
            }
            root.addView(makeSheetOption(hostContext.getString(R.string.profile_edit_display_name)) { sheet.dismiss(); openEditDisplayNameSheet() })
            root.addView(makeSheetOption(hostContext.getString(R.string.profile_edit_username)) { sheet.dismiss(); openEditUsernameSheet() })
            root.addView(makeSheetOption(hostContext.getString(R.string.profile_avatar_title)) { sheet.dismiss(); openPhotoSheet.onClick(it) })
            if (!isGoogleNoPass) {
                root.addView(
                    makeSheetOption(
                        hostContext.getString(if (hasPass) R.string.profile_pass_change_title else R.string.profile_pass_set_title)
                    ) {
                        sheet.dismiss()
                        showCreateOrChangePasswordSheet(isCreatingFirstTime = !hasPass)
                    }
                )
            }
            sheet.show()
        }

        // 2. Playback Quality Sheet
        val openQualitySheet = View.OnClickListener {
            val acc = getCurrentAccountObject(prefs)
            val savedQ = acc?.optInt("prefQualityIdx", 0) ?: 0
            val qualities = listOf(
                hostContext.getString(R.string.profile_q_auto),
                hostContext.getString(R.string.profile_q_1080),
                hostContext.getString(R.string.profile_q_720),
                hostContext.getString(R.string.profile_q_480)
            )
            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(root, hostContext.getString(R.string.profile_quality_title), hostContext.getString(R.string.profile_quality_sub))
            qualities.forEachIndexed { idx, label ->
                root.addView(makeSheetOption(label, isActive = idx == savedQ) {
                    updateCurrentAccountInStorage(hostContext) { it.put("prefQualityIdx", idx) }
                    sheet.dismiss()
                    refreshProfileHeader()
                    Toast.makeText(hostContext, hostContext.getString(R.string.profile_quality_saved, label), Toast.LENGTH_SHORT).show()
                })
            }
            sheet.show()
        }
        rootView.findViewById<View>(R.id.cardSectionPlayback)?.setOnClickListener(openQualitySheet)
        rootView.findViewById<View>(R.id.tileQuickFriends)?.setOnClickListener {
            FriendsBottomSheet.show(hostContext)
        }

        // 3. Audio & Voice Chat Sheet
        rootView.findViewById<View>(R.id.cardSectionAudioNotif)?.setOnClickListener {
            val acc = getCurrentAccountObject(prefs)
            var voice = acc?.optBoolean("voiceClear", true) ?: true
            var autoAudio = acc?.optBoolean("autoAudio", true) ?: true

            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(
                root,
                hostContext.getString(R.string.settings_audio_title),
                hostContext.getString(R.string.settings_audio_sheet_sub)
            )

            fun addSwitchRow(title: String, initial: Boolean, onChange: (Boolean) -> Unit) {
                val row = LinearLayout(hostContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.wt_bg_glass_card)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                    addView(TextView(hostContext).apply {
                        text = title
                        setTextColor(Color.WHITE)
                        textSize = 13.5f
                        typeface = fontRegular ?: Typeface.DEFAULT
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    addView(Switch(hostContext).apply {
                        isChecked = initial
                        setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
                    })
                }
                root.addView(row)
            }

            addSwitchRow(hostContext.getString(R.string.settings_audio_voice_clear), voice) { voice = it }
            addSwitchRow(hostContext.getString(R.string.settings_audio_autoplay), autoAudio) { autoAudio = it }

            root.addView(makeSheetPrimaryBtn(hostContext.getString(R.string.settings_save_prefs)) {
                updateCurrentAccountInStorage(hostContext) { accObj ->
                    accObj.put("voiceClear", voice)
                    accObj.put("autoAudio", autoAudio)
                }
                sheet.dismiss()
                refreshProfileHeader()
                Toast.makeText(hostContext, hostContext.getString(R.string.settings_saved_toast), Toast.LENGTH_SHORT).show()
            })
            sheet.show()
        }

        // 4. Language & Cache Sheet
        rootView.findViewById<View>(R.id.cardSectionLanguageApp)?.setOnClickListener {
            val currentLang = SessionManager.getLanguage(hostContext)
            val (sheet, root) = createStyledSheet(hostContext)
            addSheetHeader(root, hostContext.getString(R.string.profile_sec_lang))
            val langs = listOf("ar" to "العربية", "fr" to "Français", "en" to "English")
            for ((code, label) in langs) {
                root.addView(makeSheetOption(label, isActive = currentLang == code) {
                    updateCurrentAccountInStorage(hostContext) { it.put("appLang", code) }
                    sheet.dismiss()
                    Toast.makeText(hostContext, hostContext.getString(R.string.profile_lang_saved), Toast.LENGTH_SHORT).show()
                    com.primeott.app.presentation.common.LocaleHelper.setAppLanguage(
                        context = hostContext,
                        langCode = code,
                        restartToMain = true,
                        hostActivity = hostActivity
                    )
                    com.primeott.app.presentation.common.ReyzoNotificationCenter.ensureChannels(hostContext)
                })
            }
            root.addView(makeSheetOption(hostContext.getString(R.string.profile_clear_cache), textColor = Color.parseColor("#93C5FD")) {
                try { hostContext.cacheDir.deleteRecursively() } catch (_: Exception) {}
                com.primeott.app.data.local.SmartCacheManager.clearAll(hostContext)
                sheet.dismiss()
                Toast.makeText(hostContext, hostContext.getString(R.string.profile_cache_cleared), Toast.LENGTH_SHORT).show()
            })
            sheet.show()
        }

        // 4b. Official Telegram Channel (direct button)
        rootView.findViewById<View>(R.id.cardSectionTelegramChannel)?.setOnClickListener {
            val tgUrl = SessionManager.TELEGRAM_CHANNEL_URL.ifBlank { "https://t.me/reyzo_official" }
            runCatching { hostContext.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(tgUrl))) }
        }

        // 5. Support & About Sheet (unified modern design matching AuthUiHelper.showSupportBottomSheet)
        rootView.findViewById<View>(R.id.cardSectionSupport)?.setOnClickListener {
            val (sheet, root) = createStyledSheet(hostContext)
            val versionLabel = hostContext.getString(R.string.profile_version_label, com.primeott.app.BuildConfig.VERSION_NAME)

            // Header with Title + Version subtitle (no ✕ close icon; swipe/tap outside to dismiss)
            root.addView(
                AuthUiHelper.buildSheetHeaderWithClose(
                    context = hostContext,
                    title = hostContext.getString(R.string.profile_sec_support),
                    subtitle = versionLabel,
                    showCloseButton = false
                )
            )

            // Card 1: Official Telegram Channel (@reyzo_official)
            root.addView(
                AuthUiHelper.buildSupportActionCard(
                    context = hostContext,
                    iconRes = R.drawable.ic_telegram_channel,
                    title = hostContext.getString(R.string.support_card_telegram_channel),
                    subtitle = AuthUiHelper.telegramChannelHandle(),
                    accentHex = "#38BDF8",
                    trailingSymbol = "↗",
                    subtitleIsLtr = true
                ) {
                    sheet.dismiss()
                    AuthUiHelper.openTelegramChannel(hostContext)
                }
            )

            // Card 2: Support on Telegram (@REYZO_Support)
            root.addView(
                AuthUiHelper.buildSupportActionCard(
                    context = hostContext,
                    iconRes = R.drawable.ic_auth_help,
                    title = hostContext.getString(R.string.support_card_telegram_support),
                    subtitle = AuthUiHelper.telegramSupportHandle(),
                    accentHex = "#22D3EE",
                    trailingSymbol = "↗",
                    subtitleIsLtr = true
                ) {
                    sheet.dismiss()
                    AuthUiHelper.openTelegramSupport(hostContext)
                }
            )

            // Card 3: Email Support (reyzonsupport@gmail.com -> mailto:)
            root.addView(
                AuthUiHelper.buildSupportActionCard(
                    context = hostContext,
                    iconRes = R.drawable.ic_auth_mail,
                    title = hostContext.getString(R.string.support_card_email),
                    subtitle = AuthUiHelper.SUPPORT_EMAIL,
                    accentHex = "#60A5FA",
                    trailingSymbol = "↗",
                    subtitleIsLtr = true
                ) {
                    sheet.dismiss()
                    AuthUiHelper.openSupportEmail(hostContext)
                }
            )

            // Card 4: Check for Updates (distinct emerald accent)
            root.addView(
                AuthUiHelper.buildSupportActionCard(
                    context = hostContext,
                    iconRes = R.drawable.ic_download_cloud,
                    title = hostContext.getString(R.string.updater_check_now),
                    subtitle = versionLabel,
                    accentHex = "#10B981",
                    trailingSymbol = "›",
                    subtitleIsLtr = false
                ) {
                    sheet.dismiss()
                    Toast.makeText(hostContext, hostContext.getString(R.string.updater_checking), Toast.LENGTH_SHORT).show()
                    CoroutineScope(Dispatchers.Main).launch {
                        OttRepository.syncWithCloudflare(SessionManager.getLanguage(hostContext), forceRefresh = true)
                        val updateUrl = SessionManager.REMOTE_UPDATE_URL.trim()
                        val latestName = SessionManager.LATEST_VERSION_NAME.trim()
                        val hasUpdate = SessionManager.hasAvailableUpdate(
                            com.primeott.app.BuildConfig.VERSION_CODE,
                            com.primeott.app.BuildConfig.VERSION_NAME
                        )
                        val act = hostActivity ?: (hostContext as? Activity)
                        if (hasUpdate && updateUrl.isNotEmpty() && act != null) {
                            com.primeott.app.presentation.common.InAppUpdater.startUpdate(
                                activity = act,
                                rawUrl = updateUrl,
                                versionLabel = latestName.ifBlank { "v${SessionManager.MIN_VERSION_CODE}" },
                                isForce = false
                            )
                        } else {
                            Toast.makeText(
                                hostContext,
                                hostContext.getString(R.string.updater_up_to_date, com.primeott.app.BuildConfig.VERSION_NAME),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            )

            sheet.show()
        }

        // Favorites Sheet (Movies & Series with Posters + Open / Remove)
        rootView.findViewById<View>(R.id.tileQuickFavorites)?.apply {
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = this,
                scaleOnFocus = 1.04f,
                cornerRadiusDp = 12f,
                makeFocusable = true
            )
            setOnClickListener {
                val (sheet, root) = createStyledSheet(hostContext)
                addSheetHeader(root, hostContext.getString(R.string.home_my_favorites))
                val scroll = ScrollView(hostContext).apply {
                    isVerticalScrollBarEnabled = false
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                val listCol = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
                scroll.addView(listCol)
                root.addView(scroll)

                fun renderFavorites() {
                    listCol.removeAllViews()
                    val favs = SessionManager.getFavoriteVodList(hostContext)
                    if (favs.isEmpty()) {
                        listCol.addView(TextView(hostContext).apply {
                            text = hostContext.getString(R.string.fav_empty_list)
                            setTextColor(Color.parseColor("#94A3B8"))
                            textSize = 13.5f
                            typeface = fontRegular ?: Typeface.DEFAULT
                            gravity = Gravity.CENTER
                            setPadding(dp(12), dp(24), dp(12), dp(24))
                        })
                        return
                    }
                    favs.forEach { vod ->
                        val row = LinearLayout(hostContext).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setBackgroundResource(R.drawable.wt_bg_glass_card)
                            setPadding(dp(10), dp(10), dp(10), dp(10))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(8) }
                        }
                        val ivPoster = ImageView(hostContext).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            layoutParams = LinearLayout.LayoutParams(dp(46), dp(64)).apply { marginEnd = dp(12) }
                        }
                        if (vod.posterUrl.isNotBlank()) {
                            Glide.with(hostContext).load(vod.posterUrl).centerCrop().into(ivPoster)
                        }
                        val infoCol = LinearLayout(hostContext).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        infoCol.addView(TextView(hostContext).apply {
                            text = vod.title
                            setTextColor(Color.WHITE)
                            textSize = 14f
                            maxLines = 1
                            typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        })
                        infoCol.addView(TextView(hostContext).apply {
                            text = "${if (vod.isSeries) "TV" else "Film"}  •  ${vod.year}  •  ★ ${vod.rating}"
                            setTextColor(Color.parseColor("#94A3B8"))
                            textSize = 11.5f
                            typeface = fontRegular ?: Typeface.DEFAULT
                            setPadding(0, dp(3), 0, 0)
                        })
                        val btnRemove = TextView(hostContext).apply {
                            text = "✕"
                            setTextColor(Color.parseColor("#FF6B73"))
                            textSize = 14f
                            gravity = Gravity.CENTER
                            typeface = fontBold ?: Typeface.DEFAULT_BOLD
                            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                            setOnClickListener {
                                OttRepository.toggleFavoriteVod(vod, hostContext)
                                refreshProfileHeader()
                                renderFavorites()
                            }
                        }
                        row.addView(ivPoster)
                        row.addView(infoCol)
                        row.addView(btnRemove)
                        row.setOnClickListener {
                            sheet.dismiss()
                            PrimeVodExtractor.prefetchForVod(vod)
                            hostContext.startActivity(Intent(hostContext, ContentDetailActivity::class.java).apply {
                                putExtra(ContentDetailActivity.EXTRA_VOD, vod)
                            })
                        }
                        listCol.addView(row)
                    }
                }
                renderFavorites()
                sheet.show()
            }
        }

        // Watch History Sheet
        rootView.findViewById<View>(R.id.tileQuickHistory)?.apply {
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = this,
                scaleOnFocus = 1.04f,
                cornerRadiusDp = 12f,
                makeFocusable = true
            )
            setOnClickListener {
                val (sheet, root) = createStyledSheet(hostContext)
                addSheetHeader(root, hostContext.getString(R.string.home_continue_watching))
                val scroll = ScrollView(hostContext).apply { isVerticalScrollBarEnabled = false }
                val listCol = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
                scroll.addView(listCol)
                root.addView(scroll)

                val history = SessionManager.getWatchHistoryList(hostContext)
                if (history.isEmpty()) {
                    listCol.addView(TextView(hostContext).apply {
                        text = hostContext.getString(R.string.live_empty_recent)
                        setTextColor(Color.parseColor("#94A3B8"))
                        textSize = 13.5f
                        gravity = Gravity.CENTER
                        setPadding(dp(12), dp(24), dp(12), dp(24))
                    })
                } else {
                    history.take(25).forEach { entry ->
                        val vod = VodItem(
                            id = entry.id,
                            title = entry.title,
                            category = if (entry.isSeries) "Series" else "Movie",
                            rating = entry.rating,
                            year = entry.year,
                            posterUrl = entry.posterUrl,
                            backdropUrl = entry.backdropUrl,
                            streamUrls = emptyList(),
                            isSeries = entry.isSeries,
                            savedPositionMs = entry.positionMs,
                            totalDurationMs = entry.durationMs
                        )
                        listCol.addView(makeSheetOption("▶  ${entry.title}  (${entry.year})") {
                            sheet.dismiss()
                            PrimeVodExtractor.prefetchForVod(vod)
                            hostContext.startActivity(Intent(hostContext, ContentDetailActivity::class.java).apply {
                                putExtra(ContentDetailActivity.EXTRA_VOD, vod)
                            })
                        })
                    }
                }
                sheet.show()
            }
        }

        // Downloads Manager Sheet (Active Downloads + Play Offline + Delete)
        rootView.findViewById<View>(R.id.cardSectionDownloads)?.apply {
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = this,
                scaleOnFocus = 1.02f,
                cornerRadiusDp = 12f,
                makeFocusable = true
            )
            setOnClickListener {
                val (sheet, root) = createStyledSheet(hostContext)
                addSheetHeader(root, hostContext.getString(R.string.profile_sec_downloads))
                val scroll = ScrollView(hostContext).apply { isVerticalScrollBarEnabled = false }
                val listCol = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
                scroll.addView(listCol)
                root.addView(scroll)

                fun renderDownloads() {
                    listCol.removeAllViews()
                    val activeList = MovieDownloadManager.activeDownloads.value.values.filter {
                        it.status == DownloadStatus.PREPARING || it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.MERGING
                    }
                    val savedList = SessionManager.getDownloadedMovies(hostContext)
                        .filter { MovieDownloadManager.isRecordPlayable(hostContext, it) }

                    if (activeList.isEmpty() && savedList.isEmpty()) {
                        listCol.addView(TextView(hostContext).apply {
                            text = hostContext.getString(R.string.dl_empty_list)
                            setTextColor(Color.parseColor("#94A3B8"))
                            textSize = 13.5f
                            typeface = fontRegular ?: Typeface.DEFAULT
                            gravity = Gravity.CENTER
                            setPadding(dp(12), dp(24), dp(12), dp(24))
                        })
                        return
                    }

                    activeList.forEach { dl ->
                        val row = LinearLayout(hostContext).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setBackgroundResource(R.drawable.wt_bg_feature_crimson)
                            setPadding(dp(14), dp(12), dp(12), dp(12))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(8) }
                        }
                        val info = LinearLayout(hostContext).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        info.addView(TextView(hostContext).apply {
                            text = dl.title
                            setTextColor(Color.WHITE)
                            textSize = 13.5f
                            typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        })
                        info.addView(TextView(hostContext).apply {
                            val sizePart = if (dl.downloadedBytes > 0L) " • ${MovieDownloadManager.formatBytes(dl.downloadedBytes)}" else ""
                            text = "${dl.qualityLabel} • ${dl.progressPercent}%$sizePart"
                            setTextColor(Color.parseColor("#FCA5A5"))
                            textSize = 11.5f
                            typeface = fontRegular ?: Typeface.DEFAULT
                        })
                        val btnCancel = TextView(hostContext).apply {
                            text = hostContext.getString(R.string.common_cancel)
                            setTextColor(Color.WHITE)
                            textSize = 12f
                            typeface = fontBold ?: Typeface.DEFAULT_BOLD
                            setPadding(dp(10), dp(6), dp(10), dp(6))
                            setOnClickListener {
                                MovieDownloadManager.cancelDownload(dl.key)
                                refreshProfileHeader()
                                renderDownloads()
                            }
                        }
                        row.addView(info)
                        row.addView(btnCancel)
                        listCol.addView(row)
                    }

                    savedList.forEach { rec ->
                        val row = LinearLayout(hostContext).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setBackgroundResource(R.drawable.wt_bg_glass_card)
                            setPadding(dp(10), dp(10), dp(10), dp(10))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = dp(8) }
                        }
                        val ivPoster = ImageView(hostContext).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            layoutParams = LinearLayout.LayoutParams(dp(46), dp(64)).apply { marginEnd = dp(12) }
                        }
                        if (rec.posterUrl.isNotBlank()) {
                            Glide.with(hostContext).load(rec.posterUrl).centerCrop().into(ivPoster)
                        }
                        val info = LinearLayout(hostContext).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        info.addView(TextView(hostContext).apply {
                            text = rec.title
                            setTextColor(Color.WHITE)
                            textSize = 14f
                            maxLines = 1
                            typeface = fontBold ?: Typeface.DEFAULT_BOLD
                        })
                        info.addView(TextView(hostContext).apply {
                            text = "✓ ${rec.qualityLabel}  •  ${MovieDownloadManager.formatBytes(rec.fileSizeBytes)}"
                            setTextColor(Color.parseColor("#34D399"))
                            textSize = 11.5f
                            typeface = fontRegular ?: Typeface.DEFAULT
                            setPadding(0, dp(3), 0, 0)
                        })
                        val btnDel = TextView(hostContext).apply {
                            text = "✕"
                            setTextColor(Color.parseColor("#FF6B73"))
                            textSize = 14f
                            gravity = Gravity.CENTER
                            typeface = fontBold ?: Typeface.DEFAULT_BOLD
                            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                            setOnClickListener {
                                MovieDownloadManager.deleteDownloadedRecord(hostContext, rec)
                                refreshProfileHeader()
                                renderDownloads()
                            }
                        }
                        row.addView(ivPoster)
                        row.addView(info)
                        row.addView(btnDel)
                        row.setOnClickListener {
                            val playableUri = MovieDownloadManager.getPlayableUriForRecord(hostContext, rec)
                            if (playableUri != null) {
                                sheet.dismiss()
                                val vod = VodItem(
                                    id = rec.vodId,
                                    title = rec.title,
                                    category = if (rec.isSeries) "Series" else "Movie",
                                    rating = rec.rating,
                                    year = rec.year,
                                    posterUrl = rec.posterUrl,
                                    backdropUrl = rec.backdropUrl,
                                    streamUrls = emptyList(),
                                    isSeries = rec.isSeries
                                )
                                hostContext.startActivity(Intent(hostContext, ContentDetailActivity::class.java).apply {
                                    putExtra(ContentDetailActivity.EXTRA_VOD, vod)
                                    putExtra("offline_local_uri", playableUri)
                                    putExtra("offline_quality_label", rec.qualityLabel)
                                })
                            }
                        }
                        listCol.addView(row)
                    }
                }
                renderDownloads()
                sheet.show()
            }
        }

        // Friends Card
        rootView.findViewById<View>(R.id.cardSectionFriends)?.setOnClickListener {
            FriendsBottomSheet.show(hostContext)
        }

        // Logout Sheet (full-width spacious confirmation sheet)
        rootView.findViewById<View>(R.id.btnLogoutFromProfile)?.setOnClickListener {
            val (sheet, root) = createStyledSheet(hostContext)
            root.setPadding(dp(24), dp(14), dp(24), dp(30))

            val iconWrap = FrameLayout(hostContext).apply {
                setBackgroundResource(R.drawable.wt_bg_live_pill)
                layoutParams = LinearLayout.LayoutParams(dp(58), dp(58)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(14)
                }
            }
            iconWrap.addView(ImageView(hostContext).apply {
                setImageResource(R.drawable.ic_wt_exit)
                setColorFilter(Color.parseColor("#FF4D57"))
                layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)
            })
            root.addView(iconWrap)

            root.addView(TextView(hostContext).apply {
                text = hostContext.getString(R.string.profile_logout)
                setTextColor(Color.WHITE)
                textSize = 19f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            root.addView(TextView(hostContext).apply {
                text = hostContext.getString(R.string.profile_logout_confirm_sub)
                setTextColor(Color.parseColor("#9AA5B8"))
                textSize = 13f
                typeface = fontRegular ?: Typeface.DEFAULT
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(8), dp(22))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })

            val btnConfirm = TextView(hostContext).apply {
                text = hostContext.getString(R.string.profile_logout_confirm_yes)
                setTextColor(Color.WHITE)
                textSize = 14.5f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_btn_crimson)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply {
                    bottomMargin = dp(10)
                }
                setOnClickListener {
                    sheet.dismiss()
                    com.primeott.app.presentation.friends.FriendsManager.sendOfflineAsync(hostContext)
                    prefs.edit()
                        .putBoolean("session_active", false)
                        .putBoolean("is_guest", false)
                        .remove("current_user")
                        .remove("current_account_email")
                        .remove("auth_jwt_token")
                        .apply()
                    val i = Intent(hostContext, LoginActivity::class.java).apply {
                        putExtra("force_login", true)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    }
                    hostContext.startActivity(i)
                    hostActivity?.finish()
                }
            }
            val btnCancel = TextView(hostContext).apply {
                text = hostContext.getString(R.string.common_cancel)
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 14f
                typeface = fontBold ?: Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_glass_card)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48))
                setOnClickListener { sheet.dismiss() }
            }
            root.addView(btnConfirm)
            root.addView(btnCancel)
            sheet.show()
        }
    }

    fun handlePickedPhoto(context: Context, rootView: View?, uri: Uri?) {
        if (uri == null) return
        val userKey = FriendsManager.getCurrentUserKey(context)
        val savedFile = AvatarStorageHelper.compressSaveAndUpload(context, userKey, uri)
        if (savedFile == null) {
            Toast.makeText(context, context.getString(R.string.friends_err_op_failed), Toast.LENGTH_SHORT).show()
            return
        }

        updateCurrentAccountInStorage(context) { accObj ->
            accObj.put("photoUri", savedFile.absolutePath)
        }

        if (rootView != null) {
            val iv = rootView.findViewById<ImageView>(R.id.ivUserProfilePhoto)
            val tv = rootView.findViewById<TextView>(R.id.tvUserProfileAvatarEmoji)
            AvatarStorageHelper.loadAvatarInto(context, userKey, iv, tv, "R")
        }
        Toast.makeText(context, context.getString(R.string.settings_saved_toast), Toast.LENGTH_SHORT).show()
    }
}

class ProfileSettingsActivity : AppCompatActivity() {

    private val photoLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val root = findViewById<View>(R.id.rootProfileSettings)
            ProfileSettingsBinder.handlePickedPhoto(this, root, res.data?.data)
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.primeott.app.presentation.common.LocaleHelper.applyLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.fragment_profile_settings)
        val root = findViewById<View>(R.id.rootProfileSettings)
        applyTabletCenteredPadding(root)
        com.primeott.app.presentation.common.KeyboardInsetsHelper.attachScrollableImeSupport(
            scrollContainer = root,
            scrollContent = (root as? ViewGroup)?.getChildAt(0)
        )
        ProfileSettingsBinder.bind(this, root, this, isStandalone = true, photoPickLauncher = photoLauncher)
    }

    override fun onResume() {
        super.onResume()
        com.primeott.app.presentation.common.InAppUpdater.resumePendingInstallIfAllowed(this)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        findViewById<View>(R.id.rootProfileSettings)?.let { applyTabletCenteredPadding(it) }
    }

    private fun applyTabletCenteredPadding(root: View) {
        val inner = (root as? ViewGroup)?.getChildAt(0) ?: return
        com.primeott.app.presentation.common.DeviceDisplayUtils.applyCenteredMaxWidthPadding(inner, maxContentWidthDp = 600, baseHorizontalDp = 16)
    }
}

class ProfileSettingsFragment : Fragment() {
    private var rootViewRef: View? = null

    private val photoLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && context != null) {
            ProfileSettingsBinder.handlePickedPhoto(requireContext(), rootViewRef, res.data?.data)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_profile_settings, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        rootViewRef = view
        applyTabletCenteredPadding(view)
        com.primeott.app.presentation.common.KeyboardInsetsHelper.attachScrollableImeSupport(
            scrollContainer = view,
            scrollContent = (view as? ViewGroup)?.getChildAt(0)
        )
        ProfileSettingsBinder.bind(requireContext(), view, activity, isStandalone = false, photoPickLauncher = photoLauncher)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        rootViewRef?.let { applyTabletCenteredPadding(it) }
    }

    private fun applyTabletCenteredPadding(root: View) {
        val inner = (root as? ViewGroup)?.getChildAt(0) ?: return
        com.primeott.app.presentation.common.DeviceDisplayUtils.applyCenteredMaxWidthPadding(inner, maxContentWidthDp = 600, baseHorizontalDp = 16)
    }
}