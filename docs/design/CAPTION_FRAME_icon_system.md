# CAPTION FRAME — 1-B 아이콘 기준

- 기준 테마: CAPTION FRAME (1-A, 흑백/중성 회색).
- 런처 심볼은 민트색 말풍선 안에 음성 파형과 자막 두 줄을 배치한다. 색상은 앱의 다크 테마 강조색 #35D5AD를 사용한다.
- Android Adaptive Icon은 투명 432×432 PNG와 단색 #101010 배경으로 구성한다. 심볼은 중앙 안전 영역 안에 두고 파형과 자막 부분을 투명하게 처리한다.
- `ic_launcher.xml` / `ic_launcher_round.xml`: 동일 전경과 배경 사용.
- Android 13+ monochrome: 같은 알파 실루엣 사용. 미지원 기기는 일반 Adaptive Icon 표시.
- Compose: Filled/Default 혼용 제거, Material Icons Outlined 통일. 홈 헤더는 Outlined.Subtitles.
- Overlay: 기존 WindowManager용 24dp 선형 벡터 리소스 유지, 2dp stroke 정렬.
- 알림: Android 기본 아이콘 대신 프로젝트의 자막/일시정지/닫기 선형 리소스 사용.
- 시각적 동작(시작/중지/권한/저장/페이지 이동) 및 콘텐츠 설명 유지.
- `assets/branding/caption-frame-store-icon-512.png`는 같은 심볼을 합성한 512×512 스토어용 시안이다.
- 새 심볼은 ImageGen으로 만든 흑백 실루엣을 Android 전경 PNG의 알파 채널로 변환해 사용한다. 파형 세 줄, 길이가 다른 자막 두 줄과 말풍선이 작은 화면에서도 구분되도록 구성했다.
- 초기 흰색 자막 프레임 자료는 구글 드라이브 `06_LiveTranscribe_실시간번역/02_디자인/001_CAPTION_FRAME_브랜드_아이콘`에 보관했다.
