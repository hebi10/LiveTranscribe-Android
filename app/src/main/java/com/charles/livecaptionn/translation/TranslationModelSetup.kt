package com.charles.livecaptionn.translation

import com.charles.livecaptionn.models.OfflineModelPack
import com.charles.livecaptionn.models.OfflineModelState
import com.charles.livecaptionn.models.OfflineModelStore
import com.charles.livecaptionn.settings.CaptionTask
import com.charles.livecaptionn.settings.RecognitionLanguages
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ModelSetupStage { CHECKING, NOT_DOWNLOADED, DOWNLOADING, READY, ERROR }

data class TranslationModelState(
    val sourceCode: String = RecognitionLanguages.AUTO,
    val stage: ModelSetupStage = ModelSetupStage.CHECKING,
    val message: String? = null,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val currentFile: String? = null
)

/** Observes both offline preparation targets while keeping the default translation-facing API. */
class TranslationModelSetup(
    private val models: OfflineModelStore,
    observerScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    @Volatile private var selectedSource = RecognitionLanguages.AUTO
    private val mutable = CaptionTask.entries.associateWith { task ->
        MutableStateFlow(asTranslationState(models.stateFor(task.pack).value))
    }
    private val states = mutable.mapValues { (_, flow) -> flow.asStateFlow() }
    val state: StateFlow<TranslationModelState> = stateFor(CaptionTask.TRANSLATE)

    fun stateFor(task: CaptionTask): StateFlow<TranslationModelState> = states.getValue(task)

    init {
        // AppContainer owns this facade for the process lifetime. Observation performs no I/O.
        for (task in CaptionTask.entries) {
            observerScope.launch(start = CoroutineStart.UNDISPATCHED) {
                models.stateFor(task.pack).collect { mutable.getValue(task).value = asTranslationState(it) }
            }
        }
    }

    fun isReady(sourceCode: String, task: CaptionTask = CaptionTask.TRANSLATE): Boolean =
        RecognitionLanguages.isValidMode(sourceCode) && models.isReady(task.pack)

    suspend fun refresh(sourceCode: String, task: CaptionTask = CaptionTask.TRANSLATE) {
        if (!selectSource(sourceCode, task)) return
        try { models.refresh(task.pack) } finally { syncStates() }
    }

    suspend fun prepare(sourceCode: String, task: CaptionTask = CaptionTask.TRANSLATE) {
        if (!selectSource(sourceCode, task)) return
        try { models.prepare(task.pack) } finally { syncStates() }
    }

    fun cancel() = models.cancel()

    private fun selectSource(sourceCode: String, task: CaptionTask): Boolean {
        if (!RecognitionLanguages.isValidMode(sourceCode)) {
            mutable.getValue(task).value = TranslationModelState(sourceCode, ModelSetupStage.ERROR, "지원하지 않는 원문 언어입니다.")
            return false
        }
        selectedSource = RecognitionLanguages.normalizeMode(sourceCode)
        syncStates()
        return true
    }

    private fun syncStates() {
        for (task in CaptionTask.entries) {
            mutable.getValue(task).value = asTranslationState(models.stateFor(task.pack).value)
        }
    }

    private val CaptionTask.pack: OfflineModelPack
        get() = if (this == CaptionTask.TRANSCRIBE) OfflineModelPack.SPEECH else OfflineModelPack.FULL

    private fun asTranslationState(model: OfflineModelState) = TranslationModelState(
        sourceCode = selectedSource,
        stage = ModelSetupStage.valueOf(model.stage.name),
        message = model.message,
        downloadedBytes = model.downloadedBytes,
        totalBytes = model.totalBytes,
        currentFile = model.currentFile
    )

}
