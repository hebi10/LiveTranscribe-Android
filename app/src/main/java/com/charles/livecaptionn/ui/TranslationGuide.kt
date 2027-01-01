package com.charles.livecaptionn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.charles.livecaptionn.monetization.TimeWallet

internal enum class GuideTopic(val title: String, val start: String, val tip: String, val action: String) {
    VIDEO("영상에 한국어 자막 띄우기",
        "‘한국어 번역’과 ‘동영상 음성’을 고르세요. 분할, 팝업, 버블 중 원하는 위치를 고른 뒤 ‘자막 시작’을 누르세요.",
        "음성 전송에 동의하고 화면 공유를 허용하세요. 분할에서는 ‘함께 볼 앱 선택’을 누르세요. 재생 소리 캡처를 막은 영상은 자막이 나오지 않을 수 있습니다.",
        "동영상 음성으로 설정"),
    MIC("마이크로 듣거나 원문만 보기",
        "주변 대화에는 ‘마이크’를 선택하세요. 번역 없이 들리는 말만 읽으려면 ‘원문 자막’을 고르세요.",
        "두 입력 모두 마이크 권한이 필요합니다. 마이크만 쓸 때는 화면을 공유하지 않습니다. 팝업과 버블에는 다른 앱 위에 표시 권한이 필요합니다.",
        "마이크로 설정"),
    COMIC("만화 속 말풍선 읽기",
        "‘화면 번역’에서 다른 앱 위에 표시하도록 허용하세요. ‘만화 번역 시작’, ‘동의하고 화면 선택’을 누르고 만화 앱을 공유하세요.",
        "스크롤을 멈추면 대사를 읽습니다. 빠진 말풍선은 버블 메뉴의 ‘영역 다시 읽기’로 둘러싸세요. 일시정지 중에도 화면 공유는 유지되므로 다 읽으면 ‘공유 종료’를 누르세요.",
        "화면 번역 열기"),
    IMAGES("번역한 이미지 저장하기",
        "‘이미지 선택’을 누르고 읽는 순서를 확인하세요. 장수가 표시된 ‘번역하고 저장’을 누른 다음 ‘동의하고 번역’을 선택하세요.",
        "원본은 그대로 남습니다. 번역본은 갤러리의 LiveTranscribe 앨범에 PNG로 저장됩니다. 긴 이미지는 축소될 수 있습니다.",
        "이미지 번역 열기")
}

@Composable
internal fun TranslationGuide(canSwitch: Boolean, open: (GuideTopic) -> Unit) {
    Text("원하는 기능을 고르세요. 설정을 열어도 녹음이나 화면 공유가 시작되지는 않습니다.",
        style = MaterialTheme.typography.bodyMedium)
    if (TimeWallet.enabled) {
        Text("Google 계정으로 처음 로그인하면 10분을 한 번 받습니다. 영상·마이크와 만화 화면은 시간을 함께 쓰고, 저장용 이미지는 매일 한국 시간 자정에 5장으로 갱신됩니다.")
    }
    for (topic in GuideTopic.entries) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(topic.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(topic.start, style = MaterialTheme.typography.bodyMedium)
                Text(topic.tip, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { open(topic) }, enabled = canSwitch,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(topic.action) }
            }
        }
    }
    Text("인터넷 연결이 필요합니다. 동의한 음성 또는 기기에서 읽은 문장과 언어를 번역 서버를 거쳐 OpenAI로 보냅니다. 화면 영상과 원본 사진은 보내지 않습니다.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
