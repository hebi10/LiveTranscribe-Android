package com.charles.livecaptionn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.charles.livecaptionn.settings.CaptionPlacement

internal val placements = listOf(
    CaptionPlacement.SPLIT_SCREEN to "분할 화면",
    CaptionPlacement.POPUP to "팝업",
    CaptionPlacement.BUBBLE to "버블 자막"
)

@Composable
internal fun <T> HomeChoices(
    choices: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean,
    onSelect: (T) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    val option: @Composable (Pair<T, String>, Modifier) -> Unit = { (value, label), modifier ->
        val active = selected == value
        val background = if (active) colors.primary else colors.surfaceContainer
        val ink = if (active) colors.onPrimary else colors.onSurface
        Row(
            modifier.clip(shape)
                .graphicsLayer { alpha = if (enabled) 1f else 0.62f }
                .background(background)
                .border(1.dp, if (active) background else colors.outline, shape)
                .selectable(active, enabled, Role.RadioButton) { onSelect(value) }
                .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (value is CaptionPlacement) {
                val placement: CaptionPlacement = value
                val icon = when (placement) {
                    CaptionPlacement.SPLIT_SCREEN -> Icons.Outlined.VerticalSplit
                    CaptionPlacement.POPUP -> Icons.Outlined.PictureInPictureAlt
                    CaptionPlacement.BUBBLE -> Icons.Outlined.ChatBubbleOutline
                }
                Icon(icon, null, Modifier.size(18.dp), tint = ink)
            }
            Text(label, color = ink, style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
        }
    }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
    val longest = choices.maxOf { (_, label) ->
        measurer.measure(label, style = style, softWrap = false).size.width
    }
    val minWidth = with(LocalDensity.current) { longest.toDp() } +
        if (selected is CaptionPlacement) 32.dp else 10.dp
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val cellWidth = (maxWidth - 8.dp * (choices.size - 1)) / choices.size
        if (cellWidth >= minWidth) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choices.forEach { option(it, Modifier.weight(1f)) }
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                choices.forEach { option(it, Modifier.fillMaxWidth()) }
            }
        }
    }
}
