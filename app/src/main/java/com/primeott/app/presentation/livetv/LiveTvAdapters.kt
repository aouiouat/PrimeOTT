package com.primeott.app.presentation.livetv

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.primeott.app.R
import com.primeott.app.databinding.ItemCategoryBinding
import com.primeott.app.databinding.ItemChannelBinding
import com.primeott.app.databinding.ItemChannelGridBinding
import com.primeott.app.domain.model.Category
import com.primeott.app.domain.model.Channel
import com.primeott.app.presentation.common.AnimUtils
import com.primeott.app.presentation.player.PrimePlayerEngine
import java.util.Locale

internal fun detectChannelQualityHint(ch: Channel): String {
    val upper = ch.name.uppercase(Locale.ROOT)
    return when {
        upper.contains("4K") || upper.contains("UHD") || upper.contains("2160") -> "4K"
        upper.contains("FHD") || upper.contains("1080") -> "FHD"
        upper.contains("HD") || upper.contains("720") -> "HD"
        upper.contains("SD") || upper.contains("480") -> "SD"
        upper.contains("LOW") || upper.contains("360") -> "LOW"
        else -> ""
    }
}

/**
 * تحميل شعار الباقة أو القناة من لوحة التحكم فقط مع قصّه تلقائياً إلى دائرة كاملة (.circleCrop()):
 * - حتى لو كانت الصورة مربعة أو مستطيلة في البانل تظهر دائرية متناسقة 100%.
 * - إذا لم يوجد شعار في البانل أو فشل تحميله، يُخفى إطار الشعار بالكامل (View.GONE) بدون أي أيقونة افتراضية.
 */
internal fun loadPanelLogoOrHide(container: View, imageView: ImageView, rawUrl: String?) {
    val cleanUrl = PrimePlayerEngine.sanitizeImageUrl(rawUrl)
    val ctx = imageView.context
    container.tag = cleanUrl
    if (cleanUrl.isEmpty()) {
        Glide.with(ctx).clear(imageView)
        imageView.setImageDrawable(null)
        container.visibility = View.GONE
        return
    }
    container.visibility = View.VISIBLE
    Glide.with(ctx)
        .load(cleanUrl)
        .diskCacheStrategy(DiskCacheStrategy.ALL)
        .circleCrop()
        .listener(object : RequestListener<Drawable> {
            override fun onLoadFailed(
                e: GlideException?,
                model: Any?,
                target: Target<Drawable>,
                isFirstResource: Boolean
            ): Boolean {
                container.post {
                    if (container.tag == cleanUrl) {
                        container.visibility = View.GONE
                    }
                }
                return false
            }

            override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: Target<Drawable>?,
                dataSource: DataSource,
                isFirstResource: Boolean
            ): Boolean {
                if (container.tag == cleanUrl) {
                    container.visibility = View.VISIBLE
                }
                return false
            }
        })
        .into(imageView)
}

class CategoriesAdapter(
    private val onSelect: (Category) -> Unit
) : RecyclerView.Adapter<CategoriesAdapter.VH>() {

    private var items: List<Category> = emptyList()
    private var countsByCatId: Map<String, Int> = emptyMap()
    private var selectedId: String = ""

    inner class VH(val binding: ItemCategoryBinding) : RecyclerView.ViewHolder(binding.root)

    fun submitCategories(
        newItems: List<Category>,
        counts: Map<String, Int>,
        newSelectedId: String
    ) {
        items = newItems
        countsByCatId = counts
        selectedId = newSelectedId
        notifyDataSetChanged()
    }

    fun setSelectedCategory(catId: String) {
        val oldIdx = items.indexOfFirst { it.id == selectedId }
        val newIdx = items.indexOfFirst { it.id == catId }
        selectedId = catId
        if (oldIdx != -1) notifyItemChanged(oldIdx)
        if (newIdx != -1) notifyItemChanged(newIdx)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemCategoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        AnimUtils.attachPressBounce(binding.root)
        com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
            view = binding.root,
            scaleOnFocus = 1.03f,
            cornerRadiusDp = 22f,
            makeFocusable = true
        )
        return VH(binding)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val isSelected = item.id == selectedId
        val b = holder.binding

        b.tvCategoryName.text = item.name
        b.tvCategoryName.isSelected = true

        val count = countsByCatId[item.id] ?: 0
        if (count > 0) {
            b.tvCategoryCount.visibility = View.VISIBLE
            b.tvCategoryCount.text = count.toString()
        } else {
            b.tvCategoryCount.visibility = View.GONE
        }

        loadPanelLogoOrHide(b.flCategoryLogoContainer, b.ivCategoryIcon, item.iconUrl)

        b.viewCategoryAccentBar.visibility = View.GONE
        if (isSelected) {
            b.categoryRoot.setBackgroundResource(R.drawable.live_bg_cat_rail_active)
            b.tvCategoryName.setTextColor(Color.WHITE)
            b.tvCategoryCount.setTextColor(Color.parseColor("#FFE4E7"))
        } else {
            b.categoryRoot.setBackgroundResource(R.drawable.live_bg_cat_rail_normal)
            b.tvCategoryName.setTextColor(Color.parseColor("#E6ECF5"))
            b.tvCategoryCount.setTextColor(Color.parseColor("#8B95A8"))
        }

        b.root.setOnClickListener {
            setSelectedCategory(item.id)
            onSelect(item)
        }
    }
}

class ChannelsAdapter(
    private var isGridMode: Boolean = false,
    private val onChannelClick: (Channel) -> Unit,
    private val onFavoriteClick: (Channel) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_LIST = 0
        private const val VIEW_TYPE_GRID = 1
    }

    private var items: List<Channel> = emptyList()
    private var playingChannelId: String = ""

    inner class ListVH(val binding: ItemChannelBinding) : RecyclerView.ViewHolder(binding.root)
    inner class GridVH(val binding: ItemChannelGridBinding) : RecyclerView.ViewHolder(binding.root)

    fun submitChannels(newItems: List<Channel>, newPlayingId: String) {
        items = newItems
        playingChannelId = newPlayingId
        notifyDataSetChanged()
    }

    fun setPlayingChannelId(newPlayingId: String) {
        val oldIdx = items.indexOfFirst { it.id == playingChannelId }
        val newIdx = items.indexOfFirst { it.id == newPlayingId }
        playingChannelId = newPlayingId
        if (oldIdx != -1) notifyItemChanged(oldIdx)
        if (newIdx != -1) notifyItemChanged(newIdx)
    }

    fun updateFavoriteState(channelId: String, isFav: Boolean) {
        val idx = items.indexOfFirst { it.id == channelId }
        if (idx != -1) {
            items = items.mapIndexed { i, ch ->
                if (i == idx) ch.copy(isFavorite = isFav) else ch
            }
            notifyItemChanged(idx)
        }
    }

    fun setGridMode(grid: Boolean) {
        if (isGridMode != grid) {
            isGridMode = grid
            notifyDataSetChanged()
        }
    }

    override fun getItemViewType(position: Int): Int =
        if (isGridMode) VIEW_TYPE_GRID else VIEW_TYPE_LIST

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_GRID) {
            val b = ItemChannelGridBinding.inflate(inflater, parent, false)
            AnimUtils.attachPressBounce(b.root)
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = b.root,
                scaleOnFocus = 1.03f,
                cornerRadiusDp = 18f,
                makeFocusable = true
            )
            GridVH(b)
        } else {
            val b = ItemChannelBinding.inflate(inflater, parent, false)
            AnimUtils.attachPressBounce(b.root)
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = b.root,
                scaleOnFocus = 1.02f,
                cornerRadiusDp = 23f,
                makeFocusable = true
            )
            ListVH(b)
        }
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val ch = items[position]
        val isPlaying = ch.id == playingChannelId
        val qHint = detectChannelQualityHint(ch)

        when (holder) {
            is ListVH -> {
                val b = holder.binding
                b.tvChannelName.text = ch.name
                b.tvChannelName.isSelected = true
                b.tvChannelMeta.visibility = View.GONE
                b.viewPlayingBar.visibility = View.GONE

                loadPanelLogoOrHide(b.flChannelLogoContainer, b.ivChannelLogo, ch.logoUrl)

                b.btnChannelFavorite.setImageResource(
                    if (ch.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
                )
                val favColor = when {
                    isPlaying && ch.isFavorite -> Color.WHITE
                    isPlaying -> Color.parseColor("#FFD9DC")
                    ch.isFavorite -> Color.parseColor("#E50914")
                    else -> Color.parseColor("#9AA4B5")
                }
                b.btnChannelFavorite.setColorFilter(favColor)

                if (isPlaying) {
                    b.channelCardRoot.setBackgroundResource(R.drawable.live_bg_cat_rail_active)
                    b.badgeLiveNow.visibility = View.VISIBLE
                    b.tvChannelName.setTextColor(Color.WHITE)
                } else {
                    b.channelCardRoot.setBackgroundResource(R.drawable.live_bg_cat_rail_normal)
                    b.badgeLiveNow.visibility = View.GONE
                    b.tvChannelName.setTextColor(Color.parseColor("#F1F5F9"))
                }

                b.root.setOnClickListener {
                    setPlayingChannelId(ch.id)
                    onChannelClick(ch)
                }
                b.btnChannelFavorite.setOnClickListener {
                    onFavoriteClick(ch)
                }
            }

            is GridVH -> {
                val b = holder.binding
                b.tvGridChannelName.text = ch.name
                b.tvGridChannelName.isSelected = true
                if (qHint.isNotEmpty()) {
                    b.tvGridChannelMeta.text = qHint
                    b.tvGridChannelMeta.visibility = View.VISIBLE
                } else {
                    b.tvGridChannelMeta.visibility = View.GONE
                }

                loadPanelLogoOrHide(b.flGridLogoContainer, b.ivGridLogo, ch.logoUrl)

                b.btnGridFavorite.setImageResource(
                    if (ch.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
                )
                val gridFavColor = when {
                    isPlaying && ch.isFavorite -> Color.WHITE
                    isPlaying -> Color.parseColor("#FFD9DC")
                    ch.isFavorite -> Color.parseColor("#E50914")
                    else -> Color.parseColor("#9AA4B5")
                }
                b.btnGridFavorite.setColorFilter(gridFavColor)

                if (isPlaying) {
                    b.channelGridRoot.setBackgroundResource(R.drawable.live_bg_channel_card_active)
                    b.tvGridPlayingBadge.visibility = View.VISIBLE
                    b.tvGridChannelName.setTextColor(Color.WHITE)
                    b.tvGridChannelMeta.setTextColor(Color.parseColor("#FFE4E7"))
                } else {
                    b.channelGridRoot.setBackgroundResource(R.drawable.live_bg_channel_card)
                    b.tvGridPlayingBadge.visibility = View.GONE
                    b.tvGridChannelName.setTextColor(Color.parseColor("#F1F5F9"))
                    b.tvGridChannelMeta.setTextColor(Color.parseColor("#9AA4B5"))
                }

                b.root.setOnClickListener {
                    setPlayingChannelId(ch.id)
                    onChannelClick(ch)
                }
                b.btnGridFavorite.setOnClickListener {
                    onFavoriteClick(ch)
                }
            }
        }
    }
}