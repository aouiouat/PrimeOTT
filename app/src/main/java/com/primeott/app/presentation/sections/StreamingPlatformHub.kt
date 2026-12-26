package com.primeott.app.presentation.sections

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
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.primeott.app.R
import com.primeott.app.data.repository.OttRepository
import com.primeott.app.data.repository.PrimeVodExtractor
import com.primeott.app.databinding.ActivityStreamingPlatformBinding
import com.primeott.app.domain.model.VodItem
import com.primeott.app.presentation.common.AnimUtils
import com.primeott.app.presentation.common.DeviceDisplayUtils
import com.primeott.app.presentation.common.LocaleHelper
import com.primeott.app.presentation.detail.ContentDetailActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * StreamingPlatform — تعريف منصات البث العالمية بشعاراتها الرسمية الأصلية (TMDB) وألوان هويتها
 */
data class StreamingPlatform(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    @DrawableRes val logoResId: Int,
    val accentColor: Int,
    val ambientTopColor: Int,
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
            logoResId = R.drawable.ic_platform_netflix,
            accentColor = Color.parseColor("#E50914"),
            ambientTopColor = Color.parseColor("#5C070D"),
            tmdbNetworkIds = "213",
            tmdbProviderIds = "8",
            watchRegion = "US",
            minVoteCount = 30
        ),
        StreamingPlatform(
            id = "hbomax",
            displayName = "HBO Max",
            shortLabel = "HBO Max",
            logoResId = R.drawable.ic_platform_hbomax,
            accentColor = Color.parseColor("#7C3AED"),
            ambientTopColor = Color.parseColor("#35106B"),
            tmdbNetworkIds = "49|3186",
            tmdbProviderIds = "1899|384",
            watchRegion = "US",
            minVoteCount = 20
        ),
        StreamingPlatform(
            id = "disney",
            displayName = "Disney+",
            shortLabel = "Disney+",
            logoResId = R.drawable.ic_platform_disney,
            accentColor = Color.parseColor("#0EA5E9"),
            ambientTopColor = Color.parseColor("#053A54"),
            tmdbNetworkIds = "2739",
            tmdbProviderIds = "337",
            watchRegion = "US",
            minVoteCount = 15
        ),
        StreamingPlatform(
            id = "prime",
            displayName = "Prime Video",
            shortLabel = "Prime",
            logoResId = R.drawable.ic_platform_prime,
            accentColor = Color.parseColor("#00A8E1"),
            ambientTopColor = Color.parseColor("#04375C"),
            tmdbNetworkIds = "1024",
            tmdbProviderIds = "9|119",
            watchRegion = "US",
            minVoteCount = 15
        ),
        StreamingPlatform(
            id = "appletv",
            displayName = "Apple TV+",
            shortLabel = "Apple TV+",
            logoResId = R.drawable.ic_platform_appletv,
            accentColor = Color.parseColor("#E2E8F0"),
            ambientTopColor = Color.parseColor("#2B303B"),
            activeTabTextColor = Color.parseColor("#090B10"),
            tmdbNetworkIds = "2552",
            tmdbProviderIds = "350",
            watchRegion = "US",
            minVoteCount = 10
        ),
        StreamingPlatform(
            id = "paramount",
            displayName = "Paramount+",
            shortLabel = "Paramount+",
            logoResId = R.drawable.ic_platform_paramount,
            accentColor = Color.parseColor("#0064FF"),
            ambientTopColor = Color.parseColor("#05286B"),
            tmdbNetworkIds = "4330",
            tmdbProviderIds = "531|2303|582|1853",
            watchRegion = "US",
            minVoteCount = 10
        ),
        StreamingPlatform(
            id = "hulu",
            displayName = "Hulu",
            shortLabel = "Hulu",
            logoResId = R.drawable.ic_platform_hulu,
            accentColor = Color.parseColor("#1CE783"),
            ambientTopColor = Color.parseColor("#084228"),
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
            logoResId = R.drawable.ic_platform_shahid,
            accentColor = Color.parseColor("#00C896"),
            ambientTopColor = Color.parseColor("#053E30"),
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
            logoResId = R.drawable.ic_platform_crunchyroll,
            accentColor = Color.parseColor("#F47521"),
            ambientTopColor = Color.parseColor("#572407"),
            tmdbNetworkIds = "1112",
            tmdbProviderIds = "283",
            watchRegion = "US",
            useProviderOnlyForTv = true,
            excludeTalkAndKids = true,
            minVoteCount = 10
        )
    )

    fun findById(id: String?): StreamingPlatform =
        allPlatforms.firstOrNull { it.id == id } ?: allPlatforms.first()
}

/**
 * خلفية سوداء فاخرة تتلاشى بسلاسة من لون المنصة في الأعلى إلى الأسود الخالص #000000 (مطابقة للصورة المرجعية)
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
                ColorUtils.blendARGB(Color.BLACK, topTintColor, 0.34f),
                Color.parseColor("#060608"),
                Color.BLACK
            ),
            floatArrayOf(0f, 0.16f, 0.34f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, basePaint)

        val radius = max(w, h) * 0.56f
        auroraPaint.shader = RadialGradient(
            w * 0.50f,
            h * 0.04f,
            radius,
            intArrayOf(
                ColorUtils.setAlphaComponent(accentColor, 92),
                ColorUtils.setAlphaComponent(accentColor, 22),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h * 0.48f, auroraPaint)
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
 * صف المنصات الدائرية أسفل بانر الصفحة الرئيسية بشعاراتها الأصلية الحقيقية من TMDB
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
        holder.logoView.setImageResource(platform.logoResId)
        holder.labelView.text = platform.shortLabel
        holder.root.setOnClickListener { onPlatformClick(platform) }
    }
}

/**
 * بطاقة بوستر بنسبة أبعاد سينمائية 2:3 مضبوطة تلقائياً لعرض الشاشة (مطابقة 100% للصورة الثانية)
 */
private class PlatformPosterGridAdapter(
    private val items: List<VodItem>,
    private val spanCount: Int,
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

        val parentW = (parent.measuredWidth.takeIf { it > 0 } ?: ctx.resources.displayMetrics.widthPixels)
        val availW = (parentW - dp(20) - (spanCount * dp(10))).coerceAtLeast(dp(240))
        val colW = availW / spanCount.coerceAtLeast(1)
        val cardH = (colW * 1.48f).toInt().coerceIn(dp(165), dp(270))

        val card = CardView(ctx).apply {
            radius = 12f * d
            cardElevation = 2f * d
            setCardBackgroundColor(Color.parseColor("#101014"))
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                cardH
            ).apply {
                setMargins(dp(5), dp(5), dp(5), dp(5))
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
                    Color.parseColor("#7A000000"),
                    Color.parseColor("#E8000000")
                )
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(88),
                Gravity.BOTTOM
            )
        }

        val tvRating = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 7f * d
                setColor(Color.parseColor("#CC090A0E"))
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
            cornerRadiusDp = 12f,
            makeFocusable = true
        )
        return VH(card, ivPoster, tvRating, tvTitle)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val vod = items[position]
        val ctx = holder.itemView.context
        holder.tvTitle.text = vod.title

        val score = vod.rating.ifBlank { "7.5" }
        val ratingSpan = SpannableString("★ $score").apply {
            setSpan(ForegroundColorSpan(Color.parseColor("#FBBF24")), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        holder.tvRating.text = ratingSpan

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
            .transition(DrawableTransitionOptions.withCrossFade(160))
            .centerCrop()
            .into(holder.ivPoster)

        holder.card.setOnClickListener { onClick(vod) }
    }
}

/**
 * شاشة المنصة الحقيقية بملء الشاشة الكامل (Edge-to-Edge Activity — مطابقة 100% للصورة الثانية)
 */
class StreamingPlatformActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_PLATFORM_ID = "extra_platform_id"

        fun createIntent(context: Context, platformId: String): Intent {
            return Intent(context, StreamingPlatformActivity::class.java).apply {
                putExtra(EXTRA_PLATFORM_ID, platformId)
            }
        }
    }

    private lateinit var binding: ActivityStreamingPlatformBinding
    private lateinit var platform: StreamingPlatform

    private var isSeriesTab = true
    private var currentPage = 1
    private var isLoading = false
    private var isSearchActive = false
    private var loadJob: Job? = null
    private var searchJob: Job? = null

    private val displayedItems = mutableListOf<VodItem>()
    private val loadedCatalogItems = mutableListOf<VodItem>()
    private lateinit var posterAdapter: PlatformPosterGridAdapter
    private lateinit var gridLm: GridLayoutManager

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.applyLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        platform = StreamingPlatformsCatalog.findById(intent.getStringExtra(EXTRA_PLATFORM_ID))

        // ملء الشاشة الكامل Edge-to-Edge بدون أي قص أو هوامش مكسورة على جميع الهواتف والتلفاز
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.BLACK
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        binding = ActivityStreamingPlatformBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        binding.platformRoot.layoutDirection = LocaleHelper.layoutDirection(this)
        binding.platformRoot.background =
            PlatformAmbientBackgroundDrawable(platform.accentColor, platform.ambientTopColor)

        ViewCompat.setOnApplyWindowInsetsListener(binding.platformRoot) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, max(bars.bottom, ime.bottom))
            insets
        }

        // 1. Header
        binding.btnPlatformBack.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#24FFFFFF"))
            setStroke(dp(1), Color.parseColor("#29FFFFFF"))
        }
        binding.btnPlatformBack.setOnClickListener { finish() }
        DeviceDisplayUtils.attachTvFocusEffect(binding.btnPlatformBack, 1.08f, 20f, true)

        binding.ivPlatformLogo.setImageResource(platform.logoResId)
        binding.tvPlatformTitle.text = platform.displayName

        // 2. Search bar
        val searchPillBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 23f * d
            setColor(Color.parseColor("#14FFFFFF"))
            setStroke(dp(1), Color.parseColor("#2EFFFFFF"))
        }
        binding.platformSearchBar.background = searchPillBg
        binding.etPlatformSearch.hint = getString(R.string.platform_search_hint, platform.displayName)
        binding.pbPlatformSearch.indeterminateTintList = ColorStateList.valueOf(platform.accentColor)

        binding.etPlatformSearch.setOnFocusChangeListener { _, hasFocus ->
            searchPillBg.setStroke(
                dp(1),
                if (hasFocus) ColorUtils.setAlphaComponent(platform.accentColor, 225)
                else Color.parseColor("#2EFFFFFF")
            )
        }

        // 3. Tabs
        DeviceDisplayUtils.attachTvFocusEffect(binding.btnTabPlatformSeries, 1.03f, 13f, true)
        DeviceDisplayUtils.attachTvFocusEffect(binding.btnTabPlatformMovies, 1.03f, 13f, true)

        // 4. Responsive Grid (3 cols on phone, 4/5/6 on tablet & TV)
        val spanCount = DeviceDisplayUtils.vodGridSpanCount(this)
        gridLm = GridLayoutManager(this, spanCount)
        binding.rvPlatformGrid.layoutManager = gridLm
        posterAdapter = PlatformPosterGridAdapter(displayedItems, spanCount) { vod ->
            PrimeVodExtractor.prefetchForVod(vod)
            startActivity(Intent(this, ContentDetailActivity::class.java).apply {
                putExtra(ContentDetailActivity.EXTRA_VOD, vod)
            })
        }

        binding.btnTabPlatformSeries.setOnClickListener {
            if (!isSeriesTab) {
                isSeriesTab = true
                if (!binding.etPlatformSearch.text.isNullOrEmpty()) binding.etPlatformSearch.setText("")
                updateTabsStyle()
                loadFirstPage()
            }
        }

        binding.btnTabPlatformMovies.setOnClickListener {
            if (isSeriesTab) {
                isSeriesTab = false
                if (!binding.etPlatformSearch.text.isNullOrEmpty()) binding.etPlatformSearch.setText("")
                updateTabsStyle()
                loadFirstPage()
            }
        }

        binding.btnPlatformClearSearch.setOnClickListener {
            binding.etPlatformSearch.setText("")
        }

        binding.etPlatformSearch.doAfterTextChanged { text ->
            val q = text?.toString().orEmpty()
            binding.btnPlatformClearSearch.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
            runScopedSearch(q)
        }

        binding.etPlatformSearch.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER)
            ) {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(binding.etPlatformSearch.windowToken, 0)
                runScopedSearch(binding.etPlatformSearch.text?.toString().orEmpty())
                true
            } else false
        }

        binding.rvPlatformGrid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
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

        updateTabsStyle()
        loadFirstPage()
    }

    private fun makeTabBg(isActive: Boolean): GradientDrawable {
        val d = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 13f * d
            if (isActive) {
                setColor(platform.accentColor)
            } else {
                setColor(Color.parseColor("#141418"))
                setStroke((1f * d).toInt(), Color.parseColor("#29FFFFFF"))
            }
        }
    }

    private fun updateTabsStyle() {
        binding.btnTabPlatformSeries.background = makeTabBg(isSeriesTab)
        binding.btnTabPlatformSeries.setTextColor(
            if (isSeriesTab) platform.activeTabTextColor else Color.parseColor("#E2E8F0")
        )
        binding.btnTabPlatformMovies.background = makeTabBg(!isSeriesTab)
        binding.btnTabPlatformMovies.setTextColor(
            if (!isSeriesTab) platform.activeTabTextColor else Color.parseColor("#E2E8F0")
        )
    }

    private fun loadFirstPage() {
        loadJob?.cancel()
        searchJob?.cancel()
        isSearchActive = false
        isLoading = true
        currentPage = 1
        displayedItems.clear()
        loadedCatalogItems.clear()
        binding.tvPlatformEmpty.visibility = View.GONE
        binding.pbPlatformSearch.visibility = View.GONE

        binding.rvPlatformGrid.adapter = PrimeSkeletonHelper.VodSkeletonAdapter(
            itemCountToShow = 12,
            isGrid = true,
            isSeries = isSeriesTab
        )

        loadJob = lifecycleScope.launch {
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
            if (isFinishing || isDestroyed) return@launch

            binding.rvPlatformGrid.adapter = posterAdapter
            loadedCatalogItems.addAll(page1)
            displayedItems.addAll(page1)
            posterAdapter.notifyDataSetChanged()
            currentPage = 2
            isLoading = false
            binding.tvPlatformEmpty.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE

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
                if (!isFinishing && !isDestroyed && !isSearchActive && page2.isNotEmpty()) {
                    val start = displayedItems.size
                    loadedCatalogItems.addAll(page2)
                    displayedItems.addAll(page2)
                    posterAdapter.notifyItemRangeInserted(start, page2.size)
                    currentPage = 3
                }
            }
        }
    }

    private fun loadNextPage() {
        if (isLoading || isSearchActive) return
        isLoading = true
        val targetPage = currentPage
        loadJob = lifecycleScope.launch {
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

            if (!isFinishing && !isDestroyed && !isSearchActive && more.isNotEmpty()) {
                val start = displayedItems.size
                loadedCatalogItems.addAll(more)
                displayedItems.addAll(more)
                posterAdapter.notifyItemRangeInserted(start, more.size)
                currentPage = targetPage + 1
            }
            isLoading = false
        }
    }

    private fun runScopedSearch(query: String) {
        val clean = query.trim()
        searchJob?.cancel()
        if (clean.isEmpty()) {
            isSearchActive = false
            binding.pbPlatformSearch.visibility = View.GONE
            displayedItems.clear()
            displayedItems.addAll(loadedCatalogItems)
            binding.rvPlatformGrid.adapter = posterAdapter
            posterAdapter.notifyDataSetChanged()
            binding.tvPlatformEmpty.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE
            return
        }

        isSearchActive = true
        val instantLocal = loadedCatalogItems.filter { it.title.contains(clean, ignoreCase = true) }
        displayedItems.clear()
        displayedItems.addAll(instantLocal)
        binding.rvPlatformGrid.adapter = posterAdapter
        posterAdapter.notifyDataSetChanged()
        binding.tvPlatformEmpty.visibility = View.GONE

        if (clean.length < 2) {
            binding.pbPlatformSearch.visibility = View.GONE
            binding.tvPlatformEmpty.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE
            return
        }

        binding.pbPlatformSearch.visibility = View.VISIBLE
        searchJob = lifecycleScope.launch {
            delay(300L)
            val verified = OttRepository.searchPlatformCatalog(
                query = clean,
                platformId = platform.id,
                isSeries = isSeriesTab,
                networkIds = platform.tmdbNetworkIds,
                providerIds = platform.tmdbProviderIds,
                watchRegion = platform.watchRegion,
                alreadyLoaded = loadedCatalogItems
            )
            if (isFinishing || isDestroyed || binding.etPlatformSearch.text?.toString()?.trim() != clean) {
                return@launch
            }
            binding.pbPlatformSearch.visibility = View.GONE
            displayedItems.clear()
            displayedItems.addAll(verified)
            posterAdapter.notifyDataSetChanged()
            binding.tvPlatformEmpty.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE
        }
    }
}
