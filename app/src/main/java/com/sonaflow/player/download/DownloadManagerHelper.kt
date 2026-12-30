package com.sonaflow.player.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.sonaflow.player.data.db.DownloadDao
import com.sonaflow.player.data.db.DownloadEntity
import com.sonaflow.player.data.db.DownloadStatus
import com.sonaflow.player.data.model.DownloadMediaType
import com.sonaflow.player.data.model.TrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class DownloadManagerHelper(
    private val context: Context,
    private val downloadDao: DownloadDao
) {
    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

    suspend fun enqueueDownload(
        track: TrackItem,
        mediaType: DownloadMediaType,
        targetHeight: Int
    ): DownloadEntity = withContext(Dispatchers.IO) {
        val normalizedHeight = if (mediaType == DownloadMediaType.AUDIO) 0 else targetHeight
        val id = "${track.videoId}_${mediaType.value}_$normalizedHeight"
        val qualityLabel = if (mediaType == DownloadMediaType.AUDIO) {
            "صوت M4A"
        } else {
            "${normalizedHeight}p MP4"
        }

        val entity = DownloadEntity(
            id = id,
            videoId = track.videoId,
            title = track.title,
            channel = track.channel,
            durationSec = track.durationSec,
            thumbnailUrl = track.thumbnailUrl,
            localFilePath = "",
            mediaType = mediaType.value,
            targetHeight = normalizedHeight,
            qualityLabel = qualityLabel,
            status = DownloadStatus.QUEUED,
            progress = 0,
            workId = id,
            createdAt = System.currentTimeMillis(),
            channelUrl = track.channelUrl
        )
        downloadDao.upsert(entity)
        enqueueWorker(id, track.videoId, mediaType, normalizedHeight)
        entity
    }

    suspend fun pauseDownload(entity: DownloadEntity) = withContext(Dispatchers.IO) {
        workManager.cancelUniqueWork(uniqueWorkName(entity.id))
        downloadDao.updateStatus(entity.id, DownloadStatus.PAUSED, null)
    }

    suspend fun resumeDownload(entity: DownloadEntity) = withContext(Dispatchers.IO) {
        downloadDao.updateStatus(entity.id, DownloadStatus.QUEUED, null)
        enqueueWorker(
            downloadId = entity.id,
            videoId = entity.videoId,
            mediaType = DownloadMediaType.fromValue(entity.mediaType),
            targetHeight = entity.targetHeight
        )
    }

    suspend fun cancelDownload(entity: DownloadEntity) = withContext(Dispatchers.IO) {
        workManager.cancelUniqueWork(uniqueWorkName(entity.id))
        cleanupPartFiles(entity.id)
        if (entity.localFilePath.isNotBlank()) {
            runCatching { File(entity.localFilePath).delete() }
        }
        downloadDao.deleteById(entity.id)
    }

    suspend fun deleteDownload(entity: DownloadEntity) = withContext(Dispatchers.IO) {
        workManager.cancelUniqueWork(uniqueWorkName(entity.id))
        cleanupPartFiles(entity.id)
        if (entity.localFilePath.isNotBlank()) {
            runCatching { File(entity.localFilePath).delete() }
        }
        downloadDao.deleteById(entity.id)
    }

    private fun enqueueWorker(
        downloadId: String,
        videoId: String,
        mediaType: DownloadMediaType,
        targetHeight: Int
    ) {
        val input = Data.Builder()
            .putString(DownloadWorker.KEY_DOWNLOAD_ID, downloadId)
            .putString(DownloadWorker.KEY_VIDEO_ID, videoId)
            .putString(DownloadWorker.KEY_MEDIA_TYPE, mediaType.value)
            .putInt(DownloadWorker.KEY_TARGET_HEIGHT, targetHeight)
            .build()

        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(input)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()

        workManager.enqueueUniqueWork(
            uniqueWorkName(downloadId),
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    private fun cleanupPartFiles(downloadId: String) {
        val safeBase = downloadId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
        val tmpDir = File(context.filesDir, "downloads/tmp")
        listOf(".video.part", ".audio.part", ".prog.part").forEach { suffix ->
            val f = File(tmpDir, "$safeBase$suffix")
            if (f.exists()) runCatching { f.delete() }
        }
    }

    private fun uniqueWorkName(downloadId: String) = "sonaflow_dl_$downloadId"
}
