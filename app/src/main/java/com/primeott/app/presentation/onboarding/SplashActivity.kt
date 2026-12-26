package com.primeott.app.presentation.onboarding

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import com.primeott.app.BuildConfig
import com.primeott.app.MainActivity
import com.primeott.app.data.remote.SessionManager
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.databinding.ActivitySplashBinding
import com.primeott.app.presentation.auth.LoginActivity
import com.primeott.app.presentation.common.LocaleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * SplashActivity — دخلة سينمائية احترافية لتطبيق REYZO تعمل بسلاسة على الهواتف والتابلت وAndroid TV.
 * تقوم بتهيئة الكاش الذكي في الخلفية وتنتقل بسلاسة تامة إلى MainActivity أو LoginActivity.
 */
class SplashActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySplashBinding
    private val mainHandler = Handler(Looper.getMainLooper())
    private var navigated = false
    private val animators = mutableListOf<android.animation.Animator>()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.applyLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Immersive edge-to-edge pitch-black cinema canvas
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupCinemaDrawables()
        binding.tvSplashVersion.text = "v${BuildConfig.VERSION_NAME}"

        // Non-blocking warm-up of favorites & remote config cache during the 1.75s intro
        OttRepository.initFavorites(this)
        val lang = SessionManager.getLanguage(this)
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { OttRepository.syncWithCloudflare(lang) }
        }

        playCinemaIntroChoreography()

        mainHandler.postDelayed({ launchNextScreen() }, 1750L)
    }

    private fun setupCinemaDrawables() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        // 1. Deep radial crimson cinema spotlight
        binding.splashAmbientGlow.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = dp(170).toFloat()
            colors = intArrayOf(
                Color.parseColor("#6EE50914"),
                Color.parseColor("#24E50914"),
                Color.TRANSPARENT
            )
        }

        // 2. Expanding concentric crimson energy halo rings
        fun makePulseRing(strokeDp: Float, colorHex: String) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            setStroke((strokeDp * d).toInt().coerceAtLeast(2), Color.parseColor(colorHex))
        }
        binding.splashPulseRingOuter.background = makePulseRing(1.8f, "#8CE50914")
        binding.splashPulseRingInner.background = makePulseRing(1.4f, "#B8FF4D57")

        // 3. Rounded squircle outline for sculpted R emblem card
        binding.splashLogoCard.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(28).toFloat())
            }
        }
        binding.splashLogoCard.clipToOutline = true

        // 4. Specular diagonal light-sweep gleam bar
        binding.splashLightSweep.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(
                Color.TRANSPARENT,
                Color.parseColor("#5CFFFFFF"),
                Color.TRANSPARENT
            )
        )

        // 5. Laser-red glowing horizon beam under REYZO
        binding.splashLaserBeam.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(
                Color.TRANSPARENT,
                Color.parseColor("#99E50914"),
                Color.parseColor("#FFFF3B47"),
                Color.parseColor("#99E50914"),
                Color.TRANSPARENT
            )
        ).apply {
            cornerRadius = dp(4).toFloat()
        }
    }

    private fun playCinemaIntroChoreography() {
        val d = resources.displayMetrics.density
        val fastOutSlowIn = FastOutSlowInInterpolator()

        // Stage 1: Radial spotlight blooms smoothly (0ms -> 900ms)
        binding.splashAmbientGlow.scaleX = 0.55f
        binding.splashAmbientGlow.scaleY = 0.55f
        val glowAnim = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(binding.splashAmbientGlow, View.ALPHA, 0f, 0.92f),
                ObjectAnimator.ofFloat(binding.splashAmbientGlow, View.SCALE_X, 0.55f, 1.15f),
                ObjectAnimator.ofFloat(binding.splashAmbientGlow, View.SCALE_Y, 0.55f, 1.15f)
            )
            duration = 900L
            interpolator = DecelerateInterpolator(1.6f)
            start()
        }
        animators.add(glowAnim)

        // Stage 2: Sculpted crimson R emblem scales & floats into focus (90ms -> 760ms)
        binding.splashLogoCard.scaleX = 0.62f
        binding.splashLogoCard.scaleY = 0.62f
        binding.splashLogoCard.translationY = 18f * d
        val logoAnim = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(binding.splashLogoCard, View.ALPHA, 0f, 1f).apply { duration = 420L },
                ObjectAnimator.ofFloat(binding.splashLogoCard, View.SCALE_X, 0.62f, 1.0f).apply {
                    duration = 670L
                    interpolator = OvershootInterpolator(1.25f)
                },
                ObjectAnimator.ofFloat(binding.splashLogoCard, View.SCALE_Y, 0.62f, 1.0f).apply {
                    duration = 670L
                    interpolator = OvershootInterpolator(1.25f)
                },
                ObjectAnimator.ofFloat(binding.splashLogoCard, View.TRANSLATION_Y, 18f * d, 0f).apply {
                    duration = 600L
                    interpolator = fastOutSlowIn
                }
            )
            startDelay = 90L
            start()
        }
        animators.add(logoAnim)

        // Stage 3: Dual concentric energy pulse rings ripple outward (220ms & 400ms)
        fun fireRing(view: View, delayMs: Long, targetScale: Float) {
            val ringSet = AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(view, View.SCALE_X, 0.88f, targetScale),
                    ObjectAnimator.ofFloat(view, View.SCALE_Y, 0.88f, targetScale),
                    ObjectAnimator.ofFloat(view, View.ALPHA, 0.72f, 0f)
                )
                duration = 920L
                startDelay = delayMs
                interpolator = DecelerateInterpolator(1.8f)
                start()
            }
            animators.add(ringSet)
        }
        fireRing(binding.splashPulseRingInner, 220L, 1.65f)
        fireRing(binding.splashPulseRingOuter, 380L, 1.95f)

        // Stage 4: Specular metallic light sweep across the sculpted R (480ms -> 1040ms)
        val sweepAnim = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(binding.splashLightSweep, View.TRANSLATION_X, -110f * d, 195f * d),
                ObjectAnimator.ofFloat(binding.splashLightSweep, View.ALPHA, 0f, 0.85f, 0f)
            )
            duration = 560L
            startDelay = 480L
            interpolator = fastOutSlowIn
            start()
        }
        animators.add(sweepAnim)

        // Stage 5: Kinetic REYZO wordmark reveal with tightening letter-spacing (520ms -> 1100ms)
        binding.splashWordmarkRow.translationY = 16f * d
        val trackingAnim = ValueAnimator.ofFloat(0.36f, 0.14f).apply {
            duration = 600L
            startDelay = 520L
            interpolator = fastOutSlowIn
            addUpdateListener { va ->
                val spacing = va.animatedValue as Float
                binding.tvSplashBrandRey.letterSpacing = spacing
                binding.tvSplashBrandZo.letterSpacing = spacing
            }
            start()
        }
        animators.add(trackingAnim)

        val wordmarkAnim = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(binding.splashWordmarkRow, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(binding.splashWordmarkRow, View.TRANSLATION_Y, 16f * d, 0f)
            )
            duration = 540L
            startDelay = 520L
            interpolator = fastOutSlowIn
            start()
        }
        animators.add(wordmarkAnim)

        // Stage 6: Laser-red horizon beam shoots out from center (740ms -> 1220ms)
        val beamAnim = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(binding.splashLaserBeam, View.ALPHA, 0f, 1f),
                ObjectAnimator.ofFloat(binding.splashLaserBeam, View.SCALE_X, 0f, 1f)
            )
            duration = 480L
            startDelay = 740L
            interpolator = fastOutSlowIn
            start()
        }
        animators.add(beamAnim)

        // Stage 7: Tagline & subtle version watermark fade in (880ms -> 1320ms)
        binding.tvSplashTagline.translationY = 10f * d
        val taglineAnim = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(binding.tvSplashTagline, View.ALPHA, 0f, 0.92f),
                ObjectAnimator.ofFloat(binding.tvSplashTagline, View.TRANSLATION_Y, 10f * d, 0f),
                ObjectAnimator.ofFloat(binding.tvSplashVersion, View.ALPHA, 0f, 0.7f)
            )
            duration = 440L
            startDelay = 880L
            interpolator = fastOutSlowIn
            start()
        }
        animators.add(taglineAnim)
    }

    private fun launchNextScreen() {
        if (navigated || isFinishing || isDestroyed) return
        navigated = true

        val prefs = getSharedPreferences("royal_auth_prefs", Context.MODE_PRIVATE)
        val hasSession = prefs.getBoolean("session_active", false) &&
            !prefs.getString("current_user", "").isNullOrEmpty()

        val targetCls = if (hasSession) MainActivity::class.java else LoginActivity::class.java
        val nextIntent = Intent(this, targetCls).apply {
            if (hasSession) {
                putExtra("logged_username", prefs.getString("current_user", "") ?: "")
                putExtra("is_guest", prefs.getBoolean("is_guest", false))
            }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }

        // Smooth cinema zoom-fade exit transition
        binding.splashBrandContainer.animate()
            .alpha(0f)
            .scaleX(1.06f)
            .scaleY(1.06f)
            .setDuration(220L)
            .withEndAction {
                if (!isFinishing && !isDestroyed) {
                    startActivity(nextIntent)
                    @Suppress("DEPRECATION")
                    overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                    finish()
                }
            }
            .start()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        animators.forEach { runCatching { it.cancel() } }
        animators.clear()
        super.onDestroy()
    }
}