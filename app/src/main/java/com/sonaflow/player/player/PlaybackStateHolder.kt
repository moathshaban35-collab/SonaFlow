package com.sonaflow.player.player

import com.sonaflow.player.data.model.ExtractedMedia
import com.sonaflow.player.data.model.LoopMode
import com.sonaflow.player.data.model.QualityOption
import com.sonaflow.player.data.model.ResolvedPlaybackStream
import com.sonaflow.player.data.model.TrackItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

data class ActivePlaybackUiState(
    val currentTrack: TrackItem? = null,
    val queue: List<TrackItem> = emptyList(),
    val currentIndex: Int = -1,
    val activeQuality: QualityOption = QualityOption.AUTO,
    val displayResolution: String = "تلقائي",
    val isLoadingStream: Boolean = false,
    val loadingMessage: String? = null,
    val errorMessage: String? = null,
    val shuffleEnabled: Boolean = false,
    val loopMode: LoopMode = LoopMode.OFF,
    val extractedMedia: ExtractedMedia? = null,
    val relatedTracks: List<TrackItem> = emptyList()
)

object PlaybackStateHolder {
    private val resolvedRegistry = ConcurrentHashMap<String, ResolvedPlaybackStream>()

    private val _state = MutableStateFlow(ActivePlaybackUiState())
    val state: StateFlow<ActivePlaybackUiState> = _state.asStateFlow()

    fun registerResolvedStream(key: String, stream: ResolvedPlaybackStream) {
        if (resolvedRegistry.size > 40) {
            resolvedRegistry.clear()
        }
        resolvedRegistry[key] = stream
    }

    fun getResolvedStream(key: String): ResolvedPlaybackStream? = resolvedRegistry[key]

    fun updateState(transform: (ActivePlaybackUiState) -> ActivePlaybackUiState) {
        _state.value = transform(_state.value)
    }

    fun clearError() {
        _state.value = _state.value.copy(errorMessage = null)
    }
}
