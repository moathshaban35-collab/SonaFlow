package com.sonaflow.player.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.sonaflow.player.SonaFlowApp
import com.sonaflow.player.data.db.HistoryEntity
import com.sonaflow.player.data.model.LoopMode
import com.sonaflow.player.data.model.PlaybackSourceMode
import com.sonaflow.player.data.model.QualityOption
import com.sonaflow.player.data.model.ResolvedPlaybackStream
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import kotlin.random.Random

@OptIn(UnstableApi::class)
class SonaFlowPlaybackService : MediaSessionService() {

    private lateinit var exoPlayer: ExoPlayer
    private lateinit var forwardingPlayer: SonaFlowForwardingPlayer
    private var mediaSession: MediaSession? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null
    private var watchProgressJob: Job? = null

    private val app: SonaFlowApp get() = application as SonaFlowApp

    override fun onCreate() {
        super.onCreate()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val sourceFactory = SonaFlowMediaSourceFactory(this, app.youtubeRepository.okHttpClient)

        exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(sourceFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    startWatchSignalTracker()
                } else {
                    flushWatchProgressSignal()
                    watchProgressJob?.cancel()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    flushWatchProgressSignal(completed = true)
                    handleTrackEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val track = PlaybackStateHolder.state.value.currentTrack
                if (track != null && !track.isOffline) {
                    // Retry once with force-refreshed stream URLs in case a signed URL expired
                    val alreadyRetried = PlaybackStateHolder.state.value.errorMessage == RETRY_MARKER
                    if (!alreadyRetried) {
                        PlaybackStateHolder.updateState { it.copy(errorMessage = RETRY_MARKER) }
                        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                        loadTrackInternal(
                            track = track,
                            quality = PlaybackStateHolder.state.value.activeQuality,
                            startPositionMs = pos,
                            autoPlay = true,
                            forceRefresh = true
                        )
                        return
                    }
                }
                PlaybackStateHolder.updateState {
                    it.copy(
                        isLoadingStream = false,
                        loadingMessage = null,
                        errorMessage = "تعذر تشغيل البث: ${error.errorCodeName}"
                    )
                }
            }
        })

        forwardingPlayer = SonaFlowForwardingPlayer(exoPlayer)

        val savedLoopMode = app.prefs.loopMode
        applyLoopMode(savedLoopMode)

        val sessionActivityIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_PLAYER, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, forwardingPlayer)
            .setSessionActivity(sessionActivityIntent)
            .setCallback(SonaFlowSessionCallback())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep playing in background if currently playing; otherwise cleanly stop service.
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        watchProgressJob?.cancel()
        loadJob?.cancel()
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    private inner class SonaFlowSessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(SessionCommand(CMD_PLAY_QUEUE, Bundle.EMPTY))
                .add(SessionCommand(CMD_SWITCH_QUALITY, Bundle.EMPTY))
                .add(SessionCommand(CMD_TOGGLE_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(CMD_TOGGLE_REPEAT, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(sessionCommands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                CMD_PLAY_QUEUE -> {
                    val index = args.getInt(ARG_INDEX, 0)
                    val qualityPref = args.getString(ARG_QUALITY)
                    val quality = if (qualityPref != null) {
                        QualityOption.fromPref(qualityPref)
                    } else {
                        app.prefs.defaultQuality
                    }
                    val queue = PlaybackStateHolder.state.value.queue
                    val track = queue.getOrNull(index)
                    if (track != null) {
                        PlaybackStateHolder.updateState {
                            it.copy(
                                currentTrack = track,
                                currentIndex = index,
                                activeQuality = quality,
                                errorMessage = null
                            )
                        }
                        loadTrackInternal(track, quality, startPositionMs = 0L, autoPlay = true)
                    }
                }

                CMD_SWITCH_QUALITY -> {
                    val quality = QualityOption.fromPref(args.getString(ARG_QUALITY))
                    switchQualityMidPlayback(quality)
                }

                CMD_TOGGLE_SHUFFLE -> {
                    PlaybackStateHolder.updateState {
                        it.copy(shuffleEnabled = !it.shuffleEnabled)
                    }
                }

                CMD_TOGGLE_REPEAT -> {
                    val nextMode = PlaybackStateHolder.state.value.loopMode.next()
                    applyLoopMode(nextMode)
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    /**
     * ForwardingPlayer ensures Next/Previous and RepeatMode from Player UI, Mini-Player,
     * PiP RemoteActions, Lock-Screen Notification, and Bluetooth headsets all drive our real queue seamlessly.
     */
    private inner class SonaFlowForwardingPlayer(player: Player) : ForwardingPlayer(player) {
        override fun getAvailableCommands(): Player.Commands {
            return super.getAvailableCommands().buildUpon()
                .add(COMMAND_SEEK_TO_NEXT)
                .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(COMMAND_SEEK_TO_PREVIOUS)
                .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .add(COMMAND_SET_REPEAT_MODE)
                .build()
        }

        override fun isCommandAvailable(command: Int): Boolean {
            return when (command) {
                COMMAND_SEEK_TO_NEXT,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                COMMAND_SEEK_TO_PREVIOUS,
                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> PlaybackStateHolder.state.value.queue.isNotEmpty()
                COMMAND_SET_REPEAT_MODE -> true
                else -> super.isCommandAvailable(command)
            }
        }

        override fun getRepeatMode(): Int {
            return PlaybackStateHolder.state.value.loopMode.playerRepeatMode
        }

        override fun setRepeatMode(repeatMode: Int) {
            applyLoopMode(LoopMode.fromPlayerRepeatMode(repeatMode))
        }

        override fun hasNextMediaItem(): Boolean {
            return PlaybackStateHolder.state.value.queue.size > 1
        }

        override fun hasPreviousMediaItem(): Boolean {
            return PlaybackStateHolder.state.value.queue.isNotEmpty()
        }

        override fun seekToNext() {
            skipToNextTrack()
        }

        override fun seekToNextMediaItem() {
            skipToNextTrack()
        }

        override fun seekToPrevious() {
            skipToPreviousTrack()
        }

        override fun seekToPreviousMediaItem() {
            skipToPreviousTrack()
        }
    }

    private fun applyLoopMode(mode: LoopMode) {
        app.prefs.loopMode = mode
        PlaybackStateHolder.updateState {
            it.copy(loopMode = mode)
        }
        exoPlayer.repeatMode = if (mode == LoopMode.ONE) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }
    }

    private fun handleTrackEnded() {
        val state = PlaybackStateHolder.state.value
        when (state.loopMode) {
            LoopMode.ONE -> {
                exoPlayer.seekTo(0L)
                exoPlayer.play()
            }
            LoopMode.ALL -> {
                if (state.queue.size > 1) {
                    skipToNextTrack()
                } else {
                    exoPlayer.seekTo(0L)
                    exoPlayer.play()
                }
            }
            LoopMode.OFF -> {
                if (state.shuffleEnabled && state.queue.size > 1) {
                    skipToNextTrack()
                } else if (state.currentIndex >= 0 && state.currentIndex + 1 < state.queue.size) {
                    val nextIndex = state.currentIndex + 1
                    val nextTrack = state.queue[nextIndex]
                    PlaybackStateHolder.updateState {
                        it.copy(
                            currentTrack = nextTrack,
                            currentIndex = nextIndex,
                            errorMessage = null
                        )
                    }
                    loadTrackInternal(nextTrack, state.activeQuality, startPositionMs = 0L, autoPlay = true)
                }
            }
        }
    }

    private fun skipToNextTrack() {
        val state = PlaybackStateHolder.state.value
        val queue = state.queue
        if (queue.isEmpty()) return

        val nextIndex = if (state.shuffleEnabled && queue.size > 1) {
            var candidate = Random.nextInt(queue.size)
            if (candidate == state.currentIndex) {
                candidate = (state.currentIndex + 1) % queue.size
            }
            candidate
        } else {
            (state.currentIndex + 1) % queue.size
        }

        val nextTrack = queue[nextIndex]
        PlaybackStateHolder.updateState {
            it.copy(
                currentTrack = nextTrack,
                currentIndex = nextIndex,
                errorMessage = null
            )
        }
        loadTrackInternal(nextTrack, state.activeQuality, startPositionMs = 0L, autoPlay = true)
    }

    private fun skipToPreviousTrack() {
        if (exoPlayer.currentPosition > 3500L) {
            exoPlayer.seekTo(0L)
            if (!exoPlayer.isPlaying) exoPlayer.play()
            return
        }
        val state = PlaybackStateHolder.state.value
        val queue = state.queue
        if (queue.isEmpty()) return

        val prevIndex = if (state.currentIndex > 0) {
            state.currentIndex - 1
        } else {
            queue.lastIndex
        }
        val prevTrack = queue[prevIndex]
        PlaybackStateHolder.updateState {
            it.copy(
                currentTrack = prevTrack,
                currentIndex = prevIndex,
                errorMessage = null
            )
        }
        loadTrackInternal(prevTrack, state.activeQuality, startPositionMs = 0L, autoPlay = true)
    }

    private fun switchQualityMidPlayback(newQuality: QualityOption) {
        val state = PlaybackStateHolder.state.value
        val track = state.currentTrack ?: return
        if (track.isOffline) {
            PlaybackStateHolder.updateState {
                it.copy(activeQuality = newQuality, displayResolution = track.qualityBadge ?: "أوفلاين")
            }
            return
        }

        // Capture exact playback position & playing state BEFORE switching MediaSource
        val savedPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        val shouldResume = exoPlayer.isPlaying || exoPlayer.playWhenReady

        PlaybackStateHolder.updateState {
            it.copy(
                activeQuality = newQuality,
                isLoadingStream = true,
                loadingMessage = "جاري تبديل الجودة إلى ${newQuality.shortLabel}...",
                errorMessage = null
            )
        }

        loadTrackInternal(
            track = track,
            quality = newQuality,
            startPositionMs = savedPositionMs,
            autoPlay = shouldResume,
            forceRefresh = false
        )
    }

    private fun loadTrackInternal(
        track: TrackItem,
        quality: QualityOption,
        startPositionMs: Long,
        autoPlay: Boolean,
        forceRefresh: Boolean = false
    ) {
        loadJob?.cancel()
        loadJob = serviceScope.launch {
            // 1. Check if this track is an offline downloaded file (or has a completed download when offline)
            val localPath = track.localFilePath?.takeIf { File(it).exists() }
            if (localPath != null) {
                val resolved = ResolvedPlaybackStream(
                    mode = PlaybackSourceMode.LOCAL_FILE,
                    localFilePath = localPath,
                    effectiveQuality = quality,
                    displayResolution = track.qualityBadge ?: "أوفلاين"
                )
                applyResolvedStream(track, resolved, startPositionMs, autoPlay)
                recordHistory(track)
                return@launch
            }

            // 1b. Direct authorized web media (e.g. open HTML5 <video>/<audio> or RSS enclosure)
            val directUrl = track.directStreamUrl?.takeIf { it.isNotBlank() }
            if (directUrl != null) {
                val safeDirectUrl = runCatching {
                    com.sonaflow.player.webengine.UrlSecurityValidator.normalizeAndValidateSyntax(directUrl)
                }.getOrNull()
                if (safeDirectUrl == null) {
                    PlaybackStateHolder.updateState {
                        it.copy(
                            isLoadingStream = false,
                            loadingMessage = null,
                            errorMessage = "رابط الوسائط غير صالح أو محظور أمنياً"
                        )
                    }
                    return@launch
                }
                val lower = safeDirectUrl.lowercase()
                val resolved = when {
                    lower.contains(".m3u8") -> ResolvedPlaybackStream(
                        mode = PlaybackSourceMode.HLS,
                        videoUrl = safeDirectUrl,
                        effectiveQuality = QualityOption.AUTO,
                        displayResolution = "بث HLS"
                    )
                    track.localMediaType == com.sonaflow.player.data.model.DownloadMediaType.AUDIO ||
                        lower.contains(".mp3") || lower.contains(".m4a") || lower.contains(".ogg") -> ResolvedPlaybackStream(
                        mode = PlaybackSourceMode.AUDIO_ONLY,
                        audioUrl = safeDirectUrl,
                        effectiveQuality = QualityOption.AUDIO_ONLY,
                        displayResolution = "صوت مباشر"
                    )
                    else -> ResolvedPlaybackStream(
                        mode = PlaybackSourceMode.PROGRESSIVE,
                        videoUrl = safeDirectUrl,
                        effectiveQuality = QualityOption.AUTO,
                        displayResolution = track.qualityBadge ?: "فيديو مباشر"
                    )
                }
                applyResolvedStream(track, resolved, startPositionMs, autoPlay)
                return@launch
            }

            PlaybackStateHolder.updateState {
                it.copy(
                    isLoadingStream = true,
                    loadingMessage = if (startPositionMs > 0L) {
                        "جاري تبديل الجودة إلى ${quality.shortLabel}..."
                    } else {
                        "جاري استخراج البث بجودة عالية..."
                    }
                )
            }

            try {
                val extracted = app.youtubeRepository.extractStreams(track.videoId, forceRefresh)
                val updatedTrack = track.copy(
                    title = if (track.title.isBlank() || track.title == track.videoId || track.title == "جاري التحميل...") extracted.title else track.title,
                    channel = if (track.channel.isBlank() || track.channel == "YouTube") extracted.channel else track.channel,
                    durationSec = if (track.durationSec <= 0L) extracted.durationSec else track.durationSec,
                    viewsText = track.viewsText.ifBlank { com.sonaflow.player.data.model.FormatUtils.formatViews(extracted.viewCount) },
                    thumbnailUrl = track.thumbnailUrl.ifBlank { extracted.thumbnailUrl },
                    channelAvatarUrl = track.channelAvatarUrl.ifBlank { extracted.channelAvatarUrl },
                    channelUrl = track.channelUrl.ifBlank { extracted.channelUrl }
                )

                val resolved = extracted.selectStreamsForPlayback(quality)

                PlaybackStateHolder.updateState {
                    it.copy(
                        currentTrack = updatedTrack,
                        extractedMedia = extracted,
                        relatedTracks = if (extracted.relatedTracks.isNotEmpty()) {
                            extracted.relatedTracks
                        } else {
                            it.queue.filter { q -> q.videoId != updatedTrack.videoId }
                        },
                        activeQuality = quality,
                        displayResolution = resolved.displayResolution,
                        isLoadingStream = false,
                        loadingMessage = null,
                        errorMessage = null
                    )
                }

                applyResolvedStream(updatedTrack, resolved, startPositionMs, autoPlay)
                recordHistory(updatedTrack)

                // Personalize Watch-screen "فيديوهات مقترحة" asynchronously off main thread
                serviceScope.launch(Dispatchers.IO) {
                    val rawRelated = extracted.relatedTracks.ifEmpty {
                        app.youtubeRepository.fetchRelatedFallback(updatedTrack)
                    }
                    val personalized = app.recommendationEngine.personalizeWatchRelated(updatedTrack, rawRelated)
                    if (personalized.isNotEmpty() &&
                        PlaybackStateHolder.state.value.currentTrack?.videoId == updatedTrack.videoId
                    ) {
                        PlaybackStateHolder.updateState {
                            it.copy(relatedTracks = personalized)
                        }
                    }
                }
            } catch (e: Exception) {
                val offlineEntity = runCatching {
                    app.database.downloadDao().getCompletedForVideo(track.videoId)
                }.getOrNull()
                if (offlineEntity != null && File(offlineEntity.localFilePath).exists()) {
                    val offlineTrack = offlineEntity.toTrackItem()
                    val resolved = ResolvedPlaybackStream(
                        mode = PlaybackSourceMode.LOCAL_FILE,
                        localFilePath = offlineEntity.localFilePath,
                        effectiveQuality = quality,
                        displayResolution = "${offlineEntity.qualityLabel} • أوفلاين"
                    )
                    PlaybackStateHolder.updateState {
                        it.copy(
                            currentTrack = offlineTrack,
                            displayResolution = resolved.displayResolution,
                            isLoadingStream = false,
                            loadingMessage = null,
                            errorMessage = null
                        )
                    }
                    applyResolvedStream(offlineTrack, resolved, startPositionMs, autoPlay)
                    return@launch
                }

                PlaybackStateHolder.updateState {
                    it.copy(
                        isLoadingStream = false,
                        loadingMessage = null,
                        errorMessage = e.message ?: "تعذر استخراج البث، تأكد من الاتصال بالإنترنت"
                    )
                }
            }
        }
    }

    private fun applyResolvedStream(
        track: TrackItem,
        resolved: ResolvedPlaybackStream,
        startPositionMs: Long,
        autoPlay: Boolean
    ) {
        val streamKey = "${track.videoId}_${resolved.effectiveQuality.prefValue}_${UUID.randomUUID()}"
        PlaybackStateHolder.registerResolvedStream(streamKey, resolved)

        val extras = Bundle().apply {
            putString(SonaFlowMediaSourceFactory.EXTRA_STREAM_KEY, streamKey)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.channel)
            .setArtworkUri(track.thumbnailUrl.takeIf { it.isNotBlank() }?.let { Uri.parse(it) })
            .setExtras(extras)
            .build()

        val primaryUri = when (resolved.mode) {
            PlaybackSourceMode.LOCAL_FILE -> Uri.fromFile(File(resolved.localFilePath!!))
            PlaybackSourceMode.AUDIO_ONLY -> Uri.parse(resolved.audioUrl ?: "")
            else -> Uri.parse(resolved.videoUrl ?: resolved.audioUrl ?: "")
        }

        val mediaItem = MediaItem.Builder()
            .setMediaId(track.videoId)
            .setUri(primaryUri)
            .setMediaMetadata(metadata)
            .build()

        exoPlayer.repeatMode = if (PlaybackStateHolder.state.value.loopMode == LoopMode.ONE) {
            Player.REPEAT_MODE_ONE
        } else {
            Player.REPEAT_MODE_OFF
        }
        exoPlayer.setMediaItem(mediaItem, startPositionMs.coerceAtLeast(0L))
        exoPlayer.prepare()
        if (autoPlay) {
            exoPlayer.play()
        } else {
            exoPlayer.pause()
        }

        PlaybackStateHolder.updateState {
            it.copy(
                currentTrack = track,
                displayResolution = resolved.displayResolution,
                isLoadingStream = false,
                loadingMessage = null
            )
        }
    }

    private fun startWatchSignalTracker() {
        watchProgressJob?.cancel()
        watchProgressJob = serviceScope.launch {
            while (true) {
                kotlinx.coroutines.delay(10_000L)
                flushWatchProgressSignal()
            }
        }
    }

    private fun flushWatchProgressSignal(completed: Boolean = false) {
        val track = PlaybackStateHolder.state.value.currentTrack ?: return
        val posMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        val durMs = exoPlayer.duration.takeIf { it > 0L && it != C.TIME_UNSET }
            ?: (track.durationSec * 1000L).takeIf { it > 0L }
            ?: return
        val watchedSec = (posMs / 1000L).coerceAtLeast(0L)
        val ratio = if (completed) 1.0f else (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                app.database.historyDao().updateWatchProgress(
                    videoId = track.videoId,
                    positionMs = posMs,
                    watchedSeconds = watchedSec,
                    completionRatio = ratio
                )
            }
        }
    }

    private fun recordHistory(track: TrackItem) {
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                val dao = app.database.historyDao()
                val existing = dao.getById(track.videoId)
                dao.upsert(
                    HistoryEntity(
                        videoId = track.videoId,
                        title = track.title,
                        channel = track.channel,
                        durationSec = track.durationSec,
                        viewsText = track.viewsText,
                        thumbnailUrl = track.thumbnailUrl,
                        lastPlayedAt = System.currentTimeMillis(),
                        lastPositionMs = existing?.lastPositionMs ?: 0L,
                        channelUrl = track.channelUrl.ifBlank { existing?.channelUrl.orEmpty() },
                        channelAvatarUrl = track.channelAvatarUrl.ifBlank { existing?.channelAvatarUrl.orEmpty() },
                        watchedSeconds = existing?.watchedSeconds ?: 0L,
                        completionRatio = existing?.completionRatio ?: 0f,
                        watchCount = (existing?.watchCount ?: 0) + 1
                    )
                )
            }
        }
    }

    companion object {
        const val CMD_PLAY_QUEUE = "com.sonaflow.player.CMD_PLAY_QUEUE"
        const val CMD_SWITCH_QUALITY = "com.sonaflow.player.CMD_SWITCH_QUALITY"
        const val CMD_TOGGLE_SHUFFLE = "com.sonaflow.player.CMD_TOGGLE_SHUFFLE"
        const val CMD_TOGGLE_REPEAT = "com.sonaflow.player.CMD_TOGGLE_REPEAT"
        const val ARG_INDEX = "arg_index"
        const val ARG_QUALITY = "arg_quality"
        const val EXTRA_OPEN_PLAYER = "extra_open_player"
        private const val RETRY_MARKER = "__RETRY__"
    }
}
