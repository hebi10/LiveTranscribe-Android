package com.charles.livecaptionn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

@OptIn(ExperimentalMaterial3Api::class)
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
    var showProfiles by rememberSaveable { mutableStateOf(false) }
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
                modifier = Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 720.dp),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    Text("용어집·자막 프리셋", style = titleStyle, fontWeight = FontWeight.Bold,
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
            modifier = Modifier.fillMaxSize().padding(padding).wrapContentWidth().widthIn(max = 720.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "tool-tabs") {
                ToolTabs(showProfiles) { selected ->
                    if (selected != showProfiles && !noticeIsError) notice = null
                    showProfiles = selected
                }
            }
            if (!canChangeSettings) {
                item {
                    AppStatusMessage(message = "번역을 종료한 뒤 용어집과 프리셋을 변경할 수 있습니다.")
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
            item(key = "tool-overview") {
                ToolOverview(
                    showProfiles = showProfiles,
                    count = when {
                        loading || readFailed -> null
                        showProfiles -> profiles.size
                        else -> entries.size
                    },
                    enabled = editEnabled,
                    onAdd = {
                        if (showProfiles) {
                            editingProfile = null
                            profileEditorOpen = true
                        } else {
                            editingGlossary = null
                            glossaryEditorOpen = true
                        }
                    }
                )
            }
            if (showProfiles) {
                items(profiles, key = { "profile:" + it.id }) { profile ->
                    val supported = RecognitionLanguages.isValidMode(profile.sourceLanguage) &&
                        profile.targetLanguage == "ko" && profile.textSizeSp.isFinite()
                    ToolItem(
                        enabled = editEnabled,
                        onEdit = { editingProfile = profile; profileEditorOpen = true },
                        onDelete = { profileToDelete = profile },
                        previewEnabled = supported,
                        onPreview = { profileToPreview = profile }
                    ) {
                        Text(profile.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        if (supported) {
                            Text(
                                profileSummary(profile.sourceLanguage, profile.textSizeSp, profile.showOriginal),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                "이 프리셋은 현재 지원하는 언어 설정과 일치하지 않습니다.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            } else {
                items(entries, key = { "glossary:" + it.id }) { entry ->
                    ToolItem(
                        enabled = editEnabled,
                        onEdit = { editingGlossary = entry; glossaryEditorOpen = true },
                        onDelete = { glossaryToDelete = entry }
                    ) {
                        Text("찾을 표현", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(entry.phrase, style = MaterialTheme.typography.bodyLarge)
                        Text("변경할 표현", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary)
                        Text(entry.replacement, style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold)
                        Text(if (entry.caseSensitive) "대소문자 구별" else "대소문자 구별 안 함",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun ToolTabs(showProfiles: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().selectableGroup()
            .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.extraLarge)
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (isProfile in listOf(false, true)) {
            val selected = isProfile == showProfiles
            Row(
                modifier = Modifier.weight(1f)
                    .clip(MaterialTheme.shapes.large)
                    .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .selectable(selected = selected, role = Role.Tab, onClick = { onChange(isProfile) })
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (selected) Icon(
                    Icons.Outlined.Check, contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp)
                )
                Text(
                    if (isProfile) "프리셋" else "용어집",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ToolOverview(showProfiles: Boolean, count: Int?, enabled: Boolean, onAdd: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(
                    if (showProfiles) Icons.Outlined.Tune else Icons.AutoMirrored.Outlined.MenuBook,
                    contentDescription = null, tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    if (showProfiles) "자막 프리셋" else "사용자 용어집",
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
            }
            Text(
                if (showProfiles) "인식 언어와 글자 크기, 원문 표시 설정을 저장하고 적용 전에 미리 보세요."
                else "오프라인 한국어 번역 자막에만 적용됩니다. 원문, 온라인 자막, 만화 번역은 그대로 유지됩니다.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    Icons.Outlined.Lock, contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp)
                )
                Text("이 기기에만 저장", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(
                onClick = onAdd, enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                shape = CircleShape
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (showProfiles) "현재 설정으로 프리셋 추가" else "용어 추가",
                    textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
            }
        }
    }
    if (count != null) {
        Text(
            when {
                count == 0 && showProfiles -> "저장된 자막 프리셋이 없습니다."
                count == 0 -> "등록한 용어가 없습니다."
                showProfiles -> "저장된 프리셋 ${count}개"
                else -> "등록된 용어 ${count}개"
            },
            modifier = Modifier.fillMaxWidth().padding(top = if (count == 0) 28.dp else 16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = if (count == 0) TextAlign.Center else TextAlign.Start
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolItem(
    enabled: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    previewEnabled: Boolean = false,
    onPreview: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.large
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            content()
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (onPreview != null) {
                    FilledTonalButton(
                        onClick = onPreview, enabled = enabled && previewEnabled,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text("미리 보기") }
                }
                TextButton(onClick = onEdit, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("수정")
                }
                TextButton(
                    onClick = onDelete, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("삭제") }
            }
        }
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
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (initial == null) "용어 추가" else "용어 수정") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
                    value = phrase, onValueChange = { phrase = it },
                    label = { Text("찾을 표현") }, placeholder = { Text("예: ChatGPT") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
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
                        shape = MaterialTheme.shapes.medium,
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
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text(if (initial == null) "프리셋 추가" else "프리셋 수정") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
                    value = name, onValueChange = { name = it },
                    label = { Text("프리셋 이름") }, placeholder = { Text("예: 영화 자막") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Text("음성 인식 언어", style = MaterialTheme.typography.labelLarge)
                Column(Modifier.fillMaxWidth().selectableGroup()) {
                    for ((code, label) in listOf(
                        RecognitionLanguages.AUTO to "자동 감지", "en" to "영어", "ja" to "일본어"
                    )) {
                        val selected = language == code
                        Row(
                            modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                                .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .selectable(selected = selected, role = Role.RadioButton, onClick = { language = code })
                                .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(label, color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurface)
                        }
                    }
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
        shape = MaterialTheme.shapes.extraLarge,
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
        shape = MaterialTheme.shapes.extraLarge,
        title = { Text("항목 삭제") },
        text = {
            Text(
                "‘$name’ 항목을 삭제하시겠습니까? 삭제한 항목은 복구할 수 없습니다.",
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        },
        confirmButton = {
            TextButton(onClick = onDelete, enabled = !busy && canDelete) {
                Text("삭제", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("취소") } }
    )
}
