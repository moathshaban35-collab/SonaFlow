package com.sonaflow.player.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.sonaflow.player.data.model.PlaybackSourceMode
import com.sonaflow.player.extractor.OkHttpNewPipeDownloader
import okhttp3.OkHttpClient
import java.io.File

/**
 * Custom Media3 MediaSource.Factory that supports:
 * - Adaptive HD video-only + best audio-only paired cleanly via MergingMediaSource
 * - Progressive MP4 streams
 * - Audio-only streams (M4A / Opus)
 * - Offline downloaded local files (MP4 / M4A / WebM)
 */
@OptIn(UnstableApi::class)
class SonaFlowMediaSourceFactory(
    context: Context,
    okHttpClient: OkHttpClient
) : MediaSource.Factory {

    private val okHttpDataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
        .setUserAgent(OkHttpNewPipeDownloader.USER_AGENT)
        .setDefaultRequestProperties(
            mapOf(
                "Accept-Language" to "ar,en-US;q=0.9,en;q=0.8",
                "Origin" to "https://www.youtube.com",
                "Referer" to "https://www.youtube.com/"
            )
        )

    private val dataSourceFactory = DefaultDataSource.Factory(context, okHttpDataSourceFactory)
    private val defaultFactory = DefaultMediaSourceFactory(dataSourceFactory)
    private val progressiveFactory = ProgressiveMediaSource.Factory(dataSourceFactory)

    override fun setDrmSessionManagerProvider(
        drmSessionManagerProvider: DrmSessionManagerProvider
    ): MediaSource.Factory {
        defaultFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        progressiveFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(
        loadErrorHandlingPolicy: LoadErrorHandlingPolicy
    ): MediaSource.Factory {
        defaultFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        progressiveFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun getSupportedTypes(): IntArray = intArrayOf(
        C.CONTENT_TYPE_OTHER,
        C.CONTENT_TYPE_HLS,
        C.CONTENT_TYPE_DASH
    )

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val streamKey = mediaItem.mediaMetadata.extras?.getString(EXTRA_STREAM_KEY)
        val resolved = streamKey?.let { PlaybackStateHolder.getResolvedStream(it) }
            ?: return defaultFactory.createMediaSource(mediaItem)

        return when (resolved.mode) {
            PlaybackSourceMode.LOCAL_FILE -> {
                val path = resolved.localFilePath
                    ?: return defaultFactory.createMediaSource(mediaItem)
                val uri = Uri.fromFile(File(path))
                val localItem = mediaItem.buildUpon().setUri(uri).build()
                progressiveFactory.createMediaSource(localItem)
            }

            PlaybackSourceMode.MERGED_ADAPTIVE -> {
                val videoUrl = resolved.videoUrl
                val audioUrl = resolved.audioUrl
                if (!videoUrl.isNullOrBlank() && !audioUrl.isNullOrBlank()) {
                    val videoItem = mediaItem.buildUpon().setUri(Uri.parse(videoUrl)).build()
                    val audioItem = mediaItem.buildUpon().setUri(Uri.parse(audioUrl)).build()
                    val videoSource = progressiveFactory.createMediaSource(videoItem)
                    val audioSource = progressiveFactory.createMediaSource(audioItem)
                    MergingMediaSource(
                        /* adjustPeriodTimeOffsets = */ true,
                        /* clipDurations = */ true,
                        videoSource,
                        audioSource
                    )
                } else {
                    val fallbackUrl = videoUrl ?: audioUrl ?: ""
                    progressiveFactory.createMediaSource(
                        mediaItem.buildUpon().setUri(Uri.parse(fallbackUrl)).build()
                    )
                }
            }

            PlaybackSourceMode.PROGRESSIVE -> {
                val url = resolved.videoUrl ?: resolved.audioUrl ?: ""
                progressiveFactory.createMediaSource(
                    mediaItem.buildUpon().setUri(Uri.parse(url)).build()
                )
            }

            PlaybackSourceMode.AUDIO_ONLY -> {
                val url = resolved.audioUrl ?: resolved.videoUrl ?: ""
                progressiveFactory.createMediaSource(
                    mediaItem.buildUpon().setUri(Uri.parse(url)).build()
                )
            }

            PlaybackSourceMode.HLS -> {
                val url = resolved.videoUrl ?: ""
                defaultFactory.createMediaSource(
                    mediaItem.buildUpon().setUri(Uri.parse(url)).build()
                )
            }
        }
    }

    companion object {
        const val EXTRA_STREAM_KEY = "sonaflow_stream_key"
    }
}
