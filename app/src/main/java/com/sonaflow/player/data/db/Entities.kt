package com.sonaflow.player.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.sonaflow.player.data.model.DownloadMediaType
import com.sonaflow.player.data.model.TrackItem

@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val viewsText: String,
    val thumbnailUrl: String,
    val addedAt: Long = System.currentTimeMillis(),
    val channelUrl: String = "",
    val channelAvatarUrl: String = ""
) {
    fun toTrackItem(): TrackItem = TrackItem(
        videoId = videoId,
        title = title,
        channel = channel,
        durationSec = durationSec,
        viewsText = viewsText,
        thumbnailUrl = thumbnailUrl,
        channelAvatarUrl = channelAvatarUrl,
        channelUrl = channelUrl
    )
}

@Entity(tableName = "history")
data class HistoryEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val viewsText: String,
    val thumbnailUrl: String,
    val lastPlayedAt: Long = System.currentTimeMillis(),
    val lastPositionMs: Long = 0L,
    val channelUrl: String = "",
    val channelAvatarUrl: String = "",
    val watchedSeconds: Long = 0L,
    val completionRatio: Float = 0f,
    val watchCount: Int = 1
) {
    fun toTrackItem(): TrackItem = TrackItem(
        videoId = videoId,
        title = title,
        channel = channel,
        durationSec = durationSec,
        viewsText = viewsText,
        thumbnailUrl = thumbnailUrl,
        channelAvatarUrl = channelAvatarUrl,
        channelUrl = channelUrl
    )
}

object DownloadStatus {
    const val QUEUED = "QUEUED"
    const val DOWNLOADING = "DOWNLOADING"
    const val MUXING = "MUXING"
    const val PAUSED = "PAUSED"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
}

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val id: String,
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val thumbnailUrl: String,
    val localFilePath: String,
    val mediaType: String,
    val targetHeight: Int,
    val qualityLabel: String,
    val fileSizeBytes: Long = 0L,
    val status: String = DownloadStatus.QUEUED,
    val progress: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val workId: String = "",
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val channelUrl: String = ""
) {
    fun toTrackItem(): TrackItem = TrackItem(
        videoId = videoId,
        title = title,
        channel = channel,
        durationSec = durationSec,
        viewsText = qualityLabel,
        thumbnailUrl = thumbnailUrl,
        localFilePath = if (status == DownloadStatus.COMPLETED) localFilePath else null,
        localMediaType = DownloadMediaType.fromValue(mediaType),
        qualityBadge = qualityLabel,
        channelUrl = channelUrl
    )
}

@Entity(tableName = "subscriptions")
data class SubscriptionEntity(
    @PrimaryKey val channelUrl: String,
    val channelName: String,
    val avatarUrl: String = "",
    val bannerUrl: String = "",
    val subscriberCount: Long = -1L,
    val subscribedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "search_signals")
data class SearchSignalEntity(
    @PrimaryKey val queryNormalized: String,
    val displayQuery: String,
    val searchCount: Int = 1,
    val lastSearchedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "cached_feeds")
data class CachedFeedEntity(
    @PrimaryKey val cacheKey: String,
    val jsonPayload: String,
    val updatedAtMs: Long = System.currentTimeMillis()
)
