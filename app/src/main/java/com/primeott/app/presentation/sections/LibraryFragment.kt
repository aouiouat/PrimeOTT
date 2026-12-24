package com.primeott.app.presentation.sections

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.fragment.app.Fragment
import com.primeott.app.R

/**
 * LibraryFragment - يدمج شاشتي الأفلام والمسلسلات (VodFragment) داخل تبويب getString(R.string.nav_library_title) مع الإبقاء على الشاشتين كاملتين.
 */
class LibraryFragment : Fragment() {

    private var showingSeries = false
    private lateinit var tabMovies: TextView
    private lateinit var tabSeries: TextView
    private val containerId = View.generateViewId()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val fontBold = runCatching { ResourcesCompat.getFont(ctx, R.font.product_sans_bold) }.getOrNull()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = com.primeott.app.presentation.common.LocaleHelper.layoutDirection(ctx)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Segmented Switcher (Movies | Series) using existing theme chips
        val switcherBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        tabMovies = TextView(ctx).apply {
            text = getString(R.string.lib_movies)
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply { marginEnd = dp(8) }
            setOnClickListener { selectTab(series = false) }
        }

        tabSeries = TextView(ctx).apply {
            text = getString(R.string.lib_series)
            textSize = 13f
            typeface = fontBold ?: Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
            setOnClickListener { selectTab(series = true) }
        }

        switcherBar.addView(tabMovies)
        switcherBar.addView(tabSeries)
        root.addView(switcherBar)

        val contentFrame = FrameLayout(ctx).apply {
            id = containerId
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(contentFrame)

        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        showingSeries = savedInstanceState?.getBoolean("showing_series", false) ?: false
        selectTab(showingSeries)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("showing_series", showingSeries)
    }

    private fun selectTab(series: Boolean) {
        showingSeries = series
        tabMovies.setBackgroundResource(if (!series) R.drawable.wt_bg_chip_active else R.drawable.wt_bg_chip_inactive)
        tabMovies.setTextColor(if (!series) Color.WHITE else Color.parseColor("#C2CCDC"))
        tabSeries.setBackgroundResource(if (series) R.drawable.wt_bg_chip_active else R.drawable.wt_bg_chip_inactive)
        tabSeries.setTextColor(if (series) Color.WHITE else Color.parseColor("#C2CCDC"))

        val targetTag = if (series) "LIB_SERIES" else "LIB_MOVIES"
        val otherTag = if (series) "LIB_MOVIES" else "LIB_SERIES"

        val tx = childFragmentManager.beginTransaction()
        childFragmentManager.findFragmentByTag(otherTag)?.let { tx.hide(it) }
        var target = childFragmentManager.findFragmentByTag(targetTag)
        if (target == null) {
            target = VodFragment.newInstance(series)
            tx.add(containerId, target, targetTag)
        } else {
            tx.show(target)
        }
        tx.commitNowAllowingStateLoss()
    }
}
