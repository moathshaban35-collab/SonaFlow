package com.sonaflow.player

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.size.Precision
import com.sonaflow.player.data.cache.FeedCacheManager
import com.sonaflow.player.data.db.SonaFlowDatabase
import com.sonaflow.player.data.prefs.SonaFlowPrefs
import com.sonaflow.player.download.DownloadManagerHelper
import com.sonaflow.player.extractor.YouTubeRepository
import com.sonaflow.player.recommendation.RecommendationEngine
import com.sonaflow.player.webengine.WebsiteIntegrationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class SonaFlowApp : Application(), ImageLoaderFactory {

    lateinit var prefs: SonaFlowPrefs
        private set

    lateinit var database: SonaFlowDatabase
        private set

    lateinit var youtubeRepository: YouTubeRepository
        private set

    lateinit var feedCache: FeedCacheManager
        private set

    lateinit var recommendationEngine: RecommendationEngine
        private set

    lateinit var downloadManager: DownloadManagerHelper
        private set

    lateinit var websiteRepository: WebsiteIntegrationRepository
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        prefs = SonaFlowPrefs(this)
        database = SonaFlowDatabase.getInstance(this)
        youtubeRepository = YouTubeRepository()
        feedCache = FeedCacheManager(database.cachedFeedDao())
        recommendationEngine = RecommendationEngine(database, youtubeRepository, feedCache)
        downloadManager = DownloadManagerHelper(this, database.downloadDao())
        websiteRepository = WebsiteIntegrationRepository(this, database)
        createNotificationChannels()

        appScope.launch {
            feedCache.pruneOldEntries()
            if (database.websiteDao().getAllOnce().isNotEmpty()) {
                websiteRepository.schedulePeriodicSync()
            }
        }
    }

    /**
     * Global tuned Coil ImageLoader:
     * - 25% RAM memory cache + 100 MB disk cache for instant thumbnail/avatar rendering
     * - RGB_565 bitmap config cuts thumbnail RAM usage by 50%
     * - Shares YouTubeRepository's connection-pooled OkHttpClient
     */
    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient { youtubeRepository.okHttpClient }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "sonaflow_image_cache"))
                    .maxSizeBytes(100L * 1024L * 1024L)
                    .build()
            }
            .bitmapConfig(Bitmap.Config.RGB_565)
            .precision(Precision.INEXACT)
            .crossfade(120)
            .respectCacheHeaders(false)
            .build()
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val downloadChannel = NotificationChannel(
            CHANNEL_DOWNLOADS,
            "تنزيلات SonaFlow أوفلاين",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "عرض تقدم تنزيل الفيديوهات والملفات الصوتية"
            setShowBadge(false)
        }
        nm.createNotificationChannel(downloadChannel)
    }

    companion object {
        const val CHANNEL_DOWNLOADS = "sonaflow_downloads"
    }
}
