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
    val addedAt: Long = System.currentTimeMillis()
) {
    fun toTrackItem(): TrackItem = TrackItem(
        videoId = videoId,
        title = title,
        channel = channel,
        durationSec = durationSec,
        viewsText = viewsText,
        thumbnailUrl = thumbnailUrl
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
    val lastPositionMs: Long = 0L
) {
    fun toTrackItem(): TrackItem = TrackItem(
        videoId = videoId,
        title = title,
        channel = channel,
        durationSec = durationSec,
        viewsText = viewsText,
        thumbnailUrl = thumbnailUrl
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
    @PrimaryKey val id: String, // "${videoId}_${mediaType}_${targetHeight}"
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val thumbnailUrl: String,
    val localFilePath: String,
    val mediaType: String, // "VIDEO" or "AUDIO"
    val targetHeight: Int,
    val qualityLabel: String,
    val fileSizeBytes: Long = 0L,
    val status: String = DownloadStatus.QUEUED,
    val progress: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val workId: String = "",
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis()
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
        qualityBadge = qualityLabel
    )
}
