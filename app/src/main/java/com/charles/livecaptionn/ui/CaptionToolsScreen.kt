package com.charles.livecaptionn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.charles.livecaptionn.data.CaptionProfile
import com.charles.livecaptionn.data.CaptionProfileRepository
import com.charles.livecaptionn.data.GlossaryEntry
import com.charles.livecaptionn.data.GlossaryRepository
import com.charles.livecaptionn.data.applyGlossary
import com.charles.livecaptionn.data.newTranscriptId
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.RecognitionLanguages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CaptionToolsScreen(
    glossaryRepository: GlossaryRepository,
    profileRepository: CaptionProfileRepository,
    currentSettings: CaptionSettings,
    canChangeSettings: Boolean,
    onApplyProfile: suspend (CaptionProfile) -> Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var entries by remember(glossaryRepository) { mutableStateOf<List<GlossaryEntry>>(emptyList()) }
    var profiles by remember(profileRepository) { mutableStateOf<List<CaptionProfile>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var readFailed by remember { mutableStateOf(false) }
    var retryRead by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var noticeIsError by remember { mutableStateOf(false) }
    var glossaryEditorOpen by remember { mutableStateOf(false) }
    var editingGlossary by remember { mutableStateOf<GlossaryEntry?>(null) }
    var glossaryToDelete by remember { mutableStateOf<GlossaryEntry?>(null) }
    var profileEditorOpen by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<CaptionProfile?>(null) }
    var profileToPreview by remember { mutableStateOf<CaptionProfile?>(null) }
    var profileToDelete by remember { mutableStateOf<CaptionProfile?>(null) }

    LaunchedEffect(glossaryRepository, profileRepository, retryRead) {
        loading = true
        readFailed = false
        try {
            entries = glossaryRepository.list()
            profiles = profileRepository.list()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            readFailed = true
            notice = "저장된 항목을 불러오지 못했습니다. 원본을 보존하고 다시 읽어 주세요."
            noticeIsError = true
        } finally {
            loading = false
        }
    }

    fun execute(success: String, operation: suspend () -> Boolean) {
        if (loading || busy || readFailed || !canChangeSettings) return
        busy = true
        notice = null
        scope.launch {
            try {
                val completed = operation()
                notice = if (completed) success else "요청을 적용하지 못했습니다. 현재 번역 상태를 확인해 주세요."
                noticeIsError = !completed
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = "작업을 완료하지 못했습니다. 내용을 확인하고 다시 시도해 주세요."
                noticeIsError = true
            } finally {
                busy = false
            }
        }
    }

    val editEnabled = !loading && !busy && !readFailed && canChangeSettings

    Scaffold(
        modifier = modifier,
        topBar = {
            val titleStyle = MaterialTheme.typography.titleLarge
            TopAppBar(
                title = {
                    Text("용어집·자막 프리셋", style = titleStyle,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                expandedHeight = with(LocalDensity.current) {
                    maxOf(TopAppBarDefaults.TopAppBarExpandedHeight, titleStyle.lineHeight.toDp() * 2 + 8.dp)
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "뒤로")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text("기기에만 저장되는 사용자 설정입니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!canChangeSettings) {
                item {
                    Text("번역 중에는 용어집 편집과 프리셋 적용·변경을 할 수 없습니다. 번역을 종료한 뒤 진행해 주세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (loading) item {
                AppStatusMessage(message = "사용자 용어집과 자막 프리셋을 불러오는 중입니다.")
            }
            notice?.let { message ->
                item {
                    if (readFailed) {
                        AppStatusMessage(
                            message = message,
                            isError = true,
                            actionLabel = "다시 읽기",
                            onAction = { notice = null; retryRead += 1 }
                        )
                    } else {
                        AppStatusMessage(message = message, isError = noticeIsError)
                    }
                }
            }
            item {
                Text("사용자 용어집", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold)
                if (!loading && !readFailed) Text("등록된 용어 ${entries.size}개",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("번역된 자막의 일치하는 표현을 지정한 용어로 바꿉니다. 원문은 그대로 유지됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                OutlinedButton(
                    onClick = { editingGlossary = null; glossaryEditorOpen = true },
                    enabled = editEnabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RectangleShape
                ) { Text("용어 추가") }
            }
            if (!loading && !readFailed && entries.isEmpty()) {
                item { Text("등록한 용어가 없습니다.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(entries, key = { "glossary:" + it.id }) { entry ->
                Surface(color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RectangleShape, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(entry.phrase, fontWeight = FontWeight.SemiBold)
                        Text("변경할 표현: " + entry.replacement)
                        Text(if (entry.caseSensitive) "대소문자 구별" else "대소문자 구별 안 함",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { editingGlossary = entry; glossaryEditorOpen = true },
                                enabled = editEnabled) { Text("수정") }
                            TextButton(onClick = { glossaryToDelete = entry },
                                enabled = editEnabled) { Text("삭제") }
                        }
                    }
                }
            }
            item { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }
            item {
                Text("자막 프리셋", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold)
                if (!loading && !readFailed) Text("저장된 프리셋 ${profiles.size}개",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("인식 언어, 글자 크기, 원문 표시가 어떻게 달라지는지 미리 보고 적용하세요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                Button(onClick = { editingProfile = null; profileEditorOpen = true },
                    enabled = editEnabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RectangleShape) {
                    Text("현재 설정으로 프리셋 추가")
                }
            }
            if (!loading && !readFailed && profiles.isEmpty()) {
                item { Text("저장된 자막 프리셋이 없습니다.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(profiles, key = { "profile:" + it.id }) { profile ->
                val supported = RecognitionLanguages.isValidMode(profile.sourceLanguage) &&
                    profile.targetLanguage == "ko" && profile.textSizeSp.isFinite()
                Surface(color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RectangleShape, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(profile.name, fontWeight = FontWeight.SemiBold)
                        if (supported) Text(
                            profileSummary(profile.sourceLanguage, profile.textSizeSp, profile.showOriginal),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (!supported) Text("이 프리셋은 현재 지원하는 언어 설정과 일치하지 않습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilledTonalButton(
                                onClick = { profileToPreview = profile },
                                enabled = editEnabled && supported,
                                shape = RectangleShape
                            ) { Text("미리 보기") }
                            TextButton(onClick = { editingProfile = profile; profileEditorOpen = true },
                                enabled = editEnabled) { Text("수정") }
                            TextButton(onClick = { profileToDelete = profile },
                                enabled = editEnabled) { Text("삭제") }
                        }
                    }
                }
            }
        }
    }

    profileToPreview?.let { profile ->
        ProfilePreviewDialog(
            profile = profile,
            current = currentSettings,
            canApply = editEnabled,
            onDismiss = { profileToPreview = null },
            onConfirm = {
                profileToPreview = null
                execute("프리셋을 적용했습니다.") { onApplyProfile(profile) }
            }
        )
    }
    if (glossaryEditorOpen) GlossaryEditorDialog(
        initial = editingGlossary,
        busy = busy,
        canSave = editEnabled,
        onDismiss = { glossaryEditorOpen = false },
        onSave = { entry ->
            execute("용어를 저장했습니다.") {
                glossaryRepository.save(entry)
                entries = glossaryRepository.list()
                glossaryEditorOpen = false
                true
            }
        }
    )
    if (profileEditorOpen) ProfileEditorDialog(
        initial = editingProfile,
        currentSettings = currentSettings,
        busy = busy,
        canSave = editEnabled,
        onDismiss = { profileEditorOpen = false },
        onSave = { profile ->
            execute("자막 프리셋을 저장했습니다.") {
                profileRepository.save(profile)
                profiles = profileRepository.list()
                profileEditorOpen = false
                true
            }
        }
    )
    glossaryToDelete?.let { target ->
        ConfirmToolDeletionDialog(
            name = target.phrase,
            onDismiss = { glossaryToDelete = null },
            busy = busy,
            canDelete = editEnabled,
            onDelete = {
                execute("용어를 삭제했습니다.") {
                    val deleted = glossaryRepository.delete(target.id)
                    entries = glossaryRepository.list()
                    glossaryToDelete = null
                    deleted
                }
            }
        )
    }
    profileToDelete?.let { target ->
        ConfirmToolDeletionDialog(
            name = target.name,
            onDismiss = { profileToDelete = null },
            busy = busy,
            canDelete = editEnabled,
            onDelete = {
                execute("프리셋을 삭제했습니다.") {
                    val deleted = profileRepository.delete(target.id)
                    profiles = profileRepository.list()
                    profileToDelete = null
                    deleted
                }
            }
        )
    }
}

@Composable
private fun GlossaryEditorDialog(
    initial: GlossaryEntry?,
    busy: Boolean,
    canSave: Boolean,
    onDismiss: () -> Unit,
    onSave: (GlossaryEntry) -> Unit
) {
    var phrase by remember(initial?.id) { mutableStateOf(initial?.phrase.orEmpty()) }
    var replacement by remember(initial?.id) { mutableStateOf(initial?.replacement.orEmpty()) }
    var caseSensitive by remember(initial?.id) { mutableStateOf(initial?.caseSensitive ?: false) }
    var example by remember(initial?.id) { mutableStateOf<String?>(null) }
    val id = remember(initial?.id) { initial?.id ?: newTranscriptId() }
    val draft = remember(id, phrase, replacement, caseSensitive) {
        if (phrase.trim().length in 1..120 && replacement.trim().length in 1..160) {
            GlossaryEntry(id, phrase.trim(), replacement.trim(), caseSensitive)
        } else null
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        shape = RectangleShape,
        title = { Text(if (initial == null) "용어 추가" else "용어 수정") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = phrase, onValueChange = { phrase = it },
                    label = { Text("찾을 표현") }, placeholder = { Text("예: ChatGPT") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = replacement, onValueChange = { replacement = it },
                    label = { Text("변경할 표현") }, placeholder = { Text("예: 챗지피티") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = caseSensitive, role = Role.Switch,
                        onValueChange = { caseSensitive = it }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("대소문자 구별", modifier = Modifier.weight(1f))
                    Switch(checked = caseSensitive, onCheckedChange = null)
                }
                Text("찾을 표현은 120자, 변경할 표현은 160자까지 입력하세요. 원문은 그대로 유지됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (draft != null) {
                    val sample = example ?: (draft.phrase + " 사용법을 알아봅니다.")
                    val result = remember(draft, sample) { applyGlossary(sample, listOf(draft)) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text("이 용어만 미리 보기", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = sample,
                        onValueChange = { if (it.length <= 300) example = it },
                        label = { Text("번역문 예시") },
                        supportingText = { Text("예시는 저장하지 않습니다. 최대 300자") },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 3
                    )
                    Text("변경 후", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        when {
                            sample.isBlank() -> "번역문 예시를 입력해 주세요."
                            !sample.contains(draft.phrase, ignoreCase = !draft.caseSensitive) ->
                                "일치하는 표현이 없습니다."
                            result == sample -> "바뀌는 내용이 없습니다."
                            else -> result
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = draft != null && !busy && canSave,
                onClick = { draft?.let(onSave) }
            ) { Text("저장") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("취소") } }
    )
}

@Composable
private fun ProfileEditorDialog(
    initial: CaptionProfile?,
    currentSettings: CaptionSettings,
    busy: Boolean,
    canSave: Boolean,
    onDismiss: () -> Unit,
    onSave: (CaptionProfile) -> Unit
) {
    var name by remember(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var language by remember(initial?.id) {
        mutableStateOf(RecognitionLanguages.normalizeMode(initial?.sourceLanguage ?: currentSettings.sourceLanguageCode))
    }
    var textSize by remember(initial?.id) {
        mutableStateOf((initial?.textSizeSp ?: currentSettings.textSizeSp).coerceIn(14f, 40f))
    }
    var showOriginal by remember(initial?.id) {
        mutableStateOf(initial?.showOriginal ?: currentSettings.showOriginal)
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        shape = RectangleShape,
        title = { Text(if (initial == null) "프리셋 추가" else "프리셋 수정") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("프리셋 이름") }, placeholder = { Text("예: 영화 자막") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Text("음성 인식 언어", style = MaterialTheme.typography.labelLarge)
                for ((code, label) in listOf(
                    RecognitionLanguages.AUTO to "자동 감지", "en" to "영어", "ja" to "일본어"
                )) {
                    val selected = language == code
                    if (selected) FilledTonalButton(
                        onClick = { language = code }, shape = RectangleShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(label) }
                    else OutlinedButton(
                        onClick = { language = code }, shape = RectangleShape,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(label) }
                }
                Text("글자 크기: " + textSize.toInt() + "sp")
                Slider(value = textSize, onValueChange = { textSize = it },
                    valueRange = 14f..40f)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = showOriginal, role = Role.Switch,
                        onValueChange = { showOriginal = it }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("원문 함께 표시", modifier = Modifier.weight(1f))
                    Switch(checked = showOriginal, onCheckedChange = null)
                }
                ProfileSample("저장할 설정", language, textSize, showOriginal)
                Text("프리셋을 저장해도 현재 자막 설정은 바뀌지 않습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(enabled = name.trim().isNotEmpty() && name.trim().length <= 60 && !busy && canSave,
                onClick = {
                    val profile = if (initial == null) CaptionProfile(
                        name = name.trim(), sourceLanguage = language, targetLanguage = "ko",
                        textSizeSp = textSize, showOriginal = showOriginal
                    ) else initial.copy(
                        name = name.trim(), sourceLanguage = language, targetLanguage = "ko",
                        textSizeSp = textSize, showOriginal = showOriginal
                    )
                    onSave(profile)
                }
            ) { Text("저장") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("취소") } }
    )
}

private fun profileSummary(source: String, size: Float, showOriginal: Boolean): String {
    val language = if (RecognitionLanguages.normalizeMode(source) == RecognitionLanguages.AUTO) {
        "자동 감지"
    } else RecognitionLanguages.koreanLabel(source)
    val sizeSp = size.coerceIn(14f, 40f).toInt()
    val original = if (showOriginal) "원문 표시" else "원문 숨김"
    return "$language → 한국어 · ${sizeSp}sp · $original"
}

@Composable
private fun ProfileSample(title: String, source: String, size: Float, showOriginal: Boolean) {
    val sizeSp = size.coerceIn(14f, 40f)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        Text(
            profileSummary(source, sizeSp, showOriginal),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            "이 기기에서 자막을 읽고 있어요.",
            fontSize = sizeSp.sp, lineHeight = (sizeSp * 1.4f).sp, fontWeight = FontWeight.Medium
        )
        if (showOriginal) {
            val sourceSp = (sizeSp * 0.8f).coerceAtLeast(12f)
            Text(
                if (RecognitionLanguages.normalizeMode(source) == "ja") "この端末で字幕を読んでいます。"
                else "I'm reading captions on this device.",
                fontSize = sourceSp.sp, lineHeight = (sourceSp * 1.4f).sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ProfilePreviewDialog(
    profile: CaptionProfile,
    current: CaptionSettings,
    canApply: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RectangleShape,
        title = { Text("프리셋 미리 보기") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("‘" + profile.name + "’ · 오프라인 한국어 번역 예시",
                    style = MaterialTheme.typography.bodyMedium)
                ProfileSample("현재 설정", current.sourceLanguageCode, current.textSizeSp, current.showOriginal)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ProfileSample("적용 후", profile.sourceLanguage, profile.textSizeSp, profile.showOriginal)
                Text("처리 엔진과 기록 저장 여부는 바뀌지 않습니다. 버블 자막은 별도 설정을 사용합니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!canApply) Text("번역을 종료한 뒤 적용해 주세요.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = canApply, onClick = onConfirm) { Text("적용") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } }
    )
}

@Composable
private fun ConfirmToolDeletionDialog(
    name: String,
    busy: Boolean,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onDelete: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        shape = RectangleShape,
        title = { Text("항목 삭제") },
        text = { Text("‘" + name + "’ 항목을 삭제하시겠습니까? 삭제한 항목은 복구할 수 없습니다.") },
        confirmButton = {
            TextButton(onClick = onDelete, enabled = !busy && canDelete) {
                Text("삭제", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("취소") } }
    )
}
