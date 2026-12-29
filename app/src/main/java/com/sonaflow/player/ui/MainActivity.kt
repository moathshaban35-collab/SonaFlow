package com.sonaflow.player.ui

import android.Manifest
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
import android.annotation.SuppressLint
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
import coil.ImageLoader
import coil.load
import coil.request.ImageRequest
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.sonaflow.player.R
import com.sonaflow.player.SonaFlowApp
import com.sonaflow.player.data.db.DownloadEntity
import com.sonaflow.player.data.db.DownloadStatus
import com.sonaflow.player.data.db.FavoriteEntity
import com.sonaflow.player.data.model.BackgroundMode
import com.sonaflow.player.data.model.DownloadMediaType
import com.sonaflow.player.data.model.FormatUtils
import com.sonaflow.player.data.model.QualityOption
import com.sonaflow.player.data.model.SeekBarMath
import com.sonaflow.player.data.model.SeekStepOption
import com.sonaflow.player.data.model.TrackItem
import com.sonaflow.player.data.model.UiMode
import com.sonaflow.player.data.model.YouTubeCategory
import com.sonaflow.player.databinding.ActivityMainBinding
import com.sonaflow.player.databinding.SheetDownloadBinding
import com.sonaflow.player.databinding.SheetQualityBinding
import com.sonaflow.player.databinding.SheetTrackMenuBinding
import com.sonaflow.player.extractor.YouTubeRepository
import com.sonaflow.player.player.ActivePlaybackUiState
import com.sonaflow.player.player.PlaybackStateHolder
import com.sonaflow.player.player.SonaFlowPlaybackService
import com.sonaflow.player.ui.adapters.CarouselTrackAdapter
import com.sonaflow.player.ui.adapters.DownloadAdapter
import com.sonaflow.player.ui.adapters.SuggestionAdapter
import com.sonaflow.player.ui.adapters.VerticalTrackAdapter
import com.sonaflow.player.ui.adapters.YouTubeFeedAdapter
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
    private lateinit var searchResultsAdapter: VerticalTrackAdapter
    private lateinit var suggestionAdapter: SuggestionAdapter
    private lateinit var libraryTracksAdapter: VerticalTrackAdapter
    private lateinit var downloadAdapter: DownloadAdapter

    private var homeFeedTracks: List<TrackItem> = emptyList()
    private var youtubeFeedTracks: List<TrackItem> = emptyList()
    private var dailyFeaturedTrack: TrackItem? = null
    private var favoritesList: List<TrackItem> = emptyList()
    private var historyList: List<TrackItem> = emptyList()
    private var downloadsList: List<DownloadEntity> = emptyList()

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
    private var progressUpdaterJob: Job? = null
    private var seekOverlayFadeJob: Job? = null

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
        setupSearchTab()
        setupLibraryTab()
        setupBackgroundSettingsTab()
        setupMiniPlayerAndFullPlayer()
        setupBackNavigation()
        observeAppState()

        loadHomeFeeds()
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
        // When Background Audio-Only mode is active and user leaves the app (not entering PiP),
        // detach the video surface so playback stays smooth and battery-efficient in MediaSessionService.
        if (!isInPictureInPictureMode && app.prefs.backgroundMode == BackgroundMode.AUDIO) {
            binding.playerView.player = null
        }
    }

    override fun onDestroy() {
        progressUpdaterJob?.cancel()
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

    /**
     * Reliable Play / Pause / Resume driven directly by MediaController state (zero local boolean desync).
     */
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

        // In YouTube Mode default to Video view unless user picked an offline Audio-Only download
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
            setPlayerViewMode(audioOnly = true)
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

    /**
     * Switches smoothly between Spotify-style UI and YouTube-style UI without interrupting
     * active audio/video playback or recreating PlayerView.
     */
    private fun applyUiMode(mode: UiMode) {
        val isYoutube = mode == UiMode.YOUTUBE

        // 1. Top Bar quick switch button shows the mode user can switch to
        if (isYoutube) {
            binding.ivTopBrandIcon.setImageResource(R.drawable.ic_youtube_play)
            binding.ivTopUiMode.setImageResource(R.drawable.ic_music_note)
            binding.tvTopUiMode.text = getString(R.string.ui_mode_spotify_title)
            binding.ivPlayerUiModeIcon.setImageResource(R.drawable.ic_music_note)
            binding.tvPlayerUiModeText.text = UiMode.SPOTIFY.shortLabel
        } else {
            binding.ivTopBrandIcon.setImageResource(R.drawable.ic_music_note)
            binding.ivTopUiMode.setImageResource(R.drawable.ic_youtube_play)
            binding.tvTopUiMode.text = getString(R.string.ui_mode_youtube_title)
            binding.ivPlayerUiModeIcon.setImageResource(R.drawable.ic_youtube_play)
            binding.tvPlayerUiModeText.text = UiMode.YOUTUBE.shortLabel
        }

        // 2. Settings / الخلفية UI Mode Cards
        val bg = binding.includeTabBackground
        bg.optionUiSpotify.setBackgroundResource(
            if (!isYoutube) R.drawable.bg_espresso_card_selected else R.drawable.bg_espresso_card
        )
        bg.optionUiYoutube.setBackgroundResource(
            if (isYoutube) R.drawable.bg_espresso_card_selected else R.drawable.bg_espresso_card
        )
        bg.ivCheckUiSpotify.isVisible = !isYoutube
        bg.ivCheckUiYoutube.isVisible = isYoutube

        // 3. Home Tab: Spotify Home vs YouTube Feed
        binding.includeTabHome.spotifyHomeContainer.isVisible = !isYoutube
        binding.includeTabHome.youtubeHomeContainer.isVisible = isYoutube
        if (isYoutube && youtubeFeedTracks.isEmpty()) {
            loadYouTubeCategory(selectedYouTubeCategory, forceRefresh = false)
        }

        // 4. Player / Watch Screen layout (only if not currently in PiP or Fullscreen)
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
        runCatching {
            setPictureInPictureParams(buildPipParams())
        }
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
        runCatching {
            enterPictureInPictureMode(buildPipParams())
        }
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
            // Hide ALL app chrome and expand PlayerView to fill 100% of the PiP window!
            binding.appShellContainer.isVisible = false
            binding.playerOverlayContainer.isVisible = true
            binding.playerHeader.isVisible = false
            binding.viewModeToggleContainer.isVisible = false
            binding.playerControlsSection.isVisible = false
            binding.youtubeWatchSection.isVisible = false
            binding.videoCornerOverlay.isVisible = false
            binding.fullscreenControlsBar.isVisible = false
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

    /**
     * Shapes the shared PlayerView container cleanly for Spotify rounded 16:9 card,
     * YouTube edge-to-edge 16:9 watch player, or 100% full-bleed PiP / Fullscreen.
     */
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

    // ==================== FULLSCREEN MODE (WITH FIXED LTR SEEKBAR) ====================

    private fun toggleFullscreen() {
        if (isAudioOnlyView) {
            setPlayerViewMode(audioOnly = false)
        }
        isFullscreen = !isFullscreen
        applyFullscreenUiState(isFullscreen)
    }

    private fun applyFullscreenUiState(fullscreen: Boolean) {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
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

            // Enforce LTR direction & 0..1000 max before syncing immediate progress
            binding.fullscreenControlsBar.layoutDirection = View.LAYOUT_DIRECTION_LTR
            binding.fsSeekBar.layoutDirection = View.LAYOUT_DIRECTION_LTR
            binding.fsSeekBar.max = SeekBarMath.SEEK_BAR_MAX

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

    // ==================== TAB NAVIGATION & SCREENS ====================

    private fun setupBottomNavigation() {
        binding.btnTopUiMode.setOnClickListener { toggleUiMode() }
        binding.btnTopSettings.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_background
        }
        binding.bottomNav.setOnItemSelectedListener { item ->
            showTab(item.itemId)
            true
        }
        showTab(R.id.nav_home)
    }

    private fun showTab(tabId: Int) {
        binding.includeTabHome.root.isVisible = tabId == R.id.nav_home
        binding.includeTabSearch.root.isVisible = tabId == R.id.nav_search
        binding.includeTabLibrary.root.isVisible = tabId == R.id.nav_library
        binding.includeTabBackground.root.isVisible = tabId == R.id.nav_background
    }

    private fun setupHomeTab() {
        val home = binding.includeTabHome

        // --- Spotify Home Adapters ---
        recentAdapter = CarouselTrackAdapter { track, list, index ->
            playTrackFromList(track, list, index)
        }
        home.rvRecentCarousel.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        home.rvRecentCarousel.adapter = recentAdapter

        latestAdapter = VerticalTrackAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) }
        )
        home.rvLatestList.layoutManager = LinearLayoutManager(this)
        home.rvLatestList.adapter = latestAdapter

        // --- YouTube Home Adapter & Category Chips ---
        youtubeFeedAdapter = YouTubeFeedAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) }
        )
        home.rvYoutubeFeed.layoutManager = LinearLayoutManager(this)
        home.rvYoutubeFeed.adapter = youtubeFeedAdapter
        renderYouTubeCategoryChips()

        home.homeSwipeRefresh.setColorSchemeColors(ContextCompat.getColor(this, R.color.citrus_orange))
        home.homeSwipeRefresh.setProgressBackgroundColorSchemeColor(
            ContextCompat.getColor(this, R.color.surface_card_elevated)
        )
        home.homeSwipeRefresh.setOnRefreshListener {
            if (app.prefs.uiMode == UiMode.YOUTUBE) {
                loadYouTubeCategory(selectedYouTubeCategory, forceRefresh = true)
            } else {
                loadHomeFeeds()
            }
        }

        // Hero Shuffle Button ("تشغيل عشوائي")
        home.btnHeroShuffle.setOnClickListener {
            val pool = (homeFeedTracks + favoritesList).distinctBy { it.videoId }
            if (pool.isEmpty()) {
                Toast.makeText(this, "جاري تحميل الموسيقى...", Toast.LENGTH_SHORT).show()
                loadHomeFeeds()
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

    private fun loadYouTubeCategory(category: YouTubeCategory, forceRefresh: Boolean) {
        val home = binding.includeTabHome
        home.ytHomeLoadingIndicator.isVisible = true
        ytCategoryJob?.cancel()
        ytCategoryJob = lifecycleScope.launch {
            try {
                val items = app.youtubeRepository.fetchYouTubeCategoryFeed(category, forceRefresh)
                youtubeFeedTracks = items
                youtubeFeedAdapter.submitList(items)
                home.rvYoutubeFeed.scrollToPosition(0)
            } catch (_: Exception) {
                Toast.makeText(this@MainActivity, "تعذر تحميل الفيديوهات — تحقق من الاتصال", Toast.LENGTH_SHORT).show()
            } finally {
                home.ytHomeLoadingIndicator.isVisible = false
                home.homeSwipeRefresh.isRefreshing = false
            }
        }
    }

    private fun loadHomeFeeds() {
        val home = binding.includeTabHome
        home.homeLoadingIndicator.isVisible = true
        lifecycleScope.launch {
            try {
                val bundle = app.youtubeRepository.fetchHomeFeeds()
                homeFeedTracks = bundle.latestAdditions
                dailyFeaturedTrack = bundle.featuredDaily

                latestAdapter.submitList(homeFeedTracks)

                if (selectedYouTubeCategory == YouTubeCategory.ALL && youtubeFeedTracks.isEmpty()) {
                    youtubeFeedTracks = bundle.latestAdditions
                    youtubeFeedAdapter.submitList(bundle.latestAdditions)
                }

                if (historyList.isEmpty()) {
                    recentAdapter.submitList(bundle.arabicHits.take(10))
                }

                bundle.featuredDaily?.let { daily ->
                    home.tvDailyTitle.text = daily.title
                    home.tvDailyChannel.text = daily.channel
                    home.ivDailyThumb.load(daily.thumbnailUrl) {
                        crossfade(true)
                        placeholder(R.drawable.bg_thumb_placeholder)
                    }
                }
            } catch (_: Exception) {
                Toast.makeText(this@MainActivity, "تعذر تحديث القائمة — تحقق من الاتصال", Toast.LENGTH_SHORT).show()
            } finally {
                home.homeLoadingIndicator.isVisible = false
                home.homeSwipeRefresh.isRefreshing = false
            }
        }
    }

    private fun setupSearchTab() {
        val search = binding.includeTabSearch

        searchResultsAdapter = VerticalTrackAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) }
        )
        search.rvSearchResults.layoutManager = LinearLayoutManager(this)
        search.rvSearchResults.adapter = searchResultsAdapter

        suggestionAdapter = SuggestionAdapter { suggestion ->
            search.etSearchQuery.setText(suggestion)
            search.etSearchQuery.setSelection(suggestion.length)
            executeSearch(suggestion)
        }
        search.rvSearchSuggestions.layoutManager = LinearLayoutManager(this)
        search.rvSearchSuggestions.adapter = suggestionAdapter

        val genres = listOf(
            "أغاني عربية" to "أحدث أغاني عربية 2026",
            "طرب أصيل" to "طرب عربي أصيل أم كلثوم عبدالحليم",
            "مهرجانات" to "أحدث مهرجانات 2026",
            "موسيقى هادئة" to "موسيقى عربية هادئة للاسترخاء",
            "Lo-Fi" to "lofi hip hop chill beats",
            "Pop Hits" to "top global pop hits official music video",
            "بودكاست" to "بودكاست عربي مميز",
            "تلاوات هادئة" to "تلاوة قرآنية هادئة تريح القلب"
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

    private fun setupLibraryTab() {
        val lib = binding.includeTabLibrary

        libraryTracksAdapter = VerticalTrackAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) }
        )
        lib.rvLibraryTracks.layoutManager = LinearLayoutManager(this)
        lib.rvLibraryTracks.adapter = libraryTracksAdapter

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

    private fun setupBackgroundSettingsTab() {
        val bg = binding.includeTabBackground

        // UI Mode Selector Cards (Spotify vs YouTube)
        bg.optionUiSpotify.setOnClickListener {
            app.prefs.uiMode = UiMode.SPOTIFY
            Toast.makeText(this, "تم اختيار واجهة سبوتيفاي", Toast.LENGTH_SHORT).show()
        }

        bg.optionUiYoutube.setOnClickListener {
            app.prefs.uiMode = UiMode.YOUTUBE
            Toast.makeText(this, "تم اختيار واجهة يوتيوب", Toast.LENGTH_SHORT).show()
        }

        // Background Mode Selector Cards (PiP vs Audio)
        bg.optionBgPip.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.PIP
            Toast.makeText(this, "تم تفعيل وضع النافذة العائمة (PiP)", Toast.LENGTH_SHORT).show()
        }

        bg.optionBgAudio.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.AUDIO
            Toast.makeText(this, "تم تفعيل وضع الصوت فقط في الخلفية", Toast.LENGTH_SHORT).show()
        }

        // Configurable Double-Tap Seek Duration (5s / 10s / 15s)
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
                            channelAvatarUrl = extracted.channelAvatarUrl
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
        // Ensure consistent 0..1000 max and explicit LTR direction on ALL SeekBars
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

        // YouTube-style double-tap left/right seek + clean single-tap overlay toggle
        setupVideoDoubleTapGesture()

        // Spotify Main Transport Buttons
        binding.btnPlayerPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnPlayerNext.setOnClickListener { mediaController?.seekToNext() }
        binding.btnPlayerPrev.setOnClickListener { mediaController?.seekToPrevious() }
        binding.btnPlayerShuffle.setOnClickListener {
            sendCustomServiceCommand(SonaFlowPlaybackService.CMD_TOGGLE_SHUFFLE, Bundle.EMPTY)
        }
        binding.btnPlayerRepeat.setOnClickListener {
            sendCustomServiceCommand(SonaFlowPlaybackService.CMD_TOGGLE_REPEAT, Bundle.EMPTY)
        }
        binding.btnPlayerQuality.setOnClickListener { showQualitySheet() }
        binding.btnPlayerDownload.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { showDownloadSheet(it) }
        }
        binding.btnPlayerFavorite.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { toggleFavorite(it) }
        }
        binding.btnPlayerModePip.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.PIP
            Toast.makeText(this, "عند الخروج: نافذة عائمة (PiP)", Toast.LENGTH_SHORT).show()
        }
        binding.btnPlayerModeAudio.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.AUDIO
            Toast.makeText(this, "عند الخروج: صوت فقط في الخلفية", Toast.LENGTH_SHORT).show()
        }

        // YouTube Watch Screen Transport, Action Pills, & Related Videos Adapter
        binding.btnYtWatchPlayPause.setOnClickListener { togglePlayPause() }
        binding.btnYtWatchPrev.setOnClickListener { mediaController?.seekToPrevious() }
        binding.btnYtWatchNext.setOnClickListener { mediaController?.seekToNext() }
        binding.btnYtWatchFsInline.setOnClickListener { toggleFullscreen() }
        binding.btnYtWatchAudioVinylToggle.setOnClickListener {
            setPlayerViewMode(audioOnly = !isAudioOnlyView)
        }

        binding.btnYtActionFavorite.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { toggleFavorite(it) }
        }
        binding.btnYtActionDownload.setOnClickListener {
            PlaybackStateHolder.state.value.currentTrack?.let { showDownloadSheet(it) }
        }
        binding.btnYtActionQuality.setOnClickListener { showQualitySheet() }
        binding.btnYtActionPip.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.PIP
            enterPipNow()
        }
        binding.btnYtActionBgAudio.setOnClickListener {
            app.prefs.backgroundMode = BackgroundMode.AUDIO
            Toast.makeText(this, "تم تفعيل الصوت في الخلفية عند الخروج", Toast.LENGTH_SHORT).show()
        }
        binding.btnYtActionFullscreen.setOnClickListener { toggleFullscreen() }

        ytRelatedAdapter = VerticalTrackAdapter(
            onTrackClick = { track, list, index -> playTrackFromList(track, list, index) },
            onMoreClick = { track -> showTrackMenuSheet(track) }
        )
        binding.rvYtRelatedVideos.layoutManager = LinearLayoutManager(this)
        binding.rvYtRelatedVideos.adapter = ytRelatedAdapter

        // Unified SeekBar Listener (Portrait Spotify, YouTube Watch, & Landscape Fullscreen)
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
        // Ensure seek ripple overlay container stays physical LTR regardless of Arabic RTL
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
                    if (tapSide == currentSide) {
                        // Rapid consecutive tap on the same side accumulates immediately (+10s -> +20s -> +30s)
                        consumedRapidSeekTap = true
                        performVideoDoubleTapSeek(isForward = tapSide == SeekSide.RIGHT)
                        return true
                    } else {
                        // Tapped opposite side while ripple visible -> reset previous session cleanly
                        resetDoubleTapSeekOverlays()
                        return false
                    }
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (consumedRapidSeekTap) {
                        consumedRapidSeekTap = false
                        return true
                    }
                    // Single tap cleanly toggles video controls without accidentally seeking
                    if (isFullscreen) {
                        binding.fullscreenControlsBar.isVisible = !binding.fullscreenControlsBar.isVisible
                        if (binding.fullscreenControlsBar.isVisible) {
                            updateSeekProgressOnce()
                        }
                    } else {
                        binding.videoCornerOverlay.isVisible = !binding.videoCornerOverlay.isVisible
                    }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    consumedRapidSeekTap = false
                    val width = binding.playerView.width
                    if (width <= 0) return false
                    // MotionEvent.x is ALWAYS physical screen coordinates (0 = physical left, width = physical right)
                    val isPhysicalRight = e.x >= width / 2f
                    performVideoDoubleTapSeek(isForward = isPhysicalRight)
                    return true
                }
            }
        )

        binding.playerView.setOnTouchListener { _, event ->
            if (isInPictureInPictureMode || isAudioOnlyView) {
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

        // Immediately sync all seekbars & timestamps without waiting for the 500ms tick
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

        // Snappy directional chevron pulse on every accumulated tap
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
            // Mini-Player
            binding.tvMiniTitle.text = track.title
            binding.tvMiniSubtitle.text = track.channel
            binding.ivMiniThumb.load(track.thumbnailUrl) {
                crossfade(true)
                placeholder(R.drawable.bg_thumb_placeholder)
            }

            // Spotify Player
            binding.tvPlayerTitle.text = track.title
            binding.tvPlayerChannel.text = track.channel
            binding.tvPlayerQualityBtn.text = "الجودة: ${state.displayResolution}"
            binding.tvPlayerStatusBadge.text = if (track.isOffline) {
                "أوفلاين • ${state.displayResolution}"
            } else {
                "${state.displayResolution} • بث مباشر HD"
            }

            // YouTube Watch Screen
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
                    crossfade(true)
                    listener(onError = { _, _ -> binding.ivYtWatchAvatar.isVisible = false })
                }
            } else {
                binding.ivYtWatchAvatar.setImageDrawable(null)
                binding.ivYtWatchAvatar.isVisible = false
            }

            // Related Videos ("فيديوهات مقترحة")
            val related = state.relatedTracks.ifEmpty {
                (homeFeedTracks + youtubeFeedTracks)
                    .filter { it.videoId != track.videoId }
                    .distinctBy { it.videoId }
                    .take(15)
            }
            ytRelatedAdapter.submitList(related)

            // Spinning Vinyl Artwork
            if (track.thumbnailUrl != lastLoadedArtworkUrl) {
                lastLoadedArtworkUrl = track.thumbnailUrl
                val loader = ImageLoader(this)
                val req = ImageRequest.Builder(this)
                    .data(track.thumbnailUrl)
                    .allowHardware(false)
                    .target { drawable ->
                        val bmp = (drawable as? BitmapDrawable)?.bitmap
                        binding.citrusVinylView.setCenterArtwork(bmp)
                    }
                    .build()
                loader.enqueue(req)
            }

            updateCurrentTrackFavoriteIcon()
        }

        binding.playerLoadingOverlay.isVisible = state.isLoadingStream
        binding.tvPlayerLoadingText.text = state.loadingMessage ?: getString(R.string.loading_stream)

        val activeColor = ContextCompat.getColor(this, R.color.citrus_orange)
        val mutedColor = ContextCompat.getColor(this, R.color.text_muted)
        binding.btnPlayerShuffle.setColorFilter(if (state.shuffleEnabled) activeColor else mutedColor)
        binding.btnPlayerRepeat.setColorFilter(if (state.repeatOneEnabled) activeColor else mutedColor)

        if (!state.errorMessage.isNullOrBlank() && state.errorMessage != "__RETRY__") {
            Toast.makeText(this, state.errorMessage, Toast.LENGTH_LONG).show()
            PlaybackStateHolder.clearError()
        }
    }

    private fun renderBackgroundModeUi(mode: BackgroundMode) {
        val isPip = mode == BackgroundMode.PIP

        // 1. Home Quick Card
        binding.includeTabHome.tvHomeBgModeStatus.text = mode.arabicLabel
        binding.includeTabHome.ivHomeBgModeIcon.setImageResource(
            if (isPip) R.drawable.ic_pip else R.drawable.ic_headphones
        )

        // 2. Settings / الخلفية Tab Cards
        val bg = binding.includeTabBackground
        bg.optionBgPip.setBackgroundResource(
            if (isPip) R.drawable.bg_espresso_card_selected else R.drawable.bg_espresso_card
        )
        bg.optionBgAudio.setBackgroundResource(
            if (!isPip) R.drawable.bg_espresso_card_selected else R.drawable.bg_espresso_card
        )
        bg.ivCheckPip.isVisible = isPip
        bg.ivCheckAudio.isVisible = !isPip

        // 3. Spotify Player 2-Option Switcher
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

            // YouTube Watch Pills highlight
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

            // YouTube Watch Pills highlight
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
                        thumbnailUrl = track.thumbnailUrl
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
        if (track.isOffline) {
            Toast.makeText(this, "هذا الملف يعمل أوفلاين بجودته المحفوظة (${track.qualityBadge ?: "محلي"})", Toast.LENGTH_SHORT).show()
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
        // Always ensure max = 1000 BEFORE setting progress to prevent clamping to 100%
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
                        isFullscreen -> toggleFullscreen()
                        isPlayerExpanded -> collapsePlayerOverlay()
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
