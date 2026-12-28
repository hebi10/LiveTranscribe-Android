package com.charles.livecaptionn.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.AppThemeMode
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.BubbleSide
import com.charles.livecaptionn.settings.BubbleCaptionOptions
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.TranslationDuration
import com.charles.livecaptionn.settings.CorrectionHighlightPalette
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.captionDataStore by preferencesDataStore(name = "caption_settings")

class SettingsDataStore(private val context: Context) : SettingsRepository {
    override val settingsFlow: Flow<CaptionSettings> =
        context.captionDataStore.data.map(::readSettings)

    override suspend fun update(transform: (CaptionSettings) -> CaptionSettings) {
        context.captionDataStore.edit { p -> updatePreferences(p, transform) }
    }

    internal companion object {
        internal fun readSettings(p: Preferences): CaptionSettings {
            val defaults = CaptionSettings()
            return CaptionSettings(
                sourceLanguageCode = RecognitionLanguages.normalizeMode(p[SOURCE]),
                targetLanguageCode = p[TARGET] ?: defaults.targetLanguageCode,
                textSizeSp = (p[TEXT_SIZE] ?: defaults.textSizeSp).coerceIn(14f, 40f),
                overlayOpacity = (p[OPACITY] ?: defaults.overlayOpacity).coerceIn(0.2f, 1f),
                showOriginal = p[SHOW_ORIGINAL] ?: defaults.showOriginal,
                captionDisplayMode = CaptionDisplayMode.fromName(p[DISPLAY_MODE] ?: defaults.captionDisplayMode.name),
                readingFocusMode = p[READING_FOCUS_MODE] ?: defaults.readingFocusMode,
                stableCaptions = p[STABLE_CAPTIONS] ?: defaults.stableCaptions,
                overlayControlsExpanded = p[CONTROLS_EXPANDED] ?: defaults.overlayControlsExpanded,
                overlayX = p[OVERLAY_X] ?: defaults.overlayX,
                overlayY = p[OVERLAY_Y] ?: defaults.overlayY,
                overlayMinimized = p[OVERLAY_MIN] ?: defaults.overlayMinimized,
                bubbleSide = BubbleSide.fromName(p[BUBBLE_SIDE]),
                bubbleY = (p[BUBBLE_Y] ?: defaults.bubbleY).coerceAtLeast(0),
                bubbleHoldMs = BubbleCaptionOptions.duration(p[BUBBLE_HOLD_MS]),
                bubbleTextSizeSp = BubbleCaptionOptions.textSize(p[BUBBLE_TEXT_SIZE_SP]),
                bubbleShowOriginal = p[BUBBLE_SHOW_ORIGINAL] ?: defaults.bubbleShowOriginal,
                audioSource = AudioSource.fromName(p[AUDIO_SOURCE] ?: defaults.audioSource.name),
                overlayWidthDp = p[OVERLAY_W] ?: defaults.overlayWidthDp,
                overlayHeightDp = p[OVERLAY_H] ?: defaults.overlayHeightDp,
                overlayThemeId = p[OVERLAY_THEME] ?: defaults.overlayThemeId,
                overlayFontId = p[OVERLAY_FONT] ?: defaults.overlayFontId,
                saveHistory = p[SAVE_HISTORY] ?: defaults.saveHistory,
                captionPlacement = CaptionPlacement.fromName(p[PLACEMENT]),
                appThemeMode = AppThemeMode.fromName(p[APP_THEME_MODE]),
                aiCorrectionEnabled = p[AI_CORRECTION_ENABLED] ?: defaults.aiCorrectionEnabled,
                correctionHighlightEnabled = p[CORRECTION_HIGHLIGHT_ENABLED] ?: defaults.correctionHighlightEnabled,
                correctionHighlightColor = CorrectionHighlightPalette.normalizeColor(p[CORRECTION_COLOR]),
                correctionHighlightDurationMs = CorrectionHighlightPalette.normalizeDuration(p[CORRECTION_DURATION] ?: defaults.correctionHighlightDurationMs),
                processingEngine = p[PROCESSING_ENGINE]?.let { saved ->
                    CaptionProcessingEngine.entries.firstOrNull { it.name == saved } ?: CaptionProcessingEngine.OFFLINE
                } ?: defaults.processingEngine,
                task = CaptionTask.entries.firstOrNull { it.name == p[CAPTION_TASK] } ?: defaults.task,
                duration = TranslationDuration.fromMinutes(p[TRANSLATION_MINUTES])
            )
        }

        internal fun updatePreferences(p: MutablePreferences, transform: (CaptionSettings) -> CaptionSettings) {
            val current = readSettings(p)
            val next = transform(current)
            p[SOURCE] = RecognitionLanguages.normalizeMode(next.sourceLanguageCode)
            p[TARGET] = next.targetLanguageCode
            p[TEXT_SIZE] = next.textSizeSp.coerceIn(14f, 40f)
            p[OPACITY] = next.overlayOpacity.coerceIn(0.2f, 1f)
            p[SHOW_ORIGINAL] = next.showOriginal
            p[DISPLAY_MODE] = next.captionDisplayMode.name
            p[READING_FOCUS_MODE] = next.readingFocusMode
            p[STABLE_CAPTIONS] = next.stableCaptions
            p[CONTROLS_EXPANDED] = next.overlayControlsExpanded
            p[OVERLAY_X] = next.overlayX
            p[OVERLAY_Y] = next.overlayY
            p[OVERLAY_MIN] = next.overlayMinimized
            p[BUBBLE_SIDE] = next.bubbleSide.name
            p[BUBBLE_Y] = next.bubbleY.coerceAtLeast(0)
            p[BUBBLE_HOLD_MS] = BubbleCaptionOptions.duration(next.bubbleHoldMs)
            p[BUBBLE_TEXT_SIZE_SP] = BubbleCaptionOptions.textSize(next.bubbleTextSizeSp)
            p[BUBBLE_SHOW_ORIGINAL] = next.bubbleShowOriginal
            p[AUDIO_SOURCE] = next.audioSource.name
            p[OVERLAY_W] = next.overlayWidthDp.coerceAtLeast(CaptionSettings.MIN_OVERLAY_WIDTH_DP)
            p[OVERLAY_H] = next.overlayHeightDp.coerceAtLeast(CaptionSettings.MIN_OVERLAY_HEIGHT_DP)
            p[OVERLAY_THEME] = next.overlayThemeId
            p[OVERLAY_FONT] = next.overlayFontId
            p[SAVE_HISTORY] = next.saveHistory
            p[PLACEMENT] = next.captionPlacement.name
            p[APP_THEME_MODE] = next.appThemeMode.name
            p[AI_CORRECTION_ENABLED] = next.aiCorrectionEnabled
            p[CORRECTION_HIGHLIGHT_ENABLED] = next.correctionHighlightEnabled
            p[CORRECTION_COLOR] = CorrectionHighlightPalette.normalizeColor(next.correctionHighlightColor)
            p[CORRECTION_DURATION] = CorrectionHighlightPalette.normalizeDuration(next.correctionHighlightDurationMs)
            p[PROCESSING_ENGINE] = next.processingEngine.name
            p[CAPTION_TASK] = next.task.name
            p[TRANSLATION_MINUTES] = next.duration.minutes
        }

        private val SOURCE = stringPreferencesKey("source")
        private val TARGET = stringPreferencesKey("target")
        private val TEXT_SIZE = floatPreferencesKey("text_size")
        private val OPACITY = floatPreferencesKey("opacity")
        private val SHOW_ORIGINAL = booleanPreferencesKey("show_original")
        private val DISPLAY_MODE = stringPreferencesKey("caption_display_mode")
        private val READING_FOCUS_MODE = booleanPreferencesKey("reading_focus_mode")
        private val STABLE_CAPTIONS = booleanPreferencesKey("stable_captions")
        private val CONTROLS_EXPANDED = booleanPreferencesKey("overlay_controls_expanded")
        private val OVERLAY_X = intPreferencesKey("overlay_x")
        private val OVERLAY_Y = intPreferencesKey("overlay_y")
        private val OVERLAY_MIN = booleanPreferencesKey("overlay_min")
        private val BUBBLE_SIDE = stringPreferencesKey("bubble_side")
        private val BUBBLE_Y = intPreferencesKey("bubble_y")
        private val BUBBLE_HOLD_MS = intPreferencesKey("bubble_hold_ms")
        private val BUBBLE_TEXT_SIZE_SP = floatPreferencesKey("bubble_text_size_sp")
        private val BUBBLE_SHOW_ORIGINAL = booleanPreferencesKey("bubble_show_original")
        private val AUDIO_SOURCE = stringPreferencesKey("audio_source")
        private val OVERLAY_W = intPreferencesKey("overlay_w")
        private val OVERLAY_H = intPreferencesKey("overlay_h")
        private val OVERLAY_THEME = stringPreferencesKey("overlay_theme")
        private val OVERLAY_FONT = stringPreferencesKey("overlay_font")
        private val PLACEMENT = stringPreferencesKey("caption_placement")
        private val SAVE_HISTORY = booleanPreferencesKey("save_history")
        private val APP_THEME_MODE = stringPreferencesKey("app_theme_mode")
        private val AI_CORRECTION_ENABLED = booleanPreferencesKey("ai_correction_enabled")
        private val CORRECTION_HIGHLIGHT_ENABLED = booleanPreferencesKey("correction_highlight_enabled")
        private val CORRECTION_COLOR = stringPreferencesKey("correction_highlight_color")
        private val CORRECTION_DURATION = intPreferencesKey("correction_highlight_duration_ms")
        private val PROCESSING_ENGINE = stringPreferencesKey("caption_processing_engine")
        private val CAPTION_TASK = stringPreferencesKey("caption_task")
        private val TRANSLATION_MINUTES = intPreferencesKey("translation_duration_minutes")
    }
}
