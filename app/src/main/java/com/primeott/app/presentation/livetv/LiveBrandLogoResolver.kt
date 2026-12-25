package com.primeott.app.presentation.livetv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.content.res.ResourcesCompat
import com.primeott.app.R
import java.util.Locale
import kotlin.math.min

/**
 * LiveBrandLogoResolver — يولّد شعارات دائرية/مربّعة فخمة وواضحة تلقائياً لكل باقة وقناة
 * عندما يكون شعار البانل فارغاً (beIN, 4K HDR, Canal+, Shahid, MBC, OSN, Rotana, StarzPlay, ...).
 */
object LiveBrandLogoResolver {

    private data class BrandSpec(
        val topText: String,
        val bottomText: String,
        val bgStart: Int,
        val bgEnd: Int,
        val textColor: Int = Color.WHITE,
        val subColor: Int = Color.parseColor("#E2E8F0"),
        val ringColor: Int = Color.parseColor("#30FFFFFF"),
        val isSquareBadge: Boolean = false
    )

    fun createCategoryBadge(context: Context, categoryName: String): Drawable {
        val spec = resolveCategorySpec(categoryName)
        return BrandBadgeDrawable(context, spec)
    }

    fun createChannelBadge(context: Context, channelName: String): Drawable {
        val spec = resolveChannelSpec(channelName)
        return BrandBadgeDrawable(context, spec)
    }

    private fun resolveCategorySpec(raw: String): BrandSpec {
        val u = raw.uppercase(Locale.ROOT).trim()
        return when {
            u.contains("4K") || u.contains("HDR") || u.contains("UHD") -> BrandSpec(
                topText = "4K", bottomText = "HDR",
                bgStart = Color.parseColor("#2A1D06"), bgEnd = Color.parseColor("#110B03"),
                textColor = Color.parseColor("#FACC15"), subColor = Color.parseColor("#FDE047"),
                ringColor = Color.parseColor("#B8860B"), isSquareBadge = true
            )
            u.contains("BEIN") && u.contains("PRIME") -> BrandSpec(
                topText = "beIN", bottomText = "PRIME",
                bgStart = Color.parseColor("#FFFFFF"), bgEnd = Color.parseColor("#F1F5F9"),
                textColor = Color.parseColor("#B91C1C"), subColor = Color.parseColor("#DC2626"),
                ringColor = Color.parseColor("#E50914")
            )
            u.contains("BEIN") && u.contains("FRANCE") -> BrandSpec(
                topText = "beIN", bottomText = "FR",
                bgStart = Color.parseColor("#5B21B6"), bgEnd = Color.parseColor("#2E1065"),
                ringColor = Color.parseColor("#A78BFA")
            )
            u.contains("BEIN") && u.contains("ENTERTAINMENT") -> BrandSpec(
                topText = "beIN", bottomText = "ENT",
                bgStart = Color.parseColor("#7E22CE"), bgEnd = Color.parseColor("#3B0764"),
                ringColor = Color.parseColor("#C084FC")
            )
            u.contains("BEIN") -> BrandSpec(
                topText = "beIN", bottomText = "SPORTS",
                bgStart = Color.parseColor("#6D28D9"), bgEnd = Color.parseColor("#3B0764"),
                ringColor = Color.parseColor("#8B5CF6")
            )
            u.contains("THAMANYA") -> BrandSpec(
                topText = "8", bottomText = "SPORT",
                bgStart = Color.parseColor("#18181B"), bgEnd = Color.parseColor("#09090B"),
                textColor = Color.parseColor("#FACC15"), subColor = Color.WHITE,
                ringColor = Color.parseColor("#EAB308")
            )
            u.contains("SHAHID") -> BrandSpec(
                topText = "SH", bottomText = "SPORT",
                bgStart = Color.parseColor("#00C896"), bgEnd = Color.parseColor("#047857"),
                textColor = Color.WHITE, ringColor = Color.parseColor("#34D399")
            )
            u.contains("STARZ") || u.contains("AD SPORT") -> BrandSpec(
                topText = "AD", bottomText = "STARZ",
                bgStart = Color.parseColor("#EA580C"), bgEnd = Color.parseColor("#7C2D12"),
                ringColor = Color.parseColor("#FB923C")
            )
            u.contains("CANAL+") && u.contains("AFRICA") -> BrandSpec(
                topText = "C+", bottomText = "AF",
                bgStart = Color.parseColor("#141418"), bgEnd = Color.parseColor("#050507"),
                textColor = Color.WHITE, subColor = Color.parseColor("#E50914"),
                ringColor = Color.parseColor("#FFFFFF"), isSquareBadge = true
            )
            u.contains("CANAL+") -> BrandSpec(
                topText = "CANAL+", bottomText = "FR",
                bgStart = Color.parseColor("#141418"), bgEnd = Color.parseColor("#050507"),
                textColor = Color.WHITE, subColor = Color.parseColor("#CBD5E1"),
                ringColor = Color.parseColor("#E2E8F0"), isSquareBadge = true
            )
            u.contains("MBC") -> BrandSpec(
                topText = "mbc", bottomText = "HD",
                bgStart = Color.parseColor("#0284C7"), bgEnd = Color.parseColor("#0C4A6E"),
                ringColor = Color.parseColor("#38BDF8")
            )
            u.contains("OSN") -> BrandSpec(
                topText = "OSN", bottomText = "+",
                bgStart = Color.parseColor("#E11D48"), bgEnd = Color.parseColor("#881337"),
                ringColor = Color.parseColor("#FB7185")
            )
            u.contains("ROTANA") -> BrandSpec(
                topText = "ROT", bottomText = "TV",
                bgStart = Color.parseColor("#15803D"), bgEnd = Color.parseColor("#052E16"),
                ringColor = Color.parseColor("#4ADE80")
            )
            u.contains("NILESAT") -> BrandSpec(
                topText = "NILE", bottomText = "SAT",
                bgStart = Color.parseColor("#1D4ED8"), bgEnd = Color.parseColor("#1E3A8A"),
                ringColor = Color.parseColor("#60A5FA")
            )
            u.contains("ISLAMIC") || u.contains("ALMAJD") -> BrandSpec(
                topText = "☪", bottomText = if (u.contains("ALMAJD")) "MAJD" else "TV",
                bgStart = Color.parseColor("#0F766E"), bgEnd = Color.parseColor("#134E4A"),
                textColor = Color.parseColor("#FDE68A"), ringColor = Color.parseColor("#2DD4BF")
            )
            u.contains("KIDS") || u.contains("FAMILLE") -> BrandSpec(
                topText = "★", bottomText = "KIDS",
                bgStart = Color.parseColor("#DB2777"), bgEnd = Color.parseColor("#831843"),
                ringColor = Color.parseColor("#F472B6")
            )
            u.contains("NEWS") || u.contains("INFOS") -> BrandSpec(
                topText = "LIVE", bottomText = "NEWS",
                bgStart = Color.parseColor("#B91C1C"), bgEnd = Color.parseColor("#450A0A"),
                ringColor = Color.parseColor("#F87171")
            )
            u.contains("SPORT") -> BrandSpec(
                topText = "⚽", bottomText = "LIVE",
                bgStart = Color.parseColor("#0369A1"), bgEnd = Color.parseColor("#082F49"),
                ringColor = Color.parseColor("#38BDF8")
            )
            u.contains("CINEMA") -> BrandSpec(
                topText = "🎬", bottomText = "CINE",
                bgStart = Color.parseColor("#991B1B"), bgEnd = Color.parseColor("#2A060A"),
                ringColor = Color.parseColor("#EF4444")
            )
            u.contains("MUSIQUE") -> BrandSpec(
                topText = "♪", bottomText = "MUSIC",
                bgStart = Color.parseColor("#9333EA"), bgEnd = Color.parseColor("#3B0764"),
                ringColor = Color.parseColor("#C084FC")
            )
            u.contains("MOROCCO") -> BrandSpec("MA", "TV", Color.parseColor("#B91C1C"), Color.parseColor("#065F46"), ringColor = Color.parseColor("#EF4444"))
            u.contains("IRAQ") -> BrandSpec("IQ", "TV", Color.parseColor("#B91C1C"), Color.parseColor("#111827"), ringColor = Color.parseColor("#F87171"))
            u.contains("OMAN") -> BrandSpec("OM", "TV", Color.parseColor("#DC2626"), Color.parseColor("#15803D"), ringColor = Color.parseColor("#4ADE80"))
            u.contains("FRANCE") -> BrandSpec("FR", "TV", Color.parseColor("#1D4ED8"), Color.parseColor("#991B1B"), ringColor = Color.parseColor("#60A5FA"))
            u.contains("UK") -> BrandSpec("UK", "TV", Color.parseColor("#1E3A8A"), Color.parseColor("#991B1B"), ringColor = Color.parseColor("#93C5FD"))
            u.contains("SPAIN") -> BrandSpec("ES", "TV", Color.parseColor("#B91C1C"), Color.parseColor("#CA8A04"), ringColor = Color.parseColor("#FACC15"))
            u.contains("ITALY") -> BrandSpec("IT", "TV", Color.parseColor("#15803D"), Color.parseColor("#B91C1C"), ringColor = Color.parseColor("#4ADE80"))
            u.contains("NETHERLANDS") -> BrandSpec("NL", "TV", Color.parseColor("#EA580C"), Color.parseColor("#1D4ED8"), ringColor = Color.parseColor("#FB923C"))
            u.contains("GERMANY") -> BrandSpec("DE", "TV", Color.parseColor("#18181B"), Color.parseColor("#B91C1C"), textColor = Color.parseColor("#FACC15"), ringColor = Color.parseColor("#EAB308"))
            u.contains("PORTUGAL") -> BrandSpec("PT", "TV", Color.parseColor("#15803D"), Color.parseColor("#B91C1C"), ringColor = Color.parseColor("#4ADE80"))
            u.contains("IRAN") -> BrandSpec("IR", "TV", Color.parseColor("#15803D"), Color.parseColor("#991B1B"), ringColor = Color.parseColor("#4ADE80"))
            else -> {
                val mono = buildChannelMonogram(raw)
                BrandSpec(
                    topText = mono, bottomText = "TV",
                    bgStart = Color.parseColor("#1E293B"), bgEnd = Color.parseColor("#090D16"),
                    ringColor = Color.parseColor("#475569")
                )
            }
        }
    }

    private fun resolveChannelSpec(raw: String): BrandSpec {
        val u = raw.uppercase(Locale.ROOT).trim()
        val num = Regex("\\b(\\d{1,2})\\b").find(u)?.groupValues?.getOrNull(1).orEmpty()
        return when {
            u.contains("BEIN") && (u.contains("4K") || u.contains("UHD")) -> BrandSpec(
                topText = "beIN", bottomText = "4K",
                bgStart = Color.parseColor("#CBD5E1"), bgEnd = Color.parseColor("#475569"),
                textColor = Color.parseColor("#0F172A"), subColor = Color.parseColor("#0F172A"),
                ringColor = Color.parseColor("#F8FAFC")
            )
            u.contains("BEIN") -> BrandSpec(
                topText = "beIN", bottomText = if (num.isNotEmpty()) num else "HD",
                bgStart = Color.parseColor("#7C3AED"), bgEnd = Color.parseColor("#3B0764"),
                ringColor = Color.parseColor("#A78BFA")
            )
            u.contains("EUROSPORT") -> BrandSpec(
                topText = "EURO", bottomText = if (num.isNotEmpty()) num else "SP",
                bgStart = Color.parseColor("#FFFFFF"), bgEnd = Color.parseColor("#E2E8F0"),
                textColor = Color.parseColor("#1D4ED8"), subColor = Color.parseColor("#DC2626"),
                ringColor = Color.parseColor("#3B82F6")
            )
            u.contains("SSC") -> BrandSpec(
                topText = "SSC", bottomText = if (num.isNotEmpty()) num else "HD",
                bgStart = Color.parseColor("#991B1B"), bgEnd = Color.parseColor("#450A0A"),
                ringColor = Color.parseColor("#EF4444")
            )
            u.contains("CANAL+") -> BrandSpec(
                topText = "C+", bottomText = if (num.isNotEmpty()) num else "HD",
                bgStart = Color.parseColor("#18181B"), bgEnd = Color.parseColor("#050507"),
                textColor = Color.WHITE, subColor = Color.parseColor("#E50914"),
                ringColor = Color.parseColor("#D4D4D8"), isSquareBadge = true
            )
            u.contains("MBC") -> BrandSpec(
                topText = "mbc", bottomText = if (num.isNotEmpty()) num else "HD",
                bgStart = Color.parseColor("#0284C7"), bgEnd = Color.parseColor("#0C4A6E"),
                ringColor = Color.parseColor("#38BDF8")
            )
            u.contains("OSN") -> BrandSpec(
                topText = "OSN", bottomText = if (num.isNotEmpty()) num else "+",
                bgStart = Color.parseColor("#E11D48"), bgEnd = Color.parseColor("#881337"),
                ringColor = Color.parseColor("#FB7185")
            )
            u.contains("ROTANA") -> BrandSpec(
                topText = "ROT", bottomText = if (num.isNotEmpty()) num else "HD",
                bgStart = Color.parseColor("#15803D"), bgEnd = Color.parseColor("#052E16"),
                ringColor = Color.parseColor("#4ADE80")
            )
            u.contains("SHAHID") -> BrandSpec(
                topText = "SH", bottomText = if (num.isNotEmpty()) num else "HD",
                bgStart = Color.parseColor("#00C896"), bgEnd = Color.parseColor("#065F46"),
                ringColor = Color.parseColor("#34D399")
            )
            u.contains("THAMANYA") -> BrandSpec(
                topText = "8", bottomText = if (num.isNotEmpty()) num else "HD",
                bgStart = Color.parseColor("#18181B"), bgEnd = Color.parseColor("#09090B"),
                textColor = Color.parseColor("#FACC15"), ringColor = Color.parseColor("#EAB308")
            )
            u.contains("STARZ") || u.contains("AD SPORT") || u.contains("ABU DHABI") -> BrandSpec(
                topText = if (u.contains("STARZ")) "STZ" else "AD",
                bottomText = if (num.isNotEmpty()) num else "SP",
                bgStart = Color.parseColor("#EA580C"), bgEnd = Color.parseColor("#7C2D12"),
                ringColor = Color.parseColor("#FB923C")
            )
            u.contains("ALKASS") || u.contains("AL KASS") -> BrandSpec(
                topText = "KASS", bottomText = if (num.isNotEmpty()) num else "HD",
                bgStart = Color.parseColor("#7F1D1D"), bgEnd = Color.parseColor("#3B0808"),
                ringColor = Color.parseColor("#F59E0B")
            )
            u.contains("JAZEERA") -> BrandSpec(
                topText = "AJA", bottomText = "LIVE",
                bgStart = Color.parseColor("#B45309"), bgEnd = Color.parseColor("#451A03"),
                textColor = Color.parseColor("#FEF3C7"), ringColor = Color.parseColor("#F59E0B")
            )
            u.contains("ARABIYA") || u.contains("HADATH") -> BrandSpec(
                topText = "AR", bottomText = "NEWS",
                bgStart = Color.parseColor("#7E22CE"), bgEnd = Color.parseColor("#4C1D95"),
                ringColor = Color.parseColor("#C084FC")
            )
            u.contains("4K") || u.contains("UHD") -> BrandSpec(
                topText = buildChannelMonogram(raw), bottomText = "4K",
                bgStart = Color.parseColor("#1E293B"), bgEnd = Color.parseColor("#090D16"),
                textColor = Color.parseColor("#FACC15"), subColor = Color.parseColor("#FDE047"),
                ringColor = Color.parseColor("#CA8A04")
            )
            else -> {
                val palette = listOf(
                    Pair(Color.parseColor("#1E3A8A"), Color.parseColor("#0F172A")),
                    Pair(Color.parseColor("#6D28D9"), Color.parseColor("#1E1B4B")),
                    Pair(Color.parseColor("#0F766E"), Color.parseColor("#042F2E")),
                    Pair(Color.parseColor("#9F1239"), Color.parseColor("#3B0719")),
                    Pair(Color.parseColor("#B45309"), Color.parseColor("#3B1504")),
                    Pair(Color.parseColor("#0369A1"), Color.parseColor("#082F49"))
                )
                val pair = palette[Math.abs(u.hashCode()) % palette.size]
                BrandSpec(
                    topText = buildChannelMonogram(raw),
                    bottomText = if (num.isNotEmpty()) num else "TV",
                    bgStart = pair.first,
                    bgEnd = pair.second,
                    ringColor = Color.parseColor("#40FFFFFF")
                )
            }
        }
    }

    private class BrandBadgeDrawable(
        context: Context,
        private val spec: BrandSpec
    ) : Drawable() {
        private val fontBold: Typeface =
            runCatching { ResourcesCompat.getFont(context, R.font.product_sans_bold) }.getOrNull()
                ?: Typeface.DEFAULT_BOLD

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val topPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = fontBold
            isFakeBoldText = true
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = fontBold
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val size = min(b.width(), b.height()).toFloat().coerceAtLeast(1f)
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val stroke = (size * 0.042f).coerceAtLeast(1.6f)
            val half = (size / 2f) - stroke

            bgPaint.shader = LinearGradient(
                cx - half, cy - half, cx + half, cy + half,
                spec.bgStart, spec.bgEnd, Shader.TileMode.CLAMP
            )
            ringPaint.strokeWidth = stroke
            ringPaint.color = spec.ringColor

            if (spec.isSquareBadge) {
                val r = RectF(cx - half, cy - half, cx + half, cy + half)
                val cr = size * 0.24f
                canvas.drawRoundRect(r, cr, cr, bgPaint)
                canvas.drawRoundRect(r, cr, cr, ringPaint)
            } else {
                canvas.drawCircle(cx, cy, half, bgPaint)
                canvas.drawCircle(cx, cy, half, ringPaint)
            }

            topPaint.color = spec.textColor
            val topLen = spec.topText.length
            topPaint.textSize = when {
                topLen <= 2 -> size * 0.34f
                topLen == 3 -> size * 0.27f
                topLen == 4 -> size * 0.23f
                else -> size * 0.19f
            }

            if (spec.bottomText.isBlank()) {
                val fm = topPaint.fontMetrics
                canvas.drawText(spec.topText, cx, cy - (fm.ascent + fm.descent) / 2f, topPaint)
            } else {
                canvas.drawText(spec.topText, cx, cy + size * 0.02f, topPaint)
                subPaint.color = spec.subColor
                subPaint.textSize = size * 0.18f
                canvas.drawText(spec.bottomText, cx, cy + size * 0.28f, subPaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            bgPaint.alpha = alpha
            ringPaint.alpha = alpha
            topPaint.alpha = alpha
            subPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            bgPaint.colorFilter = colorFilter
            ringPaint.colorFilter = colorFilter
            topPaint.colorFilter = colorFilter
            subPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
