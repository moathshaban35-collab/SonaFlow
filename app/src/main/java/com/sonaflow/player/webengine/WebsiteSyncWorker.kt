package com.sonaflow.player.webengine

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.sonaflow.player.SonaFlowApp

/**
 * Background WorkManager worker that periodically synchronizes all integrated websites
 * when network connectivity is available, updating Room entities cleanly off the main thread.
 */
class WebsiteSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return runCatching {
            val app = applicationContext as SonaFlowApp
            app.websiteRepository.syncAllWebsites()
            Result.success()
        }.getOrElse {
            Result.retry()
        }
    }
}
