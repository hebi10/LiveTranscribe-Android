package com.charles.livecaptionn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.charles.livecaptionn.overlay.popupOpacity
import com.charles.livecaptionn.overlay.supportsPairedOriginal
import com.charles.livecaptionn.settings.CaptionDisplayMode
import com.charles.livecaptionn.settings.CaptionPlacement
import com.charles.livecaptionn.settings.CaptionProcessingEngine
import com.charles.livecaptionn.settings.CaptionSettings
import com.charles.livecaptionn.settings.CaptionTask

internal data class PreviewText(val primary: String, val original: String?, val sizeSp: Float, val opacity: Float)

internal fun CaptionSettings.previewText(placement: CaptionPlacement): PreviewText {
    val bubble = placement == CaptionPlacement.BUBBLE
    val translate = task == CaptionTask.TRANSLATE
    val japanese = sourceLanguageCode == "ja" && !(translate && processingEngine == CaptionProcessingEngine.OPENAI)
    val sentence = if (japanese) "この端末で字幕を読んでいます。" else "I'm reading captions on this device."
    val focusCaption = readingFocusMode && (bubble || captionDisplayMode == CaptionDisplayMode.CAPTIONS)
    val includeOriginal = supportsPairedOriginal() && !focusCaption &&
        (if (bubble) bubbleShowOriginal else showOriginal)
    return PreviewText(
        if (translate) "이 기기에서 자막을 읽고 있어요." else sentence,
        sentence.takeIf { includeOriginal },
        if (bubble) bubbleTextSizeSp else textSizeSp,
        if (placement == CaptionPlacement.POPUP) popupOpacity(overlayOpacity, focusCaption) else 1f
    )
}

/** The sample has no permission, playback, model, network, or history dependency. */
@Composable
internal fun CaptionPreview(settings: CaptionSettings, onClose: () -> Unit) {
    var placement by rememberSaveable { mutableStateOf(settings.captionPlacement) }
    val sample = settings.previewText(placement)
    val split = placement == CaptionPlacement.SPLIT_SCREEN
    val bubble = placement == CaptionPlacement.BUBBLE
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        HomeChoices(placements, placement, true) { placement = it }
        Text("예문으로 비교합니다. 음성을 사용하거나 설정을 변경하지 않습니다.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(Modifier.fillMaxWidth(), color = Color(0xFF454545)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.PlayCircleOutline, null, Modifier.padding(vertical = 48.dp), tint = Color.White)
                Row(Modifier.fillMaxWidth().padding(if (split) 0.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (bubble) Icon(Icons.Outlined.ChatBubbleOutline, null,
                        Modifier.padding(end = 8.dp), tint = Color.White)
                    Surface(
                        modifier = Modifier.weight(1f),
                        color = Color(0xFF101010).copy(alpha = sample.opacity),
                        shape = RoundedCornerShape(if (split) 0.dp else 12.dp)
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!bubble) Text("예시 자막 · " + sample.sizeSp.toInt() + "sp",
                                color = Color(0xFFD5D5D5), style = MaterialTheme.typography.labelLarge)
                            Text(sample.primary, color = Color.White, fontWeight = FontWeight.Bold,
                                fontSize = sample.sizeSp.sp, lineHeight = (sample.sizeSp * 1.4f).sp)
                            sample.original?.let {
                                Text(it, color = Color(0xFFD5D5D5), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("미리 보기 닫기")
        }
    }
}
