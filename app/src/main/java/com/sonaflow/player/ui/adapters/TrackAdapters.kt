package com.sonaflow.player.ui.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.sonaflow.player.R
import com.sonaflow.player.data.db.DownloadEntity
import com.sonaflow.player.data.db.DownloadStatus
import com.sonaflow.player.data.model.FormatUtils
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.databinding.ItemDownloadBinding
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
    private val onMoreClick: (TrackItem) -> Unit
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
                crossfade(true)
                placeholder(R.drawable.bg_thumb_placeholder)
                error(R.drawable.bg_thumb_placeholder)
            }

            root.setOnClickListener {
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) {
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
                crossfade(true)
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
                crossfade(true)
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
    private val onMoreClick: (TrackItem) -> Unit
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
                crossfade(true)
                placeholder(R.drawable.bg_thumb_placeholder)
                error(R.drawable.bg_thumb_placeholder)
            }

            val initial = item.channel.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
            tvYtAvatarInitial.text = initial
            if (item.channelAvatarUrl.isNotBlank()) {
                ivYtAvatar.isVisible = true
                ivYtAvatar.load(item.channelAvatarUrl) {
                    crossfade(true)
                    listener(
                        onError = { _, _ -> ivYtAvatar.isVisible = false }
                    )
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
            btnYtMore.setOnClickListener {
                val idx = holder.bindingAdapterPosition
                if (idx != RecyclerView.NO_POSITION) {
                    onMoreClick(getItem(idx))
                }
            }
        }
    }
}

