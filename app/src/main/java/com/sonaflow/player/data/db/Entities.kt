package com.sonaflow.player.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.sonaflow.player.data.model.DownloadMediaType
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.webengine.WebsiteConnectionStatus
import com.sonaflow.player.webengine.WebsiteContentType
import com.sonaflow.player.webengine.WebsiteSyncStatus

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

@Entity(tableName = "integrated_websites")
data class WebsiteEntity(
    @PrimaryKey val id: String,
    val name: String,
    val url: String,
    val canonicalBaseUrl: String,
    val faviconUrl: String = "",
    val description: String = "",
    val contentType: String = WebsiteContentType.GENERAL.code,
    val extractionMethod: String = "SEMANTIC_HTML",
    val connectionStatus: String = WebsiteConnectionStatus.DISCONNECTED.code,
    val syncStatus: String = WebsiteSyncStatus.IDLE.code,
    val itemCount: Int = 0,
    val categoriesJson: String = "[]",
    val feedUrl: String = "",
    val apiBaseUrl: String = "",
    val nextPageUrl: String = "",
    val robotsAllowed: Boolean = true,
    val lastSyncedAt: Long = 0L,
    val lastSuccessfulSyncAt: Long = 0L,
    val embeddedModeActive: Boolean = false,
    val embeddingAllowed: Boolean = false,
    val extractionStatus: String = "",
    val availableFeaturesJson: String = "[]",
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "website_items",
    foreignKeys = [
        ForeignKey(
            entity = WebsiteEntity::class,
            parentColumns = ["id"],
            childColumns = ["websiteId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["websiteId"]),
        Index(value = ["websiteId", "category"]),
        Index(value = ["websiteId", "url"], unique = true)
    ]
)
data class WebsiteItemEntity(
    @PrimaryKey val id: String,
    val websiteId: String,
    val title: String,
    val url: String,
    val summary: String = "",
    val fullContent: String = "",
    val imageUrl: String = "",
    val category: String = "",
    val author: String = "",
    val publishedAtText: String = "",
    val publishedAtMs: Long = 0L,
    val priceText: String = "",
    val ratingText: String = "",
    val durationText: String = "",
    val mediaUrl: String = "",
    val mediaType: String = "",
    val relatedLinksJson: String = "[]",
    val contentHash: String = "",
    val isDetailFetched: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val fetchedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "website_sync_logs",
    foreignKeys = [
        ForeignKey(
            entity = WebsiteEntity::class,
            parentColumns = ["id"],
            childColumns = ["websiteId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["websiteId", "timestampMs"])]
)
data class WebsiteSyncLogEntity(
    @PrimaryKey val id: String,
    val websiteId: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val methodUsed: String = "",
    val status: String = WebsiteSyncStatus.IDLE.code,
    val addedCount: Int = 0,
    val updatedCount: Int = 0,
    val removedCount: Int = 0,
    val totalItems: Int = 0,
    val durationMs: Long = 0L,
    val diagnosticMessage: String = ""
)
