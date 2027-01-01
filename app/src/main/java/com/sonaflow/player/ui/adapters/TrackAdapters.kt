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
import com.sonaflow.player.data.db.DownloadEntity
import com.sonaflow.player.data.db.DownloadStatus
import com.sonaflow.player.data.db.SubscriptionEntity
import com.sonaflow.player.data.model.ChannelProfile
import com.sonaflow.player.data.model.FormatUtils
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.data.model.VideoCommentItem
import com.sonaflow.player.databinding.ItemChannelHeaderBinding
import com.sonaflow.player.databinding.ItemCommentBinding
import com.sonaflow.player.databinding.ItemCommentReplyBinding
import com.sonaflow.player.databinding.ItemDownloadBinding
import com.sonaflow.player.databinding.ItemLoadingFooterBinding
import com.sonaflow.player.databinding.ItemSubscribedChannelAvatarBinding
import com.sonaflow.player.databinding.ItemSuggestionBinding
import com.sonaflow.player.databinding.ItemTrackCarouselBinding
import com.sonaflow.player.databinding.ItemTrackVerticalBinding
import com.sonaflow.player.databinding.ItemYoutubeVideoBinding

private val TRACK_DIFF = object : DiffUtil.ItemCallback<TrackItem>() {
    override fun areItemsTheSame(oldItem: TrackItem, newItem: TrackItem): Boolean =
        oldItem.videoId == newItem.videoId && oldItem.localFilePath == newItem.localFilePath

    override fun areContentsTheSame(oldItem: TrackItem, newItem: TrackItem): Boolean =
        oldItem == newItem
}

class VerticalTrackAdapter(
    private val onTrackClick: (TrackItem, List<TrackItem>, Int) -> Unit,
    private val onMoreClick: (TrackItem) -> Unit,
    private val onChannelClick: ((TrackItem) -> Unit)? = null
) : ListAdapter<TrackItem, VerticalTrackAdapter.VH>(TRACK_DIFF) {

    inner class VH(val binding: ItemTrackVerticalBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemTrackVerticalBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        with(holder.binding) {
            tvTitle.text = item.title
            val metaParts = listOf(item.channel, item.viewsText).filter { it.isNotBlank() }
            tvSubtitle.text = metaParts.joinToString(" • ")

            val dur = FormatUtils.formatDuration(item.durationSec)
            tvDuration.text = dur
            tvDuration.isVisible = item.durationSec > 0L

            ivThumb.load(item.thumbnailUrl) {
                size(280, 160)
                scale(Scale.FILL)
                placeholder(R.drawable.bg_thumb_placeholder)
                error(R.drawable.bg_thumb_placeholder)
            }

            root.setOnClickListener {
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    onTrackClick(getItem(idx), currentList, idx)
                }
            }
            tvSubtitle.setOnClickListener {
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION && onChannelClick != null) {
                    onChannelClick.invoke(getItem(idx))
                } else if (idx != RecyclerView.NO_POSITION) {
                    onTrackClick(getItem(idx), currentList, idx)
                }
            }
            btnMore.setOnClickListener {
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    onMoreClick(getItem(idx))
                }
            }
        }
    }
}

class CarouselTrackAdapter(
    private val onTrackClick: (TrackItem, List<TrackItem>, Int) -> Unit
) : ListAdapter<TrackItem, CarouselTrackAdapter.VH>(TRACK_DIFF) {

    inner class VH(val binding: ItemTrackCarouselBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemTrackCarouselBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        with(holder.binding) {
            tvCarouselTitle.text = item.title
            tvCarouselChannel.text = item.channel
            tvCarouselDuration.text = FormatUtils.formatDuration(item.durationSec)
            tvCarouselDuration.isVisible = item.durationSec > 0L

            ivCarouselThumb.load(item.thumbnailUrl) {
                size(320, 180)
                scale(Scale.FILL)
                placeholder(R.drawable.bg_thumb_placeholder)
                error(R.drawable.bg_thumb_placeholder)
            }

            root.setOnClickListener {
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    onTrackClick(getItem(idx), currentList, idx)
                }
            }
        }
    }
}

class DownloadAdapter(
    private val onPlayOffline: (DownloadEntity, List<DownloadEntity>) -> Unit,
    private val onPauseResume: (DownloadEntity) -> Unit,
    private val onDelete: (DownloadEntity) -> Unit
) : ListAdapter<DownloadEntity, DownloadAdapter.VH>(
    object : DiffUtil.ItemCallback<DownloadEntity>() {
        override fun areItemsTheSame(oldItem: DownloadEntity, newItem: DownloadEntity): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: DownloadEntity, newItem: DownloadEntity): Boolean =
            oldItem == newItem
    }
) {
    inner class VH(val binding: ItemDownloadBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemDownloadBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        with(holder.binding) {
            tvDlTitle.text = item.title
            tvDlBadge.text = item.qualityLabel

            ivDlThumb.load(item.thumbnailUrl) {
                size(240, 140)
                scale(Scale.FILL)
                placeholder(R.drawable.bg_thumb_placeholder)
                error(R.drawable.bg_thumb_placeholder)
            }

            when (item.status) {
                DownloadStatus.COMPLETED -> {
                    val size = FormatUtils.formatFileSize(item.fileSizeBytes)
                    val typeLabel = if (item.mediaType == "AUDIO") "صوت أوفلاين" else "فيديو أوفلاين"
                    tvDlMeta.text = listOf(item.channel, typeLabel, size)
                        .filter { it.isNotBlank() }
                        .joinToString(" • ")
                    dlProgressContainer.isVisible = false
                    btnDlActionPrimary.setImageResource(R.drawable.ic_play)
                    btnDlActionPrimary.isVisible = true
                }

                DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                    tvDlMeta.text = item.channel
                    dlProgressContainer.isVisible = true
                    dlProgressBar.isIndeterminate = item.status == DownloadStatus.QUEUED && item.progress == 0
                    dlProgressBar.progress = item.progress
                    val sizeStr = if (item.totalBytes > 0L) {
                        "${FormatUtils.formatFileSize(item.downloadedBytes)} / ${FormatUtils.formatFileSize(item.totalBytes)}"
                    } else {
                        "${item.progress}%"
                    }
                    tvDlStatus.text = if (item.status == DownloadStatus.QUEUED) {
                        "في الانتظار..."
                    } else {
                        "جاري التحميل... ${item.progress}% ($sizeStr)"
                    }
                    btnDlActionPrimary.setImageResource(R.drawable.ic_pause)
                    btnDlActionPrimary.isVisible = true
                }

                DownloadStatus.MUXING -> {
                    tvDlMeta.text = item.channel
                    dlProgressContainer.isVisible = true
                    dlProgressBar.isIndeterminate = true
                    tvDlStatus.text = "جاري دمج الفيديو والصوت (MediaMuxer)..."
                    btnDlActionPrimary.isVisible = false
                }

                DownloadStatus.PAUSED -> {
                    tvDlMeta.text = item.channel
                    dlProgressContainer.isVisible = true
                    dlProgressBar.isIndeterminate = false
                    dlProgressBar.progress = item.progress
                    tvDlStatus.text = "متوقف مؤقتاً (${item.progress}%) — اضغط للاستئناف"
                    btnDlActionPrimary.setImageResource(R.drawable.ic_play)
                    btnDlActionPrimary.isVisible = true
                }

                DownloadStatus.FAILED -> {
                    tvDlMeta.text = item.channel
                    dlProgressContainer.isVisible = true
                    dlProgressBar.isIndeterminate = false
                    dlProgressBar.progress = item.progress
                    tvDlStatus.text = "فشل التحميل: ${item.errorMessage ?: "حاول مجدداً"}"
                    btnDlActionPrimary.setImageResource(R.drawable.ic_play)
                    btnDlActionPrimary.isVisible = true
                }
            }

            root.setOnClickListener {
                if (item.status == DownloadStatus.COMPLETED) {
                    onPlayOffline(item, currentList.filter { it.status == DownloadStatus.COMPLETED })
                } else {
                    onPauseResume(item)
                }
            }

            btnDlActionPrimary.setOnClickListener {
                if (item.status == DownloadStatus.COMPLETED) {
                    onPlayOffline(item, currentList.filter { it.status == DownloadStatus.COMPLETED })
                } else {
                    onPauseResume(item)
                }
            }

            btnDlDelete.setOnClickListener {
                onDelete(item)
            }
        }
    }
}

class SuggestionAdapter(
    private val onClick: (String) -> Unit
) : ListAdapter<String, SuggestionAdapter.VH>(
    object : DiffUtil.ItemCallback<String>() {
        override fun areItemsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
        override fun areContentsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
    }
) {
    inner class VH(val binding: ItemSuggestionBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemSuggestionBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val text = getItem(position)
        holder.binding.tvSuggestion.text = text
        holder.binding.root.setOnClickListener { onClick(text) }
    }
}

class YouTubeFeedAdapter(
    private val onTrackClick: (TrackItem, List<TrackItem>, Int) -> Unit,
    private val onMoreClick: (TrackItem) -> Unit,
    private val onChannelClick: (TrackItem) -> Unit
) : ListAdapter<TrackItem, YouTubeFeedAdapter.VH>(TRACK_DIFF) {

    inner class VH(val binding: ItemYoutubeVideoBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemYoutubeVideoBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        with(holder.binding) {
            tvYtTitle.text = item.title
            val metaParts = listOf(item.channel, item.viewsText).filter { it.isNotBlank() }
            tvYtMeta.text = metaParts.joinToString(" • ")

            val dur = FormatUtils.formatDuration(item.durationSec)
            tvYtDuration.text = dur
            tvYtDuration.isVisible = item.durationSec > 0L

            ivYtThumb.load(item.thumbnailUrl) {
                size(640, 360)
                scale(Scale.FILL)
                placeholder(R.drawable.bg_thumb_placeholder)
                error(R.drawable.bg_thumb_placeholder)
            }

            val initial = item.channel.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
            tvYtAvatarInitial.text = initial
            if (item.channelAvatarUrl.isNotBlank()) {
                ivYtAvatar.isVisible = true
                ivYtAvatar.load(item.channelAvatarUrl) {
                    size(110, 110)
                    scale(Scale.FILL)
                    listener(onError = { _, _ -> ivYtAvatar.isVisible = false })
                }
            } else {
                ivYtAvatar.setImageDrawable(null)
                ivYtAvatar.isVisible = false
            }

            root.setOnClickListener {
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    onTrackClick(getItem(idx), currentList, idx)
                }
            }

            val openChannel = {
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    onChannelClick(getItem(idx))
                }
            }
            ivYtAvatar.setOnClickListener { openChannel() }
            tvYtAvatarInitial.setOnClickListener { openChannel() }
            tvYtMeta.setOnClickListener { openChannel() }

            btnYtMore.setOnClickListener {
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    onMoreClick(getItem(idx))
                }
            }
        }
    }
}

data class SubscribedChannelChipItem(
    val channelUrl: String?, // null represents "الكل" (All subscriptions)
    val channelName: String,
    val avatarUrl: String,
    val isSelected: Boolean
)

class SubscribedChannelsAdapter(
    private val onChipClick: (SubscribedChannelChipItem) -> Unit,
    private val onChipLongClick: (SubscribedChannelChipItem) -> Unit
) : ListAdapter<SubscribedChannelChipItem, SubscribedChannelsAdapter.VH>(
    object : DiffUtil.ItemCallback<SubscribedChannelChipItem>() {
        override fun areItemsTheSame(
            oldItem: SubscribedChannelChipItem,
            newItem: SubscribedChannelChipItem
        ): Boolean = oldItem.channelUrl == newItem.channelUrl

        override fun areContentsTheSame(
            oldItem: SubscribedChannelChipItem,
            newItem: SubscribedChannelChipItem
        ): Boolean = oldItem == newItem
    }
) {
    inner class VH(val binding: ItemSubscribedChannelAvatarBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemSubscribedChannelAvatarBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        val ctx = holder.itemView.context
        with(holder.binding) {
            tvSubChannelName.text = item.channelName
            tvSubChannelName.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (item.isSelected) R.color.citrus_orange else R.color.text_secondary
                )
            )
            subAvatarRing.setBackgroundResource(
                if (item.isSelected) R.drawable.bg_circle_orange else R.drawable.bg_circle_espresso
            )

            if (item.channelUrl == null) {
                ivSubAvatar.isVisible = false
                tvSubAvatarInitial.text = "الكل"
                tvSubAvatarInitial.textSize = 13f
            } else {
                tvSubAvatarInitial.textSize = 17f
                tvSubAvatarInitial.text = item.channelName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
                if (item.avatarUrl.isNotBlank()) {
                    ivSubAvatar.isVisible = true
                    ivSubAvatar.load(item.avatarUrl) {
                        size(120, 120)
                        scale(Scale.FILL)
                        listener(onError = { _, _ -> ivSubAvatar.isVisible = false })
                    }
                } else {
                    ivSubAvatar.setImageDrawable(null)
                    ivSubAvatar.isVisible = false
                }
            }

            root.setOnClickListener { onChipClick(item) }
            root.setOnLongClickListener {
                onChipLongClick(item)
                true
            }
        }
    }
}

sealed class ChannelListRow {
    data class Header(
        val profile: ChannelProfile,
        val isSubscribed: Boolean
    ) : ChannelListRow()

    data class Video(val track: TrackItem) : ChannelListRow()
    data object LoadingFooter : ChannelListRow()
}

/**
 * Multi-view-type 60fps RecyclerView adapter for the Channel Browsing Screen
 * supporting Channel Header + infinite-scroll video pagination without NestedScrollView overhead.
 */
class ChannelVideosAdapter(
    private val onToggleSubscribe: (ChannelProfile) -> Unit,
    private val onVideoClick: (TrackItem, List<TrackItem>, Int) -> Unit,
    private val onMoreClick: (TrackItem) -> Unit
) : ListAdapter<ChannelListRow, RecyclerView.ViewHolder>(
    object : DiffUtil.ItemCallback<ChannelListRow>() {
        override fun areItemsTheSame(oldItem: ChannelListRow, newItem: ChannelListRow): Boolean {
            return when {
                oldItem is ChannelListRow.Header && newItem is ChannelListRow.Header ->
                    oldItem.profile.channelUrl == newItem.profile.channelUrl
                oldItem is ChannelListRow.Video && newItem is ChannelListRow.Video ->
                    oldItem.track.videoId == newItem.track.videoId
                oldItem is ChannelListRow.LoadingFooter && newItem is ChannelListRow.LoadingFooter -> true
                else -> false
            }
        }

        override fun areContentsTheSame(oldItem: ChannelListRow, newItem: ChannelListRow): Boolean =
            oldItem == newItem
    }
) {
    private inner class HeaderVH(val binding: ItemChannelHeaderBinding) : RecyclerView.ViewHolder(binding.root)
    private inner class VideoVH(val binding: ItemTrackVerticalBinding) : RecyclerView.ViewHolder(binding.root)
    private inner class FooterVH(binding: ItemLoadingFooterBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is ChannelListRow.Header -> VIEW_HEADER
        is ChannelListRow.Video -> VIEW_VIDEO
        ChannelListRow.LoadingFooter -> VIEW_FOOTER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_HEADER -> HeaderVH(ItemChannelHeaderBinding.inflate(inflater, parent, false))
            VIEW_VIDEO -> VideoVH(ItemTrackVerticalBinding.inflate(inflater, parent, false))
            else -> FooterVH(ItemLoadingFooterBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is ChannelListRow.Header -> bindHeader(holder as HeaderVH, row)
            is ChannelListRow.Video -> bindVideo(holder as VideoVH, row.track)
            ChannelListRow.LoadingFooter -> Unit
        }
    }

    private fun bindHeader(holder: HeaderVH, row: ChannelListRow.Header) {
        val ctx = holder.itemView.context
        val p = row.profile
        with(holder.binding) {
            tvChannelHeaderName.text = if (p.isVerified) "${p.name} ✓" else p.name
            val subText = FormatUtils.formatSubscribers(p.subscriberCount)
            tvChannelHeaderSubs.text = subText.ifBlank { "قناة يوتيوب" }

            if (p.description.isNotBlank()) {
                tvChannelHeaderDesc.isVisible = true
                tvChannelHeaderDesc.text = p.description
            } else {
                tvChannelHeaderDesc.isVisible = false
            }

            if (p.bannerUrl.isNotBlank()) {
                ivChannelBanner.load(p.bannerUrl) {
                    size(900, 280)
                    scale(Scale.FILL)
                }
            } else {
                ivChannelBanner.setImageDrawable(null)
            }

            tvChannelHeaderInitial.text = p.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
            if (p.avatarUrl.isNotBlank()) {
                ivChannelHeaderAvatar.isVisible = true
                ivChannelHeaderAvatar.load(p.avatarUrl) {
                    size(160, 160)
                    scale(Scale.FILL)
                    listener(onError = { _, _ -> ivChannelHeaderAvatar.isVisible = false })
                }
            } else {
                ivChannelHeaderAvatar.setImageDrawable(null)
                ivChannelHeaderAvatar.isVisible = false
            }

            if (row.isSubscribed) {
                btnChannelHeaderSubscribe.setBackgroundResource(R.drawable.bg_espresso_card_selected)
                btnChannelHeaderSubscribe.setTextColor(ContextCompat.getColor(ctx, R.color.citrus_orange))
                btnChannelHeaderSubscribe.text = ctx.getString(R.string.btn_subscribed)
            } else {
                btnChannelHeaderSubscribe.setBackgroundResource(R.drawable.bg_pill_orange)
                btnChannelHeaderSubscribe.setTextColor(ContextCompat.getColor(ctx, R.color.text_on_orange))
                btnChannelHeaderSubscribe.text = ctx.getString(R.string.btn_subscribe)
            }

            btnChannelHeaderSubscribe.setOnClickListener { onToggleSubscribe(p) }
        }
    }

    private fun bindVideo(holder: VideoVH, item: TrackItem) {
        with(holder.binding) {
            val lp = root.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                val hMargin = (12 * root.resources.displayMetrics.density).toInt()
                lp.marginStart = hMargin
                lp.marginEnd = hMargin
                root.layoutParams = lp
            }
            tvTitle.text = item.title
            val metaParts = listOf(item.channel, item.viewsText).filter { it.isNotBlank() }
            tvSubtitle.text = metaParts.joinToString(" • ")

            val dur = FormatUtils.formatDuration(item.durationSec)
            tvDuration.text = dur
            tvDuration.isVisible = item.durationSec > 0L

            ivThumb.load(item.thumbnailUrl) {
                size(280, 160)
                scale(Scale.FILL)
                placeholder(R.drawable.bg_thumb_placeholder)
                error(R.drawable.bg_thumb_placeholder)
            }

            root.setOnClickListener {
                val allVideos = currentList.filterIsInstance<ChannelListRow.Video>().map { it.track }
                val idx = allVideos.indexOfFirst { it.videoId == item.videoId }.coerceAtLeast(0)
                onVideoClick(item, allVideos, idx)
            }
            btnMore.setOnClickListener { onMoreClick(item) }
        }
    }

    companion object {
        private const val VIEW_HEADER = 0
        private const val VIEW_VIDEO = 1
        private const val VIEW_FOOTER = 2
    }
}

sealed class CommentListRow {
    data class Comment(val item: VideoCommentItem) : CommentListRow()
    data object LoadingFooter : CommentListRow()
}

class CommentsAdapter(
    private val onToggleReplies: (VideoCommentItem) -> Unit,
    private val onAuthorClick: (channelUrl: String, channelName: String) -> Unit
) : ListAdapter<CommentListRow, RecyclerView.ViewHolder>(
    object : DiffUtil.ItemCallback<CommentListRow>() {
        override fun areItemsTheSame(oldItem: CommentListRow, newItem: CommentListRow): Boolean {
            return when {
                oldItem is CommentListRow.Comment && newItem is CommentListRow.Comment ->
                    oldItem.item.id == newItem.item.id
                oldItem is CommentListRow.LoadingFooter && newItem is CommentListRow.LoadingFooter -> true
                else -> false
            }
        }

        override fun areContentsTheSame(oldItem: CommentListRow, newItem: CommentListRow): Boolean =
            oldItem == newItem
    }
) {
    private inner class CommentVH(val binding: ItemCommentBinding) : RecyclerView.ViewHolder(binding.root)
    private inner class FooterVH(binding: ItemLoadingFooterBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is CommentListRow.Comment -> VIEW_COMMENT
        CommentListRow.LoadingFooter -> VIEW_FOOTER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_COMMENT -> CommentVH(ItemCommentBinding.inflate(inflater, parent, false))
            else -> FooterVH(ItemLoadingFooterBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is CommentListRow.Comment -> bindComment(holder as CommentVH, row.item)
            CommentListRow.LoadingFooter -> Unit
        }
    }

    private fun bindComment(holder: CommentVH, item: VideoCommentItem) {
        val ctx = holder.itemView.context
        val density = ctx.resources.displayMetrics.density
        with(holder.binding) {
            tvCommentPinned.isVisible = item.isPinned

            tvCommentAuthor.text = item.authorName
            if (item.isChannelOwner) {
                tvCommentAuthor.setBackgroundResource(R.drawable.bg_pill_orange)
                tvCommentAuthor.setTextColor(ContextCompat.getColor(ctx, R.color.text_on_orange))
                tvCommentAuthor.setPadding(
                    (8 * density).toInt(),
                    (2 * density).toInt(),
                    (8 * density).toInt(),
                    (2 * density).toInt()
                )
            } else {
                tvCommentAuthor.background = null
                tvCommentAuthor.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                tvCommentAuthor.setPadding(0, 0, 0, 0)
            }

            tvCommentTime.text = item.relativeTime
            tvCommentTime.isVisible = item.relativeTime.isNotBlank()

            tvCommentText.text = item.text

            tvCommentLikes.text = item.likeCountText.ifBlank { "0" }
            tvCommentHearted.isVisible = item.isHeartedByUploader

            val initial = item.authorName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "U"
            tvCommentAuthorInitial.text = initial
            if (item.authorAvatarUrl.isNotBlank()) {
                ivCommentAuthorAvatar.isVisible = true
                ivCommentAuthorAvatar.load(item.authorAvatarUrl) {
                    size(96, 96)
                    scale(Scale.FILL)
                    listener(onError = { _, _ -> ivCommentAuthorAvatar.isVisible = false })
                }
            } else {
                ivCommentAuthorAvatar.setImageDrawable(null)
                ivCommentAuthorAvatar.isVisible = false
            }

            val openAuthor = {
                if (item.authorChannelUrl.isNotBlank() || item.authorName.isNotBlank()) {
                    onAuthorClick(item.authorChannelUrl, item.authorName)
                }
            }
            commentAvatarCard.setOnClickListener { openAuthor() }
            tvCommentAuthor.setOnClickListener { openAuthor() }

            val canExpandReplies = item.hasRepliesPage || item.replyCount > 0 || item.replies.isNotEmpty()
            btnToggleReplies.isVisible = canExpandReplies
            pbRepliesLoading.isVisible = item.isLoadingReplies
            if (canExpandReplies) {
                tvToggleReplies.text = if (item.repliesExpanded) {
                    "${ctx.getString(R.string.comments_hide_replies)} ▴"
                } else {
                    val count = item.replyCount.takeIf { it > 0 } ?: item.replies.size
                    val countText = FormatUtils.formatCompactCount(count)
                    if (countText.isNotBlank()) {
                        "${ctx.getString(R.string.comments_view_replies)} ($countText) ▾"
                    } else {
                        "${ctx.getString(R.string.comments_view_replies)} ▾"
                    }
                }
                btnToggleReplies.setOnClickListener { onToggleReplies(item) }
            }

            if (item.repliesExpanded && item.replies.isNotEmpty()) {
                repliesContainer.isVisible = true
                repliesContainer.removeAllViews()
                val inflater = LayoutInflater.from(ctx)
                item.replies.forEach { reply ->
                    val rb = ItemCommentReplyBinding.inflate(inflater, repliesContainer, false)
                    rb.tvReplyAuthor.text = reply.authorName
                    if (reply.isChannelOwner) {
                        rb.tvReplyAuthor.setBackgroundResource(R.drawable.bg_pill_orange)
                        rb.tvReplyAuthor.setTextColor(ContextCompat.getColor(ctx, R.color.text_on_orange))
                        rb.tvReplyAuthor.setPadding(
                            (6 * density).toInt(),
                            (1 * density).toInt(),
                            (6 * density).toInt(),
                            (1 * density).toInt()
                        )
                    } else {
                        rb.tvReplyAuthor.background = null
                        rb.tvReplyAuthor.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                        rb.tvReplyAuthor.setPadding(0, 0, 0, 0)
                    }
                    rb.tvReplyTime.text = reply.relativeTime
                    rb.tvReplyTime.isVisible = reply.relativeTime.isNotBlank()
                    rb.tvReplyText.text = reply.text
                    rb.tvReplyLikes.text = reply.likeCountText.ifBlank { "0" }
                    rb.tvReplyHearted.isVisible = reply.isHeartedByUploader

                    val rInitial = reply.authorName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "U"
                    rb.tvReplyAuthorInitial.text = rInitial
                    if (reply.authorAvatarUrl.isNotBlank()) {
                        rb.ivReplyAuthorAvatar.isVisible = true
                        rb.ivReplyAuthorAvatar.load(reply.authorAvatarUrl) {
                            size(72, 72)
                            scale(Scale.FILL)
                            listener(onError = { _, _ -> rb.ivReplyAuthorAvatar.isVisible = false })
                        }
                    } else {
                        rb.ivReplyAuthorAvatar.setImageDrawable(null)
                        rb.ivReplyAuthorAvatar.isVisible = false
                    }

                    val openReplyAuthor = {
                        if (reply.authorChannelUrl.isNotBlank() || reply.authorName.isNotBlank()) {
                            onAuthorClick(reply.authorChannelUrl, reply.authorName)
                        }
                    }
                    rb.replyAvatarCard.setOnClickListener { openReplyAuthor() }
                    rb.tvReplyAuthor.setOnClickListener { openReplyAuthor() }
                    repliesContainer.addView(rb.root)
                }
            } else {
                repliesContainer.isVisible = false
                if (repliesContainer.childCount > 0) {
                    repliesContainer.removeAllViews()
                }
            }
        }
    }

    companion object {
        private const val VIEW_COMMENT = 0
        private const val VIEW_FOOTER = 1
    }
}
