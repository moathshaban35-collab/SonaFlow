package com.sonaflow.player.download

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.sonaflow.player.R
import com.sonaflow.player.SonaFlowApp
import com.sonaflow.player.data.db.DownloadStatus
import com.sonaflow.player.data.model.DownloadMediaType
import com.sonaflow.player.extractor.OkHttpNewPipeDownloader
import com.sonaflow.player.ui.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

class DownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val app: SonaFlowApp get() = applicationContext as SonaFlowApp
    private val dao get() = app.database.downloadDao()
    private val notificationManager by lazy {
        applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloadId = inputData.getString(KEY_DOWNLOAD_ID) ?: return@withContext Result.failure()
        val videoId = inputData.getString(KEY_VIDEO_ID) ?: return@withContext Result.failure()
        val mediaType = DownloadMediaType.fromValue(inputData.getString(KEY_MEDIA_TYPE))
        val targetHeight = inputData.getInt(KEY_TARGET_HEIGHT, 720)
        val notifId = downloadId.hashCode() and 0x7FFFFFFF

        val existing = dao.getById(downloadId) ?: return@withContext Result.failure()
        val title = existing.title

        runCatching {
            setForeground(createForegroundInfo(notifId, downloadId, title, "جاري تجهيز الروابط...", 0, true))
        }

        val downloadsDir = File(applicationContext.filesDir, "downloads").apply { mkdirs() }
        val tmpDir = File(downloadsDir, "tmp").apply { mkdirs() }
        val safeBase = sanitizeFilename(downloadId)

        try {
            dao.updateProgress(downloadId, DownloadStatus.DOWNLOADING, existing.progress, existing.downloadedBytes, existing.totalBytes)

            val extracted = app.youtubeRepository.extractStreams(videoId, forceRefresh = true)
            val plan = extracted.selectStreamsForDownload(mediaType, targetHeight)

            val outputFile = File(downloadsDir, "${safeBase}.${plan.outputExtension}")

            if (plan.mediaType == DownloadMediaType.AUDIO) {
                val audioStream = plan.audioStream
                    ?: throw IllegalStateException("لم يتم العثور على بث صوتي للتحميل")
                val partFile = File(tmpDir, "${safeBase}.audio.part")
                downloadFileResumable(
                    url = audioStream.url,
                    destPart = partFile,
                    progressStart = 0,
                    progressSpan = 98,
                    notifId = notifId,
                    downloadId = downloadId,
                    title = title,
                    statusLabel = "جاري تحميل الصوت..."
                )
                if (outputFile.exists()) outputFile.delete()
                if (!partFile.renameTo(outputFile)) {
                    partFile.copyTo(outputFile, overwrite = true)
                    partFile.delete()
                }
            } else if (!plan.requiresMuxing) {
                val videoStream = plan.videoStream
                    ?: throw IllegalStateException("لم يتم العثور على بث فيديو للتحميل")
                val partFile = File(tmpDir, "${safeBase}.prog.part")
                downloadFileResumable(
                    url = videoStream.url,
                    destPart = partFile,
                    progressStart = 0,
                    progressSpan = 98,
                    notifId = notifId,
                    downloadId = downloadId,
                    title = title,
                    statusLabel = "جاري تحميل الفيديو (${plan.qualityLabel})..."
                )
                if (outputFile.exists()) outputFile.delete()
                if (!partFile.renameTo(outputFile)) {
                    partFile.copyTo(outputFile, overwrite = true)
                    partFile.delete()
                }
            } else {
                // Adaptive HD video + best audio -> download both with Range resume, then mux with MediaMuxer
                val videoStream = plan.videoStream
                    ?: throw IllegalStateException("لم يتم العثور على مسار الفيديو")
                val audioStream = plan.audioStream
                    ?: throw IllegalStateException("لم يتم العثور على مسار الصوت")

                val videoPart = File(tmpDir, "${safeBase}.video.part")
                val audioPart = File(tmpDir, "${safeBase}.audio.part")

                downloadFileResumable(
                    url = videoStream.url,
                    destPart = videoPart,
                    progressStart = 0,
                    progressSpan = 65,
                    notifId = notifId,
                    downloadId = downloadId,
                    title = title,
                    statusLabel = "جاري تحميل الفيديو (${plan.qualityLabel})..."
                )

                downloadFileResumable(
                    url = audioStream.url,
                    destPart = audioPart,
                    progressStart = 65,
                    progressSpan = 25,
                    notifId = notifId,
                    downloadId = downloadId,
                    title = title,
                    statusLabel = "جاري تحميل مسار الصوت..."
                )

                // Mux video + audio cleanly using native MediaMuxer (progress 90..100%)
                dao.updateProgress(
                    id = downloadId,
                    status = DownloadStatus.MUXING,
                    progress = 90,
                    downloaded = videoPart.length() + audioPart.length(),
                    total = videoPart.length() + audioPart.length()
                )
                runCatching {
                    setForeground(createForegroundInfo(notifId, downloadId, title, "جاري دمج الفيديو والصوت...", 92, false))
                }

                NativeMediaMuxer.mux(
                    videoFile = videoPart,
                    audioFile = audioPart,
                    outputFile = outputFile,
                    isWebm = plan.outputExtension == "webm",
                    onProgress = { muxPct ->
                        val overall = 90 + (muxPct * 10 / 100)
                        notificationManager.notify(
                            notifId,
                            buildDownloadNotification(downloadId, title, "جاري دمج الفيديو والصوت...", overall, false)
                        )
                    },
                    isCanceled = { isStopped }
                )

                videoPart.delete()
                audioPart.delete()
            }

            val finalSize = outputFile.length()
            dao.markCompleted(
                id = downloadId,
                filePath = outputFile.absolutePath,
                fileSize = finalSize,
                qualityLabel = plan.qualityLabel
            )

            postCompletionNotification(notifId + 1, title, plan.qualityLabel)
            Result.success()
        } catch (ce: CancellationException) {
            // Check if user paused or canceled; leave DB state as managed by DownloadManagerHelper
            throw ce
        } catch (e: InterruptedException) {
            Result.success()
        } catch (e: Exception) {
            if (!isStopped) {
                dao.updateStatus(downloadId, DownloadStatus.FAILED, e.message ?: "فشل التحميل")
            }
            Result.failure()
        }
    }

    private suspend fun downloadFileResumable(
        url: String,
        destPart: File,
        progressStart: Int,
        progressSpan: Int,
        notifId: Int,
        downloadId: String,
        title: String,
        statusLabel: String
    ) {
        val existingBytes = if (destPart.exists()) destPart.length() else 0L
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", OkHttpNewPipeDownloader.USER_AGENT)
            .header("Accept", "*/*")
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        app.youtubeRepository.okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            // HTTP 416 means already completely downloaded
            if (resp.code == 416 && existingBytes > 0L) {
                return
            }
            if (!resp.isSuccessful && resp.code != 206) {
                throw IllegalStateException("خطأ في تحميل الملف (HTTP ${resp.code})")
            }

            val isResumed = resp.code == 206
            val body = resp.body ?: throw IllegalStateException("استجابة فارغة أثناء التحميل")
            val contentLen = body.contentLength()
            val totalBytes = when {
                contentLen > 0 && isResumed -> existingBytes + contentLen
                contentLen > 0 -> contentLen
                else -> -1L
            }

            var downloaded = if (isResumed) existingBytes else 0L
            val fos = FileOutputStream(destPart, isResumed)
            val buffer = ByteArray(64 * 1024)
            var lastUpdateMs = 0L

            fos.use { output ->
                body.byteStream().use { input ->
                    while (true) {
                        if (isStopped) {
                            throw InterruptedException("تم إيقاف التحميل")
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        if (now - lastUpdateMs >= 350L) {
                            lastUpdateMs = now
                            val pct = if (totalBytes > 0L) {
                                progressStart + ((downloaded.toDouble() / totalBytes.toDouble()) * progressSpan).toInt()
                            } else {
                                progressStart
                            }.coerceIn(0, 99)

                            dao.updateProgress(
                                id = downloadId,
                                status = DownloadStatus.DOWNLOADING,
                                progress = pct,
                                downloaded = downloaded,
                                total = totalBytes.coerceAtLeast(downloaded)
                            )
                            runCatching {
                                setForeground(
                                    createForegroundInfo(
                                        notifId = notifId,
                                        downloadId = downloadId,
                                        title = title,
                                        subtitle = "$statusLabel ($pct%)",
                                        progress = pct,
                                        indeterminate = totalBytes <= 0L
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun createForegroundInfo(
        notifId: Int,
        downloadId: String,
        title: String,
        subtitle: String,
        progress: Int,
        indeterminate: Boolean
    ): ForegroundInfo {
        val notification = buildDownloadNotification(downloadId, title, subtitle, progress, indeterminate)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notifId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private fun buildDownloadNotification(
        downloadId: String,
        title: String,
        subtitle: String,
        progress: Int,
        indeterminate: Boolean
    ) = NotificationCompat.Builder(applicationContext, SonaFlowApp.CHANNEL_DOWNLOADS)
        .setSmallIcon(R.drawable.ic_download)
        .setContentTitle(title)
        .setContentText(subtitle)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setProgress(100, progress, indeterminate)
        .setContentIntent(
            PendingIntent.getActivity(
                applicationContext,
                downloadId.hashCode(),
                Intent(applicationContext, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .addAction(
            R.drawable.ic_close,
            "إلغاء",
            PendingIntent.getBroadcast(
                applicationContext,
                downloadId.hashCode() + 7,
                Intent(applicationContext, DownloadActionReceiver::class.java).apply {
                    action = DownloadActionReceiver.ACTION_CANCEL_DOWNLOAD
                    putExtra(DownloadActionReceiver.EXTRA_DOWNLOAD_ID, downloadId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .build()

    private fun postCompletionNotification(notifId: Int, title: String, qualityLabel: String) {
        val notification = NotificationCompat.Builder(applicationContext, SonaFlowApp.CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_offline_pin)
            .setContentTitle("اكتمل التحميل • $qualityLabel")
            .setContentText(title)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    applicationContext,
                    notifId,
                    Intent(applicationContext, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()
        runCatching { notificationManager.notify(notifId, notification) }
    }

    private fun sanitizeFilename(raw: String): String {
        return raw.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
    }

    companion object {
        const val KEY_DOWNLOAD_ID = "key_download_id"
        const val KEY_VIDEO_ID = "key_video_id"
        const val KEY_MEDIA_TYPE = "key_media_type"
        const val KEY_TARGET_HEIGHT = "key_target_height"
    }
}
