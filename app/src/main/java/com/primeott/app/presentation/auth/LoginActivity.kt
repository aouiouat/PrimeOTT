package com.primeott.app.presentation.auth

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Patterns
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.primeott.app.R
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
    private val workerUrl = com.primeott.app.core.AppConfig.API_BASE_URL

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .writeTimeout(7, TimeUnit.SECONDS)
        .build()

    // 1. اختيار حساب Google من النظام (نافذة Google الأصلية كما في Rave)
    private val googleAccountChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val selectedEmail = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            if (!selectedEmail.isNullOrEmpty()) {
                requestGoogleOAuthConsent(selectedEmail)
                return@registerForActivityResult
            }
        }
    }

    // 2. استقبال نتيجة شاشة تفويض أندرويد الرسمية إن طُلبت من Google Play Services
    private val googleAuthConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val pendingEmail = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
            .getString("pending_google_email", "") ?: ""
        if (result.resultCode == Activity.RESULT_OK && pendingEmail.isNotEmpty()) {
            completeAuthorizedGoogleLogin(pendingEmail, "OAUTH_TOKEN_GRANTED")
        } else if (pendingEmail.isNotEmpty()) {
            showSystemMessage("⚠️ تم إلغاء تفويض الدخول عبر Google", isError = true)
        }
    }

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

        // تسجيل الدخول بواسطة (اسم المستخدم + كلمة المرور) أو (الإيميل + كلمة المرور)
        btnLoginSubmit.setOnClickListener {
            if (!isInternetAvailable()) {
                showSystemMessage("لا يوجد اتصال بالإنترنت", isError = true)
                return@setOnClickListener
            }

            val loginInput = etUsername.text.toString().trim()
            val passwordInput = etPassword.text.toString()

            if (loginInput.isEmpty()) {
                showSystemMessage("يرجى إدخال اسم المستخدم أو البريد الإلكتروني", isError = true)
                return@setOnClickListener
            }

            if (passwordInput.isEmpty()) {
                showSystemMessage("يرجى إدخال كلمة المرور", isError = true)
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

                if (matchedAccount == null && !googleOnlyNoPass) {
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
                            if (resp.isSuccessful && bodyStr.contains("\"success\":true")) {
                                val json = JSONObject(bodyStr)
                                cloudVerified = true
                                cloudUserObj = json.optJSONObject("user")
                            }
                        }
                    } catch (_: Exception) {}
                }

                mainHandler.post {
                    btnLoginSubmit.isEnabled = true
                    btnLoginSubmit.text = getString(R.string.auth_login_cta)

                    if (googleOnlyNoPass) {
                        showSystemMessage("ℹ️ هذا الحساب مسجل عبر Google ولم تُعيّن له كلمة مرور بعد. ادخل عبر زر Google ثم أنشئ كلمة مرور من البروفايل.", isError = true)
                        return@post
                    }

                    if (matchedAccount == null && !cloudVerified) {
                        if (accountFound) {
                            showSystemMessage("❌ كلمة المرور غير صحيحة!", isError = true)
                        } else {
                            showSystemMessage("❌ هذا الحساب غير مسجل! أنشئ حساباً جديداً أو سجل عبر Google.", isError = true)
                        }
                        return@post
                    }

                    val finalUsername = matchedAccount?.optString("username")
                        ?: cloudUserObj?.optString("username")
                        ?: loginInput.substringBefore("@")
                    val finalEmail = (matchedAccount?.optString("email")
                        ?: cloudUserObj?.optString("email")
                        ?: if (loginInput.contains("@")) loginInput else "$finalUsername@royaltv.local").lowercase(Locale.US)

                    // إذا جاء من السحابة ولم يكن مخزناً محلياً، نحفظه في قائمة الحسابات المعزولة
                    if (matchedAccount == null) {
                        val newAcc = JSONObject().apply {
                            put("email", finalEmail)
                            put("username", finalUsername)
                            put("fullName", finalUsername)
                            put("password", passwordInput)
                            put("hasPassword", true)
                            put("avatar", "👑")
                            put("photoUri", "")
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

        // زر المتابعة باستخدام Google (واجهة Google Play Services الأصلية بصور الحسابات والأسماء)
        btnGoogleSignIn.setOnClickListener {
            launchOfficialGoogleAccountPicker()
        }

        btnContinueAsGuest.setOnClickListener {
            prefs.edit()
                .putBoolean("is_guest", true)
                .putString("current_account_email", "guest@royaltv.local")
                .putString("current_user", "زائر")
                .putString("current_email", "")
                .putBoolean("session_active", true)
                .apply()
            navigateToMainHome("زائر", isGuest = true)
        }

        if (intent.getBooleanExtra("trigger_google_signin", false)) {
            intent.removeExtra("trigger_google_signin")
            mainHandler.post { launchOfficialGoogleAccountPicker() }
        }

        btnOpenCreateAccount.setOnClickListener {
            startActivity(Intent(this, RegisterActivity::class.java))
        }

        tvForgotPassword.setOnClickListener {
            showForgotPasswordBottomSheet()
        }

        tvContactSupport.setOnClickListener {
            showInfoBottomSheet(
                getString(R.string.auth_support),
                "تواصل معنا عبر تيليجرام: @REYZO_Support\nالبريد الإلكتروني: support@reyzo.app"
            )
        }

        tvPrivacyPolicy.setOnClickListener {
            showInfoBottomSheet(
                getString(R.string.auth_privacy),
                "جميع بيانات حسابك ومشاهداتك في REYZO محمية بالكامل ولا تتم مشاركتها مع أي طرف ثالث."
            )
        }
    }

    private fun launchOfficialGoogleAccountPicker() {
        if (!isInternetAvailable()) {
            showSystemMessage("لا يوجد اتصال بالإنترنت", isError = true)
            return
        }
        try {
            val options = com.google.android.gms.common.AccountPicker.AccountChooserOptions.Builder()
                .setAllowableAccountsTypes(listOf("com.google"))
                .setAlwaysShowAccountPicker(true)
                .build()
            val gmsIntent = com.google.android.gms.common.AccountPicker.newChooseAccountIntent(options)
            googleAccountChooserLauncher.launch(gmsIntent)
        } catch (_: Exception) {
            try {
                @Suppress("DEPRECATION")
                val fallbackIntent = AccountManager.newChooseAccountIntent(
                    null, null, arrayOf("com.google"), true, null, null, null, null
                )
                googleAccountChooserLauncher.launch(fallbackIntent)
            } catch (_: Exception) {
                showAccountChooserDialogFallback()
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

    // نافذة Google One-Tap العصرية (تشبه التطبيقات العالمية)
    private fun showAccountChooserDialogFallback() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val prefs = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val emails = LinkedHashSet<String>()

        // 1. جلب حسابات Google المسجلة على الجهاز إن أمكن
        try {
            AccountManager.get(this).getAccountsByType("com.google").forEach { acc ->
                if (acc.name.contains("@")) emails.add(acc.name.lowercase(Locale.US))
            }
        } catch (_: Exception) {}

        // 2. جلب حسابات Google السابقة المخزنة
        try {
            val usersArr = JSONArray(prefs.getString("registered_users", "[]"))
            for (i in 0 until usersArr.length()) {
                val em = usersArr.getJSONObject(i).optString("email", "").lowercase(Locale.US)
                if (em.contains("@") && !em.endsWith("@royaltv.local")) emails.add(em)
            }
        } catch (_: Exception) {}

        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(this@LoginActivity)
            setBackgroundResource(R.drawable.wt_bg_sheet)
            setPadding(dp(20), dp(12), dp(20), dp(24))
        }
        root.addView(View(this).apply {
            setBackgroundResource(R.drawable.wt_bg_chat_system)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16)
            }
        })

        // Google Header Row
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(14))
        }
        val gBadge = TextView(this).apply {
            text = "G"
            setTextColor(Color.parseColor("#0F172A"))
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_white)
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) }
        }
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = getString(R.string.auth_google_btn)
            setTextColor(Color.WHITE); textSize = 17f; setTypeface(typeface, Typeface.BOLD)
        })
        titleCol.addView(TextView(this).apply {
            text = "اختر حسابك للمتابعة إلى REYZO"
            setTextColor(Color.parseColor("#8D99AE")); textSize = 12f
        })
        headerRow.addView(gBadge)
        headerRow.addView(titleCol)
        root.addView(headerRow)

        val avatarColors = listOf("#E50914", "#2563EB", "#10B981", "#8B5CF6", "#F59E0B")
        emails.forEachIndexed { idx, email ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.wt_bg_glass_card)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener {
                    sheet.dismiss()
                    completeAuthorizedGoogleLogin(email, "GOOGLE_ONE_TAP_OK")
                }
            }
            val av = TextView(this).apply {
                text = email.take(1).uppercase(Locale.US)
                setTextColor(Color.WHITE); textSize = 15f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.parseColor(avatarColors[idx % avatarColors.size]))
                }
                layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = email.substringBefore("@"); setTextColor(Color.WHITE); textSize = 14f; setTypeface(typeface, Typeface.BOLD)
            })
            col.addView(TextView(this).apply {
                text = email; setTextColor(Color.parseColor("#93C5FD")); textSize = 11.5f
            })
            row.addView(av); row.addView(col)
            root.addView(row)
        }

        // Inline "Use another Google account" input
        val etEmail = EditText(this).apply {
            hint = "example@gmail.com"
            inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#6E7B91"))
            textSize = 13.5f; setSingleLine(true)
            setBackgroundResource(R.drawable.wt_bg_pill_input)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46)).apply {
                topMargin = dp(6); bottomMargin = dp(10)
            }
        }
        val btnContinue = TextView(this).apply {
            text = "متابعة بحساب Google"
            setTextColor(Color.parseColor("#0F172A")); textSize = 14f; setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.wt_bg_btn_white)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46))
            setOnClickListener {
                val email = etEmail.text.toString().trim().lowercase(Locale.US)
                if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                    Toast.makeText(this@LoginActivity, "يرجى إدخال بريد Google صحيح", Toast.LENGTH_SHORT).show()
                } else {
                    sheet.dismiss()
                    completeAuthorizedGoogleLogin(email, "GOOGLE_ONE_TAP_OK")
                }
            }
        }
        root.addView(etEmail)
        root.addView(btnContinue)

        sheet.setContentView(root)
        sheet.setOnShowListener {
            sheet.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }
        sheet.show()
    }

    // طلب التفويض بعد اختيار الحساب من نافذة Google الرسمية
    private fun requestGoogleOAuthConsent(selectedEmail: String) {
        val cleanEmail = selectedEmail.trim().lowercase(Locale.US)
        getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
            .edit().putString("pending_google_email", cleanEmail).apply()
        completeAuthorizedGoogleLogin(cleanEmail, "GOOGLE_ANDROID_ACCOUNT_OK")
    }

    private fun showGoogleAuthorizationSheet(email: String, oauthToken: String) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 36, 48, 24)
            setBackgroundColor(Color.parseColor("#101622"))
        }

        val tvBadge = TextView(this).apply {
            text = "🌐 Google Sign-In Authorization"
            setTextColor(Color.parseColor("#80D8FF"))
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        container.addView(tvBadge)

        val tvTitle = TextView(this).apply {
            text = "يريد تطبيق REYZO الوصول إلى حسابك على Google"
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 8)
        }
        container.addView(tvTitle)

        val tvEmailChip = TextView(this).apply {
            text = "📧 $email"
            setTextColor(Color.parseColor("#00E676"))
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 18)
        }
        container.addView(tvEmailChip)

        val tvPermissions = TextView(this).apply {
            text = "سيسمح هذا التفويض لتطبيق REYZO بما يلي:\n\n" +
                "• التحقق من هويتك وعنوان بريدك الإلكتروني الأساسي.\n" +
                "• إنشاء وربط ملفك الشخصي المستقل (الاسم والصورة الشخصية) بهذا البريد.\n" +
                "• حفظ إعداداتك الخاصة ومزامنة غرف المشاهدة الجماعية."
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setLineSpacing(6f, 1.1f)
        }
        container.addView(tvPermissions)

        AlertDialog.Builder(this)
            .setView(container)
            .setCancelable(false)
            .setPositiveButton("السماح والمتابعة (Allow) ✓") { _, _ ->
                completeAuthorizedGoogleLogin(email, oauthToken)
            }
            .setNegativeButton("رفض / إلغاء") { dialog, _ ->
                dialog.dismiss()
                showSystemMessage("⚠️ تم رفض منح صلاحية الدخول من Google", isError = true)
            }
            .show()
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

    private fun completeAuthorizedGoogleLogin(email: String, oauthToken: String) {
        val cleanEmail = email.trim().lowercase(Locale.US)
        val prefs = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val startedAt = System.currentTimeMillis()
        showGoogleLoadingOverlay(cleanEmail)

        Thread {
            var cloudUserObj: JSONObject? = null
            try {
                val payload = JSONObject().apply {
                    put("email", cleanEmail)
                    put("oauthToken", oauthToken)
                }
                val req = Request.Builder()
                    .url("$workerUrl/auth/google")
                    .post(payload.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val bodyStr = resp.body?.string() ?: ""
                    if (resp.isSuccessful && bodyStr.contains("\"success\":true")) {
                        cloudUserObj = JSONObject(bodyStr).optJSONObject("user")
                    }
                }
            } catch (_: Exception) {}

            val elapsed = System.currentTimeMillis() - startedAt
            val remainDelay = (650L - elapsed).coerceAtLeast(0L)

            mainHandler.postDelayed({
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
                        put("fullName", uniqueUsername)
                        put("password", "GOOGLE_OAUTH_ONLY")
                        put("hasPassword", false)
                        put("oauthToken", oauthToken)
                        put("avatar", "👑")
                        put("photoUri", "")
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