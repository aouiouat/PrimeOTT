package com.primeott.app.presentation.auth

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.util.Patterns
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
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
import java.util.concurrent.TimeUnit

class RegisterActivity : AppCompatActivity() {

    private var isPasswordVisible = false
    private var selectedImageUri: Uri? = null
    private var selectedDefaultAvatar: String? = "👑"

    private lateinit var ivProfileAvatar: ImageView
    private lateinit var tvEmojiAvatarOverlay: TextView
    private lateinit var btnRemoveProfilePic: TextView
    private lateinit var tvRegMessageBanner: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerUrl = com.primeott.app.core.AppConfig.REYZO_API_URL
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .build()

    private val galleryLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val uri = res.data?.data
            if (uri != null) {
                selectedImageUri = uri
                selectedDefaultAvatar = null
                tvEmojiAvatarOverlay.visibility = View.GONE
                ivProfileAvatar.visibility = View.VISIBLE
                ivProfileAvatar.setPadding(0, 0, 0, 0)
                ivProfileAvatar.setImageURI(uri)
                btnRemoveProfilePic.visibility = View.VISIBLE
            }
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.primeott.app.presentation.common.LocaleHelper.applyLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_register_royal)
        val registerScrollContent = findViewById<View>(R.id.registerScrollContent)
        AuthUiHelper.applyResponsiveAuthLayout(
            activity = this,
            scrollContent = registerScrollContent,
            cardView = findViewById(R.id.registerMainCard)
        )
        com.primeott.app.presentation.common.KeyboardInsetsHelper.attachScrollableImeSupport(
            scrollContainer = registerScrollContent?.parent as? View,
            scrollContent = registerScrollContent
        )

        ivProfileAvatar = findViewById(R.id.ivProfileAvatar)
        tvEmojiAvatarOverlay = findViewById(R.id.tvEmojiAvatarOverlay)
        btnRemoveProfilePic = findViewById(R.id.btnRemoveProfilePic)
        tvRegMessageBanner = findViewById(R.id.tvRegMessageBanner)

        val flProfilePictureContainer = findViewById<FrameLayout>(R.id.flProfilePictureContainer)
        val btnUploadProfilePic = findViewById<TextView>(R.id.btnUploadProfilePic)

        val etFullName = findViewById<EditText>(R.id.etRegFullName)
        val etUsername = findViewById<EditText>(R.id.etRegUsername)
        val etEmail = findViewById<EditText>(R.id.etRegEmail)
        val etPassword = findViewById<EditText>(R.id.etRegPassword)
        val etConfirmPassword = findViewById<EditText>(R.id.etRegConfirmPassword)
        val btnToggleRegPassword = findViewById<TextView>(R.id.btnToggleRegPassword)
        val cbAgreeTerms = findViewById<CheckBox>(R.id.cbAgreeTerms)

        val btnCreateAccountSubmit = findViewById<Button>(R.id.btnCreateAccountSubmit)
        val btnRegGoogleSignIn = findViewById<Button>(R.id.btnRegGoogleSignIn)
        val tvAlreadyHaveAccountLogin = findViewById<TextView>(R.id.tvAlreadyHaveAccountLogin)
        val btnTopBackToLogin = findViewById<TextView>(R.id.btnTopBackToLogin)
        val tvContactSupport = findViewById<TextView>(R.id.tvContactSupport)
        val tvPrivacyPolicy = findViewById<TextView>(R.id.tvPrivacyPolicy)

        listOf(
            btnCreateAccountSubmit,
            btnRegGoogleSignIn,
            btnUploadProfilePic,
            tvAlreadyHaveAccountLogin,
            btnTopBackToLogin,
            tvContactSupport,
            tvPrivacyPolicy
        ).forEach { v ->
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(v, scaleOnFocus = 1.03f, cornerRadiusDp = 14f)
        }

        com.primeott.app.presentation.common.LocaleHelper.applyLayoutDirection(this)
        val curLang = com.primeott.app.data.remote.SessionManager.getLanguage(this)
        listOf(
            "ar" to findViewById<TextView>(R.id.btnLangAr),
            "fr" to findViewById<TextView>(R.id.btnLangFr),
            "en" to findViewById<TextView>(R.id.btnLangEn)
        ).forEach { (code, tv) ->
            val isSelected = curLang.equals(code, ignoreCase = true)
            tv?.setBackgroundResource(if (isSelected) R.drawable.wt_bg_lang_pill_active else 0)
            tv?.setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#94A3B8"))
            tv?.setOnClickListener {
                if (!curLang.equals(code, ignoreCase = true)) {
                    com.primeott.app.presentation.common.LocaleHelper.setAppLanguage(
                        this@RegisterActivity,
                        code,
                        restartToMain = false,
                        hostActivity = this@RegisterActivity
                    )
                }
            }
        }

        val openAvatarMenu = View.OnClickListener {
            val options = arrayOf(
                getString(R.string.profile_avatar_pick),
                "👑 اختيار أفاتار افتراضي (Choose Default Avatar)",
                getString(R.string.profile_avatar_remove)
            )
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.profile_avatar_title))
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> {
                            val intent = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                            galleryLauncher.launch(intent)
                        }
                        1 -> showDefaultAvatarPicker()
                        2 -> removeProfilePicture()
                    }
                }
                .setNegativeButton(getString(R.string.common_close), null)
                .show()
        }
        flProfilePictureContainer.setOnClickListener(openAvatarMenu)
        btnUploadProfilePic.setOnClickListener(openAvatarMenu)
        btnRemoveProfilePic.setOnClickListener { removeProfilePicture() }

        btnToggleRegPassword.setOnClickListener {
            isPasswordVisible = !isPasswordVisible
            val type = if (isPasswordVisible) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            etPassword.inputType = type
            etConfirmPassword.inputType = type
            btnToggleRegPassword.text = if (isPasswordVisible) getString(R.string.common_hide) else getString(R.string.common_show)
            etPassword.setSelection(etPassword.text.length)
        }

        btnCreateAccountSubmit.setOnClickListener {
            if (!isInternetAvailable()) {
                showSystemMessage(getString(R.string.common_no_internet), isError = true)
                return@setOnClickListener
            }

            val fullName = etFullName.text.toString().trim()
            val username = etUsername.text.toString().trim()
            val email = etEmail.text.toString().trim()
            val password = etPassword.text.toString()
            val confirmPassword = etConfirmPassword.text.toString()

            if (fullName.isEmpty() || username.isEmpty() || email.isEmpty()) {
                showSystemMessage(getString(R.string.auth_reg_fill_fields), isError = true)
                return@setOnClickListener
            }

            if (username.length < 3) {
                showSystemMessage(getString(R.string.auth_reg_user_short), isError = true)
                return@setOnClickListener
            }

            if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
                showSystemMessage(getString(R.string.auth_reg_email_invalid), isError = true)
                return@setOnClickListener
            }

            if (password.isEmpty()) {
                showSystemMessage(getString(R.string.auth_err_enter_pass), isError = true)
                return@setOnClickListener
            }

            if (password != confirmPassword) {
                showSystemMessage(getString(R.string.auth_forgot_pass_mismatch), isError = true)
                return@setOnClickListener
            }

            if (!cbAgreeTerms.isChecked) {
                showSystemMessage(getString(R.string.auth_reg_accept_terms), isError = true)
                return@setOnClickListener
            }

            val prefs = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
            val usersArr = JSONArray(prefs.getString("registered_users", "[]"))

            for (i in 0 until usersArr.length()) {
                val u = usersArr.getJSONObject(i)
                if (u.optString("username").equals(username, ignoreCase = true)) {
                    showSystemMessage(getString(R.string.auth_reg_user_exists), isError = true)
                    return@setOnClickListener
                }
                if (u.optString("email").equals(email, ignoreCase = true)) {
                    showSystemMessage(getString(R.string.auth_reg_email_exists), isError = true)
                    return@setOnClickListener
                }
            }

            btnCreateAccountSubmit.isEnabled = false
            btnCreateAccountSubmit.text = getString(R.string.auth_reg_creating)

            val avatarVal = selectedDefaultAvatar ?: "👑"
            val photoUriVal = selectedImageUri?.toString() ?: ""
            val newUser = JSONObject().apply {
                put("fullName", fullName)
                put("username", username)
                put("email", email.lowercase(java.util.Locale.US))
                put("password", password)
                put("hasPassword", true)
                put("avatar", avatarVal)
                put("photoUri", photoUriVal)
                put("prefQualityIdx", 0)
                put("notifEnabled", true)
                put("voiceClear", true)
                put("autoAudio", true)
                put("appLang", "ar")
            }

            Thread {
                try {
                    val req = Request.Builder()
                        .url("$workerUrl/auth/register")
                        .post(newUser.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        val bodyStr = resp.body?.string() ?: ""
                        if (resp.isSuccessful && bodyStr.contains("\"success\":true")) {
                            val jwt = runCatching { JSONObject(bodyStr).optString("token", "") }.getOrDefault("")
                            if (jwt.isNotEmpty()) {
                                prefs.edit().putString("auth_jwt_token", jwt).apply()
                            }
                        }
                    }
                } catch (_: Exception) {}

                mainHandler.post {
                    btnCreateAccountSubmit.isEnabled = true
                    btnCreateAccountSubmit.text = getString(R.string.auth_register_cta)

                    usersArr.put(newUser)
                    prefs.edit().apply {
                        putString("registered_users", usersArr.toString())
                        putString("saved_username", username)
                        putString("saved_password", password)
                        apply()
                    }

                    finish()
                }
            }.start()
        }

        btnRegGoogleSignIn.setOnClickListener {
            if (!isInternetAvailable()) {
                showSystemMessage(getString(R.string.common_no_internet), isError = true)
                return@setOnClickListener
            }
            lifecycleScope.launch {
                when (val res = GoogleCredentialAuthHelper.signInWithGoogle(this@RegisterActivity)) {
                    is GoogleAuthResult.Success -> {
                        startActivity(Intent(this@RegisterActivity, LoginActivity::class.java).apply {
                            putExtra("google_email", res.email)
                            putExtra("google_id_token", res.idToken)
                            putExtra("google_display_name", res.displayName)
                            putExtra("google_photo_url", res.profilePictureUrl)
                            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        })
                        finish()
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
        tvAlreadyHaveAccountLogin.setOnClickListener { finish() }
        btnTopBackToLogin.setOnClickListener { finish() }
        tvContactSupport.setOnClickListener {
            AuthUiHelper.showSupportBottomSheet(this)
        }
        tvPrivacyPolicy.setOnClickListener {
            AuthUiHelper.showPrivacyBottomSheet(this)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        AuthUiHelper.applyResponsiveAuthLayout(
            activity = this,
            scrollContent = findViewById(R.id.registerScrollContent),
            cardView = findViewById(R.id.registerMainCard)
        )
    }

    private fun showDefaultAvatarPicker() {
        val avatars = arrayOf("👑 الملكي (Royal)", "🦁 الأسد الذهبي", "⚽ نجم الملاعب", "🎬 عاشق السينما", "🦅 الصقر")
        val emojis = arrayOf("👑", "🦁", "⚽", "🎬", "🦅")
        AlertDialog.Builder(this)
            .setTitle("اختر الأفاتار الافتراضي (Choose Default Avatar)")
            .setItems(avatars) { _, which ->
                selectedDefaultAvatar = emojis[which]
                selectedImageUri = null
                ivProfileAvatar.visibility = View.GONE
                tvEmojiAvatarOverlay.visibility = View.VISIBLE
                tvEmojiAvatarOverlay.text = emojis[which]
                btnRemoveProfilePic.visibility = View.VISIBLE
            }
            .show()
    }

    private fun removeProfilePicture() {
        selectedImageUri = null
        selectedDefaultAvatar = null
        tvEmojiAvatarOverlay.visibility = View.GONE
        ivProfileAvatar.visibility = View.VISIBLE
        ivProfileAvatar.setPadding(36, 36, 36, 36)
        ivProfileAvatar.setImageResource(android.R.drawable.ic_menu_camera)
        btnRemoveProfilePic.visibility = View.GONE
    }

    private fun showSystemMessage(msg: String, isError: Boolean) {
        tvRegMessageBanner.visibility = View.VISIBLE
        tvRegMessageBanner.text = msg
        tvRegMessageBanner.setTextColor(if (isError) Color.parseColor("#FF8A80") else Color.parseColor("#00E676"))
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
}