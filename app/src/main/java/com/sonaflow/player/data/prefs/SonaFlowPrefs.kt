package com.sonaflow.player.data.prefs

import android.content.Context
import android.content.SharedPreferences
import com.sonaflow.player.data.model.BackgroundMode
import com.sonaflow.player.data.model.LoopMode
import com.sonaflow.player.data.model.QualityOption
import com.sonaflow.player.data.model.SeekStepOption
import com.sonaflow.player.data.model.UiMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SonaFlowPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _uiMode = MutableStateFlow(
        UiMode.fromPref(prefs.getString(KEY_UI_MODE, UiMode.SPOTIFY.prefValue))
    )
    val uiModeFlow: StateFlow<UiMode> = _uiMode.asStateFlow()

    private val _backgroundMode = MutableStateFlow(
        BackgroundMode.fromPref(prefs.getString(KEY_BG_MODE, BackgroundMode.AUDIO.prefValue))
    )
    val backgroundModeFlow: StateFlow<BackgroundMode> = _backgroundMode.asStateFlow()

    private val _defaultQuality = MutableStateFlow(
        QualityOption.fromPref(prefs.getString(KEY_DEFAULT_QUALITY, QualityOption.AUTO.prefValue))
    )
    val defaultQualityFlow: StateFlow<QualityOption> = _defaultQuality.asStateFlow()

    private val _seekStep = MutableStateFlow(
        SeekStepOption.fromSeconds(prefs.getInt(KEY_SEEK_STEP_SECONDS, SeekStepOption.SEC_10.seconds))
    )
    val seekStepFlow: StateFlow<SeekStepOption> = _seekStep.asStateFlow()

    private val _loopMode = MutableStateFlow(
        LoopMode.fromPlayerRepeatMode(prefs.getInt(KEY_LOOP_MODE, LoopMode.OFF.playerRepeatMode))
    )
    val loopModeFlow: StateFlow<LoopMode> = _loopMode.asStateFlow()

    var uiMode: UiMode
        get() = _uiMode.value
        set(value) {
            prefs.edit().putString(KEY_UI_MODE, value.prefValue).apply()
            _uiMode.value = value
        }

    var backgroundMode: BackgroundMode
        get() = _backgroundMode.value
        set(value) {
            prefs.edit().putString(KEY_BG_MODE, value.prefValue).apply()
            _backgroundMode.value = value
        }

    var defaultQuality: QualityOption
        get() = _defaultQuality.value
        set(value) {
            prefs.edit().putString(KEY_DEFAULT_QUALITY, value.prefValue).apply()
            _defaultQuality.value = value
        }

    var seekStep: SeekStepOption
        get() = _seekStep.value
        set(value) {
            prefs.edit().putInt(KEY_SEEK_STEP_SECONDS, value.seconds).apply()
            _seekStep.value = value
        }

    var loopMode: LoopMode
        get() = _loopMode.value
        set(value) {
            prefs.edit().putInt(KEY_LOOP_MODE, value.playerRepeatMode).apply()
            _loopMode.value = value
        }

    var preferAudioOnlyView: Boolean
        get() = prefs.getBoolean(KEY_AUDIO_ONLY_VIEW, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUDIO_ONLY_VIEW, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "sonaflow_prefs"
        private const val KEY_UI_MODE = "ui_mode"
        private const val KEY_BG_MODE = "background_mode"
        private const val KEY_DEFAULT_QUALITY = "default_quality"
        private const val KEY_SEEK_STEP_SECONDS = "seek_step_seconds"
        private const val KEY_LOOP_MODE = "loop_mode"
        private const val KEY_AUDIO_ONLY_VIEW = "prefer_audio_only_view"
    }
}
