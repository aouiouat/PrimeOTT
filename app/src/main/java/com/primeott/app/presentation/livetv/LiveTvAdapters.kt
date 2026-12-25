package com.primeott.app.presentation.livetv

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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

internal fun buildChannelMonogram(name: String): String {
    val words = name.trim()
        .replace(Regex("[^\\p{L}\\p{N}\\s]+"), " ")
        .split(Regex("\\s+"))
        .filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "TV"
        words.size == 1 -> words[0].take(2).uppercase(Locale.ROOT)
        else -> (words[0].take(1) + words[1].take(1)).uppercase(Locale.ROOT)
    }
}

internal fun detectChannelQualityHint(ch: Channel): String {
    val upper = ch.name.uppercase(Locale.ROOT)
    val firstLabel = ch.namedSources.firstOrNull()?.label?.uppercase(Locale.ROOT).orEmpty()
    val probe = "$upper $firstLabel"
    return when {
        probe.contains("4K") || probe.contains("UHD") -> "4K"
        probe.contains("FHD") || probe.contains("1080") -> "FHD"
        probe.contains("HD") || probe.contains("720") -> "HD"
        probe.contains("SD") || probe.contains("LOW") -> "SD"
        else -> "HD"
    }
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
            cornerRadiusDp = 11f,
            makeFocusable = true
        )
        return VH(binding)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val isSelected = item.id == selectedId
        val b = holder.binding
        val ctx = holder.itemView.context

        b.tvCategoryName.text = item.name
        b.tvCategoryCount.visibility = View.GONE

        val fallbackBadge = LiveBrandLogoResolver.createCategoryBadge(ctx, item.name)
        val cleanIconUrl = PrimePlayerEngine.sanitizeImageUrl(item.iconUrl)
        if (cleanIconUrl.isNotEmpty()) {
            Glide.with(ctx)
                .load(cleanIconUrl)
                .diskCacheStrategy(DiskCacheStrategy.DATA)
                .circleCrop()
                .placeholder(fallbackBadge)
                .error(fallbackBadge)
                .into(b.ivCategoryIcon)
        } else {
            Glide.with(ctx).clear(b.ivCategoryIcon)
            b.ivCategoryIcon.setImageDrawable(fallbackBadge)
        }

        if (isSelected) {
            b.categoryRoot.setBackgroundResource(R.drawable.live_bg_cat_rail_active)
            b.viewCategoryAccentBar.visibility = View.VISIBLE
            b.tvCategoryName.setTextColor(Color.parseColor("#EF233C"))
        } else {
            b.categoryRoot.setBackgroundResource(R.drawable.live_bg_cat_rail_normal)
            b.viewCategoryAccentBar.visibility = View.INVISIBLE
            b.tvCategoryName.setTextColor(Color.parseColor("#F1F5F9"))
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
                cornerRadiusDp = 12f,
                makeFocusable = true
            )
            GridVH(b)
        } else {
            val b = ItemChannelBinding.inflate(inflater, parent, false)
            AnimUtils.attachPressBounce(b.root)
            com.primeott.app.presentation.common.DeviceDisplayUtils.attachTvFocusEffect(
                view = b.root,
                scaleOnFocus = 1.02f,
                cornerRadiusDp = 11f,
                makeFocusable = true
            )
            ListVH(b)
        }
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val ch = items[position]
        val isPlaying = ch.id == playingChannelId
        val ctx = holder.itemView.context
        val srcCount = maxOf(ch.namedSources.size, ch.streamUrls.size).coerceAtLeast(1)
        val qHint = detectChannelQualityHint(ch)
        val metaText = if (srcCount > 1) "$qHint • $srcCount Servers" else "$qHint • LIVE"
        val cleanLogo = PrimePlayerEngine.sanitizeImageUrl(ch.logoUrl)
        val fallbackBadge = LiveBrandLogoResolver.createChannelBadge(ctx, ch.name)

        when (holder) {
            is ListVH -> {
                val b = holder.binding
                b.tvChannelName.text = ch.name
                b.tvChannelMeta.text = metaText
                b.tvChannelMeta.visibility = if (isPlaying) View.VISIBLE else View.GONE
                b.tvChannelMonogram.visibility = View.GONE
                b.ivChannelLogo.visibility = View.VISIBLE

                if (cleanLogo.isNotEmpty()) {
                    Glide.with(ctx)
                        .load(cleanLogo)
                        .diskCacheStrategy(DiskCacheStrategy.DATA)
                        .circleCrop()
                        .placeholder(fallbackBadge)
                        .error(fallbackBadge)
                        .listener(object : RequestListener<Drawable> {
                            override fun onLoadFailed(
                                e: GlideException?,
                                model: Any?,
                                target: Target<Drawable>,
                                isFirstResource: Boolean
                            ): Boolean {
                                b.ivChannelLogo.setImageDrawable(fallbackBadge)
                                return true
                            }

                            override fun onResourceReady(
                                resource: Drawable,
                                model: Any,
                                target: Target<Drawable>?,
                                dataSource: DataSource,
                                isFirstResource: Boolean
                            ): Boolean = false
                        })
                        .into(b.ivChannelLogo)
                } else {
                    Glide.with(ctx).clear(b.ivChannelLogo)
                    b.ivChannelLogo.setImageDrawable(fallbackBadge)
                }

                b.btnChannelFavorite.setImageResource(
                    if (ch.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
                )
                b.btnChannelFavorite.setColorFilter(
                    if (ch.isFavorite) Color.parseColor("#E50914") else Color.parseColor("#94A3B8")
                )

                if (isPlaying) {
                    b.channelCardRoot.setBackgroundResource(R.drawable.live_bg_cat_rail_active)
                    b.viewPlayingBar.visibility = View.VISIBLE
                    b.badgeLiveNow.visibility = View.VISIBLE
                    b.tvChannelName.setTextColor(Color.parseColor("#FF4D57"))
                    b.tvChannelMeta.setTextColor(Color.parseColor("#FCA5A5"))
                } else {
                    b.channelCardRoot.setBackgroundResource(R.drawable.live_bg_cat_rail_normal)
                    b.viewPlayingBar.visibility = View.GONE
                    b.badgeLiveNow.visibility = View.GONE
                    b.tvChannelName.setTextColor(Color.parseColor("#F8FAFC"))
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
                b.tvGridChannelMeta.text = metaText

                if (cleanLogo.isNotEmpty()) {
                    Glide.with(ctx)
                        .load(cleanLogo)
                        .diskCacheStrategy(DiskCacheStrategy.DATA)
                        .circleCrop()
                        .placeholder(fallbackBadge)
                        .error(fallbackBadge)
                        .into(b.ivGridLogo)
                } else {
                    Glide.with(ctx).clear(b.ivGridLogo)
                    b.ivGridLogo.setImageDrawable(fallbackBadge)
                }

                b.btnGridFavorite.setImageResource(
                    if (ch.isFavorite) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
                )
                b.btnGridFavorite.setColorFilter(
                    if (ch.isFavorite) Color.parseColor("#E50914") else Color.parseColor("#94A3B8")
                )

                if (isPlaying) {
                    b.channelGridRoot.setBackgroundResource(R.drawable.live_bg_channel_card_active)
                    b.tvGridPlayingBadge.visibility = View.VISIBLE
                    b.tvGridChannelName.setTextColor(Color.parseColor("#FF4D57"))
                    b.tvGridChannelMeta.setTextColor(Color.parseColor("#FCA5A5"))
                } else {
                    b.channelGridRoot.setBackgroundResource(R.drawable.live_bg_channel_card)
                    b.tvGridPlayingBadge.visibility = View.GONE
                    b.tvGridChannelName.setTextColor(Color.WHITE)
                    b.tvGridChannelMeta.setTextColor(Color.parseColor("#64748B"))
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