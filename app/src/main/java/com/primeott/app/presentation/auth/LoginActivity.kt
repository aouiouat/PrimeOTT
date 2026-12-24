package com.primeott.app.presentation.auth

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.primeott.app.R
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

class LoginActivity : AppCompatActivity() {

    private var isPasswordVisible = false
    private lateinit var tvAuthMessageBanner: TextView
    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerUrl = com.primeott.app.core.AppConfig.REYZO_API_URL

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .writeTimeout(7, TimeUnit.SECONDS)
        .build()

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.primeott.app.presentation.common.LocaleHelper.applyLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("session_active", false) && !intent.getBooleanExtra("force_login", false)) {
            val currentUser = prefs.getString("current_user", "") ?: ""
            if (currentUser.isNotEmpty()) {
                navigateToMainHome(currentUser, prefs.getBoolean("is_guest", false))
                return
            }
        }

        setContentView(R.layout.activity_login_royal)
        findViewById<android.view.ViewGroup>(android.R.id.content)?.getChildAt(0)?.let { root ->
            val inner = (root as? android.view.ViewGroup)?.getChildAt(0) ?: root
            com.primeott.app.presentation.common.DeviceDisplayUtils.applyCenteredMaxWidthPadding(inner, maxContentWidthDp = 500, baseHorizontalDp = 20)
        }

        tvAuthMessageBanner = findViewById(R.id.tvAuthMessageBanner)
        val etUsername = findViewById<EditText>(R.id.etLoginUsername)
        val etPassword = findViewById<EditText>(R.id.etLoginPassword)
        val btnTogglePass = findViewById<TextView>(R.id.btnToggleLoginPassword)
        val cbRememberMe = findViewById<CheckBox>(R.id.cbRememberMe)
        val tvForgotPassword = findViewById<TextView>(R.id.tvForgotPassword)

        val btnLoginSubmit = findViewById<Button>(R.id.btnLoginSubmit)
        val btnGoogleSignIn = findViewById<Button>(R.id.btnGoogleSignIn)
        val btnContinueAsGuest = findViewById<Button>(R.id.btnContinueAsGuest)
        val btnOpenCreateAccount = findViewById<TextView>(R.id.btnOpenCreateAccount)

        listOf(btnLoginSubmit, btnGoogleSignIn, btnContinueAsGuest, btnOpenCreateAccount, tvForgotPassword).forEach { v ->
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(v, scaleOnFocus = 1.03f, cornerRadiusDp = 14f)
        }

        val tvContactSupport = findViewById<TextView>(R.id.tvContactSupport)
        val tvPrivacyPolicy = findViewById<TextView>(R.id.tvPrivacyPolicy)

        com.primeott.app.presentation.common.LocaleHelper.applyLayoutDirection(this)
        val curLang = com.primeott.app.data.remote.SessionManager.getLanguage(this)
        val langBtns = listOf(
            "ar" to findViewById<TextView>(R.id.btnLangAr),
            "fr" to findViewById<TextView>(R.id.btnLangFr),
            "en" to findViewById<TextView>(R.id.btnLangEn)
        )
        langBtns.forEach { (code, tv) ->
            val isSelected = curLang.equals(code, ignoreCase = true)
            tv?.setBackgroundResource(if (isSelected) R.drawable.wt_bg_lang_pill_active else 0)
            tv?.setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#94A3B8"))
            tv?.setOnClickListener {
                if (!curLang.equals(code, ignoreCase = true)) {
                    com.primeott.app.presentation.common.LocaleHelper.setAppLanguage(
                        this@LoginActivity,
                        code,
                        restartToMain = false,
                        hostActivity = this@LoginActivity
                    )
                }
            }
        }

        findViewById<View>(R.id.authMainCard)?.let { card ->
            card.alpha = 0f
            card.translationY = 42f
            card.animate().alpha(1f).translationY(0f).setDuration(380L).start()
        }

        if (prefs.getBoolean("remember_me", true)) {
            etUsername.setText(prefs.getString("saved_username", ""))
            etPassword.setText(prefs.getString("saved_password", ""))
            cbRememberMe.isChecked = true
        }

        btnTogglePass.setOnClickListener {
            isPasswordVisible = !isPasswordVisible
            if (isPasswordVisible) {
                etPassword.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                btnTogglePass.text = getString(R.string.common_hide)
            } else {
                etPassword.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                btnTogglePass.text = getString(R.string.common_show)
            }
            etPassword.setSelection(etPassword.text.length)
        }

        // مزامنة إعدادات التطبيق عن بُعد لتطبيق Feature Flags (الزائر / Google / التسجيل)
        lifecycleScope.launch {
            com.primeott.app.data.repository.OttRepository.syncWithCloudflare(
                com.primeott.app.data.remote.SessionManager.getLanguage(this@LoginActivity)
            )
            if (!isFinishing && !isDestroyed) {
                btnContinueAsGuest.visibility =
                    if (com.primeott.app.data.remote.SessionManager.GUEST_MODE_ENABLED) View.VISIBLE else View.GONE
                btnGoogleSignIn.visibility =
                    if (com.primeott.app.data.remote.SessionManager.GOOGLE_SIGNIN_ENABLED) View.VISIBLE else View.GONE
                btnOpenCreateAccount.visibility =
                    if (com.primeott.app.data.remote.SessionManager.REGISTRATION_ENABLED) View.VISIBLE else View.GONE
            }
        }

        // تسجيل الدخول بواسطة (اسم المستخدم + كلمة المرور) أو (الإيميل + كلمة المرور)
        btnLoginSubmit.setOnClickListener {
            if (!isInternetAvailable()) {
                showSystemMessage(getString(R.string.common_no_internet), isError = true)
                return@setOnClickListener
            }

            val loginInput = etUsername.text.toString().trim()
            val passwordInput = etPassword.text.toString()

            if (loginInput.isEmpty()) {
                showSystemMessage(getString(R.string.auth_err_enter_user), isError = true)
                return@setOnClickListener
            }

            if (passwordInput.isEmpty()) {
                showSystemMessage(getString(R.string.auth_err_enter_pass), isError = true)
                return@setOnClickListener
            }

            btnLoginSubmit.isEnabled = false
            btnLoginSubmit.text = getString(R.string.auth_checking)

            Thread {
                val usersArr = JSONArray(prefs.getString("registered_users", "[]"))
                var matchedAccount: JSONObject? = null
                var accountFound = false
                var googleOnlyNoPass = false

                for (i in 0 until usersArr.length()) {
                    val u = usersArr.getJSONObject(i)
                    val regUser = u.optString("username", "")
                    val regEmail = u.optString("email", "")
                    if (regUser.equals(loginInput, ignoreCase = true) ||
                        (regEmail.isNotEmpty() && regEmail.equals(loginInput, ignoreCase = true))) {
                        accountFound = true
                        val hasPass = u.optBoolean("hasPassword", true)
                        val savedPass = u.optString("password", "")
                        if (!hasPass || savedPass == "GOOGLE_OAUTH_ONLY") {
                            googleOnlyNoPass = true
                        } else if (savedPass == passwordInput) {
                            matchedAccount = u
                        }
                        break
                    }
                }

                var cloudVerified = false
                var cloudUserObj: JSONObject? = null
                var bannedErrorMsg: String? = null

                if (!googleOnlyNoPass) {
                    try {
                        val payload = JSONObject().apply {
                            put("username", loginInput)
                            put("password", passwordInput)
                        }
                        val req = Request.Builder()
                            .url("$workerUrl/auth/login")
                            .post(payload.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                            .build()

                        httpClient.newCall(req).execute().use { resp ->
                            val bodyStr = resp.body?.string() ?: ""
                            val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                            if (resp.code == 403 && json != null && (json.optBoolean("banned", false) || json.optString("errorType") == "BANNED")) {
                                val reason = json.optString("banReason", "")
                                bannedErrorMsg = if (reason.isNotBlank()) getString(R.string.gate_banned_reason_msg, reason) else getString(R.string.gate_banned_default_msg)
                            } else if (resp.isSuccessful && json != null && json.optBoolean("success", false)) {
                                cloudVerified = true
                                cloudUserObj = json.optJSONObject("user")
                                val jwt = json.optString("token", "")
                                val role = cloudUserObj?.optString("role", "USER") ?: "USER"
                                com.primeott.app.data.remote.SessionManager.CURRENT_USER_ROLE = role
                                com.primeott.app.data.remote.SessionManager.ACCOUNT_BANNED = false
                                com.primeott.app.data.remote.SessionManager.ACCOUNT_BAN_REASON = ""
                                prefs.edit().apply {
                                    if (jwt.isNotEmpty()) putString("auth_jwt_token", jwt)
                                    putString("current_role", role)
                                    apply()
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }

                mainHandler.post {
                    btnLoginSubmit.isEnabled = true
                    btnLoginSubmit.text = getString(R.string.auth_login_cta)

                    if (bannedErrorMsg != null) {
                        showSystemMessage(bannedErrorMsg!!, isError = true)
                        return@post
                    }

                    if (googleOnlyNoPass) {
                        showSystemMessage(getString(R.string.auth_err_google_no_pass), isError = true)
                        return@post
                    }

                    if (matchedAccount == null && !cloudVerified) {
                        if (accountFound) {
                            showSystemMessage(getString(R.string.auth_err_wrong_pass), isError = true)
                        } else {
                            showSystemMessage(getString(R.string.auth_err_not_found), isError = true)
                        }
                        return@post
                    }

                    val finalUsername = cloudUserObj?.optString("username")?.takeIf { it.isNotBlank() }
                        ?: matchedAccount?.optString("username")
                        ?: loginInput.substringBefore("@")
                    val finalEmail = (cloudUserObj?.optString("email")?.takeIf { it.isNotBlank() }
                        ?: matchedAccount?.optString("email")
                        ?: if (loginInput.contains("@")) loginInput else "$finalUsername@royaltv.local").lowercase(Locale.US)

                    // إذا جاء من السحابة ولم يكن مخزناً محلياً، نحفظه في قائمة الحسابات المعزولة
                    if (matchedAccount == null) {
                        val newAcc = JSONObject().apply {
                            put("email", finalEmail)
                            put("username", finalUsername)
                            put("fullName", cloudUserObj?.optString("fullName", finalUsername) ?: finalUsername)
                            put("password", passwordInput)
                            put("hasPassword", true)
                            put("avatar", cloudUserObj?.optString("avatar", "👑") ?: "👑")
                            put("photoUri", cloudUserObj?.optString("photoUri", "") ?: "")
                        }
                        usersArr.put(newAcc)
                        prefs.edit().putString("registered_users", usersArr.toString()).apply()
                    }

                    if (cbRememberMe.isChecked) {
                        prefs.edit()
                            .putBoolean("remember_me", true)
                            .putString("saved_username", loginInput)
                            .putString("saved_password", passwordInput)
                            .apply()
                    } else {
                        prefs.edit()
                            .putBoolean("remember_me", false)
                            .remove("saved_username")
                            .remove("saved_password")
                            .apply()
                    }

                    activateAccountSession(finalEmail)
                    navigateToMainHome(finalUsername, isGuest = false)
                }
            }.start()
        }

        // زر المتابعة باستخدام Google عبر Android Credential Manager الحديث
        btnGoogleSignIn.setOnClickListener {
            if (!com.primeott.app.data.remote.SessionManager.GOOGLE_SIGNIN_ENABLED) {
                showSystemMessage(getString(R.string.flag_google_disabled), isError = true)
                return@setOnClickListener
            }
            launchGoogleCredentialManagerSignIn()
        }

        btnContinueAsGuest.setOnClickListener {
            if (!com.primeott.app.data.remote.SessionManager.GUEST_MODE_ENABLED) {
                showSystemMessage(getString(R.string.flag_guest_disabled), isError = true)
                return@setOnClickListener
            }
            com.primeott.app.data.remote.SessionManager.CURRENT_USER_ROLE = "USER"
            com.primeott.app.data.remote.SessionManager.ACCOUNT_BANNED = false
            prefs.edit()
                .putBoolean("is_guest", true)
                .putString("current_account_email", "guest@royaltv.local")
                .putString("current_user", "زائر")
                .putString("current_email", "")
                .putString("current_role", "USER")
                .putBoolean("session_active", true)
                .apply()
            navigateToMainHome("زائر", isGuest = true)
        }

        handleGoogleIntentExtras(intent)

        btnOpenCreateAccount.setOnClickListener {
            if (!com.primeott.app.data.remote.SessionManager.REGISTRATION_ENABLED) {
                showSystemMessage(getString(R.string.flag_registration_disabled), isError = true)
                return@setOnClickListener
            }
            startActivity(Intent(this, RegisterActivity::class.java))
        }

        tvForgotPassword.setOnClickListener {
            showForgotPasswordBottomSheet()
        }

        tvContactSupport.setOnClickListener {
            showInfoBottomSheet(
                getString(R.string.auth_support),
                getString(R.string.auth_support_info)
            )
        }

        tvPrivacyPolicy.setOnClickListener {
            showInfoBottomSheet(
                getString(R.string.auth_privacy),
                getString(R.string.auth_privacy_info)
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleGoogleIntentExtras(intent)
    }

    private fun handleGoogleIntentExtras(incoming: Intent?) {
        if (incoming == null) return
        val preVerifiedEmail = incoming.getStringExtra("google_email") ?: ""
        val preVerifiedToken = incoming.getStringExtra("google_id_token") ?: ""
        if (preVerifiedEmail.isNotEmpty() && preVerifiedToken.isNotEmpty()) {
            val preName = incoming.getStringExtra("google_display_name") ?: ""
            val prePhoto = incoming.getStringExtra("google_photo_url") ?: ""
            incoming.removeExtra("google_email")
            incoming.removeExtra("google_id_token")
            incoming.removeExtra("google_display_name")
            incoming.removeExtra("google_photo_url")
            mainHandler.post {
                completeAuthorizedGoogleLogin(
                    email = preVerifiedEmail,
                    idToken = preVerifiedToken,
                    googleDisplayName = preName,
                    googlePhotoUrl = prePhoto
                )
            }
            return
        }
        if (incoming.getBooleanExtra("trigger_google_signin", false)) {
            incoming.removeExtra("trigger_google_signin")
            mainHandler.post { launchGoogleCredentialManagerSignIn() }
        }
    }

    private fun launchGoogleCredentialManagerSignIn() {
        if (!isInternetAvailable()) {
            showSystemMessage(getString(R.string.common_no_internet), isError = true)
            return
        }
        lifecycleScope.launch {
            when (val res = GoogleCredentialAuthHelper.signInWithGoogle(this@LoginActivity)) {
                is GoogleAuthResult.Success -> {
                    completeAuthorizedGoogleLogin(
                        email = res.email,
                        idToken = res.idToken,
                        googleDisplayName = res.displayName,
                        googlePhotoUrl = res.profilePictureUrl
                    )
                }
                GoogleAuthResult.Cancelled -> {
                    showSystemMessage(getString(R.string.auth_google_cancelled), isError = false)
                }
                GoogleAuthResult.NoAccount -> {
                    showSystemMessage(getString(R.string.auth_google_no_account), isError = true)
                }
                GoogleAuthResult.MissingClientId -> {
                    showSystemMessage(getString(R.string.auth_google_missing_client_id), isError = true)
                }
                is GoogleAuthResult.Error -> {
                    showSystemMessage(getString(R.string.auth_google_error, res.message), isError = true)
                }
            }
        }
    }

    private fun showInfoBottomSheet(title: String, message: String) {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(this@LoginActivity)
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(22), dp(14), dp(22), dp(24))
        }
        root.addView(View(this).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16)
            }
        })
        root.addView(TextView(this).apply {
            text = title; setTextColor(Color.WHITE); textSize = 18f; setTypeface(typeface, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = message; setTextColor(Color.parseColor("#CBD5E1")); textSize = 13.5f
            setPadding(0, dp(10), 0, dp(18))
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.common_close); setTextColor(Color.WHITE); textSize = 14f
            setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46))
            setOnClickListener { sheet.dismiss() }
        })
        sheet.setContentView(root)
        sheet.setOnShowListener {
            val bs = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            bs?.setBackgroundColor(Color.TRANSPARENT)
            bs?.let {
                it.layoutParams = it.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
                com.google.android.material.bottomsheet.BottomSheetBehavior.from(it).apply {
                    skipCollapsed = true
                    state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
                }
            }
        }
        sheet.show()
    }

    private fun showForgotPasswordBottomSheet() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val screenW = resources.displayMetrics.widthPixels
        val dir = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(this)
        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = dir
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(22), dp(14), dp(22), dp(26))
            minimumWidth = screenW
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Drag handle
        root.addView(View(this).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        })

        // Key Icon Badge
        val iconWrap = FrameLayout(this).apply {
            setBackgroundResource(R.drawable.wt_bg_live_pill)
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(12)
            }
        }
        iconWrap.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_wt_key)
            setColorFilter(Color.parseColor("#FF4D57"))
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
        })
        root.addView(iconWrap)

        root.addView(TextView(this).apply {
            text = getString(R.string.auth_forgot_title)
            setTextColor(Color.WHITE)
            textSize = 19f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })

        val tvSubtitle = TextView(this).apply {
            text = getString(R.string.auth_forgot_sub)
            setTextColor(Color.parseColor("#9AA5B8"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(6), dp(6), dp(16))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        root.addView(tvSubtitle)

        val tvSheetStatus = TextView(this).apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
        root.addView(tvSheetStatus)

        fun showSheetError(msg: String) {
            tvSheetStatus.visibility = View.VISIBLE
            tvSheetStatus.text = msg
            tvSheetStatus.setTextColor(Color.parseColor("#FCA5A5"))
            tvSheetStatus.setBackgroundResource(R.drawable.wt_bg_feature_crimson)
        }

        fun showSheetInfo(msg: String) {
            tvSheetStatus.visibility = View.VISIBLE
            tvSheetStatus.text = msg
            tvSheetStatus.setTextColor(Color.parseColor("#86EFAC"))
            tvSheetStatus.setBackgroundResource(R.drawable.wt_bg_btn_glass)
        }

        fun makeStyledInput(hintText: String, inputTypeVal: Int): EditText = EditText(this).apply {
            hint = hintText
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#6E7B91"))
            textSize = 14f
            isSingleLine = true
            inputType = inputTypeVal
            setBackgroundResource(R.drawable.wt_bg_pill_input)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply {
                bottomMargin = dp(10)
            }
        }

        // STEP 1 CONTAINER: Identifier -> Request Email OTP
        val step1Container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val etIdentifier = makeStyledInput(
            getString(R.string.auth_forgot_identifier_hint),
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        )
        val btnSendCode = TextView(this).apply {
            text = getString(R.string.auth_forgot_send_code)
            setTextColor(Color.WHITE)
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply {
                topMargin = dp(4)
                bottomMargin = dp(10)
            }
        }
        step1Container.addView(etIdentifier)
        step1Container.addView(btnSendCode)
        root.addView(step1Container)

        // STEP 2 CONTAINER: 6-digit OTP + New Password + Confirm Password
        val step2Container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val etOtpCode = makeStyledInput(
            getString(R.string.auth_forgot_code_hint),
            android.text.InputType.TYPE_CLASS_NUMBER
        ).apply {
            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
            gravity = Gravity.CENTER
            letterSpacing = 0.25f
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
        }
        val etNewPass = makeStyledInput(
            getString(R.string.auth_forgot_new_pass_hint),
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        val etConfirmPass = makeStyledInput(
            getString(R.string.auth_forgot_confirm_pass_hint),
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        val btnResetPass = TextView(this).apply {
            text = getString(R.string.auth_forgot_reset_cta)
            setTextColor(Color.WHITE)
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_crimson)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply {
                topMargin = dp(4)
                bottomMargin = dp(8)
            }
        }
        val btnResendCode = TextView(this).apply {
            text = getString(R.string.auth_forgot_resend)
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        step2Container.addView(etOtpCode)
        step2Container.addView(etNewPass)
        step2Container.addView(etConfirmPass)
        step2Container.addView(btnResetPass)
        step2Container.addView(btnResendCode)
        root.addView(step2Container)

        val btnClose = TextView(this).apply {
            text = getString(R.string.common_cancel)
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_glass_card)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(4)
            }
            setOnClickListener { sheet.dismiss() }
        }
        root.addView(btnClose)

        var activeIdentifier = ""
        var activeResetEndpointBase = com.primeott.app.core.AppConfig.SOCIAL_API_URL.trimEnd('/')

        fun postWithFallback(path: String, payload: JSONObject, onDone: (Int, JSONObject) -> Unit) {
            Thread {
                val bases = listOf(
                    workerUrl.trimEnd('/'),
                    com.primeott.app.core.AppConfig.SOCIAL_API_URL.trimEnd('/')
                ).distinct()
                var lastCode = 0
                var lastJson = JSONObject()
                for (base in bases) {
                    try {
                        val req = Request.Builder()
                            .url("$base$path")
                            .post(payload.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                            .build()
                        httpClient.newCall(req).execute().use { resp ->
                            val raw = resp.body?.string() ?: "{}"
                            val parsed = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
                            if (resp.code != 404 || parsed.has("errorType")) {
                                activeResetEndpointBase = base
                                mainHandler.post { onDone(resp.code, parsed) }
                                return@Thread
                            }
                            lastCode = resp.code
                            lastJson = parsed
                        }
                    } catch (_: Exception) {}
                }
                mainHandler.post { onDone(lastCode, lastJson) }
            }.start()
        }

        fun requestOtp(targetInput: String) {
            if (targetInput.isEmpty()) {
                showSheetError(getString(R.string.auth_forgot_identifier_hint))
                return
            }
            if (!isInternetAvailable()) {
                showSheetError(getString(R.string.common_no_internet))
                return
            }
            activeIdentifier = targetInput
            btnSendCode.isEnabled = false
            btnResendCode.isEnabled = false
            btnSendCode.text = getString(R.string.auth_forgot_sending)
            tvSheetStatus.visibility = View.GONE

            val payload = JSONObject().apply {
                put("identifier", targetInput)
                put("lang", com.primeott.app.data.remote.SessionManager.getLanguage(this@LoginActivity))
            }
            postWithFallback("/auth/forgot-password", payload) { code, json ->
                btnSendCode.isEnabled = true
                btnResendCode.isEnabled = true
                btnSendCode.text = getString(R.string.auth_forgot_send_code)
                if (code == 200 && json.optBoolean("success", false)) {
                    val maskedEmail = json.optString("maskedEmail", targetInput)
                    tvSubtitle.text = getString(R.string.auth_forgot_code_sent, maskedEmail)
                    showSheetInfo(getString(R.string.auth_forgot_code_sent, maskedEmail))
                    step1Container.visibility = View.GONE
                    step2Container.visibility = View.VISIBLE
                    etOtpCode.requestFocus()
                } else {
                    val errType = json.optString("errorType", "")
                    val errMsg = when (errType) {
                        "GOOGLE_NO_PASS" -> getString(R.string.auth_forgot_google_only)
                        "EMAIL_NOT_CONFIGURED" -> getString(R.string.auth_forgot_service_unavailable)
                        else -> json.optString("message").ifBlank { getString(R.string.auth_forgot_service_unavailable) }
                    }
                    showSheetError(errMsg)
                }
            }
        }

        btnSendCode.setOnClickListener { requestOtp(etIdentifier.text.toString().trim()) }
        btnResendCode.setOnClickListener { requestOtp(activeIdentifier) }

        btnResetPass.setOnClickListener {
            val otp = etOtpCode.text.toString().trim()
            val newPass = etNewPass.text.toString()
            val confirmPass = etConfirmPass.text.toString()

            if (otp.length != 6) {
                showSheetError(getString(R.string.auth_forgot_code_invalid))
                return@setOnClickListener
            }
            if (newPass.length < 6) {
                showSheetError(getString(R.string.auth_forgot_pass_short))
                return@setOnClickListener
            }
            if (newPass != confirmPass) {
                showSheetError(getString(R.string.auth_forgot_pass_mismatch))
                return@setOnClickListener
            }

            btnResetPass.isEnabled = false
            tvSheetStatus.visibility = View.GONE
            val payload = JSONObject().apply {
                put("identifier", activeIdentifier)
                put("code", otp)
                put("newPassword", newPass)
            }
            Thread {
                try {
                    val req = Request.Builder()
                        .url("$activeResetEndpointBase/auth/reset-password")
                        .post(payload.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        val raw = resp.body?.string() ?: "{}"
                        val json = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
                        mainHandler.post {
                            btnResetPass.isEnabled = true
                            if (resp.isSuccessful && json.optBoolean("success", false)) {
                                // Sync local account cache if user already exists locally
                                val prefs = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
                                val usersArr = JSONArray(prefs.getString("registered_users", "[]"))
                                val updatedEmail = json.optString("email", "").lowercase(Locale.US)
                                for (i in 0 until usersArr.length()) {
                                    val u = usersArr.getJSONObject(i)
                                    val matchEmail = updatedEmail.isNotEmpty() && u.optString("email").equals(updatedEmail, ignoreCase = true)
                                    val matchId = u.optString("username").equals(activeIdentifier, ignoreCase = true) ||
                                        u.optString("email").equals(activeIdentifier, ignoreCase = true)
                                    if (matchEmail || matchId) {
                                        u.put("password", newPass)
                                        u.put("hasPassword", true)
                                        prefs.edit().putString("registered_users", usersArr.toString()).apply()
                                        break
                                    }
                                }
                                sheet.dismiss()
                                showSystemMessage(getString(R.string.auth_forgot_success), isError = false)
                            } else {
                                showSheetError(json.optString("message").ifBlank { getString(R.string.auth_forgot_code_invalid) })
                            }
                        }
                    }
                } catch (_: Exception) {
                    mainHandler.post {
                        btnResetPass.isEnabled = true
                        showSheetError(getString(R.string.common_no_internet))
                    }
                }
            }.start()
        }

        sheet.setContentView(root)
        sheet.behavior.apply {
            skipCollapsed = true
            state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        }
        sheet.setOnShowListener {
            val bs = sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            if (bs != null) {
                bs.setBackgroundColor(Color.TRANSPARENT)
                bs.layoutParams = bs.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
                bs.requestLayout()
                com.google.android.material.bottomsheet.BottomSheetBehavior.from(bs).apply {
                    skipCollapsed = true
                    state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
                }
            }
        }
        sheet.show()
    }

    private fun showGoogleLoadingOverlay(email: String) {
        findViewById<View>(R.id.layoutGoogleLoadingOverlay)?.let { overlay ->
            findViewById<TextView>(R.id.tvGoogleLoadingEmail)?.apply {
                text = email
                visibility = View.VISIBLE
            }
            overlay.alpha = 0f
            overlay.visibility = View.VISIBLE
            overlay.animate().alpha(1f).setDuration(220L).start()
        }
    }

    private fun completeAuthorizedGoogleLogin(
        email: String,
        idToken: String,
        googleDisplayName: String = "",
        googlePhotoUrl: String = ""
    ) {
        val cleanEmail = email.trim().lowercase(Locale.US)
        val prefs = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val startedAt = System.currentTimeMillis()
        showGoogleLoadingOverlay(cleanEmail)

        Thread {
            var cloudUserObj: JSONObject? = null
            var bannedErrorMsg: String? = null
            try {
                val payload = JSONObject().apply {
                    put("email", cleanEmail)
                    put("idToken", idToken)
                    put("oauthToken", idToken)
                    if (googleDisplayName.isNotBlank()) put("fullName", googleDisplayName)
                    if (googlePhotoUrl.isNotBlank()) put("photoUri", googlePhotoUrl)
                }
                val req = Request.Builder()
                    .url("$workerUrl/auth/google")
                    .post(payload.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string() ?: ""
                    val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                    if (resp.code == 403 && json != null && (json.optBoolean("banned", false) || json.optString("errorType") == "BANNED")) {
                        val reason = json.optString("banReason", "")
                        bannedErrorMsg = if (reason.isNotBlank()) getString(R.string.gate_banned_reason_msg, reason) else getString(R.string.gate_banned_default_msg)
                    } else if (resp.isSuccessful && json != null && json.optBoolean("success", false)) {
                        cloudUserObj = json.optJSONObject("user")
                        val jwt = json.optString("token", "")
                        val role = cloudUserObj?.optString("role", "USER") ?: "USER"
                        com.primeott.app.data.remote.SessionManager.CURRENT_USER_ROLE = role
                        com.primeott.app.data.remote.SessionManager.ACCOUNT_BANNED = false
                        com.primeott.app.data.remote.SessionManager.ACCOUNT_BAN_REASON = ""
                        prefs.edit().apply {
                            if (jwt.isNotEmpty()) putString("auth_jwt_token", jwt)
                            putString("current_role", role)
                            apply()
                        }
                    }
                }
            } catch (_: Exception) {}

            val elapsed = System.currentTimeMillis() - startedAt
            val remainDelay = (650L - elapsed).coerceAtLeast(0L)

            mainHandler.postDelayed({
                if (bannedErrorMsg != null) {
                    findViewById<View>(R.id.layoutGoogleLoadingOverlay)?.visibility = View.GONE
                    showSystemMessage(bannedErrorMsg!!, isError = true)
                    return@postDelayed
                }
                val usersArr = JSONArray(prefs.getString("registered_users", "[]"))
                var existingAccount: JSONObject? = null
                for (i in 0 until usersArr.length()) {
                    val u = usersArr.getJSONObject(i)
                    if (u.optString("email").equals(cleanEmail, ignoreCase = true)) {
                        existingAccount = u
                        break
                    }
                }

                if (cloudUserObj != null) {
                    if (existingAccount != null) {
                        for (k in listOf("username", "fullName", "password", "hasPassword", "avatar", "photoUri", "prefQualityIdx", "notifEnabled", "voiceClear", "autoAudio", "appLang")) {
                            if (cloudUserObj!!.has(k)) existingAccount.put(k, cloudUserObj!!.get(k))
                        }
                    } else {
                        usersArr.put(cloudUserObj)
                        existingAccount = cloudUserObj
                    }
                    prefs.edit().putString("registered_users", usersArr.toString()).apply()
                } else if (existingAccount == null) {
                    var uniqueUsername = cleanEmail.substringBefore("@")
                    var counter = 1
                    while (isUsernameTakenByAnotherEmail(usersArr, uniqueUsername, cleanEmail)) {
                        uniqueUsername = "${cleanEmail.substringBefore("@")}_$counter"
                        counter++
                    }
                    val newGoogleAccount = JSONObject().apply {
                        put("email", cleanEmail)
                        put("username", uniqueUsername)
                        put("fullName", googleDisplayName.ifBlank { uniqueUsername })
                        put("password", "GOOGLE_OAUTH_ONLY")
                        put("hasPassword", false)
                        put("oauthToken", idToken)
                        put("avatar", "👑")
                        put("photoUri", googlePhotoUrl)
                        put("prefQualityIdx", 0)
                        put("notifEnabled", true)
                        put("voiceClear", true)
                        put("autoAudio", true)
                        put("appLang", "ar")
                    }
                    usersArr.put(newGoogleAccount)
                    prefs.edit().putString("registered_users", usersArr.toString()).apply()
                    existingAccount = newGoogleAccount
                }

                val finalUsername = existingAccount?.optString("username") ?: cleanEmail.substringBefore("@")
                activateAccountSession(cleanEmail)
                navigateToMainHome(finalUsername, isGuest = false)
            }, remainDelay)
        }.start()
    }

    private fun isUsernameTakenByAnotherEmail(usersArr: JSONArray, username: String, myEmail: String): Boolean {
        for (i in 0 until usersArr.length()) {
            val u = usersArr.getJSONObject(i)
            val em = u.optString("email", "")
            val un = u.optString("username", "")
            if (!em.equals(myEmail, ignoreCase = true) && un.equals(username, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    // تحميل بيانات الحساب الخاص بهذا الإيميل فقط دون المساس بالحسابات الأخرى
    private fun activateAccountSession(email: String) {
        val cleanEmail = email.trim().lowercase(Locale.US)
        val prefs = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val usersArr = JSONArray(prefs.getString("registered_users", "[]"))

        var targetAccount: JSONObject? = null
        for (i in 0 until usersArr.length()) {
            val u = usersArr.getJSONObject(i)
            if (u.optString("email").equals(cleanEmail, ignoreCase = true)) {
                targetAccount = u
                break
            }
        }

        val username = targetAccount?.optString("username")?.takeIf { it.isNotEmpty() } ?: cleanEmail.substringBefore("@")
        val displayName = targetAccount?.optString("fullName")?.takeIf { it.isNotEmpty() } ?: username
        val avatar = targetAccount?.optString("avatar", "👑") ?: "👑"
        val photoUri = targetAccount?.optString("photoUri", "") ?: ""
        val hasPass = targetAccount?.optBoolean("hasPassword", true) ?: true

        prefs.edit().apply {
            putString("current_account_email", cleanEmail)
            putString("current_email", cleanEmail)
            putString("current_user", username)
            putString("current_display_name", displayName)
            putString("current_avatar", avatar)
            putString("current_photo_uri", photoUri)
            putBoolean("current_has_password", hasPass)
            putBoolean("is_guest", false)
            putBoolean("session_active", true)
            apply()
        }

        com.primeott.app.data.remote.SessionManager.setUserName(this, displayName)
        getSharedPreferences("prime_ott_prefs", Context.MODE_PRIVATE).edit()
            .putString("username", username)
            .apply()
        getSharedPreferences("watch_together_prefs", Context.MODE_PRIVATE).edit()
            .putString("display_name", displayName)
            .apply()
    }

    private fun showSystemMessage(msg: String, isError: Boolean) {
        tvAuthMessageBanner.visibility = View.VISIBLE
        tvAuthMessageBanner.text = msg
        tvAuthMessageBanner.setTextColor(if (isError) Color.parseColor("#FF8A80") else Color.parseColor("#00E676"))
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun isInternetAvailable(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun navigateToMainHome(username: String, isGuest: Boolean) {
        try {
            val mainCls = Class.forName("com.primeott.app.MainActivity")
            val intent = Intent(this, mainCls).apply {
                putExtra("logged_username", username)
                putExtra("is_guest", isGuest)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            startActivity(intent)
            finish()
        } catch (_: Exception) {}
    }
}