package com.sonaflow.player.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sonaflow.player.SonaFlowApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_CANCEL_DOWNLOAD) {
            val downloadId = intent.getStringExtra(EXTRA_DOWNLOAD_ID) ?: return
            val app = context.applicationContext as? SonaFlowApp ?: return
            CoroutineScope(Dispatchers.IO).launch {
                val entity = app.database.downloadDao().getById(downloadId) ?: return@launch
                app.downloadManager.cancelDownload(entity)
            }
        }
    }

    companion object {
        const val ACTION_CANCEL_DOWNLOAD = "com.sonaflow.player.ACTION_CANCEL_DOWNLOAD"
        const val EXTRA_DOWNLOAD_ID = "extra_download_id"
    }
}
