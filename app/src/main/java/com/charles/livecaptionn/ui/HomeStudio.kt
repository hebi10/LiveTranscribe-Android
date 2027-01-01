package com.charles.livecaptionn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.ui.res.painterResource
import com.charles.livecaptionn.R
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.charles.livecaptionn.settings.AudioSource
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask

@Composable
internal fun HomeStudio(
    settings: CaptionSettings,
    availableHeight: Dp,
    onTask: (CaptionTask) -> Unit,
    onSource: (AudioSource) -> Unit,
    onPlacement: (CaptionPlacement) -> Unit,
    onPreview: () -> Unit,
    details: @Composable () -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scaled = LocalDensity.current.fontScale > 1.25f
        val short = availableHeight < 485.dp || scaled
        val wide = maxWidth >= 620.dp && availableHeight < 500.dp
        // With 4 dp of outer padding the normal two-column controls need 204 dp.
        val tightLandscape = wide && !scaled && availableHeight < 204.dp
        val compactText = scaled && maxWidth < 380.dp
        val gap = if (wide || compactText) 6.dp else if (short) 10.dp else 16.dp
        val imageHeight = (availableHeight - if (short) 354.dp else 414.dp)
            .coerceIn(104.dp, (maxWidth * 0.58f).coerceIn(104.dp, 290.dp))
        val selectors: @Composable () -> Unit = {
            TaskPicker(settings.task, compactText, onTask)
            AudioPicker(settings.audioSource, short, compactText, tightLandscape, onSource)
        }
        val placement: @Composable () -> Unit = {
            HomeChoices(placements, settings.captionPlacement, true, onPlacement)
        }
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val controlGap = if (tightLandscape) 4.dp else gap
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(controlGap)) {
                    selectors()
                    placement()
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(gap)) {
                    SampleCard(settings, (availableHeight - 126.dp).coerceIn(88.dp, 160.dp), onPreview)
                    details()
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                selectors()
                // Keep the language and processing mode together above the fixed start button.
                val folded = scaled || availableHeight < 405.dp
                if (compactText) details()
                if (short) placement()
                if (folded && !compactText) details()
                SampleCard(settings, imageHeight, onPreview, compact = folded)
                if (!short) placement()
                if (!folded) details()
            }
        }
    }
}

@Composable
private fun TaskPicker(selected: CaptionTask, narrow: Boolean, onSelect: (CaptionTask) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).selectableGroup()
        .background(colors.surfaceContainer, CircleShape).padding(4.dp)) {
        for (task in listOf(CaptionTask.TRANSCRIBE, CaptionTask.TRANSLATE)) {
            val active = task == selected
            Row(
                Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                    .background(if (active) colors.primaryContainer else Color.Transparent)
                    .selectable(active, role = Role.RadioButton) { onSelect(task) }
                    .heightIn(min = 48.dp).padding(horizontal = if (narrow) 2.dp else 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else 7.dp, Alignment.CenterHorizontally)
            ) {
                if (active) Box(Modifier.size(if (narrow) 5.dp else 7.dp).background(colors.primary, CircleShape))
                Text(task.optionLabel, style = MaterialTheme.typography.titleMedium,
                    letterSpacing = if (narrow) (-0.3).sp else MaterialTheme.typography.titleMedium.letterSpacing,
                    color = if (active) colors.onSurface else colors.onSurfaceVariant,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun AudioPicker(
    selected: AudioSource, compact: Boolean, textOnly: Boolean, tightLandscape: Boolean,
    onSelect: (AudioSource) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    val minHeight = when {
        tightLandscape -> 48.dp
        textOnly -> 52.dp
        compact -> 76.dp
        else -> 100.dp
    }
    val iconSize = if (tightLandscape) 18.dp else if (compact) 27.dp else 34.dp
    val iconGap = if (tightLandscape) 2.dp else if (compact) 4.dp else 8.dp
    val inset = if (tightLandscape) 2.dp else if (textOnly) 4.dp else 10.dp
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (source in listOf(AudioSource.SYSTEM, AudioSource.MIC)) {
            val active = source == selected
            val video = source == AudioSource.SYSTEM
            Box(
                Modifier.weight(1f).clip(shape)
                    .background(if (active) colors.primary.copy(alpha = 0.09f) else colors.surfaceContainer)
                    .border(if (active) 1.5.dp else 1.dp, if (active) colors.primary else colors.outlineVariant, shape)
                    .selectable(active, role = Role.RadioButton) { onSelect(source) }
                    .heightIn(min = minHeight),
                contentAlignment = Alignment.Center
            ) {
                if (active && !textOnly) Icon(Icons.Outlined.CheckCircle, null,
                    Modifier.align(Alignment.TopEnd).padding(10.dp).size(16.dp), tint = colors.primary)
                Column(
                    Modifier.padding(horizontal = 6.dp, vertical = inset),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(iconGap)
                ) {
                    if (!textOnly) Icon(if (video) Icons.Outlined.GraphicEq else Icons.Outlined.MicNone,
                        null, Modifier.size(iconSize),
                        tint = if (active) colors.primary else colors.onSurfaceVariant)
                    Text(if (video) "동영상 음성" else "마이크",
                        style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                        color = if (active) colors.onSurface else colors.onSurfaceVariant,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
internal fun DetailsButton(summary: String, expanded: Boolean, onClick: () -> Unit) {
    val largeText = LocalDensity.current.fontScale > 1.25f
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.semantics { stateDescription = if (expanded) "펼쳐짐" else "접힘" }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = if (largeText) 2.dp else 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (largeText) {
                Column(Modifier.weight(1f)) {
                    Text("세부 설정", Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold)
                    Text(summary, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Icon(Icons.Outlined.Tune, null, Modifier.size(20.dp))
                Text("세부 설정", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(summary, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.End, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(painterResource(if (expanded) R.drawable.ic_overlay_collapse else R.drawable.ic_overlay_expand),
                null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
