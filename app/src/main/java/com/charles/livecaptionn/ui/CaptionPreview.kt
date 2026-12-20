package com.charles.livecaptionn.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import com.charles.livecaptionn.R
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
import androidx.compose.ui.BiasAlignment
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
    val sentence = if (japanese) "もうすぐ山を越えます。" else "We're crossing the mountains."
    val focusCaption = readingFocusMode && (bubble || captionDisplayMode == CaptionDisplayMode.CAPTIONS)
    val includeOriginal = supportsPairedOriginal() && !focusCaption &&
        (if (bubble) bubbleShowOriginal else showOriginal)
    return PreviewText(
        if (translate) "이제 산을 넘어갑니다." else sentence,
        sentence.takeIf { includeOriginal },
        if (bubble) bubbleTextSizeSp else textSizeSp,
        if (placement == CaptionPlacement.POPUP) popupOpacity(overlayOpacity, focusCaption) else 1f
    )
}

/** Local artwork only. Comparing layouts never starts capture or writes the selected placement. */
@Composable
internal fun CaptionPreview(settings: CaptionSettings, onClose: () -> Unit) {
    var placement by rememberSaveable { mutableStateOf(settings.captionPlacement) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val sample = settings.previewText(placement)
        CaptionScene(placement, sample, imageHeight = 218.dp)
        HomeChoices(placements, placement, true) { placement = it }
        Text("예시 자막 · " + sample.sizeSp.toInt() + "sp",
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("녹음이나 설정 변경 없이 비교해 보세요.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center)
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("미리 보기 닫기")
        }
    }
}

@Composable
internal fun SampleCard(
    settings: CaptionSettings,
    imageHeight: Dp,
    onPreview: () -> Unit,
    compact: Boolean = false
) {
    val placement = settings.captionPlacement
    Surface(
        onClick = onPreview, shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()
    ) {
        val sample = settings.previewText(placement)
        val header: @Composable () -> Unit = {
            Row(
                Modifier.fillMaxWidth().heightIn(min = if (compact) 38.dp else 48.dp)
                    .padding(horizontal = if (compact) 10.dp else 3.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.PlayCircleOutline, null, Modifier.size(21.dp))
                Text("예문 미리 보기", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold)
                Icon(Icons.Outlined.Fullscreen, null, Modifier.size(22.dp))
            }
        }
        if (compact) {
            // The expanded preview always uses the selected font size.
            Box {
                CaptionScene(placement, sample.copy(sizeSp = minOf(sample.sizeSp, 13f)), 100.dp, header = true)
                Surface(color = Color(0xC4121419), contentColor = Color.White) { header() }
            }
        } else {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                header()
                CaptionScene(placement, sample, imageHeight)
            }
        }
    }
}

@Composable
internal fun CaptionScene(
    placement: CaptionPlacement,
    sample: PreviewText,
    imageHeight: Dp,
    header: Boolean = false
) {
    val split = placement == CaptionPlacement.SPLIT_SCREEN
    val bubble = placement == CaptionPlacement.BUBBLE
    Box(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .heightIn(min = imageHeight).background(Color(0xFF0E1116))
    ) {
        Image(painterResource(R.drawable.alpine_railway), null, Modifier.matchParentSize(),
            contentScale = ContentScale.Crop, alignment = BiasAlignment(0f, -0.35f))
        // Make room for multi-line and large-font captions instead of clipping the sample.
        Row(
            Modifier.align(if (bubble) Alignment.CenterEnd else Alignment.BottomCenter)
                .padding(top = if (header) 38.dp else if (bubble) 16.dp else imageHeight * 0.4f)
                .padding(if (split) 0.dp else if (header) 6.dp else 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.weight(1f, fill = !bubble),
                color = Color(0xFF101318).copy(alpha = sample.opacity),
                shape = RoundedCornerShape(if (split) 0.dp else if (bubble) 20.dp else 10.dp)
            ) {
                Column(
                    Modifier.padding(horizontal = 10.dp, vertical = if (header) 5.dp else 9.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(sample.primary, color = Color.White, fontWeight = FontWeight.SemiBold,
                        fontSize = sample.sizeSp.sp, lineHeight = (sample.sizeSp * 1.35f).sp,
                        textAlign = TextAlign.Center)
                    sample.original?.let {
                        Text(it, color = Color(0xFFD6DEE6), style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center)
                    }
                }
            }
            if (bubble) {
                Icon(Icons.Outlined.ChatBubbleOutline, null,
                    Modifier.background(MaterialTheme.colorScheme.primary, CircleShape)
                        .padding(9.dp).size(20.dp),
                    tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
    }
}
