package com.charles.livecaptionn.ui

import android.Manifest
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.charles.livecaptionn.data.CaptionProfile
import com.charles.livecaptionn.di.AppContainer
import com.charles.livecaptionn.service.manuallySelectedCaptionLanguage
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.AppThemeMode
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.TranslationDuration
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.BubbleSide
import com.charles.livecaptionn.settings.BubbleCaptionOptions
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.comic.ComicSession
import com.charles.livecaptionn.comic.ComicImages
import com.charles.livecaptionn.speech.RecognitionStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class MainViewModel(
    private val container: AppContainer,
    application: Application
) : AndroidViewModel(application) {
    private val mutable = MutableStateFlow(MainUiState())
    private val captionSelection = CaptionSelection(container.settingsRepository)
    internal val comicImages = ComicImages(application, container, viewModelScope)

    internal suspend fun settingsForCaptionStart() = captionSelection.snapshot()

    val state: StateFlow<MainUiState> = mutable.asStateFlow()

    init {
        viewModelScope.launch {
            container.settingsRepository.settingsFlow.collect { settings ->
                mutable.value = mutable.value.copy(settings = settings)
                refreshPermissionState()
            }
        }
        viewModelScope.launch {
            container.runtimeStore.state.collect { runtime ->
                mutable.value = mutable.value.copy(runtime = runtime)
            }
        }
        refreshPermissionState()
        refreshCloudState()
    }

    fun refreshPermissionState() {
        val context: Context = getApplication()
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        mutable.value = mutable.value.copy(
            micPermissionGranted = mic,
            overlayPermissionGranted = Settings.canDrawOverlays(context)
        )
    }

    fun selectSourceLanguage(code: String) {
        if (!RecognitionLanguages.isValidMode(code)) return
        if (container.runtimeStore.state.value.running || container.runtimeStore.state.value.stopping) return
        viewModelScope.launch {
            captionSelection.update {
                if (container.runtimeStore.state.value.running || container.runtimeStore.state.value.stopping) it
                else it.copy(sourceLanguageCode = code)
            }
            container.runtimeStore.update {
                manuallySelectedCaptionLanguage(it, code)
            }
        }
    }

    suspend fun applyCaptionProfile(profile: CaptionProfile): Boolean {
        val language = profile.sourceLanguage
        if (!RecognitionLanguages.isValidMode(language) ||
            profile.targetLanguage != "ko" || !profile.textSizeSp.isFinite()) return false
        if (container.runtimeStore.state.value.running || container.runtimeStore.state.value.stopping) return false
        var applied = false
        container.settingsRepository.update { settings ->
            val runtime = container.runtimeStore.state.value
            if (runtime.running || runtime.stopping) settings
            else {
                applied = true
                settings.copy(
                    sourceLanguageCode = language,
                    textSizeSp = profile.textSizeSp.coerceIn(14f, 40f),
                    showOriginal = profile.showOriginal
                )
            }
        }
        if (applied) {
            container.runtimeStore.update { manuallySelectedCaptionLanguage(it, language) }
        }
        return applied
    }

    fun selectDuration(duration: TranslationDuration) {
        viewModelScope.launch {
            captionSelection.update {
                val runtime = container.runtimeStore.state.value
                if (runtime.running || runtime.stopping || ComicSession.active || comicImages.running) it
                else it.copy(duration = duration)
            }
        }
    }

    fun selectAudioSource(source: AudioSource) {
        if (container.runtimeStore.state.value.running) return
        viewModelScope.launch {
            captionSelection.update {
                if (container.runtimeStore.state.value.running) it else it.copy(audioSource = source)
            }
        }
    }

    fun selectCaptionTask(task: CaptionTask) {
        viewModelScope.launch {
            captionSelection.update {
                val runtime = container.runtimeStore.state.value
                if (runtime.running || runtime.stopping) it else it.copy(task = task)
            }
        }
    }

    fun dismissSessionError() {
        val displayed = mutable.value.runtime
        container.runtimeStore.update { runtime ->
            if (runtime.running || runtime.stopping || runtime.sessionId != displayed.sessionId ||
                runtime.lastError != displayed.lastError) runtime
            else runtime.copy(lastError = null, status = RecognitionStatus.IDLE)
        }
    }

    fun refreshCloudState() {
        mutable.value = mutable.value.copy(cloudRelayAvailable = container.cloudCaptionClient.isAvailable)
    }

    fun updateBubbleHoldMs(durationMs: Int) {
        val duration = BubbleCaptionOptions.duration(durationMs)
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(bubbleHoldMs = duration) }
        }
    }

    fun updateBubbleTextSizeSp(size: Float) {
        val normalized = BubbleCaptionOptions.textSize(size)
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(bubbleTextSizeSp = normalized) }
        }
    }

    fun resetBubblePosition() {
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(bubbleSide = BubbleSide.RIGHT, bubbleY = 260) }
        }
    }

    fun resetOverlayPosition() {
        viewModelScope.launch {
            val defaults = com.charles.livecaptionn.settings.CaptionSettings()
            container.settingsRepository.update {
                it.copy(overlayX = defaults.overlayX, overlayY = defaults.overlayY,
                    overlayWidthDp = defaults.overlayWidthDp,
                    overlayHeightDp = defaults.overlayHeightDp, overlayMinimized = false)
            }
        }
    }

    fun updateAppThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            container.settingsRepository.update { it.copy(appThemeMode = mode) }
        }
    }

    fun updateTextSize(size: Float) {
        viewModelScope.launch { container.settingsRepository.update { it.copy(textSizeSp = size) } }
    }

    fun updateOpacity(opacity: Float) {
        viewModelScope.launch { container.settingsRepository.update { it.copy(overlayOpacity = opacity) } }
    }

    fun updateShowOriginal(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.update { it.copy(showOriginal = enabled) } }
    }

    fun updateCaptionPlacement(placement: CaptionPlacement) {
        if (!mutable.value.placementSelectionEnabled) return
        viewModelScope.launch {
            captionSelection.update {
                val runtime = container.runtimeStore.state.value
                if (runtime.running || runtime.stopping) it else it.copy(captionPlacement = placement)
            }
        }
    }

    fun updateReadingFocusMode(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.update { it.copy(readingFocusMode = enabled) } }
    }

    fun updateCaptionDisplayMode(mode: CaptionDisplayMode) {
        viewModelScope.launch { container.settingsRepository.update { it.copy(captionDisplayMode = mode) } }
    }

    fun openOverlayPermissionSettings(context: Context): Boolean = try {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))
        )
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
