package com.sonaflow.player.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.imageLoader
import coil.load
import coil.request.ImageRequest
import coil.size.Scale
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.sonaflow.player.R
import com.sonaflow.player.SonaFlowApp
import com.sonaflow.player.data.cache.FeedCacheManager
import com.sonaflow.player.data.db.DownloadEntity
import com.sonaflow.player.data.db.DownloadStatus
import com.sonaflow.player.data.db.FavoriteEntity
import com.sonaflow.player.data.db.SubscriptionEntity
import com.sonaflow.player.data.model.BackgroundMode
import com.sonaflow.player.data.model.ChannelProfile
import com.sonaflow.player.data.model.DownloadMediaType
import com.sonaflow.player.data.model.FormatUtils
import com.sonaflow.player.data.model.LoopMode
import com.sonaflow.player.data.model.QualityOption
import com.sonaflow.player.data.model.SeekBarMath
import com.sonaflow.player.data.model.SeekStepOption
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.data.model.UiMode
import com.sonaflow.player.data.model.VideoCommentItem
import com.sonaflow.player.data.model.YouTubeCategory
import com.sonaflow.player.databinding.ActivityMainBinding
import com.sonaflow.player.databinding.SheetCommentsBinding
import com.sonaflow.player.databinding.SheetDownloadBinding
import com.sonaflow.player.databinding.SheetQualityBinding
import com.sonaflow.player.databinding.SheetTrackMenuBinding
import com.sonaflow.player.extractor.ChannelSession
import com.sonaflow.player.extractor.YouTubeRepository
import com.sonaflow.player.player.ActivePlaybackUiState
import com.sonaflow.player.player.PlaybackStateHolder
import com.sonaflow.player.player.SonaFlowPlaybackService
import com.sonaflow.player.ui.adapters.CarouselTrackAdapter
import com.sonaflow.player.ui.adapters.ChannelListRow
import com.sonaflow.player.ui.adapters.ChannelVideosAdapter
import com.sonaflow.player.ui.adapters.CommentListRow
import com.sonaflow.player.ui.adapters.CommentsAdapter
import com.sonaflow.player.ui.adapters.DownloadAdapter
import com.sonaflow.player.ui.adapters.SubscribedChannelChipItem
import com.sonaflow.player.ui.adapters.SubscribedChannelsAdapter
import com.sonaflow.player.ui.adapters.SuggestionAdapter
import com.sonaflow.player.ui.adapters.VerticalTrackAdapter
import com.sonaflow.player.ui.adapters.YouTubeFeedAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val app: SonaFlowApp get() = application as SonaFlowApp

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    private lateinit var recentAdapter: CarouselTrackAdapter
    private lateinit var latestAdapter: VerticalTrackAdapter
    private lateinit var youtubeFeedAdapter: YouTubeFeedAdapter
    private lateinit var ytRelatedAdapter: VerticalTrackAdapter
    private lateinit var subscribedChannelsAdapter: SubscribedChannelsAdapter
    private lateinit var subscriptionsFeedAdapter: YouTubeFeedAdapter
    private lateinit var channelVideosAdapter: ChannelVideosAdapter
    private lateinit var searchResultsAdapter: VerticalTrackAdapter
    private lateinit var suggestionAdapter: SuggestionAdapter
    private lateinit var libraryTracksAdapter: VerticalTrackAdapter
    private lateinit var downloadAdapter: DownloadAdapter
    private lateinit var websiteHubController: WebsiteHubController

    private var homeFeedTracks: List<TrackItem> = emptyList()
    private var youtubeFeedTracks: List<TrackItem> = emptyList()
    private var dailyFeaturedTrack: TrackItem? = null
    private var favoritesList: List<TrackItem> = emptyList()
    private var historyList: List<TrackItem> = emptyList()
    private var downloadsList: List<DownloadEntity> = emptyList()
    private var subscriptionsList: List<SubscriptionEntity> = emptyList()
    private var allSubscriptionFeedTracks: List<TrackItem> = emptyList()
    private var selectedSubscriptionChannelUrl: String? = null // null = All

    private var activeChannelSession: ChannelSession? = null
    private var isChannelScreenOpen = false
    private var isLoadingMoreChannelVideos = false

    private var activeLibrarySubTab = LibrarySubTab.FAVORITES
    private var selectedYouTubeCategory = YouTubeCategory.ALL
    private var isPlayerExpanded = false
    private var isAudioOnlyView = false
    private var isFullscreen = false
    private var isSeekingUser = false
    private var lastLoadedArtworkUrl: String? = null

    private var suggestionJob: Job? = null
    private var searchJob: Job? = null
    private var ytCategoryJob: Job? = null
    private var homeFeedJob: Job? = null
    private var subsFeedJob: Job? = null
    private var channelLoadJob: Job? = null
    private var channelNextPageJob: Job? = null
    private var progressUpdaterJob: Job? = null
    private var seekOverlayFadeJob: Job? = null
    private var commentsPreviewJob: Job? = null
    private var commentsSheetJob: Job? = null
    private var lastCommentsPreviewVideoId: String? = null

    private var activeSeekSide: SeekSide? = null
    private var accumulatedSeekSec: Int = 0
    private var consumedRapidSeekTap: Boolean = false

    private enum class LibrarySubTab { FAVORITES, HISTORY, DOWNLOADS }
    private enum class VideoStageStyle { SPOTIFY_CARD, YOUTUBE_EDGE_TO_EDGE, FULL_BLEED }
    private enum class SeekSide { LEFT, RIGHT }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Permission result handled gracefully */ }

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctrl = mediaController ?: return
            when (intent?.action) {
                ACTION_PIP_PREV -> ctrl.seekToPrevious()
                ACTION_PIP_PLAY_PAUSE -> togglePlayPause()
                ACTION_PIP_NEXT -> ctrl.seekToNext()
            }
        }
    }

    /**
     * Single source of truth for Play/Pause/Resume state across Spotify Player, YouTube Watch,
     * Mini-Player, Fullscreen overlay, Spinning Vinyl animation, and PiP RemoteAction icons.
     */
    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncPlayPauseUi(isPlaying)
            updatePipParams()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val ctrl = mediaController
            syncPlayPauseUi(ctrl?.isPlaying == true)
            updateSeekProgressOnce()
            updatePipParams()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            renderLoopModeUi(PlaybackStateHolder.state.value.loopMode)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Force crisp Arabic RTL layout direction regardless of system locale
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        binding.root.layoutDirection = View.LAYOUT_DIRECTION_RTL

        isAudioOnlyView = app.prefs.preferAudioOnlyView

        requestNotificationPermissionIfNeeded()
        registerPipBroadcastReceiver()
        setupBottomNavigation()
        setupHomeTab()
        setupSubscriptionsTab()
        setupChannelScreen()
        setupWebsitesHub()
        setupSearchTab()
        setupLibraryTab()
        setupBackgroundSettingsTab()
        setupMiniPlayerAndFullPlayer()
        setupBackNavigation()
        observeAppState()

        loadHomeFeeds(forceRefresh = false)
        if (app.prefs.uiMode == UiMode.YOUTUBE) {
            loadYouTubeCategory(selectedYouTubeCategory, forceRefresh = false)
        }
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        connectMediaController()
    }

    override fun onResume() {
        super.onResume()
        startProgressUpdater()
        reattachVideoSurfaceIfNeeded()
        syncPlayPauseUi(mediaController?.isPlaying == true)
        updateSeekProgressOnce()
        updatePipParams()
    }

    override fun onPause() {
        super.onPause()
        if (!isInPictureInPictureMode) {
            progressUpdaterJob?.cancel()
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode && app.prefs.backgroundMode == BackgroundMode.AUDIO) {
            binding.playerView.player = null
        }
    }

    override fun onDestroy() {
        suggestionJob?.cancel()
        searchJob?.cancel()
        ytCategoryJob?.cancel()
        homeFeedJob?.cancel()
        subsFeedJob?.cancel()
        channelLoadJob?.cancel()
        channelNextPageJob?.cancel()
        progressUpdaterJob?.cancel()
        seekOverlayFadeJob?.cancel()
        commentsPreviewJob?.cancel()
        commentsSheetJob?.cancel()
        if (::websiteHubController.isInitialized) {
            websiteHubController.destroy()
        }
        runCatching { unregisterReceiver(pipActionReceiver) }
        mediaController?.removeListener(playerListener)
        binding.playerView.player = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    // ==================== MEDIA3 CONTROLLER BINDING ====================

    private fun connectMediaController() {
        if (mediaController != null) {
            reattachVideoSurfaceIfNeeded()
            syncPlayPauseUi(mediaController?.isPlaying == true)
            return
        }
        val token = SessionToken(this, ComponentName(this, SonaFlowPlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching {
                    val controller = future.get()
                    mediaController = controller
                    controller.addListener(playerListener)
                    reattachVideoSurfaceIfNeeded()
                    syncPlayPauseUi(controller.isPlaying)
                    updateSeekProgressOnce()
                    updatePipParams()
                }
            },
            MoreExecutors.directExecutor()
        )
    }

    private fun reattachVideoSurfaceIfNeeded() {
        val ctrl = mediaController ?: return
        val shouldAttachVideo = isInPictureInPictureMode || isFullscreen || !isAudioOnlyView
        if (shouldAttachVideo) {
            if (binding.playerView.player !== ctrl) {
                binding.playerView.player = ctrl
            }
        } else {
            binding.playerView.player = null
        }
    }

    private fun togglePlayPause() {
        val ctrl = mediaController ?: return
        if (ctrl.isPlaying || (ctrl.playWhenReady && ctrl.playbackState == Player.STATE_BUFFERING)) {
            ctrl.pause()
        } else {
            if (ctrl.playbackState == Player.STATE_ENDED) {
                ctrl.seekTo(0L)
            } else if (ctrl.playbackState == Player.STATE_IDLE && ctrl.mediaItemCount > 0) {
                ctrl.prepare()
            }
            ctrl.play()
        }
    }

    private fun syncPlayPauseUi(isPlaying: Boolean) {
        val iconRes = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        binding.ivPlayerPlayPause.setImageResource(iconRes)
        binding.ivMiniPlayPause.setImageResource(iconRes)
        binding.btnFsPlayPause.setImageResource(iconRes)
        binding.btnYtWatchPlayPause.setImageResource(iconRes)
        binding.citrusVinylView.setSpinning(isPlaying && isAudioOnlyView && isPlayerExpanded && !isInPictureInPictureMode)
    }

    private fun playTrackFromList(
        track: TrackItem,
        queue: List<TrackItem>,
        index: Int,
        openPlayerScreen: Boolean = true
    ) {
        val effectiveQueue = if (queue.isNotEmpty()) queue else listOf(track)
        val safeIndex = index.coerceIn(0, effectiveQueue.lastIndex)

        PlaybackStateHolder.updateState {
            it.copy(
                queue = effectiveQueue,
                currentTrack = track,
                currentIndex = safeIndex,
                errorMessage = null
            )
        }

        if (track.isOffline && track.localMediaType == DownloadMediaType.AUDIO) {
            setPlayerViewMode(audioOnly = true)
        } else if (app.prefs.uiMode == UiMode.YOUTUBE) {
            setPlayerViewMode(audioOnly = false)
        } else if (app.prefs.defaultQuality == QualityOption.AUDIO_ONLY && !track.isOffline) {
            setPlayerViewMode(audioOnly = true)
        }

        if (openPlayerScreen) {
            expandPlayerOverlay()
        }

        sendCustomServiceCommand(
            SonaFlowPlaybackService.CMD_PLAY_QUEUE,
            Bundle().apply {
                putInt(SonaFlowPlaybackService.ARG_INDEX, safeIndex)
                putString(SonaFlowPlaybackService.ARG_QUALITY, app.prefs.defaultQuality.prefValue)
            }
        )
    }

    private fun switchQuality(option: QualityOption) {
        if (option == QualityOption.AUDIO_ONLY) {
            if (!isFullscreen) {
                setPlayerViewMode(audioOnly = true)
            }
        } else if (isAudioOnlyView) {
            setPlayerViewMode(audioOnly = false)
        }

        sendCustomServiceCommand(
            SonaFlowPlaybackService.CMD_SWITCH_QUALITY,
            Bundle().apply {
                putString(SonaFlowPlaybackService.ARG_QUALITY, option.prefValue)
            }
        )
    }

    private fun sendCustomServiceCommand(action: String, args: Bundle) {
        val ctrl = mediaController
        if (ctrl != null) {
            ctrl.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)
        } else {
            connectMediaController()
            lifecycleScope.launch {
                delay(400)
                mediaController?.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)
            }
        }
    }

    // ==================== UI MODE SWITCHING (SPOTIFY <-> YOUTUBE) ====================

    private fun toggleUiMode() {
        val next = if (app.prefs.uiMode == UiMode.SPOTIFY) UiMode.YOUTUBE else UiMode.SPOTIFY
        app.prefs.uiMode = next
        Toast.makeText(this, "تم التبديل إلى ${next.arabicLabel}", Toast.LENGTH_SHORT).show()
    }

    private fun applyUiMode(mode: UiMode) {
        val isYoutube = mode == UiMode.YOUTUBE

        if (isYoutube) {
            binding.ivTopBrandIcon.setImageResource(R.drawable.ic_youtube_play)
            binding.ivTopUiMode.setImageResource(R.drawable.ic_music_note)
            binding.tvTopUiMode.text = UiMode.SPOTIFY.shortLabel
            binding.ivPlayerUiModeIcon.setImageResource(R.drawable.ic_music_note)
            binding.tvPlayerUiModeText.text = UiMode.SPOTIFY.shortLabel
        } else {
            binding.ivTopBrandIcon.setImageResource(R.drawable.ic_music_note)
            binding.ivTopUiMode.setImageResource(R.drawable.ic_youtube_play)
            binding.tvTopUiMode.text = UiMode.YOUTUBE.shortLabel
            binding.ivPlayerUiModeIcon.setImageResource(R.drawable.ic_youtube_play)
            binding.tvPlayerUiModeText.text = UiMode.YOUTUBE.shortLabel
        }

        val bg = binding.includeTabBackground
        bg.optionUiSpotify.setBackgroundResource(
            if (!isYoutube) R.drawable.bg_espresso_card_selected else R.drawable.bg_espresso_card
        )
        bg.optionUiYoutube.setBackgroundResource(
            if (isYoutube) R.drawable.bg_espresso_card_selected else R.drawable.bg_espresso_card
        )
        bg.ivCheckUiSpotify.isVisible = !isYoutube
        bg.ivCheckUiYoutube.isVisible = isYoutube

        binding.includeTabHome.spotifyHomeContainer.isVisible = !isYoutube
        binding.includeTabHome.youtubeHomeContainer.isVisible = isYoutube
        if (isYoutube && youtubeFeedTracks.isEmpty()) {
            loadYouTubeCategory(selectedYouTubeCategory, forceRefresh = false)
        }

        if (!isInPictureInPictureMode && !isFullscreen) {
            applyNormalPlayerModeLayout(mode)
        }
    }

    private fun applyNormalPlayerModeLayout(mode: UiMode) {
        val isYoutube = mode == UiMode.YOUTUBE
        binding.playerHeader.isVisible = true
        binding.viewModeToggleContainer.isVisible = !isYoutube
        binding.playerControlsSection.isVisible = !isYoutube
        binding.youtubeWatchSection.isVisible = isYoutube
        binding.videoCornerOverlay.isVisible = true
        binding.fullscreenControlsBar.isVisible = false
        binding.fullscreenQualityOverlay.isVisible = false

        applyVideoStageStyle(
            if (isYoutube) VideoStageStyle.YOUTUBE_EDGE_TO_EDGE else VideoStageStyle.SPOTIFY_CARD
        )
        binding.videoAspectWrapper.isVisible = !isAudioOnlyView
        binding.vinylStageContainer.isVisible = isAudioOnlyView
        binding.btnYtWatchAudioVinylToggle.text = if (isAudioOnlyView) "عرض الفيديو" else "وضع الصوت"
        reattachVideoSurfaceIfNeeded()
        updateSeekProgressOnce()
    }

    // ==================== PICTURE-IN-PICTURE & BACKGROUND MODES ====================

    private fun registerPipBroadcastReceiver() {
        val filter = IntentFilter().apply {
            addAction(ACTION_PIP_PREV)
            addAction(ACTION_PIP_PLAY_PAUSE)
            addAction(ACTION_PIP_NEXT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipActionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(pipActionReceiver, filter)
        }
    }

    private fun buildPipParams(): PictureInPictureParams {
        val isPlaying = mediaController?.isPlaying == true
        val prevAction = RemoteAction(
            Icon.createWithResource(this, R.drawable.ic_skip_previous),
            getString(R.string.pip_prev),
            getString(R.string.pip_prev),
            PendingIntent.getBroadcast(
                this, 101, Intent(ACTION_PIP_PREV).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        val playPauseAction = RemoteAction(
            Icon.createWithResource(this, if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play),
            getString(if (isPlaying) R.string.pip_pause else R.string.pip_play),
            getString(if (isPlaying) R.string.pip_pause else R.string.pip_play),
            PendingIntent.getBroadcast(
                this, 102, Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        val nextAction = RemoteAction(
            Icon.createWithResource(this, R.drawable.ic_skip_next),
            getString(R.string.pip_next),
            getString(R.string.pip_next),
            PendingIntent.getBroadcast(
                this, 103, Intent(ACTION_PIP_NEXT).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setActions(listOf(prevAction, playPauseAction, nextAction))

        val rect = Rect()
        if (binding.playerView.getGlobalVisibleRect(rect) && !rect.isEmpty) {
            builder.setSourceRectHint(rect)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val shouldAutoEnter = app.prefs.backgroundMode == BackgroundMode.PIP &&
                isPlaying &&
                PlaybackStateHolder.state.value.currentTrack != null
            builder.setAutoEnterEnabled(shouldAutoEnter)
            builder.setSeamlessResizeEnabled(true)
        }

        return builder.build()
    }

    private fun updatePipParams() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        runCatching { setPictureInPictureParams(buildPipParams()) }
    }

    private fun enterPipNow() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "وضع النافذة العائمة غير مدعوم على هذا الجهاز", Toast.LENGTH_SHORT).show()
            return
        }
        if (PlaybackStateHolder.state.value.currentTrack == null) {
            Toast.makeText(this, "شغّل مقطعاً أولاً للدخول في النافذة العائمة", Toast.LENGTH_SHORT).show()
            return
        }
        binding.playerOverlayContainer.isVisible = true
        binding.videoAspectWrapper.isVisible = true
        binding.vinylStageContainer.isVisible = false
        binding.playerView.player = mediaController
        runCatching { enterPictureInPictureMode(buildPipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (app.prefs.backgroundMode == BackgroundMode.PIP &&
            mediaController?.isPlaying == true &&
            PlaybackStateHolder.state.value.currentTrack != null &&
            !isInPictureInPictureMode
        ) {
            enterPipNow()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            binding.appShellContainer.isVisible = false
            binding.playerOverlayContainer.isVisible = true
            binding.playerHeader.isVisible = false
            binding.viewModeToggleContainer.isVisible = false
            binding.playerControlsSection.isVisible = false
            binding.youtubeWatchSection.isVisible = false
            binding.videoCornerOverlay.isVisible = false
            binding.fullscreenControlsBar.isVisible = false
            binding.fullscreenQualityOverlay.isVisible = false
            binding.vinylStageContainer.isVisible = false
            binding.videoAspectWrapper.isVisible = true
            binding.citrusVinylView.setSpinning(false)
            resetDoubleTapSeekOverlays()
            binding.playerView.player = mediaController
            applyVideoStageStyle(VideoStageStyle.FULL_BLEED)
        } else {
            if (isFullscreen) {
                applyFullscreenUiState(true)
            } else {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                    PlaybackStateHolder.state.value.currentTrack != null
                ) {
                    isPlayerExpanded = true
                }
                binding.appShellContainer.isVisible = true
                binding.playerOverlayContainer.isVisible = isPlayerExpanded
                applyNormalPlayerModeLayout(app.prefs.uiMode)
                setPlayerViewMode(isAudioOnlyView)
            }
            updatePipParams()
        }
    }

    private fun applyVideoStageStyle(style: VideoStageStyle) {
        val stageLp = binding.mediaStageContainer.layoutParams as LinearLayout.LayoutParams
        val wrapperLp = binding.videoAspectWrapper.layoutParams
        val cardLp = binding.videoCardContainer.layoutParams as ConstraintLayout.LayoutParams

        when (style) {
            VideoStageStyle.FULL_BLEED -> {
                binding.mediaStageContainer.setPadding(0, 0, 0, 0)
                stageLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                stageLp.height = ViewGroup.LayoutParams.MATCH_PARENT
                wrapperLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                wrapperLp.height = ViewGroup.LayoutParams.MATCH_PARENT
                cardLp.dimensionRatio = null
                binding.videoCardContainer.radius = 0f
                binding.videoCardContainer.strokeWidth = 0
            }

            VideoStageStyle.YOUTUBE_EDGE_TO_EDGE -> {
                binding.mediaStageContainer.setPadding(0, 0, 0, 0)
                stageLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                stageLp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                wrapperLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                wrapperLp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                cardLp.dimensionRatio = "16:9"
                binding.videoCardContainer.radius = 0f
                binding.videoCardContainer.strokeWidth = 0
            }

            VideoStageStyle.SPOTIFY_CARD -> {
                val hPad = dpToPx(16)
                binding.mediaStageContainer.setPadding(hPad, 0, hPad, 0)
                stageLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                stageLp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                wrapperLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                wrapperLp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                cardLp.dimensionRatio = "16:9"
                binding.videoCardContainer.radius = dpToPx(18).toFloat()
                binding.videoCardContainer.strokeWidth = dpToPx(1)
            }
        }

        binding.mediaStageContainer.layoutParams = stageLp
        binding.videoAspectWrapper.layoutParams = wrapperLp
        binding.videoCardContainer.layoutParams = cardLp
    }

    // ==================== FULLSCREEN MODE ====================

    private fun toggleFullscreen() {
        if (isAudioOnlyView) {
            setPlayerViewMode(audioOnly = false)
        }
        isFullscreen = !isFullscreen
        applyFullscreenUiState(isFullscreen)
    }

    private fun applyFullscreenUiState(fullscreen: Boolean) {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        binding.fullscreenQualityOverlay.isVisible = false
        if (fullscreen) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())

            binding.appShellContainer.isVisible = false
            binding.playerOverlayContainer.isVisible = true
            binding.playerHeader.isVisible = false
            binding.viewModeToggleContainer.isVisible = false
            binding.playerControlsSection.isVisible = false
            binding.youtubeWatchSection.isVisible = false
            binding.vinylStageContainer.isVisible = false
            binding.videoAspectWrapper.isVisible = true
            binding.videoCornerOverlay.isVisible = false
            binding.fullscreenControlsBar.isVisible = true

            binding.fullscreenControlsBar.layoutDirection = View.LAYOUT_DIRECTION_LTR
            binding.fsSeekBar.layoutDirection = View.LAYOUT_DIRECTION_LTR
            binding.fsSeekBar.max = SeekBarMath.SEEK_BAR_MAX

            val currentState = PlaybackStateHolder.state.value
            binding.tvFsQuality.text = currentState.displayResolution
            renderLoopModeUi(currentState.loopMode)

            binding.playerView.player = mediaController
            applyVideoStageStyle(VideoStageStyle.FULL_BLEED)
            syncPlayPauseUi(mediaController?.isPlaying == true)
            updateSeekProgressOnce()
            startProgressUpdater()
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            insetsController.show(WindowInsetsCompat.Type.systemBars())

            binding.appShellContainer.isVisible = true
            binding.playerOverlayContainer.isVisible = isPlayerExpanded
            applyNormalPlayerModeLayout(app.prefs.uiMode)
            setPlayerViewMode(isAudioOnlyView)
            updateSeekProgressOnce()
        }
    }

    // ==================== TAB NAVIGATION ====================

    private fun setupBottomNavigation() {
        binding.btnTopWebsites.setOnClickListener {
            closeChannelScreen()
            websiteHubController.openDashboard()
        }
        binding.btnTopUiMode.setOnClickListener { toggleUiMode() }
        binding.btnTopSettings.setOnClickListener {
            closeChannelScreen()
            if (::websiteHubController.isInitialized) websiteHubController.close()
            binding.bottomNav.selectedItemId = R.id.nav_background
        }
        binding.bottomNav.setOnItemSelectedListener { item ->
            closeChannelScreen()
            if (::websiteHubController.isInitialized) websiteHubController.close()
            showTab(item.itemId)
            true
        }
        showTab(R.id.nav_home)
    }

    private fun setupWebsitesHub() {
        websiteHubController = WebsiteHubController(
            context = this,
            binding = binding.includeWebsitesHub,
            repository = app.websiteRepository,
            scope = lifecycleScope,
            onPlayDirectMedia = { track ->
                playTrackFromList(track, listOf(track), 0, openPlayerScreen = true)
            },
            onPlayYouTubeUrl = { ytUrl ->
                playDirectYouTubeUrl(ytUrl)
            },
            onWebsiteCountChanged = { count ->
                binding.tvTopWebsites.text = if (count > 0) {
                    "${getString(R.string.btn_top_websites)} ($count)"
                } else {
                    getString(R.string.btn_top_websites)
                }
            }
        )
        websiteHubController.initialize()
    }

    private fun showTab(tabId: Int) {
        binding.includeTabHome.root.isVisible = tabId == R.id.nav_home
        binding.includeTabSubscriptions.root.isVisible = tabId == R.id.nav_subscriptions
        binding.includeTabSearch.root.isVisible = tabId == R.id.nav_search
        binding.includeTabLibrary.root.isVisible = tabId == R.id.nav_library
        binding.includeTabBackground.root.isVisible = tabId == R.id.nav_background

        if (tabId == R.id.nav_subscriptions && subscriptionsList.isNotEmpty() && allSubscriptionFeedTracks.isEmpty()) {
            loadSubscriptionsFeed(forceRefresh = false)
        }
    }

    // ==================== HOME TAB (SPOTIFY + PERSONALIZED YOUTUBE TOPICS) ====================

    private fun setupHomeTab() {
        val home = binding.includeTabHome

        recentAdapter = CarouselTrackAdapter { track, list, index ->
            playTrackFromList(track, list, index)
        }
        home.rvRecentCarousel.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        home.rvRecentCarousel.adapter = recentAdapter
        home.rvRecentCarousel.setItemViewCacheSize(12)

        latestAdapter = VerticalTrackAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) },
            onChannelClick = { track -> openChannelFromTrack(track) }
        )
        home.rvLatestList.layoutManager = LinearLayoutManager(this)
        home.rvLatestList.adapter = latestAdapter
        home.rvLatestList.setItemViewCacheSize(16)

        youtubeFeedAdapter = YouTubeFeedAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) },
            onChannelClick = { track -> openChannelFromTrack(track) }
        )
        home.rvYoutubeFeed.layoutManager = LinearLayoutManager(this)
        home.rvYoutubeFeed.adapter = youtubeFeedAdapter
        home.rvYoutubeFeed.setHasFixedSize(true)
        home.rvYoutubeFeed.setItemViewCacheSize(14)
        renderYouTubeCategoryChips()

        home.homeSwipeRefresh.setColorSchemeColors(ContextCompat.getColor(this, R.color.citrus_orange))
        home.homeSwipeRefresh.setProgressBackgroundColorSchemeColor(
            ContextCompat.getColor(this, R.color.surface_card_elevated)
        )
        home.homeSwipeRefresh.setOnRefreshListener {
            if (app.prefs.uiMode == UiMode.YOUTUBE) {
                loadYouTubeCategory(selectedYouTubeCategory, forceRefresh = true)
            } else {
                loadHomeFeeds(forceRefresh = true)
            }
        }

        home.btnHeroShuffle.setOnClickListener {
            val pool = (homeFeedTracks + favoritesList).distinctBy { it.videoId }
            if (pool.isEmpty()) {
                Toast.makeText(this, "جاري تحميل الموسيقى...", Toast.LENGTH_SHORT).show()
                loadHomeFeeds(forceRefresh = true)
                return@setOnClickListener
            }
            val shuffled = pool.shuffled()
            playTrackFromList(shuffled.first(), shuffled, 0)
        }

        home.cardHomeFavorites.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_library
            selectLibrarySubTab(LibrarySubTab.FAVORITES)
        }

        home.cardHomeBgMode.setOnClickListener {
            val next = if (app.prefs.backgroundMode == BackgroundMode.PIP) {
                BackgroundMode.AUDIO
            } else {
                BackgroundMode.PIP
            }
            app.prefs.backgroundMode = next
            Toast.makeText(this, "وضع الخلفية: ${next.arabicLabel}", Toast.LENGTH_SHORT).show()
        }

        home.bannerDailySqueeze.setOnClickListener {
            val featured = dailyFeaturedTrack ?: homeFeedTracks.firstOrNull()
            if (featured != null) {
                val idx = homeFeedTracks.indexOfFirst { it.videoId == featured.videoId }.coerceAtLeast(0)
                playTrackFromList(featured, homeFeedTracks.ifEmpty { listOf(featured) }, idx)
            }
        }
    }

    private fun renderYouTubeCategoryChips() {
        val container = binding.includeTabHome.ytCategoryChipsContainer
        container.removeAllViews()
        for (cat in YouTubeCategory.entries) {
            val chip = createStyledPillChip(cat.arabicLabel, selected = cat == selectedYouTubeCategory) {
                if (selectedYouTubeCategory != cat) {
                    selectedYouTubeCategory = cat
                    renderYouTubeCategoryChips()
                    loadYouTubeCategory(cat, forceRefresh = false)
                }
            }
            container.addView(chip)
        }
    }

    /**
     * Stale-while-revalidate topic loader:
     * - Displays Room/memory cached feed instantly (0ms spinner)
     * - Powers "الكل" (For You) with our on-device RecommendationEngine
     * - Cancels previous stale coroutine immediately when switching topics
     */
    private fun loadYouTubeCategory(category: YouTubeCategory, forceRefresh: Boolean) {
        val home = binding.includeTabHome
        ytCategoryJob?.cancel()
        ytCategoryJob = lifecycleScope.launch {
            val cacheKey = if (category == YouTubeCategory.ALL) FeedCacheManager.KEY_FOR_YOU else category.cacheKey
            val cached = app.feedCache.get(cacheKey, FeedCacheManager.DEFAULT_TTL_MS)

            if (cached != null && cached.items.isNotEmpty()) {
                youtubeFeedTracks = cached.items
                youtubeFeedAdapter.submitList(cached.items) {
                    home.rvYoutubeFeed.scrollToPosition(0)
                }
                if (!forceRefresh && cached.isFresh) {
                    home.ytHomeLoadingIndicator.isVisible = false
                    home.homeSwipeRefresh.isRefreshing = false
                    return@launch
                }
            }

            home.ytHomeLoadingIndicator.isVisible = true
            try {
                val freshItems = if (category == YouTubeCategory.ALL) {
                    app.recommendationEngine.buildPersonalizedForYouFeed(forceRefresh = true)
                } else {
                    val fetched = app.youtubeRepository.fetchYouTubeCategoryFeed(category, forceRefresh)
                    if (fetched.isNotEmpty()) {
                        app.feedCache.put(cacheKey, fetched)
                    }
                    fetched
                }

                if (freshItems.isNotEmpty()) {
                    youtubeFeedTracks = freshItems
                    youtubeFeedAdapter.submitList(freshItems) {
                        if (cached == null || forceRefresh) {
                            home.rvYoutubeFeed.scrollToPosition(0)
                        }
                    }
                }
            } catch (_: Exception) {
                if (cached == null) {
                    Toast.makeText(this@MainActivity, "تعذر تحميل الفيديوهات — تحقق من الاتصال", Toast.LENGTH_SHORT).show()
                }
            } finally {
                home.ytHomeLoadingIndicator.isVisible = false
                home.homeSwipeRefresh.isRefreshing = false
            }
        }
    }

    private fun loadHomeFeeds(forceRefresh: Boolean) {
        val home = binding.includeTabHome
        homeFeedJob?.cancel()
        homeFeedJob = lifecycleScope.launch {
            val cached = app.feedCache.get(FeedCacheManager.KEY_SPOTIFY_HOME, FeedCacheManager.DEFAULT_TTL_MS)
            if (cached != null && cached.items.isNotEmpty()) {
                applySpotifyHomeFeed(cached.items)
                if (!forceRefresh && cached.isFresh) {
                    home.homeLoadingIndicator.isVisible = false
                    home.homeSwipeRefresh.isRefreshing = false
                    return@launch
                }
            }

            home.homeLoadingIndicator.isVisible = true
            try {
                val bundle = app.youtubeRepository.fetchHomeFeeds()
                if (bundle.latestAdditions.isNotEmpty()) {
                    app.feedCache.put(FeedCacheManager.KEY_SPOTIFY_HOME, bundle.latestAdditions)
                    applySpotifyHomeFeed(bundle.latestAdditions, bundle.featuredDaily, bundle.arabicHits)
                }
            } catch (_: Exception) {
                if (cached == null) {
                    Toast.makeText(this@MainActivity, "تعذر تحديث القائمة — تحقق من الاتصال", Toast.LENGTH_SHORT).show()
                }
            } finally {
                home.homeLoadingIndicator.isVisible = false
                home.homeSwipeRefresh.isRefreshing = false
            }
        }
    }

    private fun applySpotifyHomeFeed(
        tracks: List<TrackItem>,
        featuredOverride: TrackItem? = null,
        arabicOverride: List<TrackItem>? = null
    ) {
        val home = binding.includeTabHome
        homeFeedTracks = tracks
        dailyFeaturedTrack = featuredOverride ?: tracks.firstOrNull()
        latestAdapter.submitList(tracks)

        if (historyList.isEmpty()) {
            recentAdapter.submitList((arabicOverride ?: tracks).take(10))
        }

        dailyFeaturedTrack?.let { daily ->
            home.tvDailyTitle.text = daily.title
            home.tvDailyChannel.text = daily.channel
            home.ivDailyThumb.load(daily.thumbnailUrl) {
                size(160, 160)
                scale(Scale.FILL)
                placeholder(R.drawable.bg_thumb_placeholder)
            }
        }
    }

    // ==================== SUBSCRIPTIONS TAB ("الاشتراكات") ====================

    private fun setupSubscriptionsTab() {
        val subs = binding.includeTabSubscriptions

        subscribedChannelsAdapter = SubscribedChannelsAdapter(
            onChipClick = { chip ->
                selectedSubscriptionChannelUrl = chip.channelUrl
                renderSubscribedChannelsStrip()
                applySubscriptionsFilter()
            },
            onChipLongClick = { chip ->
                chip.channelUrl?.let { openChannelScreen(it, chip.channelName) }
            }
        )
        subs.rvSubscribedChannels.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        subs.rvSubscribedChannels.adapter = subscribedChannelsAdapter
        subs.rvSubscribedChannels.setHasFixedSize(true)

        subscriptionsFeedAdapter = YouTubeFeedAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) },
            onChannelClick = { track -> openChannelFromTrack(track) }
        )
        subs.rvSubscriptionsFeed.layoutManager = LinearLayoutManager(this)
        subs.rvSubscriptionsFeed.adapter = subscriptionsFeedAdapter
        subs.rvSubscriptionsFeed.setHasFixedSize(true)
        subs.rvSubscriptionsFeed.setItemViewCacheSize(14)

        subs.subsSwipeRefresh.setColorSchemeColors(ContextCompat.getColor(this, R.color.citrus_orange))
        subs.subsSwipeRefresh.setProgressBackgroundColorSchemeColor(
            ContextCompat.getColor(this, R.color.surface_card_elevated)
        )
        subs.subsSwipeRefresh.setOnRefreshListener {
            loadSubscriptionsFeed(forceRefresh = true)
        }

        subs.btnSubsOpenChannel.setOnClickListener {
            val url = selectedSubscriptionChannelUrl ?: return@setOnClickListener
            val sub = subscriptionsList.firstOrNull { it.channelUrl == url }
            openChannelScreen(url, sub?.channelName.orEmpty())
        }
    }

    private fun renderSubscribedChannelsStrip() {
        val subs = binding.includeTabSubscriptions
        val hasSubs = subscriptionsList.isNotEmpty()
        subs.subsChannelsHeader.isVisible = hasSubs
        subs.subsEmptyState.isVisible = !hasSubs
        subs.subsSwipeRefresh.isVisible = hasSubs

        if (!hasSubs) {
            selectedSubscriptionChannelUrl = null
            subscriptionsFeedAdapter.submitList(emptyList())
            return
        }

        if (selectedSubscriptionChannelUrl != null &&
            subscriptionsList.none { it.channelUrl == selectedSubscriptionChannelUrl }
        ) {
            selectedSubscriptionChannelUrl = null
        }

        val chips = buildList {
            add(
                SubscribedChannelChipItem(
                    channelUrl = null,
                    channelName = getString(R.string.subs_all_channels),
                    avatarUrl = "",
                    isSelected = selectedSubscriptionChannelUrl == null
                )
            )
            for (s in subscriptionsList) {
                add(
                    SubscribedChannelChipItem(
                        channelUrl = s.channelUrl,
                        channelName = s.channelName,
                        avatarUrl = s.avatarUrl,
                        isSelected = selectedSubscriptionChannelUrl == s.channelUrl
                    )
                )
            }
        }
        subscribedChannelsAdapter.submitList(chips)

        val activeSub = subscriptionsList.firstOrNull { it.channelUrl == selectedSubscriptionChannelUrl }
        subs.subsFilterBar.isVisible = activeSub != null
        if (activeSub != null) {
            subs.tvSubsFilterLabel.text = "فيديوهات ${activeSub.channelName}"
        }
    }

    private fun applySubscriptionsFilter() {
        val filterUrl = selectedSubscriptionChannelUrl
        val filtered = if (filterUrl == null) {
            allSubscriptionFeedTracks
        } else {
            val subName = subscriptionsList.firstOrNull { it.channelUrl == filterUrl }?.channelName
            allSubscriptionFeedTracks.filter {
                it.channelUrl == filterUrl ||
                    (!subName.isNullOrBlank() && it.channel.equals(subName, ignoreCase = true))
            }
        }
        subscriptionsFeedAdapter.submitList(filtered)
    }

    private fun loadSubscriptionsFeed(forceRefresh: Boolean) {
        val subs = binding.includeTabSubscriptions
        if (subscriptionsList.isEmpty()) {
            subs.subsSwipeRefresh.isRefreshing = false
            subs.subsLoadingBar.isVisible = false
            return
        }

        subsFeedJob?.cancel()
        subsFeedJob = lifecycleScope.launch {
            val cached = app.feedCache.get(
                FeedCacheManager.KEY_SUBSCRIPTIONS_FEED,
                FeedCacheManager.SUBSCRIPTIONS_TTL_MS
            )
            if (cached != null && cached.items.isNotEmpty()) {
                allSubscriptionFeedTracks = cached.items
                applySubscriptionsFilter()
                if (!forceRefresh && cached.isFresh) {
                    subs.subsLoadingBar.isVisible = false
                    subs.subsSwipeRefresh.isRefreshing = false
                    return@launch
                }
            }

            subs.subsLoadingBar.isVisible = true
            try {
                val fresh = app.youtubeRepository.fetchSubscriptionsFeed(subscriptionsList)
                if (fresh.isNotEmpty()) {
                    allSubscriptionFeedTracks = fresh
                    app.feedCache.put(FeedCacheManager.KEY_SUBSCRIPTIONS_FEED, fresh)
                    applySubscriptionsFilter()
                }
            } catch (_: Exception) {
                if (cached == null) {
                    Toast.makeText(this@MainActivity, "تعذر تحديث الاشتراكات", Toast.LENGTH_SHORT).show()
                }
            } finally {
                subs.subsLoadingBar.isVisible = false
                subs.subsSwipeRefresh.isRefreshing = false
            }
        }
    }

    private fun toggleSubscription(
        channelUrl: String?,
        channelName: String,
        avatarUrl: String = "",
        bannerUrl: String = "",
        subscriberCount: Long = -1L
    ) {
        lifecycleScope.launch {
            val resolvedUrl = app.youtubeRepository.resolveChannelUrl(channelUrl, channelName)
            if (resolvedUrl.isNullOrBlank()) {
                Toast.makeText(this@MainActivity, "تعذر تحديد رابط القناة للاشتراك", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val dao = app.database.subscriptionDao()
            val alreadySubscribed = dao.isSubscribed(resolvedUrl)
            if (alreadySubscribed) {
                dao.deleteByUrl(resolvedUrl)
                Toast.makeText(this@MainActivity, "تم إلغاء الاشتراك من $channelName", Toast.LENGTH_SHORT).show()
            } else {
                dao.upsert(
                    SubscriptionEntity(
                        channelUrl = resolvedUrl,
                        channelName = channelName.ifBlank { "قناة يوتيوب" },
                        avatarUrl = avatarUrl,
                        bannerUrl = bannerUrl,
                        subscriberCount = subscriberCount,
                        subscribedAt = System.currentTimeMillis()
                    )
                )
                Toast.makeText(this@MainActivity, "تم الاشتراك في $channelName ✓", Toast.LENGTH_SHORT).show()
            }
            // Refresh unified subscriptions feed silently in the background
            loadSubscriptionsFeed(forceRefresh = true)
        }
    }

    private fun isSubscribedTo(channelUrl: String?, channelName: String?): Boolean {
        if (!channelUrl.isNullOrBlank() && subscriptionsList.any { it.channelUrl == channelUrl }) {
            return true
        }
        if (!channelName.isNullOrBlank() &&
            subscriptionsList.any { it.channelName.equals(channelName, ignoreCase = true) }
        ) {
            return true
        }
        return false
    }

    private fun styleSubscribeButton(button: TextView, subscribed: Boolean) {
        if (subscribed) {
            button.setBackgroundResource(R.drawable.bg_espresso_card_selected)
            button.setTextColor(ContextCompat.getColor(this, R.color.citrus_orange))
            button.text = getString(R.string.btn_subscribed)
        } else {
            button.setBackgroundResource(R.drawable.bg_pill_orange)
            button.setTextColor(ContextCompat.getColor(this, R.color.text_on_orange))
            button.text = getString(R.string.btn_subscribe)
        }
    }

    // ==================== FULL CHANNEL BROWSING SCREEN ("تصفح القنوات") ====================

    private fun setupChannelScreen() {
        val ch = binding.includeChannelScreen

        channelVideosAdapter = ChannelVideosAdapter(
            onToggleSubscribe = { profile ->
                toggleSubscription(
                    channelUrl = profile.channelUrl,
                    channelName = profile.name,
                    avatarUrl = profile.avatarUrl,
                    bannerUrl = profile.bannerUrl,
                    subscriberCount = profile.subscriberCount
                )
            },
            onVideoClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) }
        )

        val layoutManager = LinearLayoutManager(this)
        ch.rvChannelVideos.layoutManager = layoutManager
        ch.rvChannelVideos.adapter = channelVideosAdapter
        ch.rvChannelVideos.setItemViewCacheSize(16)

        // Infinite-scroll pagination via ChannelTabInfo.getMoreItems(getNextPage)
        ch.rvChannelVideos.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || isLoadingMoreChannelVideos) return
                val session = activeChannelSession ?: return
                if (!session.hasMore) return
                val total = layoutManager.itemCount
                val lastVisible = layoutManager.findLastVisibleItemPosition()
                if (lastVisible >= total - 5) {
                    loadMoreChannelVideos()
                }
            }
        })

        ch.btnChannelBack.setOnClickListener { closeChannelScreen() }
        ch.btnChannelTopSubscribe.setOnClickListener {
            val profile = activeChannelSession?.profile ?: return@setOnClickListener
            toggleSubscription(
                channelUrl = profile.channelUrl,
                channelName = profile.name,
                avatarUrl = profile.avatarUrl,
                bannerUrl = profile.bannerUrl,
                subscriberCount = profile.subscriberCount
            )
        }

        ch.channelSwipeRefresh.setColorSchemeColors(ContextCompat.getColor(this, R.color.citrus_orange))
        ch.channelSwipeRefresh.setProgressBackgroundColorSchemeColor(
            ContextCompat.getColor(this, R.color.surface_card_elevated)
        )
        ch.channelSwipeRefresh.setOnRefreshListener {
            val profile = activeChannelSession?.profile
            if (profile != null) {
                openChannelScreen(profile.channelUrl, profile.name, forceRefresh = true)
            } else {
                ch.channelSwipeRefresh.isRefreshing = false
            }
        }
    }

    private fun openChannelFromTrack(track: TrackItem) {
        if (isPlayerExpanded) {
            collapsePlayerOverlay()
        }
        openChannelScreen(track.channelUrl, track.channel)
    }

    private fun openChannelScreen(
        channelUrl: String?,
        fallbackChannelName: String,
        forceRefresh: Boolean = false
    ) {
        if (::websiteHubController.isInitialized) {
            websiteHubController.close()
        }
        val ch = binding.includeChannelScreen
        isChannelScreenOpen = true
        ch.root.isVisible = true
        ch.tvChannelTopTitle.text = fallbackChannelName.ifBlank { "القناة" }
        styleSubscribeButton(ch.btnChannelTopSubscribe, isSubscribedTo(channelUrl, fallbackChannelName))

        channelLoadJob?.cancel()
        channelNextPageJob?.cancel()
        isLoadingMoreChannelVideos = false

        channelLoadJob = lifecycleScope.launch {
            if (!forceRefresh && activeChannelSession?.profile?.channelUrl != channelUrl) {
                ch.channelLoadingState.isVisible = true
                ch.channelSwipeRefresh.isVisible = false
            }
            try {
                val session = app.youtubeRepository.loadChannel(
                    channelUrl = channelUrl,
                    fallbackChannelName = fallbackChannelName,
                    forceRefresh = forceRefresh
                )
                activeChannelSession = session
                ch.tvChannelTopTitle.text = session.profile.name
                renderActiveChannelSession()
                ch.channelLoadingState.isVisible = false
                ch.channelSwipeRefresh.isVisible = true
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, e.message ?: "تعذر فتح القناة", Toast.LENGTH_SHORT).show()
                if (activeChannelSession == null) {
                    closeChannelScreen()
                }
            } finally {
                ch.channelLoadingState.isVisible = false
                ch.channelSwipeRefresh.isRefreshing = false
            }
        }
    }

    private fun renderActiveChannelSession() {
        val session = activeChannelSession ?: return
        val subscribed = isSubscribedTo(session.profile.channelUrl, session.profile.name)
        styleSubscribeButton(binding.includeChannelScreen.btnChannelTopSubscribe, subscribed)

        val rows = buildList {
            add(ChannelListRow.Header(session.profile, subscribed))
            for (v in session.videos) {
                add(ChannelListRow.Video(v))
            }
            if (isLoadingMoreChannelVideos) {
                add(ChannelListRow.LoadingFooter)
            }
        }
        channelVideosAdapter.submitList(rows)
    }

    private fun loadMoreChannelVideos() {
        val session = activeChannelSession ?: return
        if (!session.hasMore || isLoadingMoreChannelVideos) return
        isLoadingMoreChannelVideos = true
        renderActiveChannelSession()

        channelNextPageJob?.cancel()
        channelNextPageJob = lifecycleScope.launch {
            try {
                val updated = app.youtubeRepository.loadNextChannelPage(session)
                activeChannelSession = updated
            } catch (_: Exception) {
                // Keep existing loaded items intact
            } finally {
                isLoadingMoreChannelVideos = false
                renderActiveChannelSession()
            }
        }
    }

    private fun closeChannelScreen() {
        if (!isChannelScreenOpen) return
        isChannelScreenOpen = false
        channelLoadJob?.cancel()
        channelNextPageJob?.cancel()
        isLoadingMoreChannelVideos = false
        binding.includeChannelScreen.root.isVisible = false
    }

    // ==================== SEARCH TAB ====================

    private fun setupSearchTab() {
        val search = binding.includeTabSearch

        searchResultsAdapter = VerticalTrackAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) },
            onChannelClick = { track -> openChannelFromTrack(track) }
        )
        search.rvSearchResults.layoutManager = LinearLayoutManager(this)
        search.rvSearchResults.adapter = searchResultsAdapter
        search.rvSearchResults.setHasFixedSize(true)
        search.rvSearchResults.setItemViewCacheSize(16)

        suggestionAdapter = SuggestionAdapter { suggestion ->
            search.etSearchQuery.setText(suggestion)
            search.etSearchQuery.setSelection(suggestion.length)
            executeSearch(suggestion)
        }
        search.rvSearchSuggestions.layoutManager = LinearLayoutManager(this)
        search.rvSearchSuggestions.adapter = suggestionAdapter

        val genres = listOf(
            "جيمنج وألعاب" to "ألعاب فيديو جيمنج تختيم عربي 2026",
            "أنمي" to "ملخصات انمي ومراجعات انميشن عربي",
            "تقنية وبرمجة" to "مراجعات هواتف تقنية وبرمجة ذكاء اصطناعي",
            "أفلام ومسلسلات" to "ملخص أفلام ومراجعة مسلسلات عربي",
            "بودكاست" to "بودكاست عربي مميز 2026",
            "أغاني عربية" to "أحدث أغاني عربية 2026",
            "علوم ووثائقيات" to "وثائقي علمي فضاء وتاريخ بالعربي",
            "رياضة" to "ملخص مباريات كرة قدم أهداف 2026"
        )
        search.searchGenreChipsContainer.removeAllViews()
        for ((label, query) in genres) {
            val chip = createStyledPillChip(label, selected = false) {
                search.etSearchQuery.setText(label)
                search.etSearchQuery.setSelection(label.length)
                executeSearch(query)
            }
            search.searchGenreChipsContainer.addView(chip)
        }

        search.etSearchQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                executeSearch(search.etSearchQuery.text.toString())
                true
            } else false
        }

        search.btnClearSearch.setOnClickListener {
            search.etSearchQuery.setText("")
            search.rvSearchSuggestions.isVisible = false
            search.rvSearchResults.isVisible = false
            search.searchEmptyState.isVisible = true
        }

        search.etSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                search.btnClearSearch.isVisible = q.isNotEmpty()
                suggestionJob?.cancel()
                if (q.trim().length < 2) {
                    search.rvSearchSuggestions.isVisible = false
                    return
                }
                suggestionJob = lifecycleScope.launch {
                    delay(280)
                    val suggestions = app.youtubeRepository.getSuggestions(q)
                    if (suggestions.isNotEmpty() && search.etSearchQuery.hasFocus()) {
                        suggestionAdapter.submitList(suggestions)
                        search.rvSearchSuggestions.isVisible = true
                    } else {
                        search.rvSearchSuggestions.isVisible = false
                    }
                }
            }
        })
    }

    private fun executeSearch(rawQuery: String) {
        val search = binding.includeTabSearch
        val query = rawQuery.trim()
        if (query.isBlank()) return

        hideKeyboard(search.etSearchQuery)
        search.rvSearchSuggestions.isVisible = false
        search.searchEmptyState.isVisible = false
        search.searchProgressBar.isVisible = true

        val directId = YouTubeRepository.extractVideoId(query)
        if (directId != null && (query.contains("youtu", ignoreCase = true) || query.length == 11)) {
            search.searchProgressBar.isVisible = false
            playDirectYouTubeUrl(query)
            return
        }

        // Feed search query into the local recommendation engine (strictly off main thread)
        lifecycleScope.launch(Dispatchers.IO) {
            app.recommendationEngine.recordSearchSignal(query)
        }

        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            try {
                val results = app.youtubeRepository.search(query)
                searchResultsAdapter.submitList(results)
                if (results.isEmpty()) {
                    search.rvSearchResults.isVisible = false
                    search.searchEmptyState.isVisible = true
                    search.tvSearchEmptyTitle.text = getString(R.string.search_no_results)
                } else {
                    search.searchEmptyState.isVisible = false
                    search.rvSearchResults.isVisible = true
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "تعذر البحث في يوتيوب: ${e.message}", Toast.LENGTH_SHORT).show()
            } finally {
                search.searchProgressBar.isVisible = false
            }
        }
    }

    // ==================== LIBRARY TAB ====================

    private fun setupLibraryTab() {
        val lib = binding.includeTabLibrary

        libraryTracksAdapter = VerticalTrackAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) },
            onChannelClick = { track -> openChannelFromTrack(track) }
        )
        lib.rvLibraryTracks.layoutManager = LinearLayoutManager(this)
        lib.rvLibraryTracks.adapter = libraryTracksAdapter
        lib.rvLibraryTracks.setHasFixedSize(true)
        lib.rvLibraryTracks.setItemViewCacheSize(16)

        downloadAdapter = DownloadAdapter(
            onPlayOffline = { clicked, completedList ->
                val tracks = completedList.map { it.toTrackItem() }
                val idx = completedList.indexOfFirst { it.id == clicked.id }.coerceAtLeast(0)
                playTrackFromList(clicked.toTrackItem(), tracks, idx)
            },
            onPauseResume = { entity ->
                lifecycleScope.launch {
                    when (entity.status) {
                        DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED ->
                            app.downloadManager.pauseDownload(entity)
                        DownloadStatus.PAUSED, DownloadStatus.FAILED ->
                            app.downloadManager.resumeDownload(entity)
                    }
                }
            },
            onDelete = { entity ->
                lifecycleScope.launch {
                    app.downloadManager.deleteDownload(entity)
                    Toast.makeText(this@MainActivity, "تم حذف التنزيل", Toast.LENGTH_SHORT).show()
                }
            }
        )
        lib.rvLibraryDownloads.layoutManager = LinearLayoutManager(this)
        lib.rvLibraryDownloads.adapter = downloadAdapter
        lib.rvLibraryDownloads.setHasFixedSize(true)

        lib.tabLibFavorites.setOnClickListener { selectLibrarySubTab(LibrarySubTab.FAVORITES) }
        lib.tabLibHistory.setOnClickListener { selectLibrarySubTab(LibrarySubTab.HISTORY) }
        lib.tabLibDownloads.setOnClickListener { selectLibrarySubTab(LibrarySubTab.DOWNLOADS) }

        lib.btnClearHistory.setOnClickListener {
            lifecycleScope.launch {
                app.database.historyDao().clearAll()
                Toast.makeText(this@MainActivity, "تم مسح سجل الاستماع", Toast.LENGTH_SHORT).show()
            }
        }

        selectLibrarySubTab(LibrarySubTab.FAVORITES)
    }

    private fun selectLibrarySubTab(tab: LibrarySubTab) {
        activeLibrarySubTab = tab
        val lib = binding.includeTabLibrary

        fun styleSegment(tv: TextView, active: Boolean) {
            if (active) {
                tv.setBackgroundResource(R.drawable.bg_pill_orange)
                tv.setTextColor(ContextCompat.getColor(this, R.color.text_on_orange))
            } else {
                tv.background = null
                tv.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            }
        }

        styleSegment(lib.tabLibFavorites, tab == LibrarySubTab.FAVORITES)
        styleSegment(lib.tabLibHistory, tab == LibrarySubTab.HISTORY)
        styleSegment(lib.tabLibDownloads, tab == LibrarySubTab.DOWNLOADS)

        refreshLibraryListUi()
    }

    private fun refreshLibraryListUi() {
        val lib = binding.includeTabLibrary
        when (activeLibrarySubTab) {
            LibrarySubTab.FAVORITES -> {
                lib.btnClearHistory.isVisible = false
                lib.rvLibraryDownloads.isVisible = false
                lib.tvLibSubtitle.text = "المفضلة (${favoritesList.size})"
                libraryTracksAdapter.submitList(favoritesList)
                lib.rvLibraryTracks.isVisible = favoritesList.isNotEmpty()
                lib.libEmptyState.isVisible = favoritesList.isEmpty()
                lib.ivLibEmptyIcon.setImageResource(R.drawable.ic_heart_outline)
                lib.tvLibEmptyText.text = getString(R.string.empty_favorites)
            }

            LibrarySubTab.HISTORY -> {
                lib.btnClearHistory.isVisible = historyList.isNotEmpty()
                lib.rvLibraryDownloads.isVisible = false
                lib.tvLibSubtitle.text = "سجل الاستماع (${historyList.size})"
                libraryTracksAdapter.submitList(historyList)
                lib.rvLibraryTracks.isVisible = historyList.isNotEmpty()
                lib.libEmptyState.isVisible = historyList.isEmpty()
                lib.ivLibEmptyIcon.setImageResource(R.drawable.ic_history)
                lib.tvLibEmptyText.text = getString(R.string.empty_history)
            }

            LibrarySubTab.DOWNLOADS -> {
                lib.btnClearHistory.isVisible = false
                lib.rvLibraryTracks.isVisible = false
                val completedCount = downloadsList.count { it.status == DownloadStatus.COMPLETED }
                lib.tvLibSubtitle.text = "التنزيلات أوفلاين ($completedCount مكتمل / ${downloadsList.size} إجمالي)"
                downloadAdapter.submitList(downloadsList)
                lib.rvLibraryDownloads.isVisible = downloadsList.isNotEmpty()
                lib.libEmptyState.isVisible = downloadsList.isEmpty()
                lib.ivLibEmptyIcon.setImageResource(R.drawable.ic_offline_pin)
                lib.tvLibEmptyText.text = getString(R.string.empty_downloads)
            }
        }
    }

    // ==================== BACKGROUND & SETTINGS TAB ====================

    private fun setupBackgroundSettingsTab() {
        val bg = binding.includeTabBackground

        bg.optionUiSpotify.setOnClickListener {
            app.prefs.uiMode = UiMode.SPOTIFY
            Toast.makeText(this, "تم اختيار واجهة سبوتيفاي", Toast.LENGTH_SHORT).show()
        }

        bg.optionUiYoutube.setOnClickListener {
            app.prefs.uiMode = UiMode.YOUTUBE
            Toast.makeText(this, "تم اختيار واجهة يوتيوب", Toast.LENGTH_SHORT).show()
        }

        bg.optionBgPip.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.PIP
            Toast.makeText(this, "تم تفعيل وضع النافذة العائمة (PiP)", Toast.LENGTH_SHORT).show()
        }

        bg.optionBgAudio.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.AUDIO
            Toast.makeText(this, "تم تفعيل وضع الصوت فقط في الخلفية", Toast.LENGTH_SHORT).show()
        }

        bg.btnSeekStep5.setOnClickListener {
            app.prefs.seekStep = SeekStepOption.SEC_5
            Toast.makeText(this, "مدة التقديم والترجيع: ${SeekStepOption.SEC_5.arabicLabel}", Toast.LENGTH_SHORT).show()
        }
        bg.btnSeekStep10.setOnClickListener {
            app.prefs.seekStep = SeekStepOption.SEC_10
            Toast.makeText(this, "مدة التقديم والترجيع: ${SeekStepOption.SEC_10.arabicLabel}", Toast.LENGTH_SHORT).show()
        }
        bg.btnSeekStep15.setOnClickListener {
            app.prefs.seekStep = SeekStepOption.SEC_15
            Toast.makeText(this, "مدة التقديم والترجيع: ${SeekStepOption.SEC_15.arabicLabel}", Toast.LENGTH_SHORT).show()
        }

        bg.btnPasteUrl.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            if (text.isNotBlank()) {
                bg.etDirectYoutubeUrl.setText(text)
            } else {
                Toast.makeText(this, "الحافظة فارغة", Toast.LENGTH_SHORT).show()
            }
        }

        bg.btnDirectPlay.setOnClickListener {
            playDirectYouTubeUrl(bg.etDirectYoutubeUrl.text.toString())
        }

        bg.btnDirectDownload.setOnClickListener {
            val raw = bg.etDirectYoutubeUrl.text.toString().trim()
            val videoId = YouTubeRepository.extractVideoId(raw)
            if (videoId == null) {
                Toast.makeText(this, "يرجى إدخال رابط يوتيوب صحيح", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            lifecycleScope.launch {
                Toast.makeText(this@MainActivity, "جاري جلب معلومات الفيديو...", Toast.LENGTH_SHORT).show()
                runCatching { app.youtubeRepository.extractStreams(videoId) }
                    .onSuccess { extracted ->
                        val track = TrackItem(
                            videoId = extracted.videoId,
                            title = extracted.title,
                            channel = extracted.channel,
                            durationSec = extracted.durationSec,
                            viewsText = FormatUtils.formatViews(extracted.viewCount),
                            thumbnailUrl = extracted.thumbnailUrl,
                            channelAvatarUrl = extracted.channelAvatarUrl,
                            channelUrl = extracted.channelUrl
                        )
                        showDownloadSheet(track)
                    }
                    .onFailure {
                        Toast.makeText(this@MainActivity, "تعذر قراءة الرابط: ${it.message}", Toast.LENGTH_SHORT).show()
                    }
            }
        }
    }

    private fun renderSeekStepUi(selected: SeekStepOption) {
        val bg = binding.includeTabBackground
        val onOrange = ContextCompat.getColor(this, R.color.text_on_orange)
        val secondary = ContextCompat.getColor(this, R.color.text_secondary)

        fun styleStep(tv: TextView, active: Boolean) {
            if (active) {
                tv.setBackgroundResource(R.drawable.bg_pill_orange)
                tv.setTextColor(onOrange)
            } else {
                tv.background = null
                tv.setTextColor(secondary)
            }
        }

        styleStep(bg.btnSeekStep5, selected == SeekStepOption.SEC_5)
        styleStep(bg.btnSeekStep10, selected == SeekStepOption.SEC_10)
        styleStep(bg.btnSeekStep15, selected == SeekStepOption.SEC_15)
    }

    private fun renderDefaultQualityChips(selected: QualityOption) {
        val container = binding.includeTabBackground.defaultQualityChipsContainer
        container.removeAllViews()
        for (option in QualityOption.defaultSettingOrder) {
            val chip = createStyledPillChip(option.arabicLabel, selected == option) {
                app.prefs.defaultQuality = option
                Toast.makeText(this, "الجودة الافتراضية: ${option.arabicLabel}", Toast.LENGTH_SHORT).show()
            }
            container.addView(chip)
        }
    }

    private fun playDirectYouTubeUrl(rawUrl: String) {
        val videoId = YouTubeRepository.extractVideoId(rawUrl)
        if (videoId == null) {
            Toast.makeText(this, "رابط يوتيوب غير صالح", Toast.LENGTH_SHORT).show()
            return
        }
        val placeholderTrack = TrackItem(
            videoId = videoId,
            title = "جاري التحميل...",
            channel = "YouTube",
            durationSec = 0L,
            thumbnailUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        )
        playTrackFromList(placeholderTrack, listOf(placeholderTrack), 0, openPlayerScreen = true)
    }

    // ==================== MINI-PLAYER, SPOTIFY PLAYER, & YOUTUBE WATCH CONTROLS ====================

    private fun setupMiniPlayerAndFullPlayer() {
        binding.playerSeekBar.max = SeekBarMath.SEEK_BAR_MAX
        binding.playerSeekBar.layoutDirection = View.LAYOUT_DIRECTION_LTR
        binding.ytWatchSeekBar.max = SeekBarMath.SEEK_BAR_MAX
        binding.ytWatchSeekBar.layoutDirection = View.LAYOUT_DIRECTION_LTR
        binding.fsSeekBar.max = SeekBarMath.SEEK_BAR_MAX
        binding.fsSeekBar.layoutDirection = View.LAYOUT_DIRECTION_LTR
        binding.fullscreenControlsBar.layoutDirection = View.LAYOUT_DIRECTION_LTR
        binding.ytWatchScrubberBar.layoutDirection = View.LAYOUT_DIRECTION_LTR

        // Mini-Player
        binding.miniPlayerContainer.setOnClickListener { expandPlayerOverlay() }
        binding.btnMiniPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnMiniNext.setOnClickListener { mediaController?.seekToNext() }

        // Player Overlay Header & Quick UI Mode Switch
        binding.btnPlayerCollapse.setOnClickListener { collapsePlayerOverlay() }
        binding.btnPlayerUiModeSwitch.setOnClickListener { toggleUiMode() }
        binding.btnPlayerMore.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { showTrackMenuSheet(it) }
        }
        binding.btnViewModeVideo.setOnClickListener { setPlayerViewMode(audioOnly = false) }
        binding.btnViewModeAudio.setOnClickListener { setPlayerViewMode(audioOnly = true) }

        // Video Stage Overlay & Fullscreen Buttons
        binding.btnStageFullscreen.setOnClickListener { toggleFullscreen() }
        binding.btnStagePip.setOnClickListener { enterPipNow() }
        binding.btnPlayerFullscreen.setOnClickListener { toggleFullscreen() }
        binding.btnFsExit.setOnClickListener { if (isFullscreen) toggleFullscreen() }
        binding.btnFsPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnFsRepeat.setOnClickListener { cycleLoopMode() }
        binding.btnFsQuality.setOnClickListener { showFullscreenQualityOverlay() }
        binding.fullscreenQualityOverlay.setOnClickListener { hideFullscreenQualityOverlay() }
        binding.btnCloseFsQuality.setOnClickListener { hideFullscreenQualityOverlay() }
        binding.fullscreenQualityPanel.setOnClickListener { /* Consume taps inside panel */ }

        // YouTube-style double-tap left/right seek + clean single-tap overlay toggle
        setupVideoDoubleTapGesture()

        // Spotify Main Transport, Comments & Channel Subscribe
        binding.btnPlayerPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnPlayerNext.setOnClickListener { mediaController?.seekToNext() }
        binding.btnPlayerPrev.setOnClickListener { mediaController?.seekToPrevious() }
        binding.btnPlayerShuffle.setOnClickListener {
            sendCustomServiceCommand(SonaFlowPlaybackService.CMD_TOGGLE_SHUFFLE, Bundle.EMPTY)
        }
        binding.btnPlayerRepeat.setOnClickListener { cycleLoopMode() }
        binding.btnPlayerQuality.setOnClickListener { showQualitySheet() }
        binding.btnPlayerDownload.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { showDownloadSheet(it) }
        }
        binding.btnSpotifyComments.setOnClickListener { showCommentsSheet() }
        binding.btnPlayerFavorite.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { toggleFavorite(it) }
        }
        binding.tvPlayerChannel.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { openChannelFromTrack(it) }
        }
        binding.btnSpotifySubscribe.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { t ->
                toggleSubscription(t.channelUrl, t.channel, t.channelAvatarUrl)
            }
        }
        binding.btnPlayerModePip.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.PIP
            Toast.makeText(this, "عند الخروج: نافذة عائمة (PiP)", Toast.LENGTH_SHORT).show()
        }
        binding.btnPlayerModeAudio.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.AUDIO
            Toast.makeText(this, "عند الخروج: صوت فقط في الخلفية", Toast.LENGTH_SHORT).show()
        }

        // YouTube Watch Screen Transport, Clickable Channel, Subscribe, Actions, Comments & Related Videos
        binding.btnYtWatchPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnYtWatchPrev.setOnClickListener { mediaController?.seekToPrevious() }
        binding.btnYtWatchNext.setOnClickListener { mediaController?.seekToNext() }
        binding.btnYtWatchFsInline.setOnClickListener { toggleFullscreen() }
        binding.btnYtWatchAudioVinylToggle.setOnClickListener {
            setPlayerViewMode(audioOnly = !isAudioOnlyView)
        }
        binding.ytWatchChannelClickable.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { openChannelFromTrack(it) }
        }
        binding.btnYtWatchSubscribe.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { t ->
                toggleSubscription(t.channelUrl, t.channel, t.channelAvatarUrl)
            }
        }

        binding.btnYtActionFavorite.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { toggleFavorite(it) }
        }
        binding.btnYtActionDownload.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { showDownloadSheet(it) }
        }
        binding.btnYtActionQuality.setOnClickListener { showQualitySheet() }
        binding.btnYtActionRepeat.setOnClickListener { cycleLoopMode() }
        binding.btnYtActionPip.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.PIP
            enterPipNow()
        }
        binding.btnYtActionBgAudio.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.AUDIO
            Toast.makeText(this, "تم تفعيل الصوت في الخلفية عند الخروج", Toast.LENGTH_SHORT).show()
        }
        binding.btnYtActionFullscreen.setOnClickListener { toggleFullscreen() }
        binding.cardYtComments.setOnClickListener { showCommentsSheet() }

        ytRelatedAdapter = VerticalTrackAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) },
            onChannelClick = { track -> openChannelFromTrack(track) }
        )
        binding.rvYtRelatedVideos.layoutManager = LinearLayoutManager(this)
        binding.rvYtRelatedVideos.adapter = ytRelatedAdapter
        binding.rvYtRelatedVideos.setItemViewCacheSize(14)

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || seekBar == null) return
                val duration = mediaController?.duration ?: 0L
                if (!SeekBarMath.isValidDuration(duration)) return
                val targetMs = SeekBarMath.computeTargetPositionMs(progress, duration, seekBar.max)
                val formatted = FormatUtils.formatDurationMs(targetMs)
                binding.tvPlayerCurrentTime.text = formatted
                binding.tvYtWatchCurrent.text = formatted
                binding.tvFsCurrent.text = formatted
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isSeekingUser = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val sb = seekBar ?: run {
                    isSeekingUser = false
                    return
                }
                val duration = mediaController?.duration ?: 0L
                if (SeekBarMath.isValidDuration(duration)) {
                    val targetMs = SeekBarMath.computeTargetPositionMs(sb.progress, duration, sb.max)
                    mediaController?.seekTo(targetMs)
                    val normalized = SeekBarMath.computeProgress(targetMs, duration, SeekBarMath.SEEK_BAR_MAX)
                    syncAllSeekBars(normalized, FormatUtils.formatDurationMs(targetMs), FormatUtils.formatDurationMs(duration))
                }
                isSeekingUser = false
            }
        }
        binding.playerSeekBar.setOnSeekBarChangeListener(seekListener)
        binding.ytWatchSeekBar.setOnSeekBarChangeListener(seekListener)
        binding.fsSeekBar.setOnSeekBarChangeListener(seekListener)

        setPlayerViewMode(isAudioOnlyView)
        renderLoopModeUi(app.prefs.loopMode)
    }

    private fun setPlayerViewMode(audioOnly: Boolean) {
        isAudioOnlyView = audioOnly
        app.prefs.preferAudioOnlyView = audioOnly

        if (!isInPictureInPictureMode && !isFullscreen) {
            binding.videoAspectWrapper.isVisible = !audioOnly
            binding.vinylStageContainer.isVisible = audioOnly
        }
        binding.btnYtWatchAudioVinylToggle.text = if (audioOnly) "عرض الفيديو" else "وضع الصوت"

        if (audioOnly) {
            binding.btnViewModeAudio.setBackgroundResource(R.drawable.bg_pill_orange)
            binding.btnViewModeAudio.setTextColor(ContextCompat.getColor(this, R.color.text_on_orange))
            binding.btnViewModeVideo.background = null
            binding.btnViewModeVideo.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        } else {
            binding.btnViewModeVideo.setBackgroundResource(R.drawable.bg_pill_orange)
            binding.btnViewModeVideo.setTextColor(ContextCompat.getColor(this, R.color.text_on_orange))
            binding.btnViewModeAudio.background = null
            binding.btnViewModeAudio.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }

        reattachVideoSurfaceIfNeeded()
        syncPlayPauseUi(mediaController?.isPlaying == true)
    }

    private fun expandPlayerOverlay() {
        isPlayerExpanded = true
        binding.playerOverlayContainer.isVisible = true
        if (!isInPictureInPictureMode && !isFullscreen) {
            applyNormalPlayerModeLayout(app.prefs.uiMode)
        }
        reattachVideoSurfaceIfNeeded()
        syncPlayPauseUi(mediaController?.isPlaying == true)
        updateSeekProgressOnce()
    }

    private fun collapsePlayerOverlay() {
        if (isFullscreen) {
            toggleFullscreen()
            return
        }
        isPlayerExpanded = false
        binding.playerOverlayContainer.isVisible = false
        binding.citrusVinylView.setSpinning(false)
        resetDoubleTapSeekOverlays()
    }

    // ==================== YOUTUBE-STYLE DOUBLE-TAP SEEK GESTURE ====================

    @SuppressLint("ClickableViewAccessibility")
    private fun setupVideoDoubleTapGesture() {
        binding.seekRippleContainer.layoutDirection = View.LAYOUT_DIRECTION_LTR

        val gestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    val currentSide = activeSeekSide ?: return false
                    val width = binding.playerView.width
                    if (width <= 0) return false
                    val tapSide = if (e.x >= width / 2f) SeekSide.RIGHT else SeekSide.LEFT
                    return if (tapSide == currentSide) {
                        consumedRapidSeekTap = true
                        performVideoDoubleTapSeek(isForward = tapSide == SeekSide.RIGHT)
                        true
                    } else {
                        resetDoubleTapSeekOverlays()
                        false
                    }
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (consumedRapidSeekTap) {
                        consumedRapidSeekTap = false
                        return true
                    }
                    if (isFullscreen) {
                        if (binding.fullscreenQualityOverlay.isVisible) {
                            hideFullscreenQualityOverlay()
                        } else {
                            binding.fullscreenControlsBar.isVisible = !binding.fullscreenControlsBar.isVisible
                            if (binding.fullscreenControlsBar.isVisible) {
                                updateSeekProgressOnce()
                            }
                        }
                    } else {
                        binding.videoCornerOverlay.isVisible = !binding.videoCornerOverlay.isVisible
                    }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (binding.fullscreenQualityOverlay.isVisible) return true
                    consumedRapidSeekTap = false
                    val width = binding.playerView.width
                    if (width <= 0) return false
                    val isPhysicalRight = e.x >= width / 2f
                    performVideoDoubleTapSeek(isForward = isPhysicalRight)
                    return true
                }
            }
        )

        binding.playerView.setOnTouchListener { _, event ->
            if (isInPictureInPictureMode || (isAudioOnlyView && !isFullscreen)) {
                false
            } else {
                gestureDetector.onTouchEvent(event)
                true
            }
        }
    }

    private fun performVideoDoubleTapSeek(isForward: Boolean) {
        val ctrl = mediaController ?: return
        val step = app.prefs.seekStep
        val deltaMs = if (isForward) step.millis else -step.millis
        val duration = ctrl.duration
        val currentPos = ctrl.currentPosition.coerceAtLeast(0L)
        val targetPos = SeekBarMath.computeSeekDeltaTarget(currentPos, duration, deltaMs)

        ctrl.seekTo(targetPos)

        if (SeekBarMath.isValidDuration(duration)) {
            val progress = SeekBarMath.computeProgress(targetPos, duration, SeekBarMath.SEEK_BAR_MAX)
            binding.miniPlayerProgress.max = SeekBarMath.SEEK_BAR_MAX
            binding.miniPlayerProgress.progress = progress
            syncAllSeekBars(
                progress = progress,
                currentText = FormatUtils.formatDurationMs(targetPos),
                totalText = FormatUtils.formatDurationMs(duration)
            )
        } else {
            val curStr = FormatUtils.formatDurationMs(targetPos)
            binding.tvPlayerCurrentTime.text = curStr
            binding.tvYtWatchCurrent.text = curStr
            binding.tvFsCurrent.text = curStr
        }

        val tappedSide = if (isForward) SeekSide.RIGHT else SeekSide.LEFT
        if (activeSeekSide == tappedSide) {
            accumulatedSeekSec += step.seconds
        } else {
            activeSeekSide = tappedSide
            accumulatedSeekSec = step.seconds
        }

        showAnimatedSeekOverlay(tappedSide, accumulatedSeekSec)
    }

    private fun showAnimatedSeekOverlay(side: SeekSide, totalSeconds: Int) {
        val activeOverlay: View
        val oppositeOverlay: View
        val iconView: ImageView
        val labelView: TextView

        if (side == SeekSide.RIGHT) {
            activeOverlay = binding.seekOverlayRight
            oppositeOverlay = binding.seekOverlayLeft
            iconView = binding.ivSeekRightIcon
            labelView = binding.tvSeekRightLabel
            labelView.text = "+${totalSeconds} ث ⏩"
        } else {
            activeOverlay = binding.seekOverlayLeft
            oppositeOverlay = binding.seekOverlayRight
            iconView = binding.ivSeekLeftIcon
            labelView = binding.tvSeekLeftLabel
            labelView.text = "⏪ -${totalSeconds} ث"
        }

        oppositeOverlay.animate().cancel()
        oppositeOverlay.visibility = View.INVISIBLE
        oppositeOverlay.alpha = 0f

        activeOverlay.animate().cancel()
        activeOverlay.visibility = View.VISIBLE
        if (activeOverlay.alpha < 0.5f) {
            activeOverlay.alpha = 0f
            activeOverlay.scaleX = 0.92f
            activeOverlay.scaleY = 0.92f
        }
        activeOverlay.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(140L)
            .start()

        iconView.animate().cancel()
        iconView.scaleX = 1.22f
        iconView.scaleY = 1.22f
        iconView.translationX = if (side == SeekSide.RIGHT) dpToPx(8).toFloat() else -dpToPx(8).toFloat()
        iconView.animate()
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .setDuration(220L)
            .start()

        seekOverlayFadeJob?.cancel()
        seekOverlayFadeJob = lifecycleScope.launch {
            delay(850L)
            activeOverlay.animate()
                .alpha(0f)
                .setDuration(240L)
                .withEndAction {
                    activeOverlay.visibility = View.INVISIBLE
                    if (activeSeekSide == side) {
                        activeSeekSide = null
                        accumulatedSeekSec = 0
                        consumedRapidSeekTap = false
                    }
                }
                .start()
        }
    }

    private fun resetDoubleTapSeekOverlays() {
        seekOverlayFadeJob?.cancel()
        activeSeekSide = null
        accumulatedSeekSec = 0
        consumedRapidSeekTap = false
        binding.seekOverlayLeft.animate().cancel()
        binding.seekOverlayRight.animate().cancel()
        binding.seekOverlayLeft.alpha = 0f
        binding.seekOverlayRight.alpha = 0f
        binding.seekOverlayLeft.visibility = View.INVISIBLE
        binding.seekOverlayRight.visibility = View.INVISIBLE
    }

    // ==================== REACTIVE STATE OBSERVERS ====================

    private fun observeAppState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    app.prefs.uiModeFlow.collectLatest { mode ->
                        applyUiMode(mode)
                    }
                }
                launch {
                    PlaybackStateHolder.state.collectLatest { state ->
                        renderPlaybackState(state)
                    }
                }
                launch {
                    app.prefs.backgroundModeFlow.collectLatest { mode ->
                        renderBackgroundModeUi(mode)
                        updatePipParams()
                    }
                }
                launch {
                    app.prefs.defaultQualityFlow.collectLatest { q ->
                        renderDefaultQualityChips(q)
                    }
                }
                launch {
                    app.prefs.seekStepFlow.collectLatest { step ->
                        renderSeekStepUi(step)
                    }
                }
                launch {
                    app.prefs.loopModeFlow.collectLatest { mode ->
                        renderLoopModeUi(mode)
                    }
                }
                launch {
                    app.database.subscriptionDao().observeAll().collectLatest { subs ->
                        subscriptionsList = subs
                        renderSubscribedChannelsStrip()
                        updateCurrentTrackSubscribeButtons()
                        if (isChannelScreenOpen) {
                            renderActiveChannelSession()
                        }
                        if (subs.isNotEmpty() && allSubscriptionFeedTracks.isEmpty()) {
                            loadSubscriptionsFeed(forceRefresh = false)
                        }
                    }
                }
                launch {
                    app.database.favoriteDao().observeAll().collectLatest { favs ->
                        favoritesList = favs.map { it.toTrackItem() }
                        binding.includeTabHome.tvHomeFavCount.text =
                            getString(R.string.tracks_count_format, favoritesList.size)
                        updateCurrentTrackFavoriteIcon()
                        if (activeLibrarySubTab == LibrarySubTab.FAVORITES) {
                            refreshLibraryListUi()
                        }
                    }
                }
                launch {
                    app.database.historyDao().observeRecent().collectLatest { hist ->
                        historyList = hist.map { it.toTrackItem() }
                        if (historyList.isNotEmpty()) {
                            recentAdapter.submitList(historyList.take(15))
                        }
                        if (activeLibrarySubTab == LibrarySubTab.HISTORY) {
                            refreshLibraryListUi()
                        }
                    }
                }
                launch {
                    app.database.downloadDao().observeAll().collectLatest { dls ->
                        downloadsList = dls
                        if (activeLibrarySubTab == LibrarySubTab.DOWNLOADS) {
                            refreshLibraryListUi()
                        }
                    }
                }
            }
        }
    }

    private fun renderPlaybackState(state: ActivePlaybackUiState) {
        val track = state.currentTrack
        binding.miniPlayerContainer.isVisible = track != null

        if (track != null) {
            binding.tvMiniTitle.text = track.title
            binding.tvMiniSubtitle.text = track.channel
            binding.ivMiniThumb.load(track.thumbnailUrl) {
                size(120, 120)
                scale(Scale.FILL)
                placeholder(R.drawable.bg_thumb_placeholder)
            }

            binding.tvPlayerTitle.text = track.title
            binding.tvPlayerChannel.text = track.channel
            binding.tvPlayerQualityBtn.text = "الجودة: ${state.displayResolution}"
            binding.tvFsQuality.text = state.displayResolution
            binding.tvPlayerStatusBadge.text = if (track.isOffline) {
                "أوفلاين • ${state.displayResolution}"
            } else {
                "${state.displayResolution} • بث مباشر HD"
            }

            binding.tvYtWatchTitle.text = track.title
            binding.tvYtWatchChannel.text = track.channel
            val statsParts = listOf(
                track.viewsText,
                if (track.isOffline) "أوفلاين (${state.displayResolution})" else state.displayResolution
            ).filter { it.isNotBlank() }
            binding.tvYtWatchStats.text = statsParts.joinToString(" • ")
            binding.tvYtActionQuality.text = "الجودة: ${state.displayResolution}"

            val chInitial = track.channel.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
            binding.tvYtWatchAvatarInitial.text = chInitial
            if (track.channelAvatarUrl.isNotBlank()) {
                binding.ivYtWatchAvatar.isVisible = true
                binding.ivYtWatchAvatar.load(track.channelAvatarUrl) {
                    size(110, 110)
                    scale(Scale.FILL)
                    listener(onError = { _, _ -> binding.ivYtWatchAvatar.isVisible = false })
                }
            } else {
                binding.ivYtWatchAvatar.setImageDrawable(null)
                binding.ivYtWatchAvatar.isVisible = false
            }

            val related = state.relatedTracks.ifEmpty {
                (youtubeFeedTracks + homeFeedTracks)
                    .filter { it.videoId != track.videoId }
                    .distinctBy { it.videoId }
                    .take(15)
            }
            ytRelatedAdapter.submitList(related)

            // Reuse singleton Coil imageLoader (zero memory leak!)
            if (track.thumbnailUrl != lastLoadedArtworkUrl) {
                lastLoadedArtworkUrl = track.thumbnailUrl
                val req = ImageRequest.Builder(this)
                    .data(track.thumbnailUrl)
                    .size(280, 280)
                    .allowHardware(false)
                    .target { drawable ->
                        val bmp = (drawable as? BitmapDrawable)?.bitmap
                        binding.citrusVinylView.setCenterArtwork(bmp)
                    }
                    .build()
                imageLoader.enqueue(req)
            }

            if (track.videoId != lastCommentsPreviewVideoId) {
                lastCommentsPreviewVideoId = track.videoId
                loadCommentsPreviewForTrack(track)
            }

            updateCurrentTrackFavoriteIcon()
            updateCurrentTrackSubscribeButtons()
        }

        binding.playerLoadingOverlay.isVisible = state.isLoadingStream
        binding.tvPlayerLoadingText.text = state.loadingMessage ?: getString(R.string.loading_stream)

        val activeColor = ContextCompat.getColor(this, R.color.citrus_orange)
        val mutedColor = ContextCompat.getColor(this, R.color.text_muted)
        binding.btnPlayerShuffle.setColorFilter(if (state.shuffleEnabled) activeColor else mutedColor)
        renderLoopModeUi(state.loopMode)

        if (!state.errorMessage.isNullOrBlank() && state.errorMessage != "__RETRY__") {
            Toast.makeText(this, state.errorMessage, Toast.LENGTH_LONG).show()
            PlaybackStateHolder.clearError()
        }
    }

    private fun updateCurrentTrackSubscribeButtons() {
        val track = PlaybackStateHolder.state.value.currentTrack
        val subscribed = track != null && isSubscribedTo(track.channelUrl, track.channel)
        styleSubscribeButton(binding.btnYtWatchSubscribe, subscribed)
        styleSubscribeButton(binding.btnSpotifySubscribe, subscribed)
    }

    private fun renderBackgroundModeUi(mode: BackgroundMode) {
        val isPip = mode == BackgroundMode.PIP

        binding.includeTabHome.tvHomeBgModeStatus.text = mode.arabicLabel
        binding.includeTabHome.ivHomeBgModeIcon.setImageResource(
            if (isPip) R.drawable.ic_pip else R.drawable.ic_headphones
        )

        val bg = binding.includeTabBackground
        bg.optionBgPip.setBackgroundResource(
            if (isPip) R.drawable.bg_espresso_card_selected else R.drawable.bg_espresso_card
        )
        bg.optionBgAudio.setBackgroundResource(
            if (!isPip) R.drawable.bg_espresso_card_selected else R.drawable.bg_espresso_card
        )
        bg.ivCheckPip.isVisible = isPip
        bg.ivCheckAudio.isVisible = !isPip

        val onOrange = ContextCompat.getColor(this, R.color.text_on_orange)
        val secondary = ContextCompat.getColor(this, R.color.text_secondary)
        val primaryText = ContextCompat.getColor(this, R.color.text_primary)
        val citrus = ContextCompat.getColor(this, R.color.citrus_orange)

        if (isPip) {
            binding.btnPlayerModePip.setBackgroundResource(R.drawable.bg_pill_orange)
            binding.tvPlayerModePip.setTextColor(onOrange)
            binding.ivPlayerModePip.setColorFilter(onOrange)

            binding.btnPlayerModeAudio.background = null
            binding.tvPlayerModeAudio.setTextColor(secondary)
            binding.ivPlayerModeAudio.setColorFilter(secondary)

            binding.btnYtActionPip.setBackgroundResource(R.drawable.bg_pill_orange)
            binding.tvYtActionPip.setTextColor(onOrange)
            binding.ivYtActionPip.setColorFilter(onOrange)

            binding.btnYtActionBgAudio.setBackgroundResource(R.drawable.bg_pill_dark)
            binding.tvYtActionBgAudio.setTextColor(primaryText)
            binding.ivYtActionBgAudio.setColorFilter(citrus)
        } else {
            binding.btnPlayerModeAudio.setBackgroundResource(R.drawable.bg_pill_orange)
            binding.tvPlayerModeAudio.setTextColor(onOrange)
            binding.ivPlayerModeAudio.setColorFilter(onOrange)

            binding.btnPlayerModePip.background = null
            binding.tvPlayerModePip.setTextColor(secondary)
            binding.ivPlayerModePip.setColorFilter(secondary)

            binding.btnYtActionBgAudio.setBackgroundResource(R.drawable.bg_pill_orange)
            binding.tvYtActionBgAudio.setTextColor(onOrange)
            binding.ivYtActionBgAudio.setColorFilter(onOrange)

            binding.btnYtActionPip.setBackgroundResource(R.drawable.bg_pill_dark)
            binding.tvYtActionPip.setTextColor(primaryText)
            binding.ivYtActionPip.setColorFilter(citrus)
        }
    }

    private fun updateCurrentTrackFavoriteIcon() {
        val currentId = PlaybackStateHolder.state.value.currentTrack?.videoId
        val isFav = currentId != null && favoritesList.any { it.videoId == currentId }
        val iconRes = if (isFav) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        binding.ivPlayerFavorite.setImageResource(iconRes)
        binding.ivYtActionFavorite.setImageResource(iconRes)
    }

    private fun toggleFavorite(track: TrackItem) {
        lifecycleScope.launch {
            val dao = app.database.favoriteDao()
            if (dao.isFavorite(track.videoId)) {
                dao.deleteById(track.videoId)
                Toast.makeText(this@MainActivity, "تمت الإزالة من المفضلة", Toast.LENGTH_SHORT).show()
            } else {
                dao.upsert(
                    FavoriteEntity(
                        videoId = track.videoId,
                        title = track.title,
                        channel = track.channel,
                        durationSec = track.durationSec,
                        viewsText = track.viewsText,
                        thumbnailUrl = track.thumbnailUrl,
                        channelUrl = track.channelUrl,
                        channelAvatarUrl = track.channelAvatarUrl
                    )
                )
                Toast.makeText(this@MainActivity, "تمت الإضافة إلى المفضلة ❤️", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ==================== BOTTOM SHEETS (QUALITY, DOWNLOAD, TRACK MENU) ====================

    private fun showQualitySheet() {
        val state = PlaybackStateHolder.state.value
        val track = state.currentTrack ?: return
        if (track.isOffline || track.isDirectWebMedia) {
            val label = if (track.isOffline) {
                "هذا الملف يعمل أوفلاين بجودته المحفوظة (${track.qualityBadge ?: "محلي"})"
            } else {
                "هذا البث المباشر من الموقع يعمل بجودته الأصلية"
            }
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
            return
        }

        val dialog = BottomSheetDialog(this)
        val sheetBinding = SheetQualityBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)

        val availableHeights = state.extractedMedia?.availableHeights().orEmpty()
        sheetBinding.qualityOptionsList.removeAllViews()

        for (option in QualityOption.selectorOrder) {
            val isSelected = state.activeQuality == option
            val isAvailable = option == QualityOption.AUTO ||
                option == QualityOption.AUDIO_ONLY ||
                availableHeights.isEmpty() ||
                availableHeights.contains(option.targetHeight)

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpToPx(14), dpToPx(12), dpToPx(14), dpToPx(12))
                setBackgroundResource(
                    if (isSelected) R.drawable.bg_espresso_card_selected else R.drawable.bg_espresso_card
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToPx(8) }
                alpha = if (isAvailable) 1.0f else 0.5f
            }

            val tvLabel = TextView(this).apply {
                text = option.arabicLabel
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (isSelected) R.color.citrus_orange else R.color.text_primary
                    )
                )
                textSize = 15f
                setTypeface(null, if (isSelected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(tvLabel)

            if (!isAvailable) {
                val tvTag = TextView(this).apply {
                    text = "أقرب جودة"
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
                    textSize = 11f
                }
                row.addView(tvTag)
            } else if (isSelected) {
                val ivCheck = ImageView(this).apply {
                    setImageResource(R.drawable.ic_check_circle)
                    setColorFilter(ContextCompat.getColor(this@MainActivity, R.color.citrus_orange))
                    layoutParams = LinearLayout.LayoutParams(dpToPx(22), dpToPx(22))
                }
                row.addView(ivCheck)
            }

            row.setOnClickListener {
                dialog.dismiss()
                switchQuality(option)
            }
            sheetBinding.qualityOptionsList.addView(row)
        }

        dialog.show()
    }

    // ==================== 3-STATE LOOP / REPEAT UI SYNC ====================

    private fun cycleLoopMode() {
        val nextMode = PlaybackStateHolder.state.value.loopMode.next()
        sendCustomServiceCommand(SonaFlowPlaybackService.CMD_TOGGLE_REPEAT, Bundle.EMPTY)
        Toast.makeText(this, nextMode.arabicLabel, Toast.LENGTH_SHORT).show()
    }

    private fun renderLoopModeUi(mode: LoopMode) {
        val activeColor = ContextCompat.getColor(this, R.color.citrus_orange)
        val mutedColor = ContextCompat.getColor(this, R.color.text_muted)
        val secondaryColor = ContextCompat.getColor(this, R.color.text_secondary)
        val primaryColor = ContextCompat.getColor(this, R.color.text_primary)
        val whiteColor = ContextCompat.getColor(this, R.color.white)

        val iconRes = if (mode == LoopMode.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
        val isActive = mode != LoopMode.OFF

        // Spotify Player Repeat Icon
        binding.btnPlayerRepeat.setImageResource(iconRes)
        binding.btnPlayerRepeat.setColorFilter(if (isActive) activeColor else mutedColor)
        binding.btnPlayerRepeat.contentDescription = mode.arabicLabel

        // Fullscreen Overlay Repeat Icon
        binding.btnFsRepeat.setImageResource(iconRes)
        binding.btnFsRepeat.setColorFilter(if (isActive) activeColor else whiteColor)
        binding.btnFsRepeat.contentDescription = mode.arabicLabel

        // YouTube Watch Screen Repeat Pill
        binding.ivYtActionRepeat.setImageResource(iconRes)
        binding.tvYtActionRepeat.text = mode.shortLabel
        if (isActive) {
            binding.btnYtActionRepeat.setBackgroundResource(R.drawable.bg_espresso_card_selected)
            binding.ivYtActionRepeat.setColorFilter(activeColor)
            binding.tvYtActionRepeat.setTextColor(activeColor)
        } else {
            binding.btnYtActionRepeat.setBackgroundResource(R.drawable.bg_pill_dark)
            binding.ivYtActionRepeat.setColorFilter(secondaryColor)
            binding.tvYtActionRepeat.setTextColor(primaryColor)
        }
    }

    // ==================== IN-FULLSCREEN QUALITY PICKER OVERLAY ====================

    private fun showFullscreenQualityOverlay() {
        val state = PlaybackStateHolder.state.value
        val track = state.currentTrack ?: return
        if (track.isOffline || track.isDirectWebMedia) {
            val label = if (track.isOffline) {
                "هذا الملف يعمل أوفلاين بجودته المحفوظة (${track.qualityBadge ?: "محلي"})"
            } else {
                "هذا البث المباشر من الموقع يعمل بجودته الأصلية"
            }
            Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
            return
        }

        val availableHeights = state.extractedMedia?.availableHeights().orEmpty()
        binding.fsQualityOptionsList.removeAllViews()

        for (option in QualityOption.selectorOrder) {
            val isSelected = state.activeQuality == option
            val isAvailable = option == QualityOption.AUTO ||
                option == QualityOption.AUDIO_ONLY ||
                availableHeights.isEmpty() ||
                availableHeights.contains(option.targetHeight)

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpToPx(12), dpToPx(9), dpToPx(12), dpToPx(9))
                setBackgroundResource(
                    if (isSelected) R.drawable.bg_espresso_card_selected else R.drawable.bg_pill_dark
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpToPx(6) }
                alpha = if (isAvailable) 1.0f else 0.55f
            }

            val tvLabel = TextView(this).apply {
                text = option.arabicLabel
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (isSelected) R.color.citrus_orange else R.color.text_primary
                    )
                )
                textSize = 13f
                setTypeface(
                    null,
                    if (isSelected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
                )
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(tvLabel)

            if (!isAvailable) {
                val tvTag = TextView(this).apply {
                    text = "أقرب جودة"
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
                    textSize = 10.5f
                }
                row.addView(tvTag)
            } else if (isSelected) {
                val ivCheck = ImageView(this).apply {
                    setImageResource(R.drawable.ic_check_circle)
                    setColorFilter(ContextCompat.getColor(this@MainActivity, R.color.citrus_orange))
                    layoutParams = LinearLayout.LayoutParams(dpToPx(18), dpToPx(18))
                }
                row.addView(ivCheck)
            }

            row.setOnClickListener {
                hideFullscreenQualityOverlay()
                switchQuality(option)
            }
            binding.fsQualityOptionsList.addView(row)
        }

        binding.fullscreenControlsBar.isVisible = false
        binding.fullscreenQualityOverlay.isVisible = true
    }

    private fun hideFullscreenQualityOverlay() {
        binding.fullscreenQualityOverlay.isVisible = false
    }

    // ==================== YOUTUBE COMMENTS PREVIEW & BOTTOM SHEET ====================

    private fun loadCommentsPreviewForTrack(track: TrackItem) {
        commentsPreviewJob?.cancel()

        if (track.isOffline || track.isDirectWebMedia) {
            binding.tvYtCommentsCount.isVisible = false
            binding.tvSpotifyCommentsCount.isVisible = false
            binding.tvYtCommentsPreview.text = if (track.isOffline) {
                getString(R.string.comments_offline_title)
            } else {
                "التعليقات متاحة لمقاطع يوتيوب فقط"
            }
            binding.tvSpotifyCommentsPreview.text = if (track.isOffline) "أوفلاين" else "بث موقع"
            return
        }

        val cached = app.youtubeRepository.getCachedComments(track.videoId)
        if (cached != null) {
            applyCommentsPreview(track.videoId, cached)
            return
        }

        binding.tvYtCommentsCount.isVisible = false
        binding.tvSpotifyCommentsCount.isVisible = false
        binding.tvYtCommentsPreview.text = getString(R.string.comments_tap_to_read)
        binding.tvSpotifyCommentsPreview.text = getString(R.string.comments_tap_to_read)

        commentsPreviewJob = lifecycleScope.launch {
            delay(650L)
            runCatching { app.youtubeRepository.loadComments(track.videoId, forceRefresh = false) }
                .onSuccess { result ->
                    if (PlaybackStateHolder.state.value.currentTrack?.videoId == track.videoId) {
                        applyCommentsPreview(track.videoId, result)
                    }
                }
        }
    }

    private fun applyCommentsPreview(
        videoId: String,
        result: com.sonaflow.player.data.model.CommentsPageResult
    ) {
        if (PlaybackStateHolder.state.value.currentTrack?.videoId != videoId) return

        if (result.isDisabled) {
            binding.tvYtCommentsCount.isVisible = false
            binding.tvSpotifyCommentsCount.isVisible = false
            binding.tvYtCommentsPreview.text = getString(R.string.comments_disabled_title)
            binding.tvSpotifyCommentsPreview.text = "معطّلة"
            return
        }

        val countFormatted = FormatUtils.formatCompactCount(result.totalCount)
        if (countFormatted.isNotBlank()) {
            binding.tvYtCommentsCount.text = countFormatted
            binding.tvYtCommentsCount.isVisible = true
            binding.tvSpotifyCommentsCount.text = "($countFormatted)"
            binding.tvSpotifyCommentsCount.isVisible = true
        } else {
            binding.tvYtCommentsCount.isVisible = false
            binding.tvSpotifyCommentsCount.isVisible = false
        }

        val firstComment = result.comments.firstOrNull()
        if (firstComment != null) {
            val snippet = firstComment.text.replace('\n', ' ').trim()
            binding.tvYtCommentsPreview.text = "${firstComment.authorName}: $snippet"
            binding.tvSpotifyCommentsPreview.text = snippet
        } else {
            binding.tvYtCommentsPreview.text = getString(R.string.comments_empty_title)
            binding.tvSpotifyCommentsPreview.text = getString(R.string.comments_empty_title)
        }
    }

    private fun showCommentsSheet() {
        val track = PlaybackStateHolder.state.value.currentTrack ?: return
        val dialog = BottomSheetDialog(this)
        val sheetBinding = SheetCommentsBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        val targetHeight = (resources.displayMetrics.heightPixels * 0.68f).toInt().coerceAtLeast(dpToPx(360))
        sheetBinding.commentsContentContainer.layoutParams =
            sheetBinding.commentsContentContainer.layoutParams.apply { height = targetHeight }

        sheetBinding.btnCloseComments.setOnClickListener { dialog.dismiss() }

        if (track.isOffline || track.isDirectWebMedia) {
            sheetBinding.rvComments.isVisible = false
            sheetBinding.commentsLoadingBar.isVisible = false
            sheetBinding.commentsEmptyState.isVisible = true
            sheetBinding.tvCommentsEmptyTitle.text = if (track.isOffline) {
                getString(R.string.comments_offline_title)
            } else {
                "التعليقات متاحة لمقاطع يوتيوب فقط"
            }
            sheetBinding.tvCommentsEmptySub.text = if (track.isOffline) {
                getString(R.string.comments_offline_sub)
            } else {
                "هذا المقطع يتم تشغيله مباشرة من الموقع المدمج"
            }
            sheetBinding.btnCommentsRetry.isVisible = false
            dialog.show()
            return
        }

        var currentComments: List<VideoCommentItem> = emptyList()
        var hasNextPage = false
        var isLoadingMore = false
        val replyJobs = mutableListOf<Job>()
        lateinit var commentsAdapter: CommentsAdapter

        fun submitCommentRows() {
            val rows = buildList {
                for (c in currentComments) {
                    add(CommentListRow.Comment(c))
                }
                if (isLoadingMore) {
                    add(CommentListRow.LoadingFooter)
                }
            }
            commentsAdapter.submitList(rows)
        }

        commentsAdapter = CommentsAdapter(
            onToggleReplies = { clicked ->
                if (clicked.repliesExpanded) {
                    currentComments = currentComments.map {
                        if (it.id == clicked.id) it.copy(repliesExpanded = false) else it
                    }
                    submitCommentRows()
                } else if (clicked.replies.isNotEmpty()) {
                    currentComments = currentComments.map {
                        if (it.id == clicked.id) it.copy(repliesExpanded = true) else it
                    }
                    submitCommentRows()
                } else if (!clicked.isLoadingReplies) {
                    currentComments = currentComments.map {
                        if (it.id == clicked.id) it.copy(isLoadingReplies = true) else it
                    }
                    submitCommentRows()

                    val job = lifecycleScope.launch {
                        runCatching {
                            app.youtubeRepository.loadCommentReplies(track.videoId, clicked.id)
                        }.onSuccess { replies ->
                            currentComments = currentComments.map {
                                if (it.id == clicked.id) {
                                    it.copy(
                                        replies = replies,
                                        repliesExpanded = replies.isNotEmpty(),
                                        isLoadingReplies = false
                                    )
                                } else {
                                    it
                                }
                            }
                            submitCommentRows()
                            if (replies.isEmpty()) {
                                Toast.makeText(this@MainActivity, "لا توجد ردود متاحة حالياً", Toast.LENGTH_SHORT).show()
                            }
                        }.onFailure {
                            currentComments = currentComments.map {
                                if (it.id == clicked.id) it.copy(isLoadingReplies = false) else it
                            }
                            submitCommentRows()
                            Toast.makeText(this@MainActivity, "تعذر تحميل الردود", Toast.LENGTH_SHORT).show()
                        }
                    }
                    replyJobs.add(job)
                }
            },
            onAuthorClick = { channelUrl, channelName ->
                dialog.dismiss()
                if (isPlayerExpanded) collapsePlayerOverlay()
                openChannelScreen(channelUrl, channelName)
            }
        )

        val layoutManager = LinearLayoutManager(this)
        sheetBinding.rvComments.layoutManager = layoutManager
        sheetBinding.rvComments.adapter = commentsAdapter
        sheetBinding.rvComments.setItemViewCacheSize(16)

        fun renderPageResult(result: com.sonaflow.player.data.model.CommentsPageResult) {
            applyCommentsPreview(track.videoId, result)
            sheetBinding.commentsLoadingBar.isVisible = false
            sheetBinding.btnCommentsRetry.isVisible = false

            if (result.isDisabled) {
                sheetBinding.rvComments.isVisible = false
                sheetBinding.tvCommentsSheetCount.isVisible = false
                sheetBinding.commentsEmptyState.isVisible = true
                sheetBinding.tvCommentsEmptyTitle.text = getString(R.string.comments_disabled_title)
                sheetBinding.tvCommentsEmptySub.text = getString(R.string.comments_disabled_sub)
                return
            }

            val countText = FormatUtils.formatCompactCount(result.totalCount)
            sheetBinding.tvCommentsSheetCount.isVisible = countText.isNotBlank()
            sheetBinding.tvCommentsSheetCount.text = countText

            if (result.comments.isEmpty()) {
                sheetBinding.rvComments.isVisible = false
                sheetBinding.commentsEmptyState.isVisible = true
                sheetBinding.tvCommentsEmptyTitle.text = getString(R.string.comments_empty_title)
                sheetBinding.tvCommentsEmptySub.text = getString(R.string.comments_empty_sub)
                return
            }

            val existingById = currentComments.associateBy { it.id }
            currentComments = result.comments.map { fresh ->
                val prev = existingById[fresh.id]
                if (prev != null) {
                    fresh.copy(
                        replies = prev.replies.ifEmpty { fresh.replies },
                        repliesExpanded = prev.repliesExpanded,
                        isLoadingReplies = prev.isLoadingReplies
                    )
                } else {
                    fresh
                }
            }
            hasNextPage = result.hasNextPage
            sheetBinding.commentsEmptyState.isVisible = false
            sheetBinding.rvComments.isVisible = true
            submitCommentRows()
        }

        fun loadInitial(forceRefresh: Boolean) {
            if (!forceRefresh) {
                app.youtubeRepository.getCachedComments(track.videoId)?.let { cached ->
                    renderPageResult(cached)
                    return
                }
            }
            sheetBinding.commentsEmptyState.isVisible = false
            sheetBinding.rvComments.isVisible = false
            sheetBinding.commentsLoadingBar.isVisible = true

            commentsSheetJob?.cancel()
            commentsSheetJob = lifecycleScope.launch {
                runCatching {
                    app.youtubeRepository.loadComments(track.videoId, forceRefresh = forceRefresh)
                }.onSuccess { result ->
                    renderPageResult(result)
                }.onFailure { err ->
                    sheetBinding.commentsLoadingBar.isVisible = false
                    sheetBinding.rvComments.isVisible = false
                    sheetBinding.commentsEmptyState.isVisible = true
                    sheetBinding.tvCommentsEmptyTitle.text = getString(R.string.comments_error_title)
                    sheetBinding.tvCommentsEmptySub.text = err.message ?: "تحقق من الاتصال بالإنترنت"
                    sheetBinding.btnCommentsRetry.isVisible = true
                }
            }
        }

        sheetBinding.btnCommentsRetry.setOnClickListener { loadInitial(forceRefresh = true) }

        // Infinite-scroll pagination via CommentsInfo.getMoreItems(getNextPage)
        sheetBinding.rvComments.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0 || isLoadingMore || !hasNextPage) return
                val total = layoutManager.itemCount
                val lastVisible = layoutManager.findLastVisibleItemPosition()
                if (lastVisible >= total - 4) {
                    isLoadingMore = true
                    submitCommentRows()
                    commentsSheetJob = lifecycleScope.launch {
                        runCatching {
                            app.youtubeRepository.loadMoreComments(track.videoId)
                        }.onSuccess { moreResult ->
                            isLoadingMore = false
                            renderPageResult(moreResult)
                        }.onFailure {
                            isLoadingMore = false
                            submitCommentRows()
                        }
                    }
                }
            }
        })

        dialog.setOnDismissListener {
            commentsSheetJob?.cancel()
            replyJobs.forEach { it.cancel() }
            replyJobs.clear()
        }

        dialog.show()
        loadInitial(forceRefresh = false)
    }

    private fun showDownloadSheet(track: TrackItem) {
        if (track.isOffline) {
            Toast.makeText(this, "هذا المقطع محمّل بالفعل للتشغيل أوفلاين", Toast.LENGTH_SHORT).show()
            return
        }
        val dialog = BottomSheetDialog(this)
        val sheetBinding = SheetDownloadBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)
        sheetBinding.tvDownloadSheetTrackTitle.text = "${track.title} • ${track.channel}"

        fun triggerDownload(type: DownloadMediaType, height: Int) {
            dialog.dismiss()
            lifecycleScope.launch {
                app.downloadManager.enqueueDownload(track, type, height)
                Toast.makeText(
                    this@MainActivity,
                    "بدأ التحميل في الخلفية — تابعه من مكتبتي > التنزيلات",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        sheetBinding.btnDlVideo360.setOnClickListener { triggerDownload(DownloadMediaType.VIDEO, 360) }
        sheetBinding.btnDlVideo720.setOnClickListener { triggerDownload(DownloadMediaType.VIDEO, 720) }
        sheetBinding.btnDlVideo1080.setOnClickListener { triggerDownload(DownloadMediaType.VIDEO, 1080) }
        sheetBinding.btnDlAudioOnly.setOnClickListener { triggerDownload(DownloadMediaType.AUDIO, 0) }

        dialog.show()
    }

    private fun showTrackMenuSheet(track: TrackItem) {
        val dialog = BottomSheetDialog(this)
        val sheetBinding = SheetTrackMenuBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)

        sheetBinding.tvMenuTrackTitle.text = track.title
        sheetBinding.tvMenuTrackChannel.text = track.channel

        val isFav = favoritesList.any { it.videoId == track.videoId }
        sheetBinding.ivMenuFav.setImageResource(
            if (isFav) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        )
        sheetBinding.tvMenuFav.text = if (isFav) "إزالة من المفضلة" else "إضافة إلى المفضلة"

        sheetBinding.menuActionPlay.setOnClickListener {
            dialog.dismiss()
            playTrackFromList(track, listOf(track), 0)
        }
        sheetBinding.menuActionFavorite.setOnClickListener {
            dialog.dismiss()
            toggleFavorite(track)
        }
        sheetBinding.menuActionOpenChannel.setOnClickListener {
            dialog.dismiss()
            openChannelFromTrack(track)
        }
        sheetBinding.menuActionDownload.setOnClickListener {
            dialog.dismiss()
            showDownloadSheet(track)
        }

        dialog.show()
    }

    // ==================== PROGRESS POLLING & SEEKBAR SYNC ====================

    private fun startProgressUpdater() {
        progressUpdaterJob?.cancel()
        progressUpdaterJob = lifecycleScope.launch {
            while (isActive) {
                updateSeekProgressOnce()
                delay(500L)
            }
        }
    }

    private fun updateSeekProgressOnce() {
        val ctrl = mediaController ?: return
        val duration = ctrl.duration
        if (!SeekBarMath.isValidDuration(duration)) {
            if (!isSeekingUser) {
                syncAllSeekBars(0, "0:00", "0:00")
            }
            return
        }
        val position = ctrl.currentPosition.coerceIn(0L, duration)
        val progress = SeekBarMath.computeProgress(position, duration, SeekBarMath.SEEK_BAR_MAX)

        binding.miniPlayerProgress.max = SeekBarMath.SEEK_BAR_MAX
        binding.miniPlayerProgress.progress = progress

        if (!isSeekingUser) {
            syncAllSeekBars(
                progress = progress,
                currentText = FormatUtils.formatDurationMs(position),
                totalText = FormatUtils.formatDurationMs(duration)
            )
        }
    }

    private fun syncAllSeekBars(progress: Int, currentText: String, totalText: String) {
        if (binding.playerSeekBar.max != SeekBarMath.SEEK_BAR_MAX) {
            binding.playerSeekBar.max = SeekBarMath.SEEK_BAR_MAX
        }
        if (binding.ytWatchSeekBar.max != SeekBarMath.SEEK_BAR_MAX) {
            binding.ytWatchSeekBar.max = SeekBarMath.SEEK_BAR_MAX
        }
        if (binding.fsSeekBar.max != SeekBarMath.SEEK_BAR_MAX) {
            binding.fsSeekBar.max = SeekBarMath.SEEK_BAR_MAX
        }

        binding.playerSeekBar.progress = progress
        binding.ytWatchSeekBar.progress = progress
        binding.fsSeekBar.progress = progress

        binding.tvPlayerCurrentTime.text = currentText
        binding.tvPlayerTotalTime.text = totalText
        binding.tvYtWatchCurrent.text = currentText
        binding.tvYtWatchTotal.text = totalText
        binding.tvFsCurrent.text = currentText
        binding.tvFsTotal.text = totalText
    }

    private fun createStyledPillChip(
        label: String,
        selected: Boolean,
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            textSize = 13f
            setPadding(dpToPx(16), dpToPx(8), dpToPx(16), dpToPx(8))
            setBackgroundResource(if (selected) R.drawable.bg_pill_orange else R.drawable.bg_pill_dark)
            setTextColor(
                ContextCompat.getColor(
                    this@MainActivity,
                    if (selected) R.color.text_on_orange else R.color.text_primary
                )
            )
            setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dpToPx(8) }
            setOnClickListener { onClick() }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        binding.fullscreenQualityOverlay.isVisible -> hideFullscreenQualityOverlay()
                        isFullscreen -> toggleFullscreen()
                        isPlayerExpanded -> collapsePlayerOverlay()
                        ::websiteHubController.isInitialized && websiteHubController.handleBackPressed() -> Unit
                        isChannelScreenOpen -> closeChannelScreen()
                        binding.bottomNav.selectedItemId != R.id.nav_home ->
                            binding.bottomNav.selectedItemId = R.id.nav_home
                        else -> moveTaskToBack(true)
                    }
                }
            }
        )
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(SonaFlowPlaybackService.EXTRA_OPEN_PLAYER, false)) {
            if (PlaybackStateHolder.state.value.currentTrack != null) {
                expandPlayerOverlay()
            }
        }
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank() && YouTubeRepository.extractVideoId(sharedText) != null) {
                playDirectYouTubeUrl(sharedText)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun hideKeyboard(view: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    companion object {
        private const val ACTION_PIP_PREV = "com.sonaflow.player.ACTION_PIP_PREV"
        private const val ACTION_PIP_PLAY_PAUSE = "com.sonaflow.player.ACTION_PIP_PLAY_PAUSE"
        private const val ACTION_PIP_NEXT = "com.sonaflow.player.ACTION_PIP_NEXT"
    }
}
