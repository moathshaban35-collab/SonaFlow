package com.sonaflow.player

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import com.sonaflow.player.data.db.SonaFlowDatabase
import com.sonaflow.player.data.prefs.SonaFlowPrefs
import com.sonaflow.player.download.DownloadManagerHelper
import com.sonaflow.player.extractor.YouTubeRepository

class SonaFlowApp : Application() {

    lateinit var prefs: SonaFlowPrefs
        private set

    lateinit var database: SonaFlowDatabase
        private set

    lateinit var youtubeRepository: YouTubeRepository
        private set

    lateinit var downloadManager: DownloadManagerHelper
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = SonaFlowPrefs(this)
        database = SonaFlowDatabase.getInstance(this)
        youtubeRepository = YouTubeRepository()
        downloadManager = DownloadManagerHelper(this, database.downloadDao())
        createNotificationChannels()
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
