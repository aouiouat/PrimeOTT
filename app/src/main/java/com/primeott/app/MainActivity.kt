package com.primeott.app

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.widget.ImageViewCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.media3.common.util.UnstableApi
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.databinding.ActivityMainBinding
import com.primeott.app.presentation.auth.LoginActivity
import com.primeott.app.presentation.livetv.LiveTvFragment
import com.primeott.app.presentation.sections.HomeFragment
import com.primeott.app.presentation.sections.VodFragment
import com.primeott.app.presentation.watch.WatchRoomActivity
import com.primeott.app.presentation.profile.ProfileFragment
import com.primeott.app.presentation.watch.WatchRoomsFragment
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var activeTag: String = ""
    private val tabOrder = listOf("HOME", "LIBRARY", "LIVE", "ROOMS", "PROFILE")
    private var circleSlideAnimator: ValueAnimator? = null
    private var ambientColorAnimator: ValueAnimator? = null

    private lateinit var ambientBgDrawable: FlixVisionStandardBgDrawable
    private lateinit var bottomBarGlassDrawable: BottomBarHarmonyGlassDrawable
    private lateinit var activePillGlowDrawable: ActiveNavPillGlowDrawable

    private var lastHomeHeroColor: Int = Color.parseColor("#1B2838")
    private var lastMoviesHeroColor: Int = Color.parseColor("#1B2838")
    private var lastSeriesHeroColor: Int = Color.parseColor("#1B2838")

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.primeott.app.presentation.common.LocaleHelper.applyLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val d = resources.displayMetrics.density
        ambientBgDrawable = FlixVisionStandardBgDrawable()
        bottomBarGlassDrawable = BottomBarHarmonyGlassDrawable(d)
        activePillGlowDrawable = ActiveNavPillGlowDrawable(d)

        binding.root.background = ambientBgDrawable

        binding.floatingBottomBar.background = bottomBarGlassDrawable
        binding.liveTvCircleBg.background = activePillGlowDrawable
        applyResponsiveBottomNavLayout()
        com.primeott.app.presentation.common.KeyboardInsetsHelper.attachImeListener(
            targetView = binding.root,
            applySafeBottomPadding = false
        ) { imeVisible, _ ->
            if (imeVisible) {
                binding.floatingBottomBar.visibility = View.GONE
            } else {
                ensureBottomNavState()
            }
        }

        val royalAuthPrefs = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val loggedUser = royalAuthPrefs.getString("current_user", null)
        if (!royalAuthPrefs.getBoolean("session_active", false) || loggedUser.isNullOrEmpty()) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        OttRepository.initFavorites(this)
        com.primeott.app.presentation.common.InAppUpdater.cleanupTempUpdateFiles(this)
        com.primeott.app.data.remote.SessionManager.getLanguage(this)
        com.primeott.app.data.remote.SessionManager.CURRENT_USER_ROLE =
            royalAuthPrefs.getString("current_role", "USER") ?: "USER"

        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            OttRepository.syncWithCloudflare(com.primeott.app.data.remote.SessionManager.getLanguage(this@MainActivity))
            enforceRemoteGates()
            if (!remoteGateDialogShown && !isUpdateDialogShowing &&
                !com.primeott.app.presentation.common.InAppUpdater.isUpdateFlowActive()
            ) {
                com.primeott.app.presentation.common.InAppNotificationManager.checkAndShowNext(this@MainActivity)
            }
        }

        if (savedInstanceState == null) {
            switchToTab("HOME", animate = false)
        }

        listOf(
            binding.navTabHome,
            binding.navTabLibrary,
            binding.navTabLive,
            binding.navTabMatches,
            binding.navTabWatch
        ).forEach { tab ->
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = tab,
                scaleOnFocus = 1.07f,
                cornerRadiusDp = 18f,
                makeFocusable = true
            )
        }

        binding.navTabHome.setOnClickListener { switchToTab("HOME", animate = true) }
        binding.navTabLibrary.setOnClickListener { switchToTab("LIBRARY", animate = true) }
        binding.navTabLive.setOnClickListener { switchToTab("LIVE", animate = true) }
        binding.navTabMatches.setOnClickListener {
            val sm = com.primeott.app.data.remote.SessionManager
            if (!sm.WATCH_TOGETHER_ENABLED && !sm.isCurrentUserAdmin(this)) {
                android.widget.Toast.makeText(
                    this,
                    getString(R.string.flag_watch_together_disabled),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            switchToTab("ROOMS", animate = true)
        }
        binding.navTabWatch.setOnClickListener { switchToTab("PROFILE", animate = true) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (activeTag != "HOME") {
                    switchToTab("HOME", animate = true)
                } else {
                    finish()
                }
            }
        })

        handleIncomingDeepLink(intent)
        startFriendsPresenceLoop()
    }

    private fun applyResponsiveBottomNavLayout() {
        val d = resources.displayMetrics.density
        binding.floatingBottomBar.post {
            val lp = binding.floatingBottomBar.layoutParams as? android.widget.FrameLayout.LayoutParams ?: return@post
            if (com.primeott.app.presentation.common.DeviceDisplayUtils.isLargeScreen(this)) {
                lp.width = com.primeott.app.presentation.common.DeviceDisplayUtils.dp(this, 560)
                lp.gravity = android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL
                lp.leftMargin = 0
                lp.rightMargin = 0
            } else {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                lp.gravity = android.view.Gravity.BOTTOM
                lp.leftMargin = (16 * d).toInt()
                lp.rightMargin = (16 * d).toInt()
            }
            lp.bottomMargin = (12 * d).toInt()
            binding.floatingBottomBar.layoutParams = lp
            binding.floatingBottomBar.elevation = 22f * d
            ensureBottomNavState()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveBottomNavLayout()
        val roomsFrag = supportFragmentManager.findFragmentByTag("ROOMS") as? WatchRoomsFragment
        if (roomsFrag != null && roomsFrag.isAdded && !roomsFrag.isHidden) {
            roomsFrag.onConfigurationChanged(newConfig)
        }
        ensureBottomNavState()
        binding.root.post { ensureBottomNavState() }
    }

    @Deprecated("Deprecated in Java")
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        val roomsFrag = supportFragmentManager.findFragmentByTag("ROOMS") as? WatchRoomsFragment
        if (roomsFrag != null && roomsFrag.isAdded && !roomsFrag.isHidden) {
            roomsFrag.onPictureInPictureModeChanged(isInPictureInPictureMode)
        }
        if (isInPictureInPictureMode) {
            setBottomNavVisible(false)
        } else {
            ensureBottomNavState()
        }
    }

    private var remoteGateDialogShown = false
    private var activeGateDialog: android.app.Dialog? = null
    private var activeGateType: String = ""
    private var isUpdateDialogShowing = false
    private var isDownloadingUpdate = false

    private fun dismissActiveGateDialog() {
        runCatching { activeGateDialog?.dismiss() }
        activeGateDialog = null
        activeGateType = ""
        remoteGateDialogShown = false
        isUpdateDialogShowing = false
    }

    private fun enforceRemoteGates() {
        if (isFinishing || isDestroyed) return
        val sm = com.primeott.app.data.remote.SessionManager
        val updater = com.primeott.app.presentation.common.InAppUpdater
        isDownloadingUpdate = updater.isDownloadingUpdate

        val desiredGate = when {
            sm.ACCOUNT_BANNED -> "BANNED"
            sm.MAINTENANCE_MODE && !sm.isCurrentUserAdmin(this) -> "MAINTENANCE"
            sm.needsForceUpdate(BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME) -> "UPDATE"
            else -> ""
        }

        // Auto-dismiss live if Admin turned off Maintenance or Force Update, or app is already up-to-date!
        if (desiredGate.isEmpty()) {
            if (remoteGateDialogShown) {
                dismissActiveGateDialog()
            }
            if (updater.isForceFlowActive()) {
                updater.dismissDialog()
                isDownloadingUpdate = false
            }
            return
        }

        // CRITICAL: Never stack or re-open Update dialog while downloading, installing, or already visible!
        if (desiredGate == "UPDATE") {
            if (isUpdateDialogShowing || isDownloadingUpdate || updater.isUpdateFlowActive()) {
                return
            }
            if (remoteGateDialogShown && activeGateType == "UPDATE" && activeGateDialog?.isShowing == true) {
                isUpdateDialogShowing = true
                return
            }
        } else if (remoteGateDialogShown && activeGateType == desiredGate && activeGateDialog?.isShowing == true) {
            return
        }

        // Replace lower-priority gate if escalated (e.g. BANNED while MAINTENANCE or UPDATE is shown)
        if (remoteGateDialogShown) {
            dismissActiveGateDialog()
        }
        if (desiredGate != "UPDATE" && updater.isForceFlowActive()) {
            updater.dismissDialog()
            isDownloadingUpdate = false
        }

        when (desiredGate) {
            "BANNED" -> {
                remoteGateDialogShown = true
                activeGateType = "BANNED"
                val reason = sm.ACCOUNT_BAN_REASON.trim()
                val msg = if (reason.isNotBlank()) getString(R.string.gate_banned_reason_msg, reason)
                else getString(R.string.gate_banned_default_msg)
                showRemoteGateDialog(
                    iconRes = R.drawable.ic_auth_shield,
                    accentHex = "#FF4D57",
                    title = getString(R.string.gate_banned_title),
                    message = msg,
                    primaryLabel = getString(R.string.gate_logout),
                    secondaryLabel = null,
                    onPrimary = {
                        sm.ACCOUNT_BANNED = false
                        sm.ACCOUNT_BAN_REASON = ""
                        com.primeott.app.presentation.friends.FriendsManager.sendOfflineAsync(this)
                        getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE).edit()
                            .putBoolean("session_active", false)
                            .remove("auth_jwt_token")
                            .apply()
                        startActivity(Intent(this, LoginActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        })
                        finish()
                    },
                    onSecondary = null
                )
            }
            "MAINTENANCE" -> {
                remoteGateDialogShown = true
                activeGateType = "MAINTENANCE"
                val msg = sm.MAINTENANCE_MESSAGE.ifBlank {
                    getString(R.string.gate_maintenance_default_msg)
                }
                showRemoteGateDialog(
                    iconRes = R.drawable.ic_wt_settings,
                    accentHex = "#F59E0B",
                    title = getString(R.string.gate_maintenance_title),
                    message = msg,
                    primaryLabel = getString(R.string.gate_retry),
                    secondaryLabel = getString(R.string.gate_close_app),
                    onPrimary = {
                        dismissActiveGateDialog()
                        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                            OttRepository.syncWithCloudflare(sm.getLanguage(this@MainActivity), forceRefresh = true)
                            enforceRemoteGates()
                        }
                    },
                    onSecondary = { finishAffinity() }
                )
            }
            "UPDATE" -> {
                remoteGateDialogShown = true
                activeGateType = "UPDATE"
                isUpdateDialogShowing = true
                val verLabel = sm.LATEST_VERSION_NAME.ifBlank { "v${BuildConfig.VERSION_NAME}" }
                val baseMsg = sm.REMOTE_UPDATE_MSG.ifBlank {
                    getString(R.string.gate_update_default_msg, verLabel)
                }
                val changelog = sm.REMOTE_UPDATE_CHANGELOG.trim()
                val msg = if (changelog.isNotEmpty()) "$baseMsg\n\n$changelog" else baseMsg
                val updateUrl = sm.REMOTE_UPDATE_URL.ifBlank {
                    "https://github.com/makhloufadel2002-dotcom/PrimeOTT/releases/latest"
                }
                showRemoteGateDialog(
                    iconRes = R.drawable.ic_download_cloud,
                    accentHex = "#38BDF8",
                    title = getString(R.string.gate_update_title, verLabel),
                    message = msg,
                    primaryLabel = getString(R.string.gate_update_now),
                    secondaryLabel = getString(R.string.gate_close_app),
                    onPrimary = {
                        // Mark downloading BEFORE dismissing gate dialog so no pulse/onResume race can re-open it!
                        isDownloadingUpdate = true
                        isUpdateDialogShowing = true
                        runCatching { activeGateDialog?.dismiss() }
                        activeGateDialog = null
                        activeGateType = ""
                        remoteGateDialogShown = false
                        updater.startUpdate(
                            activity = this,
                            rawUrl = updateUrl,
                            versionLabel = verLabel,
                            isForce = true,
                            onDismissOrCancel = {
                                isDownloadingUpdate = false
                                isUpdateDialogShowing = false
                            }
                        )
                    },
                    onSecondary = { finishAffinity() }
                )
            }
        }
    }

    private fun showRemoteGateDialog(
        iconRes: Int,
        accentHex: String,
        title: String,
        message: String,
        primaryLabel: String,
        secondaryLabel: String?,
        onPrimary: () -> Unit,
        onSecondary: (() -> Unit)?
    ) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fontBold = runCatching { androidx.core.content.res.ResourcesCompat.getFont(this, R.font.product_sans_bold) }.getOrNull()
        val fontReg = runCatching { androidx.core.content.res.ResourcesCompat.getFont(this, R.font.product_sans_egular) }.getOrNull()
        val accentColor = Color.parseColor(accentHex)

        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))

        val card = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            layoutDirection = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(this@MainActivity)
            setBackgroundResource(R.drawable.wt_bg_dialog_card)
            setPadding(dp(24), dp(28), dp(24), dp(22))
            gravity = android.view.Gravity.CENTER_HORIZONTAL
        }

        // Symmetrical Glowing Circular Vector Icon Badge
        val iconCircle = android.widget.FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.argb(42, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
                setStroke(dp(1), Color.argb(115, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)))
            }
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(62), dp(62)).apply {
                bottomMargin = dp(16)
            }
        }
        iconCircle.addView(android.widget.ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(accentColor)
            layoutParams = android.widget.FrameLayout.LayoutParams(dp(28), dp(28), android.view.Gravity.CENTER)
        })
        card.addView(iconCircle)

        // Title
        card.addView(android.widget.TextView(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 19.5f
            typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        // Message
        card.addView(android.widget.TextView(this).apply {
            text = message
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            typeface = fontReg ?: android.graphics.Typeface.DEFAULT
            setLineSpacing(dp(3).toFloat(), 1.0f)
            gravity = android.view.Gravity.CENTER
            setPadding(dp(4), dp(12), dp(4), dp(22))
            layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        // Primary Action Button
        card.addView(android.widget.TextView(this).apply {
            text = primaryLabel
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
            )
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = this, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true
            )
            setOnClickListener {
                onPrimary()
                runCatching { dialog.dismiss() }
            }
        })

        // Secondary Action Button (styled glass pill)
        if (!secondaryLabel.isNullOrBlank() && onSecondary != null) {
            card.addView(android.widget.TextView(this).apply {
                text = secondaryLabel
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 13.5f
                typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
                gravity = android.view.Gravity.CENTER
                setBackgroundResource(R.drawable.wt_bg_btn_glass)
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
                ).apply { topMargin = dp(10) }
                com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                    view = this, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true
                )
                setOnClickListener {
                    runCatching { dialog.dismiss() }
                    onSecondary()
                }
            })
        }

        dialog.setContentView(card)
        val dialogWidth = minOf((resources.displayMetrics.widthPixels * 0.88).toInt(), dp(460))
        dialog.window?.setLayout(dialogWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.setOnDismissListener {
            if (activeGateDialog === dialog) {
                activeGateDialog = null
                activeGateType = ""
                remoteGateDialogShown = false
                if (!isDownloadingUpdate && !com.primeott.app.presentation.common.InAppUpdater.isUpdateFlowActive()) {
                    isUpdateDialogShowing = false
                }
            }
        }
        activeGateDialog = dialog
        dialog.show()
    }

    private val shownInviteIds = HashSet<String>()
    private val shownFriendReqKeys = HashSet<String>()
    private val presenceHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var isPulseRunning = false
    private val presenceRunnable = object : Runnable {
        override fun run() {
            if (!isPulseRunning || isFinishing || isDestroyed) return
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                val pulse = com.primeott.app.presentation.friends.FriendsManager.sendLivePulse(this@MainActivity)
                if (isFinishing || isDestroyed) return@launch

                // Live enforcement of Ban, Maintenance Mode (including auto-dismiss!), and Force Update
                enforceRemoteGates()
                if (remoteGateDialogShown || isUpdateDialogShowing ||
                    com.primeott.app.presentation.common.InAppUpdater.isUpdateFlowActive()
                ) return@launch

                val fresh = pulse.invites.firstOrNull { !shownInviteIds.contains(it.inviteId) }
                if (fresh != null) {
                    shownInviteIds.add(fresh.inviteId)
                    com.primeott.app.presentation.common.ReyzoNotificationCenter.markInviteSeen(this@MainActivity, fresh.inviteId)
                    showIncomingRoomInvitePopup(fresh)
                } else {
                    com.primeott.app.presentation.common.InAppNotificationManager.showFromPulse(
                        this@MainActivity,
                        pulse.notifications
                    )
                }

                for (req in pulse.friendRequests) {
                    val key = "${req.fromUsername}_${req.createdAt}"
                    if (shownFriendReqKeys.add(key)) {
                        com.primeott.app.presentation.common.ReyzoNotificationCenter.markFriendRequestSeen(
                            this@MainActivity,
                            req.fromUsername,
                            req.createdAt
                        )
                    }
                }
            }
            presenceHandler.postDelayed(this, 6_000L)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
        val prefs = getSharedPreferences("reyzo_notif_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_os_notif_perm", false)) return
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            prefs.edit().putBoolean("asked_os_notif_perm", true).apply()
            androidx.core.app.ActivityCompat.requestPermissions(
                this,
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                912
            )
        }
    }

    private fun startFriendsPresenceLoop(immediateDelayMs: Long = 1_500L) {
        isPulseRunning = true
        presenceHandler.removeCallbacks(presenceRunnable)
        presenceHandler.postDelayed(presenceRunnable, immediateDelayMs)
    }

    private fun stopFriendsPresenceLoop() {
        isPulseRunning = false
        presenceHandler.removeCallbacks(presenceRunnable)
    }

    override fun onResume() {
        super.onResume()
        requestNotificationPermissionIfNeeded()
        val updaterActive = com.primeott.app.presentation.common.InAppUpdater.resumePendingInstallIfAllowed(this)
        isDownloadingUpdate = com.primeott.app.presentation.common.InAppUpdater.isDownloadingUpdate
        isUpdateDialogShowing = updaterActive || (activeGateType == "UPDATE" && activeGateDialog?.isShowing == true)
        ensureBottomNavState()
        startFriendsPresenceLoop(immediateDelayMs = if (updaterActive) 6_000L else 400L)
    }

    override fun onStop() {
        stopFriendsPresenceLoop()
        super.onStop()
    }

    private fun showIncomingRoomInvitePopup(inv: com.primeott.app.presentation.friends.RoomInviteEntry) {
        if (isFinishing || isDestroyed) return
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fontBold = runCatching { androidx.core.content.res.ResourcesCompat.getFont(this, R.font.product_sans_bold) }.getOrNull()
        val fontReg = runCatching { androidx.core.content.res.ResourcesCompat.getFont(this, R.font.product_sans_egular) }.getOrNull()

        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            layoutDirection = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(this@MainActivity)
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(20), dp(12), dp(20), dp(24))
            gravity = android.view.Gravity.CENTER_HORIZONTAL
        }

        // Drag handle
        root.addView(View(this).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                bottomMargin = dp(16)
            }
        })

        // Glowing Live Invite Pill
        val pill = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.wt_bg_live_pill)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        pill.addView(View(this).apply {
            setBackgroundResource(R.drawable.wt_bg_live_dot)
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(6) }
        })
        pill.addView(android.widget.TextView(this).apply {
            text = getString(R.string.invite_popup_badge)
            setTextColor(Color.parseColor("#FF6B74"))
            textSize = 11.5f
            typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
        })
        root.addView(pill)

        // Inviter Circular Avatar + Online Dot
        val avatarWrap = android.widget.FrameLayout(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(66), dp(66)).apply { bottomMargin = dp(10) }
        }
        val tvInitial = android.widget.TextView(this).apply {
            setBackgroundResource(R.drawable.wt_bg_avatar_glow)
            text = inv.fromDisplayName.trim().take(1).uppercase(java.util.Locale.getDefault()).ifEmpty { "R" }
            setTextColor(Color.WHITE)
            textSize = 24f
            typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            layoutParams = android.widget.FrameLayout.LayoutParams(dp(64), dp(64), android.view.Gravity.CENTER)
        }
        val ivAvatar = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            layoutParams = android.widget.FrameLayout.LayoutParams(dp(64), dp(64), android.view.Gravity.CENTER)
        }
        avatarWrap.addView(tvInitial)
        avatarWrap.addView(ivAvatar)
        avatarWrap.addView(View(this).apply {
            setBackgroundResource(R.drawable.wt_bg_online_dot)
            layoutParams = android.widget.FrameLayout.LayoutParams(dp(14), dp(14), android.view.Gravity.BOTTOM or android.view.Gravity.END)
        })
        com.primeott.app.presentation.auth.AvatarStorageHelper.loadAvatarInto(
            context = this,
            userKey = inv.fromUsername.ifBlank { inv.fromDisplayName },
            ivPhoto = ivAvatar,
            tvFallback = tvInitial,
            fallbackText = inv.fromDisplayName.trim().take(1).uppercase(java.util.Locale.getDefault()).ifEmpty { "R" }
        )
        root.addView(avatarWrap)

        // Inviter Name & Subtitle
        root.addView(android.widget.TextView(this).apply {
            text = getString(R.string.friends_invited_you, inv.fromDisplayName)
            setTextColor(Color.WHITE)
            textSize = 17.5f
            typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
        })

        // Room + Movie Glass Info Card
        val infoCard = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.wt_bg_glass_card)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14); bottomMargin = dp(18) }
        }
        val iconWrap = android.widget.FrameLayout(this).apply {
            setBackgroundResource(R.drawable.wt_bg_live_pill)
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) }
        }
        iconWrap.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_wt_movie)
            setColorFilter(Color.parseColor("#FF4D57"))
            layoutParams = android.widget.FrameLayout.LayoutParams(dp(20), dp(20), android.view.Gravity.CENTER)
        })
        val infoCol = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        infoCol.addView(android.widget.TextView(this).apply {
            text = inv.roomName.ifBlank { "#${inv.roomCode}" }
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        infoCol.addView(android.widget.TextView(this).apply {
            text = "${getString(R.string.invite_popup_watching)}: ${inv.streamTitle.ifBlank { getString(R.string.wt_title) }}"
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 12f
            typeface = fontReg ?: android.graphics.Typeface.DEFAULT
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val codeChip = android.widget.TextView(this).apply {
            text = "#${inv.roomCode}"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11f
            typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            setPadding(dp(9), dp(4), dp(9), dp(4))
        }
        infoCard.addView(iconWrap)
        infoCard.addView(infoCol)
        infoCard.addView(codeChip)
        root.addView(infoCard)

        // Action Row: Join Now (Crimson) + Later (Glass)
        val btnRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(48)
            )
        }
        val btnJoin = android.widget.TextView(this).apply {
            text = getString(R.string.common_join_now)
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.5f).apply {
                marginEnd = dp(10)
            }
            setOnClickListener {
                sheet.dismiss()
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    com.primeott.app.presentation.friends.FriendsManager.dismissRoomInvite(this@MainActivity, inv.inviteId)
                }
                startActivity(Intent(this@MainActivity, WatchRoomActivity::class.java).apply {
                    putExtra(WatchRoomActivity.EXTRA_ROOM_CODE, inv.roomCode)
                })
            }
        }
        val btnLater = android.widget.TextView(this).apply {
            text = getString(R.string.common_later)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13.5f
            typeface = fontBold ?: android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_glass)
            layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener {
                sheet.dismiss()
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    com.primeott.app.presentation.friends.FriendsManager.dismissRoomInvite(this@MainActivity, inv.inviteId)
                }
            }
        }
        btnRow.addView(btnJoin)
        btnRow.addView(btnLater)
        root.addView(btnRow)

        sheet.setContentView(root)
        sheet.setOnShowListener {
            sheet.findViewById<android.widget.FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }
        sheet.show()
    }

    private val bottomBarScrollHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var isBottomBarCompact: Boolean = false
    private val expandBottomBarRunnable = Runnable { setBottomBarCompact(false) }

    override fun onDestroy() {
        bottomBarScrollHandler.removeCallbacks(expandBottomBarRunnable)
        stopFriendsPresenceLoop()
        dismissActiveGateDialog()
        super.onDestroy()
    }

    fun updateAmbientColorFromHero(extractedColor: Int) {
        updateAmbientColorForTab("HOME", extractedColor)
    }

    fun setBottomBarCompact(compact: Boolean) {
        if (isFinishing || isDestroyed) return
        if (com.primeott.app.presentation.common.DeviceDisplayUtils.isTv(this)) {
            if (isBottomBarCompact) {
                isBottomBarCompact = false
                binding.floatingBottomBar.animate().cancel()
                binding.floatingBottomBar.scaleX = 1f
                binding.floatingBottomBar.scaleY = 1f
                binding.floatingBottomBar.translationY = 0f
                binding.floatingBottomBar.alpha = 1f
            }
            return
        }
        val bar = binding.floatingBottomBar
        if (bar.visibility != View.VISIBLE) return
        if (isBottomBarCompact == compact) return
        isBottomBarCompact = compact

        val d = resources.displayMetrics.density
        bar.pivotX = (bar.width / 2f).coerceAtLeast(1f)
        bar.pivotY = bar.height.toFloat().coerceAtLeast(1f)
        bar.animate().cancel()
        if (compact) {
            bar.animate()
                .scaleX(0.74f)
                .scaleY(0.74f)
                .translationY(14f * d)
                .alpha(0.68f)
                .setDuration(210L)
                .setInterpolator(FastOutSlowInInterpolator())
                .start()
        } else {
            bar.animate()
                .scaleX(1f)
                .scaleY(1f)
                .translationY(0f)
                .alpha(1f)
                .setDuration(250L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
    }

    fun onContentScrolled(dy: Int, atTop: Boolean = false) {
        if (isFinishing || isDestroyed) return
        if (com.primeott.app.presentation.common.DeviceDisplayUtils.isTv(this)) return
        if (binding.floatingBottomBar.visibility != View.VISIBLE) return
        if (atTop || dy < -6) {
            bottomBarScrollHandler.removeCallbacks(expandBottomBarRunnable)
            setBottomBarCompact(false)
        } else if (dy > 6) {
            bottomBarScrollHandler.removeCallbacks(expandBottomBarRunnable)
            setBottomBarCompact(true)
            bottomBarScrollHandler.postDelayed(expandBottomBarRunnable, 750L)
        }
    }

    fun onContentScrollIdle() {
        if (isBottomBarCompact) {
            bottomBarScrollHandler.removeCallbacks(expandBottomBarRunnable)
            bottomBarScrollHandler.postDelayed(expandBottomBarRunnable, 350L)
        }
    }

    fun attachBottomBarScrollBehavior(rv: androidx.recyclerview.widget.RecyclerView) {
        rv.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                if (dy != 0) {
                    onContentScrolled(dy, atTop = !recyclerView.canScrollVertically(-1))
                }
            }

            override fun onScrollStateChanged(recyclerView: androidx.recyclerview.widget.RecyclerView, newState: Int) {
                if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) {
                    onContentScrollIdle()
                }
            }
        })
    }

    fun attachBottomBarScrollBehavior(scrollView: View) {
        if (scrollView is androidx.core.widget.NestedScrollView) {
            scrollView.setOnScrollChangeListener(
                androidx.core.widget.NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                    onContentScrolled(scrollY - oldScrollY, atTop = scrollY <= 8)
                }
            )
        } else {
            scrollView.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                onContentScrolled(scrollY - oldScrollY, atTop = scrollY <= 8)
            }
        }
    }

    fun setBottomNavVisible(visible: Boolean) {
        bottomBarScrollHandler.removeCallbacks(expandBottomBarRunnable)
        isBottomBarCompact = false
        if (visible) {
            binding.floatingBottomBar.animate().cancel()
            binding.floatingBottomBar.visibility = View.VISIBLE
            binding.floatingBottomBar.alpha = 1f
            binding.floatingBottomBar.scaleX = 1f
            binding.floatingBottomBar.scaleY = 1f
            binding.floatingBottomBar.isEnabled = true
            binding.floatingBottomBar.translationY = 0f
            binding.floatingBottomBar.bringToFront()
            binding.floatingBottomBar.requestLayout()
        } else {
            binding.floatingBottomBar.animate().cancel()
            binding.floatingBottomBar.visibility = View.GONE
            binding.floatingBottomBar.alpha = 0f
            binding.floatingBottomBar.scaleX = 1f
            binding.floatingBottomBar.scaleY = 1f
            binding.floatingBottomBar.translationY = 0f
            binding.floatingBottomBar.isEnabled = false
        }
    }

    fun ensureBottomNavState() {
        val roomsFrag = supportFragmentManager.findFragmentByTag("ROOMS") as? WatchRoomsFragment
        val inEmbeddedRoom = activeTag == "ROOMS" && roomsFrag?.isInActiveRoom() == true
        val liveFrag = supportFragmentManager.findFragmentByTag("LIVE") as? LiveTvFragment
        val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val isTv = com.primeott.app.presentation.common.DeviceDisplayUtils.isTv(this)
        val inLiveLandscapeOrFull = activeTag == "LIVE" && (
            liveFrag?.isFullscreenOrLandscape() == true || (isLandscape && !isTv)
        )
        setBottomNavVisible(!inEmbeddedRoom && !inLiveLandscapeOrFull)
    }

    /**
     * تحديث لون خلفية التطبيق حسب أول فيلم في Home أو Movies أو Series
     */
    fun updateAmbientColorForTab(tabTag: String, extractedColor: Int) {
        when (tabTag) {
            "HOME" -> lastHomeHeroColor = extractedColor
            "MOVIES" -> lastMoviesHeroColor = extractedColor
            "SERIES" -> lastSeriesHeroColor = extractedColor
        }
        if (activeTag == tabTag || (activeTag == "LIBRARY" && (tabTag == "MOVIES" || tabTag == "SERIES"))) {
            animateAmbientThemeTo(extractedColor)
        }
    }

    /**
     * تحديث لحظي للون الخلفية أثناء سحب البانر بالإصبع (Live Color Cross-fade)
     */
    fun setAmbientColorImmediateForHome(blendedColor: Int) {
        lastHomeHeroColor = blendedColor
        if (activeTag == "HOME") {
            ambientColorAnimator?.cancel()
            ambientBgDrawable.updateAccentColor(blendedColor)
        }
    }

    private fun animateAmbientThemeTo(targetColor: Int) {
        ambientColorAnimator?.cancel()
        val startColor = ambientBgDrawable.currentAccentColor
        if (startColor == targetColor) return
        val evaluator = ArgbEvaluator()
        ambientColorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 550L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener { va ->
                val blended = evaluator.evaluate(va.animatedFraction, startColor, targetColor) as Int
                ambientBgDrawable.updateAccentColor(blended)
            }
            start()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingDeepLink(intent)
    }

    private fun handleIncomingDeepLink(intent: Intent?) {
        if (intent?.getBooleanExtra(com.primeott.app.presentation.common.ReyzoNotificationCenter.EXTRA_OPEN_FRIENDS, false) == true) {
            intent.removeExtra(com.primeott.app.presentation.common.ReyzoNotificationCenter.EXTRA_OPEN_FRIENDS)
            binding.root.post {
                if (!isFinishing && !isDestroyed) {
                    com.primeott.app.presentation.friends.FriendsBottomSheet.show(this)
                }
            }
            return
        }
        val data = intent?.data ?: return
        val codeFromQuery = data.getQueryParameter("code")
        val codeFromPath = if (data.path?.startsWith("/join/") == true) {
            data.path?.substringAfter("/join/")?.trim()
        } else null
        val roomCode = (codeFromQuery ?: codeFromPath)?.uppercase() ?: return
        if (roomCode.isNotEmpty()) {
            startActivity(Intent(this, WatchRoomActivity::class.java).apply {
                putExtra("room_code", roomCode)
            })
        }
    }

    @OptIn(UnstableApi::class)
    private fun switchToTab(tag: String, animate: Boolean = true) {
        if (activeTag == tag && supportFragmentManager.findFragmentByTag(tag) != null) {
            ensureBottomNavState()
            return
        }

        val oldIndex = tabOrder.indexOf(activeTag)
        val newIndex = tabOrder.indexOf(tag)
        val movingForward = oldIndex == -1 || newIndex >= oldIndex
        val tabDistance = if (oldIndex == -1) 1 else abs(newIndex - oldIndex).coerceAtLeast(1)

        val tx = supportFragmentManager.beginTransaction()

        supportFragmentManager.fragments.forEach { frag ->
            if (frag.isVisible) tx.hide(frag)
        }

        var target = supportFragmentManager.findFragmentByTag(tag)
        if (target == null) {
            target = when (tag) {
                "HOME" -> HomeFragment()
                "LIBRARY" -> com.primeott.app.presentation.sections.LibraryFragment()
                "LIVE" -> LiveTvFragment()
                "ROOMS" -> WatchRoomsFragment()
                "PROFILE" -> ProfileFragment()
                else -> HomeFragment()
            }
            tx.add(R.id.fragmentContainer, target, tag)
        } else {
            tx.show(target)
        }

        tx.commitNowAllowingStateLoss()

        if (animate) {
            target.view?.let { pageView ->
                val density = resources.displayMetrics.density
                val gentleSlidePx = (14f * density) * if (movingForward) 1f else -1f
                pageView.animate().cancel()
                pageView.scaleX = 0.992f
                pageView.scaleY = 0.992f
                pageView.translationY = 0f
                pageView.alpha = 0f
                pageView.translationX = gentleSlidePx
                pageView.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(360L)
                    .setInterpolator(DecelerateInterpolator(1.6f))
                    .start()
            }
        }

        activeTag = tag

        val tabThemeColor = when (tag) {
            "HOME" -> lastHomeHeroColor
            "LIBRARY" -> lastMoviesHeroColor
            else -> Color.BLACK
        }
        animateAmbientThemeTo(tabThemeColor)

        updateBottomBarIcons(tag, animate, tabDistance)
        ensureBottomNavState()
    }

    private fun updateBottomBarIcons(tag: String, animate: Boolean, tabDistance: Int) {
        val activeColor = Color.parseColor("#FF1E27")
        val inactiveColor = Color.parseColor("#D0D7E2")
        val activeTint = ColorStateList.valueOf(activeColor)
        val inactiveTint = ColorStateList.valueOf(inactiveColor)

        data class NavTabItem(val tag: String, val container: View, val icon: android.widget.ImageView, val label: android.widget.TextView)

        val tabs = listOf(
            NavTabItem("HOME", binding.navTabHome, binding.ivNavHome, binding.tvNavHome),
            NavTabItem("LIBRARY", binding.navTabLibrary, binding.ivNavLibrary, binding.tvNavLibrary),
            NavTabItem("LIVE", binding.navTabLive, binding.ivNavLive, binding.tvNavLive),
            NavTabItem("ROOMS", binding.navTabMatches, binding.ivNavMatches, binding.tvNavMatches),
            NavTabItem("PROFILE", binding.navTabWatch, binding.ivNavProfile, binding.tvNavProfile)
        )

        var selectedTabView: View = binding.navTabHome

        tabs.forEach { item ->
            val isSelected = (item.tag == tag)
            item.icon.isSelected = isSelected
            ImageViewCompat.setImageTintList(item.icon, if (isSelected) activeTint else inactiveTint)
            item.label.setTextColor(if (isSelected) activeColor else inactiveColor)

            item.icon.animate().cancel()
            item.icon.rotation = 0f
            item.icon.translationY = 0f
            if (isSelected) {
                selectedTabView = item.container
                if (animate) {
                    item.icon.scaleX = 0.90f
                    item.icon.scaleY = 0.90f
                    item.icon.animate()
                        .scaleX(1.08f)
                        .scaleY(1.08f)
                        .setDuration(310L)
                        .setInterpolator(OvershootInterpolator(1.2f))
                        .start()
                } else {
                    item.icon.scaleX = 1.08f
                    item.icon.scaleY = 1.08f
                }
            } else {
                if (animate) {
                    item.icon.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(260L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                } else {
                    item.icon.scaleX = 1.0f
                    item.icon.scaleY = 1.0f
                }
            }
        }

        moveActiveCircleToTab(selectedTabView, animate, tabDistance)
    }

    private fun moveActiveCircleToTab(targetTab: View, animate: Boolean, tabDistance: Int) {
        val circle = binding.liveTvCircleBg
        val row = binding.navTabsRow

        val applyPosition = {
            val destX = (row.left + targetTab.left - circle.left) +
                    (targetTab.width - circle.width) / 2f
            circleSlideAnimator?.cancel()

            if (animate) {
                val startX = circle.translationX
                val maxStretchX = (1.10f + (tabDistance * 0.025f)).coerceAtMost(1.20f)
                val animDuration = (310L + tabDistance * 20L).coerceAtMost(380L)

                circleSlideAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = animDuration
                    interpolator = FastOutSlowInInterpolator()
                    addUpdateListener { va ->
                        val f = va.animatedFraction
                        circle.translationX = startX + (destX - startX) * f
                        circle.translationY = 0f
                        val wave = sin(f * Math.PI).toFloat()
                        circle.scaleX = 1f + (maxStretchX - 1f) * wave
                        circle.scaleY = 1f - (0.04f * wave)
                    }
                    start()
                }
            } else {
                circle.translationX = destX
                circle.translationY = 0f
                circle.scaleX = 1.0f
                circle.scaleY = 1.0f
            }
        }

        if (targetTab.width == 0 || circle.width == 0) {
            targetTab.post { applyPosition() }
        } else {
            applyPosition()
        }
    }
}

class FlixVisionStandardBgDrawable : Drawable() {

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val topAuroraPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val bottomVignettePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

    var currentAccentColor: Int = Color.parseColor("#1B2838")
        private set

    fun updateAccentColor(color: Int) {
        currentAccentColor = color
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat().coerceAtLeast(1f)
        val h = b.height().toFloat().coerceAtLeast(1f)

        val deepTop = ColorUtils.blendARGB(Color.parseColor("#0B0F17"), currentAccentColor, 0.22f)
        val deepMid = ColorUtils.blendARGB(Color.parseColor("#06080D"), currentAccentColor, 0.10f)
        basePaint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(
                deepTop,
                deepMid,
                Color.parseColor("#040508"),
                Color.parseColor("#000000")
            ),
            floatArrayOf(0f, 0.38f, 0.74f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, basePaint)

        val topRadius = max(w, h) * 0.65f
        val glowCore = ColorUtils.setAlphaComponent(currentAccentColor, 95)
        val glowMid = ColorUtils.setAlphaComponent(currentAccentColor, 38)
        topAuroraPaint.shader = RadialGradient(
            w * 0.50f,
            h * 0.18f,
            topRadius,
            intArrayOf(glowCore, glowMid, Color.TRANSPARENT),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, topAuroraPaint)

        bottomVignettePaint.shader = LinearGradient(
            0f, h * 0.75f, 0f, h,
            intArrayOf(Color.TRANSPARENT, Color.parseColor("#CC000000")),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, h * 0.75f, w, h, bottomVignettePaint)
    }

    override fun setAlpha(alpha: Int) {
        basePaint.alpha = alpha
        topAuroraPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        basePaint.colorFilter = colorFilter
        topAuroraPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

class BottomBarHarmonyGlassDrawable(private val density: Float) : Drawable() {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val topGlossPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }
    private val rectF = RectF()
    private val glossRectF = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat().coerceAtLeast(1f)
        val h = b.height().toFloat().coerceAtLeast(1f)
        val radius = h / 2f
        val inset = strokePaint.strokeWidth / 2f
        rectF.set(inset, inset, w - inset, h - inset)

        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Color.parseColor("#F2151922"),
                Color.parseColor("#F60E1118"),
                Color.parseColor("#FA090B10")
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rectF, radius, radius, bgPaint)

        glossRectF.set(inset + 2f * density, inset + 1f * density, w - inset - 2f * density, h * 0.45f)
        topGlossPaint.shader = LinearGradient(
            0f, 0f, 0f, h * 0.45f,
            intArrayOf(Color.parseColor("#18FFFFFF"), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(glossRectF, radius, radius, topGlossPaint)

        strokePaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                Color.parseColor("#38FFFFFF"),
                Color.parseColor("#1AFFFFFF")
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rectF, radius, radius, strokePaint)
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = alpha
        strokePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class ActiveNavPillGlowDrawable(private val density: Float) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.15f * density
    }
    private val rectF = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat().coerceAtLeast(1f)
        val h = b.height().toFloat().coerceAtLeast(1f)
        val radius = h / 2f
        val inset = strokePaint.strokeWidth / 2f
        rectF.set(inset, inset, w - inset, h - inset)

        fillPaint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(
                Color.parseColor("#42E50914"),
                Color.parseColor("#2499060E"),
                Color.parseColor("#CC10131B")
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rectF, radius, radius, fillPaint)

        strokePaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(Color.parseColor("#B3FF2A36"), Color.parseColor("#38FF1E27")),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rectF, radius, radius, strokePaint)
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}