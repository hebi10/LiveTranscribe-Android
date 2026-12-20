package com.charles.livecaptionn.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.charles.livecaptionn.data.HistoryPolicy
import com.charles.livecaptionn.data.TranscriptEntry
import com.charles.livecaptionn.data.TranscriptHistoryStore
import com.charles.livecaptionn.settings.RecognitionLanguages
import com.charles.livecaptionn.ui.l10n.LocalUiStrings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    historyStore: TranscriptHistoryStore,
    historySavingEnabled: Flow<Boolean>,
    onHistorySavingChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val t = LocalUiStrings.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val snackbars = remember { SnackbarHostState() }
    fun copyText(text: String) {
        val message = try {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            checkNotNull(clipboard).setPrimaryClip(historyClipData(text))
            // On Android 13+ the system already confirms the copy.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            "클립보드에 복사했습니다."
        } catch (_: RuntimeException) {
            "복사하지 못했습니다. 다시 시도해 주세요."
        }
        scope.launch {
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(message)
        }
    }

    val controller = remember(historyStore) {
        HistoryController(
            load = historyStore::getAll,
            delete = { historyStore.deleteById(it) },
            clear = historyStore::clear
        )
    }
    val history by controller.state.collectAsStateWithLifecycle()
    val saveHistory: Boolean? by historySavingEnabled.collectAsStateWithLifecycle(initialValue = null)
    val historyLimit = remember { HistoryPolicy().maxEntries }
    val entries = history.entries
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<TranscriptEntry?>(null) }

    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(historyStore) {
        historyStore.revisions.collect { controller.refresh() }
    }

    val filteredEntries = remember(entries, searchQuery) {
        filterHistoryEntries(entries, searchQuery)
    }

    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text(t["Delete entry"]) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("선택한 번역 기록을 삭제합니다. 삭제 후에는 복구할 수 없습니다.")
                    Text(
                        deleteTarget?.translatedText?.take(80).orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = deleteTarget ?: return@TextButton
                    scope.launch { controller.delete(target.id) }
                    deleteTarget = null
                }, enabled = !history.busy && history.error == null,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(t["Delete"])
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(t["Cancel"])
                }
            }
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text("전체 기록 삭제") },
            text = {
                Text(
                    "저장된 번역 기록 ${entries.size}개를 모두 삭제합니다. 삭제 후에는 복구할 수 없습니다. 기록 저장 설정은 변경되지 않습니다.",
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    scope.launch { controller.clear() }
                }, enabled = !history.busy && history.error == null,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("전체 삭제") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("취소") }
            }
        )
    }

    Scaffold(
        modifier = modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            TopAppBar(
                modifier = Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 720.dp),
                title = { Text(t["Transcript History"], fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = t["Back"])
                    }
                },
                actions = {
                    if (entries.isNotEmpty()) {
                        val clearEnabled = !history.busy && history.error == null
                        if (LocalDensity.current.fontScale > 1.25f) {
                            IconButton(onClick = { confirmClear = true }, enabled = clearEnabled) {
                                Icon(Icons.Outlined.DeleteSweep, contentDescription = "전체 삭제")
                            }
                        } else {
                            TextButton(
                                onClick = { confirmClear = true },
                                enabled = clearEnabled,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("전체 삭제")
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .wrapContentWidth()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "history-saving") {
                HistorySavingCard(saveHistory, historyLimit, onHistorySavingChange)
            }
            history.error?.let { message ->
                item(key = "history-error") {
                    AppStatusMessage(
                        message = if (entries.isNotEmpty())
                            "$message 마지막으로 확인한 기록 목록은 유지했습니다."
                        else message,
                        isError = true,
                        actionLabel = "다시 시도",
                        onAction = { scope.launch { controller.retry() } },
                        actionEnabled = !history.busy
                    )
                }
            }
            if (entries.isNotEmpty() || searchQuery.isNotBlank()) {
                item(key = "history-search") {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("원문·번역문 검색") },
                        placeholder = { Text("검색어 입력") },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Outlined.Close, contentDescription = t["Clear search"], modifier = Modifier.size(20.dp))
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                        shape = MaterialTheme.shapes.large
                    )
                }
            }
            if (entries.isNotEmpty()) {
                item(key = "history-result-count") {
                    Text(
                        historyResultLabel(entries.size, filteredEntries.size, searchQuery),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics {
                            heading()
                            liveRegion = LiveRegionMode.Polite
                        }
                    )
                }
            }
            if (entries.isEmpty() && (history.error != null || history.busy)) {
                if (history.busy) {
                    item(key = "history-loading") {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            Text("기록을 불러오는 중…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            } else if (filteredEntries.isEmpty()) {
                item(key = "history-empty") {
                    val noMatches = entries.isNotEmpty() && searchQuery.isNotBlank()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = if (noMatches) 4.dp else 36.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        if (!noMatches) Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                            Icon(
                                Icons.Outlined.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(16.dp).size(32.dp)
                            )
                        }
                        Text(
                            if (noMatches) "검색 결과가 없습니다."
                            else historyResultLabel(entries.size, filteredEntries.size, searchQuery),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (noMatches) {
                            TextButton(onClick = { searchQuery = "" }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("검색 초기화")
                            }
                        }
                    }
                }
            } else {
                items(filteredEntries, key = { "entry:${it.id}" }) { entry ->
                    TranscriptCard(
                        entry = entry,
                        onCopy = ::copyText,
                        onDelete = { deleteTarget = entry },
                        actionsEnabled = !history.busy && history.error == null
                    )
                }
            }
        }
    }
}

@Composable
private fun HistorySavingCard(
    saving: Boolean?,
    limit: Int,
    onChange: (Boolean) -> Unit
) {
    val state = when (saving) {
        true -> "켜짐"
        false -> "꺼짐"
        null -> "설정 확인 중"
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .toggleable(value = saving == true, enabled = saving != null, role = Role.Switch, onValueChange = onChange)
                .semantics { stateDescription = state }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (LocalDensity.current.fontScale <= 1.25f) Icon(
                    Icons.Outlined.Lock, contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp)
                )
                Text(
                    "이 기기에만 저장",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Switch(checked = saving == true, onCheckedChange = null, enabled = saving != null)
            }
            Text(
                when (saving) {
                    true -> "오프라인 번역 기록 · 켜짐"
                    false -> "오프라인 번역 기록 · 기본 꺼짐"
                    null -> "오프라인 번역 기록 설정 확인 중"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "최대 ${limit}개, 꺼도 기존 기록 유지",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TranscriptCard(
    entry: TranscriptEntry,
    onCopy: (String) -> Unit,
    onDelete: () -> Unit,
    actionsEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val t = LocalUiStrings.current
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    var originalOverflow by remember(entry.originalText) { mutableStateOf(false) }
    var translatedOverflow by remember(entry.translatedText) { mutableStateOf(false) }
    val timeStr = remember(entry.timestamp) {
        val fmt = SimpleDateFormat("M월 d일 a h:mm", Locale.KOREAN)
        fmt.format(Date(entry.timestamp))
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "${historyLanguageLabel(entry.sourceLanguage)} → ${historyLanguageLabel(entry.targetLanguage)}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = timeStr,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                HistoryCopyMenu(entry = entry, enabled = actionsEnabled, onCopy = onCopy)
                Spacer(Modifier.width(8.dp))
                IconButton(
                    onClick = onDelete,
                    enabled = actionsEnabled,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = t["Delete"],
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.error.copy(alpha = if (actionsEnabled) 1f else 0.38f)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(12.dp))
            Text("번역", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary)
            Text(
                text = entry.translatedText,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) translatedOverflow = it.hasVisualOverflow }
            )
            Spacer(Modifier.height(12.dp))
            Text("원문", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = entry.originalText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) originalOverflow = it.hasVisualOverflow }
            )
            if (expanded || originalOverflow || translatedOverflow) {
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.heightIn(min = 48.dp).semantics {
                        stateDescription = if (expanded) "전체 내용 펼쳐짐" else "내용 접힘"
                    }
                ) { Text(if (expanded) "접기" else "전체 내용 펼치기") }
            }
        }
    }
}

@Composable
internal fun HistoryCopyMenu(
    entry: TranscriptEntry,
    enabled: Boolean = true,
    onCopy: (String) -> Unit
) {
    var expanded by remember(entry.id) { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            enabled = enabled && (entry.translatedText.isNotBlank() || entry.originalText.isNotBlank()),
            modifier = Modifier.size(48.dp)
        ) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = "복사", modifier = Modifier.size(22.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            HistoryCopy.entries.forEach { option ->
                val text = option.textOf(entry)
                DropdownMenuItem(
                    text = { Text(option.label) },
                    enabled = enabled && text != null,
                    onClick = {
                        expanded = false
                        if (text != null) onCopy(text)
                    }
                )
            }
        }
    }
}

internal fun historyClipData(text: String): ClipData = ClipData.newPlainText("번역 기록", text).apply {
    description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
}

internal fun historyLanguageLabel(code: String): String = RecognitionLanguages.koreanLabel(code)
