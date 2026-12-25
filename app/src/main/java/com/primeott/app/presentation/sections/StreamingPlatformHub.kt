package com.primeott.app.presentation.sections

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.primeott.app.R
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.PrimeVodExtractor
import com.primeott.app.domain.model.VodItem
import com.primeott.app.presentation.common.AnimUtils
import com.primeott.app.presentation.common.DeviceDisplayUtils
import com.primeott.app.presentation.common.LocaleHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * StreamingPlatform — تعريف منصات البث العالمية بألوانها وهويتها الحقيقية ومعرفات TMDB الدقيقة
 */
data class StreamingPlatform(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val accentColor: Int,
    val ambientTopColor: Int,
    val ringColor: Int,
    val activeTabTextColor: Int = Color.WHITE,
    val tmdbNetworkIds: String,
    val tmdbProviderIds: String,
    val watchRegion: String = "US",
    val useProviderOnlyForTv: Boolean = false,
    val excludeTalkAndKids: Boolean = true,
    val minVoteCount: Int = 15
)

object StreamingPlatformsCatalog {
    val allPlatforms: List<StreamingPlatform> = listOf(
        StreamingPlatform(
            id = "netflix",
            displayName = "NETFLIX",
            shortLabel = "NETFLIX",
            accentColor = Color.parseColor("#E50914"),
            ambientTopColor = Color.parseColor("#6E0B12"),
            ringColor = Color.parseColor("#B91C1C"),
            tmdbNetworkIds = "213",
            tmdbProviderIds = "8",
            watchRegion = "US",
            minVoteCount = 30
        ),
        StreamingPlatform(
            id = "hbomax",
            displayName = "HBO Max",
            shortLabel = "HBO Max",
            accentColor = Color.parseColor("#7C3AED"),
            ambientTopColor = Color.parseColor("#35146B"),
            ringColor = Color.parseColor("#8B5CF6"),
            tmdbNetworkIds = "49|3186",
            tmdbProviderIds = "1899|384",
            watchRegion = "US",
            minVoteCount = 20
        ),
        StreamingPlatform(
            id = "disney",
            displayName = "Disney+",
            shortLabel = "Disney+",
            accentColor = Color.parseColor("#0EA5E9"),
            ambientTopColor = Color.parseColor("#063A56"),
            ringColor = Color.parseColor("#22D3EE"),
            tmdbNetworkIds = "2739",
            tmdbProviderIds = "337",
            watchRegion = "US",
            minVoteCount = 15
        ),
        StreamingPlatform(
            id = "prime",
            displayName = "Prime Video",
            shortLabel = "Prime",
            accentColor = Color.parseColor("#00A8E1"),
            ambientTopColor = Color.parseColor("#043554"),
            ringColor = Color.parseColor("#38BDF8"),
            tmdbNetworkIds = "1024",
            tmdbProviderIds = "9|119",
            watchRegion = "US",
            minVoteCount = 15
        ),
        StreamingPlatform(
            id = "appletv",
            displayName = "Apple TV+",
            shortLabel = "Apple TV+",
            accentColor = Color.parseColor("#E2E8F0"),
            ambientTopColor = Color.parseColor("#2B303B"),
            ringColor = Color.parseColor("#CBD5E1"),
            activeTabTextColor = Color.parseColor("#0A0C12"),
            tmdbNetworkIds = "2552",
            tmdbProviderIds = "350",
            watchRegion = "US",
            minVoteCount = 10
        ),
        StreamingPlatform(
            id = "paramount",
            displayName = "Paramount+",
            shortLabel = "Paramount+",
            accentColor = Color.parseColor("#0064FF"),
            ambientTopColor = Color.parseColor("#06296E"),
            ringColor = Color.parseColor("#3B82F6"),
            tmdbNetworkIds = "4330",
            tmdbProviderIds = "531|2303|582|1853",
            watchRegion = "US",
            minVoteCount = 10
        ),
        StreamingPlatform(
            id = "hulu",
            displayName = "Hulu",
            shortLabel = "Hulu",
            accentColor = Color.parseColor("#1CE783"),
            ambientTopColor = Color.parseColor("#08452A"),
            ringColor = Color.parseColor("#1CE783"),
            activeTabTextColor = Color.parseColor("#07130D"),
            tmdbNetworkIds = "453",
            tmdbProviderIds = "15",
            watchRegion = "US",
            minVoteCount = 15
        ),
        StreamingPlatform(
            id = "shahid",
            displayName = "SHAHID",
            shortLabel = "Shahid",
            accentColor = Color.parseColor("#00C896"),
            ambientTopColor = Color.parseColor("#054032"),
            ringColor = Color.parseColor("#10B981"),
            activeTabTextColor = Color.parseColor("#061612"),
            tmdbNetworkIds = "3626",
            tmdbProviderIds = "1715",
            watchRegion = "SA",
            excludeTalkAndKids = false,
            minVoteCount = 0
        ),
        StreamingPlatform(
            id = "crunchyroll",
            displayName = "Crunchyroll",
            shortLabel = "Crunchyroll",
            accentColor = Color.parseColor("#F47521"),
            ambientTopColor = Color.parseColor("#5C2708"),
            ringColor = Color.parseColor("#FB923C"),
            tmdbNetworkIds = "1112",
            tmdbProviderIds = "283",
            watchRegion = "US",
            useProviderOnlyForTv = true,
            excludeTalkAndKids = true,
            minVoteCount = 10
        )
    )
}

/**
 * شعار دائري فائق الدقة لكل منصة بث مرسوم بالمتجهات (Vector/Canvas) لوضوح 100% على الهواتف والتلفاز 4K
 */
class PlatformCircleDrawable(
    private val platform: StreamingPlatform,
    private val boldTypeface: Typeface? = null
) : Drawable() {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = boldTypeface ?: Typeface.DEFAULT_BOLD
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val size = min(b.width(), b.height()).toFloat().coerceAtLeast(1f)
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val strokeW = (size * 0.036f).coerceAtLeast(2.2f)
        val radius = (size / 2f) - strokeW

        // 1. خلفية الدائرة المميزة لكل منصة
        when (platform.id) {
            "disney" -> {
                bgPaint.shader = LinearGradient(
                    cx - radius, cy - radius, cx + radius, cy + radius,
                    intArrayOf(
                        Color.parseColor("#0A1D4D"),
                        Color.parseColor("#0D5E7A"),
                        Color.parseColor("#06B6D4")
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            "prime" -> {
                bgPaint.shader = LinearGradient(
                    cx, cy - radius, cx, cy + radius,
                    intArrayOf(Color.parseColor("#00A8E1"), Color.parseColor("#0072B8")),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            "paramount" -> {
                bgPaint.shader = LinearGradient(
                    cx, cy - radius, cx, cy + radius,
                    intArrayOf(Color.parseColor("#0064FF"), Color.parseColor("#003594")),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            "hbomax" -> {
                bgPaint.shader = RadialGradient(
                    cx, cy, radius,
                    intArrayOf(Color.parseColor("#1D1138"), Color.parseColor("#0B0814")),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            "shahid" -> {
                bgPaint.shader = RadialGradient(
                    cx, cy, radius,
                    intArrayOf(Color.parseColor("#082E26"), Color.parseColor("#061210")),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            else -> {
                bgPaint.shader = null
                bgPaint.color = Color.parseColor("#08090D")
            }
        }
        canvas.drawCircle(cx, cy, radius, bgPaint)

        // 2. رسم رمز المنصة بدقة عالية
        when (platform.id) {
            "netflix" -> drawNetflixRibbon(canvas, cx, cy, radius)
            "hbomax" -> drawHboMax(canvas, cx, cy, radius)
            "disney" -> drawDisneyPlus(canvas, cx, cy, radius)
            "prime" -> drawPrimeVideo(canvas, cx, cy, radius)
            "appletv" -> drawAppleTv(canvas, cx, cy, radius)
            "paramount" -> drawParamountPlus(canvas, cx, cy, radius)
            "hulu" -> drawHulu(canvas, cx, cy, radius)
            "shahid" -> drawShahid(canvas, cx, cy, radius)
            "crunchyroll" -> drawCrunchyroll(canvas, cx, cy, radius)
        }

        // 3. الإطار الدائري المتوهج بلون المنصة
        ringPaint.strokeWidth = strokeW
        ringPaint.color = ColorUtils.setAlphaComponent(platform.ringColor, 225)
        canvas.drawCircle(cx, cy, radius, ringPaint)
    }

    private fun drawNetflixRibbon(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val h = r * 1.12f
        val w = r * 0.68f
        val barW = w * 0.30f
        val left = cx - w / 2f
        val top = cy - h / 2f
        val right = cx + w / 2f
        val bottom = cy + h / 2f

        // الساق اليسرى واليمنى (أحمر داكن سينمائي)
        shapePaint.style = Paint.Style.FILL
        shapePaint.color = Color.parseColor("#B1060F")
        canvas.drawRect(left, top, left + barW, bottom, shapePaint)
        canvas.drawRect(right - barW, top, right, bottom, shapePaint)

        // الشريط المائل الأمامي المضيء
        val diagPath = Path().apply {
            moveTo(left, top)
            lineTo(left + barW, top)
            lineTo(right, bottom)
            lineTo(right - barW, bottom)
            close()
        }
        shapePaint.color = Color.parseColor("#E50914")
        canvas.drawPath(diagPath, shapePaint)
    }

    private fun drawHboMax(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        textPaint.color = Color.WHITE
        textPaint.isFakeBoldText = true
        textPaint.textSize = r * 0.56f
        canvas.drawText("HBO", cx, cy - r * 0.03f, textPaint)

        textPaint.textSize = r * 0.42f
        textPaint.isFakeBoldText = false
        textPaint.color = Color.parseColor("#E9D5FF")
        canvas.drawText("max", cx, cy + r * 0.44f, textPaint)
        textPaint.isFakeBoldText = false
    }

    private fun drawDisneyPlus(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        // القوس المضيء العلوي المميز لـ Disney+
        shapePaint.style = Paint.Style.STROKE
        shapePaint.strokeWidth = r * 0.065f
        shapePaint.strokeCap = Paint.Cap.ROUND
        shapePaint.color = Color.parseColor("#CCFBF1")
        val arcRect = RectF(cx - r * 0.66f, cy - r * 0.62f, cx + r * 0.62f, cy + r * 0.32f)
        canvas.drawArc(arcRect, 195f, 145f, false, shapePaint)

        textPaint.color = Color.WHITE
        textPaint.isFakeBoldText = true
        textPaint.textSize = r * 0.44f
        canvas.drawText("Disney+", cx, cy + r * 0.22f, textPaint)
        textPaint.isFakeBoldText = false
    }

    private fun drawPrimeVideo(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        textPaint.color = Color.WHITE
        textPaint.isFakeBoldText = true
        textPaint.textSize = r * 0.44f
        canvas.drawText("prime", cx, cy - r * 0.08f, textPaint)

        textPaint.textSize = r * 0.42f
        canvas.drawText("video", cx, cy + r * 0.30f, textPaint)

        // سهم الابتسامة السفلي
        shapePaint.style = Paint.Style.STROKE
        shapePaint.strokeWidth = r * 0.075f
        shapePaint.strokeCap = Paint.Cap.ROUND
        shapePaint.color = Color.WHITE
        val smileRect = RectF(cx - r * 0.48f, cy + r * 0.16f, cx + r * 0.48f, cy + r * 0.62f)
        canvas.drawArc(smileRect, 22f, 136f, false, shapePaint)
        textPaint.isFakeBoldText = false
    }

    private fun drawAppleTv(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        textPaint.color = Color.WHITE
        textPaint.isFakeBoldText = true
        textPaint.textSize = r * 0.62f
        canvas.drawText("tv+", cx, cy + r * 0.22f, textPaint)
        textPaint.isFakeBoldText = false
    }

    private fun drawParamountPlus(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        // قوس النجوم
        shapePaint.style = Paint.Style.FILL
        shapePaint.color = Color.WHITE
        for (i in -3..3) {
            val angleRad = Math.toRadians((-90 + i * 24).toDouble())
            val sx = cx + (r * 0.62f * cos(angleRad)).toFloat()
            val sy = cy - r * 0.02f + (r * 0.56f * sin(angleRad)).toFloat()
            canvas.drawCircle(sx, sy, r * 0.045f, shapePaint)
        }
        // قمة الجبل
        val mountain = Path().apply {
            moveTo(cx - r * 0.48f, cy + r * 0.28f)
            lineTo(cx, cy - r * 0.34f)
            lineTo(cx + r * 0.48f, cy + r * 0.28f)
            close()
        }
        shapePaint.color = Color.parseColor("#CCE6FF")
        canvas.drawPath(mountain, shapePaint)

        textPaint.color = Color.WHITE
        textPaint.isFakeBoldText = true
        textPaint.textSize = r * 0.30f
        canvas.drawText("Paramount+", cx, cy + r * 0.60f, textPaint)
        textPaint.isFakeBoldText = false
    }

    private fun drawHulu(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        textPaint.color = Color.parseColor("#1CE783")
        textPaint.isFakeBoldText = true
        textPaint.textSize = r * 0.60f
        canvas.drawText("hulu", cx, cy + r * 0.22f, textPaint)
        textPaint.isFakeBoldText = false
    }

    private fun drawShahid(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        shapePaint.style = Paint.Style.FILL
        shapePaint.color = Color.parseColor("#00C896")
        canvas.drawCircle(cx, cy - r * 0.38f, r * 0.13f, shapePaint)

        textPaint.color = Color.WHITE
        textPaint.isFakeBoldText = true
        textPaint.textSize = r * 0.36f
        canvas.drawText("SHAHID", cx, cy + r * 0.24f, textPaint)
        textPaint.isFakeBoldText = false
    }

    private fun drawCrunchyroll(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        shapePaint.style = Paint.Style.FILL
        shapePaint.color = Color.parseColor("#F47521")
        canvas.drawCircle(cx, cy, r * 0.52f, shapePaint)

        shapePaint.color = Color.parseColor("#08090D")
        canvas.drawCircle(cx + r * 0.12f, cy - r * 0.04f, r * 0.34f, shapePaint)

        shapePaint.color = Color.parseColor("#F47521")
        canvas.drawCircle(cx + r * 0.24f, cy - r * 0.10f, r * 0.14f, shapePaint)
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = alpha
        ringPaint.alpha = alpha
        shapePaint.alpha = alpha
        textPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        ringPaint.colorFilter = colorFilter
        shapePaint.colorFilter = colorFilter
        textPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * خلفية سينمائية فاخرة تتلون ديناميكياً بلون كل منصة (Netflix Red / HBO Purple / Disney Cyan-Blue / ...)
 */
class PlatformAmbientBackgroundDrawable(
    private val accentColor: Int,
    private val topTintColor: Int
) : Drawable() {
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val auroraPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat().coerceAtLeast(1f)
        val h = b.height().toFloat().coerceAtLeast(1f)

        basePaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(
                topTintColor,
                ColorUtils.blendARGB(Color.parseColor("#07080D"), topTintColor, 0.24f),
                Color.parseColor("#05060A"),
                Color.parseColor("#000000")
            ),
            floatArrayOf(0f, 0.24f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, basePaint)

        val radius = max(w, h) * 0.62f
        auroraPaint.shader = RadialGradient(
            w * 0.50f,
            h * 0.05f,
            radius,
            intArrayOf(
                ColorUtils.setAlphaComponent(accentColor, 115),
                ColorUtils.setAlphaComponent(accentColor, 34),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h * 0.65f, auroraPaint)
    }

    override fun setAlpha(alpha: Int) {
        basePaint.alpha = alpha
        auroraPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        basePaint.colorFilter = colorFilter
        auroraPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/**
 * صف المنصات الدائرية أسفل بانر الصفحة الرئيسية (مطابق 100% للصورة الأولى + دعم Android TV D-Pad)
 */
class StreamingPlatformsRowAdapter(
    private val platforms: List<StreamingPlatform>,
    private val onPlatformClick: (StreamingPlatform) -> Unit
) : RecyclerView.Adapter<StreamingPlatformsRowAdapter.VH>() {

    class VH(
        val root: LinearLayout,
        val logoView: ImageView,
        val labelView: TextView
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fontReg = runCatching { ResourcesCompat.getFont(ctx, R.font.product_sans_egular) }.getOrNull()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            layoutParams = RecyclerView.LayoutParams(dp(74), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            }
        }

        val logoView = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
        }

        val labelView = TextView(ctx).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11.5f
            typeface = fontReg ?: Typeface.DEFAULT
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(7)
            }
        }

        root.addView(logoView)
        root.addView(labelView)
        AnimUtils.attachPressBounce(root)
        DeviceDisplayUtils.attachTvFocusEffect(
            view = root,
            scaleOnFocus = 1.08f,
            cornerRadiusDp = 16f,
            makeFocusable = true
        )
        return VH(root, logoView, labelView)
    }

    override fun getItemCount(): Int = platforms.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val platform = platforms[position]
        val fontBold = runCatching { ResourcesCompat.getFont(holder.itemView.context, R.font.product_sans_bold) }.getOrNull()
        holder.logoView.setImageDrawable(PlatformCircleDrawable(platform, fontBold))
        holder.labelView.text = platform.shortLabel
        holder.root.setOnClickListener { onPlatformClick(platform) }
    }
}

/**
 * بطاقة البوستر داخل صفحة المنصة (مطابقة 100% للصورة الثانية: تقييم ★ أعلى اليمين + عنوان أسفل اليسار)
 */
private class PlatformPosterGridAdapter(
    private val items: List<VodItem>,
    private val accentColor: Int,
    private val onClick: (VodItem) -> Unit
) : RecyclerView.Adapter<PlatformPosterGridAdapter.VH>() {

    class VH(
        val card: CardView,
        val ivPoster: ImageView,
        val tvRating: TextView,
        val tvTitle: TextView
    ) : RecyclerView.ViewHolder(card)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ctx = parent.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fontBold = runCatching { ResourcesCompat.getFont(ctx, R.font.product_sans_bold) }.getOrNull()

        val card = CardView(ctx).apply {
            radius = 13f * d
            cardElevation = 3f * d
            setCardBackgroundColor(Color.parseColor("#141720"))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(186)
            ).apply {
                setMargins(dp(4.5f.toInt()), dp(5), dp(4.5f.toInt()), dp(5))
            }
        }

        val frame = FrameLayout(ctx).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val ivPoster = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val bottomScrim = View(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.parseColor("#8C000000"),
                    Color.parseColor("#E6000000")
                )
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(86),
                Gravity.BOTTOM
            )
        }

        val tvRating = TextView(ctx).apply {
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 10.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 7f * d
                setColor(Color.parseColor("#C2080A10"))
            }
            setPadding(dp(7), dp(3), dp(7), dp(3))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                setMargins(dp(6), dp(6), dp(6), dp(6))
            }
        }

        val tvTitle = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.START
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                setMargins(dp(8), 0, dp(8), dp(8))
            }
        }

        frame.addView(ivPoster)
        frame.addView(bottomScrim)
        frame.addView(tvRating)
        frame.addView(tvTitle)
        card.addView(frame)

        AnimUtils.attachPressBounce(card)
        DeviceDisplayUtils.attachTvFocusEffect(
            view = card,
            scaleOnFocus = 1.05f,
            cornerRadiusDp = 13f,
            makeFocusable = true
        )
        return VH(card, ivPoster, tvRating, tvTitle)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val vod = items[position]
        val ctx = holder.itemView.context
        holder.tvTitle.text = vod.title
        holder.tvRating.text = "★ ${vod.rating.ifBlank { "7.5" }}"

        val placeholder = PrimeSkeletonHelper.createCardPlaceholderDrawable(
            ctx,
            if (vod.isSeries) PrimeSkeletonHelper.MediaSkeletonType.SERIES
            else PrimeSkeletonHelper.MediaSkeletonType.MOVIE
        )
        val thumbUrl = vod.posterUrl.replace("/w500/", "/w342/")
        Glide.with(ctx)
            .load(thumbUrl)
            .diskCacheStrategy(DiskCacheStrategy.ALL)
            .placeholder(placeholder)
            .error(placeholder)
            .transition(DrawableTransitionOptions.withCrossFade(180))
            .centerCrop()
            .into(holder.ivPoster)

        holder.card.setOnClickListener { onClick(vod) }
    }
}

/**
 * فتح شاشة المنصة الكاملة (مطابقة 100% للصورة الثانية) مع تلوين ديناميكي كامل بلون المنصة
 */
fun showStreamingPlatformHubDialog(
    ctx: Context,
    scope: CoroutineScope,
    platform: StreamingPlatform,
    onSelectVod: (VodItem) -> Unit
) {
    val d = ctx.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val fontBold = runCatching { ResourcesCompat.getFont(ctx, R.font.product_sans_bold) }.getOrNull()
    val fontReg = runCatching { ResourcesCompat.getFont(ctx, R.font.product_sans_egular) }.getOrNull()

    val dialog = Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.BLACK))

    val root = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = PlatformAmbientBackgroundDrawable(platform.accentColor, platform.ambientTopColor)
        layoutDirection = LocaleHelper.layoutDirection(ctx)
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    // 1. Top Header Bar: Circular Back Button + Platform Emblem + Brand Title
    val headerRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setPadding(dp(16), dp(14), dp(16), dp(10))
    }

    val btnBack = FrameLayout(ctx).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#24FFFFFF"))
            setStroke(dp(1), Color.parseColor("#29FFFFFF"))
        }
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_back_chevron)
            setColorFilter(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER)
        })
        setOnClickListener { dialog.dismiss() }
    }
    DeviceDisplayUtils.attachTvFocusEffect(btnBack, scaleOnFocus = 1.08f, cornerRadiusDp = 20f, makeFocusable = true)

    val ivLogo = ImageView(ctx).apply {
        setImageDrawable(PlatformCircleDrawable(platform, fontBold))
        layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            marginStart = dp(12)
        }
    }

    val tvBrandTitle = TextView(ctx).apply {
        text = platform.displayName
        setTextColor(Color.WHITE)
        textSize = 21f
        typeface = fontBold ?: Typeface.DEFAULT_BOLD
        letterSpacing = 0.03f
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(11)
        }
    }

    headerRow.addView(btnBack)
    headerRow.addView(ivLogo)
    headerRow.addView(tvBrandTitle)
    root.addView(headerRow)

    // 2. Rounded Search Pill (Search NETFLIX...)
    val searchPillBg = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 24f * d
        setColor(Color.parseColor("#1A1C24"))
        setStroke(dp(1), Color.parseColor("#33FFFFFF"))
    }
    val searchBar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = searchPillBg
        setPadding(dp(14), 0, dp(10), 0)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(46)
        ).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
            topMargin = dp(4)
        }
    }

    val ivSearch = ImageView(ctx).apply {
        setImageResource(R.drawable.ic_search)
        setColorFilter(Color.parseColor("#94A3B8"))
        layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(10) }
    }

    val etSearch = EditText(ctx).apply {
        hint = ctx.getString(R.string.platform_search_hint, platform.displayName)
        setHintTextColor(Color.parseColor("#8892A4"))
        setTextColor(Color.WHITE)
        textSize = 14f
        typeface = fontReg ?: Typeface.DEFAULT
        background = null
        setSingleLine(true)
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
    }

    val btnClearSearch = TextView(ctx).apply {
        text = "✕"
        setTextColor(Color.parseColor("#94A3B8"))
        textSize = 14f
        gravity = Gravity.CENTER
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
        setOnClickListener { etSearch.setText("") }
    }

    val searchSpinner = ProgressBar(ctx).apply {
        visibility = View.GONE
        indeterminateTintList = ColorStateList.valueOf(platform.accentColor)
        layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) }
    }

    searchBar.addView(ivSearch)
    searchBar.addView(etSearch)
    searchBar.addView(searchSpinner)
    searchBar.addView(btnClearSearch)
    root.addView(searchBar)

    etSearch.setOnFocusChangeListener { _, hasFocus ->
        searchPillBg.setStroke(
            dp(1),
            if (hasFocus) ColorUtils.setAlphaComponent(platform.accentColor, 220) else Color.parseColor("#33FFFFFF")
        )
    }

    // 3. Full-Width Equal Tabs: Series | Movies (Active Tab = Platform Signature Color)
    val tabsRow = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        weightSum = 2f
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(46)
        ).apply {
            marginStart = dp(16)
            marginEnd = dp(16)
            topMargin = dp(12)
            bottomMargin = dp(12)
        }
    }

    fun makeTabBg(isActive: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 12f * d
        if (isActive) {
            setColor(platform.accentColor)
        } else {
            setColor(Color.parseColor("#181A22"))
            setStroke(dp(1), Color.parseColor("#29FFFFFF"))
        }
    }

    val btnTabSeries = TextView(ctx).apply {
        text = ctx.getString(R.string.lib_series)
        textSize = 14.5f
        typeface = fontBold ?: Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(5)
        }
    }

    val btnTabMovies = TextView(ctx).apply {
        text = ctx.getString(R.string.lib_movies)
        textSize = 14.5f
        typeface = fontBold ?: Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(5)
        }
    }

    DeviceDisplayUtils.attachTvFocusEffect(btnTabSeries, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true)
    DeviceDisplayUtils.attachTvFocusEffect(btnTabMovies, scaleOnFocus = 1.03f, cornerRadiusDp = 12f, makeFocusable = true)
    tabsRow.addView(btnTabSeries)
    tabsRow.addView(btnTabMovies)
    root.addView(tabsRow)

    // 4. Content Grid + Empty State
    val gridContainer = FrameLayout(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }

    val spanCount = DeviceDisplayUtils.vodGridSpanCount(ctx)
    val gridLm = GridLayoutManager(ctx, spanCount)
    val rvGrid = RecyclerView(ctx).apply {
        layoutManager = gridLm
        clipToPadding = false
        setPadding(dp(11), dp(2), dp(11), dp(28))
        overScrollMode = View.OVER_SCROLL_NEVER
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
    }

    val tvEmpty = TextView(ctx).apply {
        text = ctx.getString(R.string.platform_no_results)
        setTextColor(Color.parseColor("#94A3B8"))
        textSize = 14f
        typeface = fontBold ?: Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        visibility = View.GONE
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
    }

    gridContainer.addView(rvGrid)
    gridContainer.addView(tvEmpty)
    root.addView(gridContainer)

    // State
    var isSeriesTab = true
    var currentPage = 1
    var isLoading = false
    var isSearchActive = false
    var loadJob: Job? = null
    var searchJob: Job? = null
    val displayedItems = mutableListOf<VodItem>()
    val loadedCatalogItems = mutableListOf<VodItem>()

    val posterAdapter = PlatformPosterGridAdapter(displayedItems, platform.accentColor) { vod ->
        PrimeVodExtractor.prefetchForVod(vod)
        onSelectVod(vod)
    }

    fun updateTabsStyle() {
        btnTabSeries.background = makeTabBg(isSeriesTab)
        btnTabSeries.setTextColor(if (isSeriesTab) platform.activeTabTextColor else Color.parseColor("#E2E8F0"))
        btnTabMovies.background = makeTabBg(!isSeriesTab)
        btnTabMovies.setTextColor(if (!isSeriesTab) platform.activeTabTextColor else Color.parseColor("#E2E8F0"))
    }

    fun loadFirstPage() {
        loadJob?.cancel()
        searchJob?.cancel()
        isSearchActive = false
        isLoading = true
        currentPage = 1
        displayedItems.clear()
        loadedCatalogItems.clear()
        tvEmpty.visibility = View.GONE
        searchSpinner.visibility = View.GONE

        rvGrid.adapter = PrimeSkeletonHelper.VodSkeletonAdapter(
            itemCountToShow = 12,
            isGrid = true,
            isSeries = isSeriesTab
        )

        loadJob = scope.launch {
            val page1 = OttRepository.fetchPlatformCatalogPage(
                platformId = platform.id,
                isSeries = isSeriesTab,
                page = 1,
                networkIds = platform.tmdbNetworkIds,
                providerIds = platform.tmdbProviderIds,
                watchRegion = platform.watchRegion,
                useProviderOnlyForTv = platform.useProviderOnlyForTv,
                excludeTalkAndKids = platform.excludeTalkAndKids,
                minVoteCount = platform.minVoteCount
            )
            if (!dialog.isShowing) return@launch

            rvGrid.adapter = posterAdapter
            loadedCatalogItems.addAll(page1)
            displayedItems.addAll(page1)
            posterAdapter.notifyDataSetChanged()
            currentPage = 2
            isLoading = false
            tvEmpty.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE

            // تسخين الصفحة الثانية تلقائياً لتصفح سلس بدون توقف
            if (page1.isNotEmpty() && !isSearchActive) {
                val page2 = OttRepository.fetchPlatformCatalogPage(
                    platformId = platform.id,
                    isSeries = isSeriesTab,
                    page = 2,
                    networkIds = platform.tmdbNetworkIds,
                    providerIds = platform.tmdbProviderIds,
                    watchRegion = platform.watchRegion,
                    useProviderOnlyForTv = platform.useProviderOnlyForTv,
                    excludeTalkAndKids = platform.excludeTalkAndKids,
                    minVoteCount = platform.minVoteCount
                ).filter { n -> loadedCatalogItems.none { it.id == n.id } }
                if (dialog.isShowing && !isSearchActive && page2.isNotEmpty()) {
                    val start = displayedItems.size
                    loadedCatalogItems.addAll(page2)
                    displayedItems.addAll(page2)
                    posterAdapter.notifyItemRangeInserted(start, page2.size)
                    currentPage = 3
                }
            }
        }
    }

    fun loadNextPage() {
        if (isLoading || isSearchActive) return
        isLoading = true
        val targetPage = currentPage
        loadJob = scope.launch {
            val more = OttRepository.fetchPlatformCatalogPage(
                platformId = platform.id,
                isSeries = isSeriesTab,
                page = targetPage,
                networkIds = platform.tmdbNetworkIds,
                providerIds = platform.tmdbProviderIds,
                watchRegion = platform.watchRegion,
                useProviderOnlyForTv = platform.useProviderOnlyForTv,
                excludeTalkAndKids = platform.excludeTalkAndKids,
                minVoteCount = platform.minVoteCount
            ).filter { n -> loadedCatalogItems.none { it.id == n.id } }

            if (dialog.isShowing && !isSearchActive && more.isNotEmpty()) {
                val start = displayedItems.size
                loadedCatalogItems.addAll(more)
                displayedItems.addAll(more)
                posterAdapter.notifyItemRangeInserted(start, more.size)
                currentPage = targetPage + 1
            }
            isLoading = false
        }
    }

    fun runScopedSearch(query: String) {
        val clean = query.trim()
        searchJob?.cancel()
        if (clean.isEmpty()) {
            isSearchActive = false
            searchSpinner.visibility = View.GONE
            displayedItems.clear()
            displayedItems.addAll(loadedCatalogItems)
            rvGrid.adapter = posterAdapter
            posterAdapter.notifyDataSetChanged()
            tvEmpty.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE
            return
        }

        isSearchActive = true
        // تصفية فورية في 0ms من العناصر المحملة ثم تعزيزها بنتائج TMDB الموثّقة لنفس المنصة
        val instantLocal = loadedCatalogItems.filter { it.title.contains(clean, ignoreCase = true) }
        displayedItems.clear()
        displayedItems.addAll(instantLocal)
        rvGrid.adapter = posterAdapter
        posterAdapter.notifyDataSetChanged()
        tvEmpty.visibility = View.GONE

        if (clean.length < 2) {
            searchSpinner.visibility = View.GONE
            tvEmpty.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE
            return
        }

        searchSpinner.visibility = View.VISIBLE
        searchJob = scope.launch {
            delay(320L)
            val verified = OttRepository.searchPlatformCatalog(
                query = clean,
                platformId = platform.id,
                isSeries = isSeriesTab,
                networkIds = platform.tmdbNetworkIds,
                providerIds = platform.tmdbProviderIds,
                watchRegion = platform.watchRegion,
                alreadyLoaded = loadedCatalogItems
            )
            if (!dialog.isShowing || etSearch.text?.toString()?.trim() != clean) return@launch
            searchSpinner.visibility = View.GONE
            displayedItems.clear()
            displayedItems.addAll(verified)
            posterAdapter.notifyDataSetChanged()
            tvEmpty.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    btnTabSeries.setOnClickListener {
        if (!isSeriesTab) {
            isSeriesTab = true
            etSearch.setText("")
            updateTabsStyle()
            loadFirstPage()
        }
    }

    btnTabMovies.setOnClickListener {
        if (isSeriesTab) {
            isSeriesTab = false
            etSearch.setText("")
            updateTabsStyle()
            loadFirstPage()
        }
    }

    etSearch.doAfterTextChanged { text ->
        val q = text?.toString().orEmpty()
        btnClearSearch.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
        runScopedSearch(q)
    }

    etSearch.setOnEditorActionListener { _, actionId, event ->
        if (actionId == EditorInfo.IME_ACTION_SEARCH || (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER)) {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(etSearch.windowToken, 0)
            runScopedSearch(etSearch.text?.toString().orEmpty())
            true
        } else false
    }

    rvGrid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy > 0 && !isSearchActive) {
                val total = gridLm.itemCount
                val lastVisible = gridLm.findLastVisibleItemPosition()
                if (lastVisible >= total - 6) {
                    loadNextPage()
                }
            }
        }
    })

    dialog.setOnDismissListener {
        loadJob?.cancel()
        searchJob?.cancel()
    }

    dialog.setContentView(root)
    dialog.window?.apply {
        setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        statusBarColor = Color.TRANSPARENT
        navigationBarColor = Color.BLACK
        WindowCompat.setDecorFitsSystemWindows(this, false)
    }
    ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        v.setPadding(0, bars.top, 0, max(bars.bottom, ime.bottom))
        insets
    }

    updateTabsStyle()
    dialog.show()
    loadFirstPage()
}
