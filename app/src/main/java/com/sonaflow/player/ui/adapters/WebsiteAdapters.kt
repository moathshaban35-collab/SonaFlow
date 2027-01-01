package com.sonaflow.player.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import coil.size.Scale
import com.sonaflow.player.R
import com.sonaflow.player.data.db.WebsiteEntity
import com.sonaflow.player.data.db.WebsiteItemEntity
import com.sonaflow.player.databinding.ItemLoadingFooterBinding
import com.sonaflow.player.databinding.ItemWebsiteContentGridBinding
import com.sonaflow.player.databinding.ItemWebsiteContentListBinding
import com.sonaflow.player.databinding.ItemWebsiteDashboardBinding
import com.sonaflow.player.webengine.ExtractionStrategy
import com.sonaflow.player.webengine.WebsiteConnectionStatus
import com.sonaflow.player.webengine.WebsiteContentType
import com.sonaflow.player.webengine.WebsiteJsonCodec
import com.sonaflow.player.webengine.WebsiteSyncStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ConnectedWebsitesAdapter(
    private val onOpenSection: (WebsiteEntity) -> Unit,
    private val onSync: (WebsiteEntity) -> Unit,
    private val onViewLogs: (WebsiteEntity) -> Unit,
    private val onEdit: (WebsiteEntity) -> Unit,
    private val onDelete: (WebsiteEntity) -> Unit
) : ListAdapter<WebsiteEntity, ConnectedWebsitesAdapter.VH>(
    object : DiffUtil.ItemCallback<WebsiteEntity>() {
        override fun areItemsTheSame(oldItem: WebsiteEntity, newItem: WebsiteEntity): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: WebsiteEntity, newItem: WebsiteEntity): Boolean =
            oldItem == newItem
    }
) {
    inner class VH(val binding: ItemWebsiteDashboardBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemWebsiteDashboardBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val site = getItem(position)
        val ctx = holder.itemView.context
        val conn = WebsiteConnectionStatus.fromCode(site.connectionStatus)
        val sync = WebsiteSyncStatus.fromCode(site.syncStatus)
        val type = WebsiteContentType.fromCode(site.contentType)
        val method = ExtractionStrategy.fromCode(site.extractionMethod)
        val features = WebsiteJsonCodec.decodeStringList(site.availableFeaturesJson)

        with(holder.binding) {
            tvSiteName.text = site.name
            tvSiteUrl.text = site.url

            tvSiteInitial.text = site.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "W"
            if (site.faviconUrl.isNotBlank()) {
                ivSiteFavicon.isVisible = true
                ivSiteFavicon.load(site.faviconUrl) {
                    size(96, 96)
                    scale(Scale.FILL)
                    listener(onError = { _, _ -> ivSiteFavicon.isVisible = false })
                }
            } else {
                ivSiteFavicon.setImageDrawable(null)
                ivSiteFavicon.isVisible = false
            }

            tvSiteConnStatus.text = conn.arabicLabel
            val statusColorRes = when (conn) {
                WebsiteConnectionStatus.CONNECTED -> R.color.status_success
                WebsiteConnectionStatus.SYNCING -> R.color.citrus_orange
                WebsiteConnectionStatus.RESTRICTED -> R.color.status_offline
                WebsiteConnectionStatus.ERROR, WebsiteConnectionStatus.DISCONNECTED -> R.color.status_error
            }
            tvSiteConnStatus.setTextColor(ContextCompat.getColor(ctx, statusColorRes))

            tvSiteContentType.text = "${type.badgeIcon} ${type.arabicLabel}"
            tvSiteItemCount.text = "${site.itemCount} عنصر"
            tvSiteMethod.text = method.arabicLabel

            tvSiteEmbeddedBadge.isVisible = site.embeddedModeActive

            if (site.extractionStatus.isNotBlank()) {
                tvSiteExtractionStatus.isVisible = true
                tvSiteExtractionStatus.text = site.extractionStatus
            } else {
                tvSiteExtractionStatus.isVisible = false
            }

            if (features.isNotEmpty()) {
                tvSiteFeatures.isVisible = true
                tvSiteFeatures.text = "الميزات: ${features.joinToString(" • ")}"
            } else {
                tvSiteFeatures.isVisible = false
            }

            val lastSuccessStr = if (site.lastSuccessfulSyncAt > 0L) {
                SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(site.lastSuccessfulSyncAt))
            } else {
                "لم تنجح بعد"
            }
            tvSiteSyncInfo.text = "المزامنة: ${sync.arabicLabel} • آخر مزامنة ناجحة: $lastSuccessStr"

            if (!site.lastError.isNullOrBlank()) {
                tvSiteError.isVisible = true
                tvSiteError.text = site.lastError
            } else {
                tvSiteError.isVisible = false
            }

            btnSiteOpen.text = if (site.embeddedModeActive && site.itemCount == 0) {
                ctx.getString(R.string.websites_open_embedded)
            } else {
                ctx.getString(R.string.websites_open_section)
            }

            val isBusy = sync == WebsiteSyncStatus.SYNCING
            btnSiteSync.text = if (isBusy) "جاري..." else ctx.getString(R.string.websites_sync_now)
            btnSiteSync.isEnabled = !isBusy

            root.setOnClickListener { onOpenSection(site) }
            btnSiteOpen.setOnClickListener { onOpenSection(site) }
            btnSiteSync.setOnClickListener { onSync(site) }
            btnSiteLogs.setOnClickListener { onViewLogs(site) }
            btnSiteEdit.setOnClickListener { onEdit(site) }
            btnSiteDelete.setOnClickListener { onDelete(site) }
        }
    }
}

sealed class WebsiteSectionRow {
    data class Content(val item: WebsiteItemEntity) : WebsiteSectionRow()
    data object LoadingFooter : WebsiteSectionRow()
}

/**
 * Adaptive 60fps RecyclerView adapter rendering website content in either:
 * - Rich Editorial / News / Education / Blog List cards
 * - 2-Column Poster / Product Grid cards (auto-selected for MEDIA_VIDEO & SHOPPING websites)
 */
class WebsiteItemsAdapter(
    private val onItemClick: (WebsiteItemEntity) -> Unit
) : ListAdapter<WebsiteSectionRow, RecyclerView.ViewHolder>(
    object : DiffUtil.ItemCallback<WebsiteSectionRow>() {
        override fun areItemsTheSame(oldItem: WebsiteSectionRow, newItem: WebsiteSectionRow): Boolean {
            return when {
                oldItem is WebsiteSectionRow.Content && newItem is WebsiteSectionRow.Content ->
                    oldItem.item.id == newItem.item.id
                oldItem is WebsiteSectionRow.LoadingFooter && newItem is WebsiteSectionRow.LoadingFooter -> true
                else -> false
            }
        }

        override fun areContentsTheSame(oldItem: WebsiteSectionRow, newItem: WebsiteSectionRow): Boolean =
            oldItem == newItem
    }
) {
    var useGridCards: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    private inner class ListVH(val binding: ItemWebsiteContentListBinding) : RecyclerView.ViewHolder(binding.root)
    private inner class GridVH(val binding: ItemWebsiteContentGridBinding) : RecyclerView.ViewHolder(binding.root)
    private inner class FooterVH(binding: ItemLoadingFooterBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is WebsiteSectionRow.Content -> if (useGridCards) VIEW_GRID else VIEW_LIST
        WebsiteSectionRow.LoadingFooter -> VIEW_FOOTER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_GRID -> GridVH(ItemWebsiteContentGridBinding.inflate(inflater, parent, false))
            VIEW_LIST -> ListVH(ItemWebsiteContentListBinding.inflate(inflater, parent, false))
            else -> FooterVH(ItemLoadingFooterBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is WebsiteSectionRow.Content -> {
                when (holder) {
                    is GridVH -> bindGrid(holder, row.item)
                    is ListVH -> bindList(holder, row.item)
                }
            }
            WebsiteSectionRow.LoadingFooter -> Unit
        }
    }

    private fun bindList(holder: ListVH, item: WebsiteItemEntity) {
        with(holder.binding) {
            tvWebListTitle.text = item.title
            tvWebListSummary.text = item.summary
            tvWebListSummary.isVisible = item.summary.isNotBlank()

            tvWebListCategory.text = item.category
            tvWebListCategory.isVisible = item.category.isNotBlank()
            tvWebListDate.text = item.publishedAtText
            tvWebListDate.isVisible = item.publishedAtText.isNotBlank()

            val hasThumb = item.imageUrl.isNotBlank()
            webListThumbContainer.isVisible = hasThumb
            if (hasThumb) {
                ivWebListThumb.load(item.imageUrl) {
                    size(280, 210)
                    scale(Scale.FILL)
                    placeholder(R.drawable.bg_thumb_placeholder)
                    error(R.drawable.bg_thumb_placeholder)
                }
            }

            val mediaLabel = when {
                item.durationText.isNotBlank() -> "▶ ${item.durationText}"
                item.mediaType == "VIDEO" || item.mediaType == "YOUTUBE" -> "▶ فيديو"
                item.mediaType == "AUDIO" -> "♪ صوت"
                else -> ""
            }
            tvWebListMediaBadge.text = mediaLabel
            tvWebListMediaBadge.isVisible = mediaLabel.isNotBlank() && hasThumb

            val showExtra = item.priceText.isNotBlank() || item.ratingText.isNotBlank() || item.author.isNotBlank()
            webListExtraRow.isVisible = showExtra
            tvWebListPrice.text = item.priceText
            tvWebListPrice.isVisible = item.priceText.isNotBlank()
            tvWebListRating.text = item.ratingText
            tvWebListRating.isVisible = item.ratingText.isNotBlank()
            tvWebListAuthor.text = item.author
            tvWebListAuthor.isVisible = item.author.isNotBlank()

            root.setOnClickListener { onItemClick(item) }
        }
    }

    private fun bindGrid(holder: GridVH, item: WebsiteItemEntity) {
        with(holder.binding) {
            tvWebGridTitle.text = item.title
            val meta = listOf(item.category, item.author, item.publishedAtText)
                .firstOrNull { it.isNotBlank() }
                .orEmpty()
            tvWebGridMeta.text = meta

            tvWebGridPriceBadge.text = item.priceText
            tvWebGridPriceBadge.isVisible = item.priceText.isNotBlank()

            tvWebGridRating.text = item.ratingText
            tvWebGridRating.isVisible = item.ratingText.isNotBlank()

            val mediaLabel = when {
                item.durationText.isNotBlank() -> "▶ ${item.durationText}"
                item.mediaType == "VIDEO" || item.mediaType == "YOUTUBE" -> "▶ تشغيل"
                item.mediaType == "AUDIO" -> "♪ صوت"
                else -> ""
            }
            tvWebGridMediaBadge.text = mediaLabel
            tvWebGridMediaBadge.isVisible = mediaLabel.isNotBlank()

            if (item.imageUrl.isNotBlank()) {
                ivWebGridThumb.load(item.imageUrl) {
                    size(360, 270)
                    scale(Scale.FILL)
                    placeholder(R.drawable.bg_thumb_placeholder)
                    error(R.drawable.bg_thumb_placeholder)
                }
            } else {
                ivWebGridThumb.setImageResource(R.drawable.bg_thumb_placeholder)
            }

            root.setOnClickListener { onItemClick(item) }
        }
    }

    companion object {
        private const val VIEW_LIST = 0
        private const val VIEW_GRID = 1
        private const val VIEW_FOOTER = 2
    }
}
