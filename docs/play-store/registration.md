# Google Play 최초 등록

대상은 `hebi10/LiveTranscribe-Android`의 `com.hebi.livetranslate`입니다. 다른 앱의 서명키·배포 계정·등록 정보를 사용하지 않습니다.

## 등록 정보

2026-11-24 보완: 초기 무료·광고 없음 상태의 Console 기록과 현재 ADS-01 광고·구독 코드를 구분합니다. 운영 설정, 실제 결제, 데이터 보안 및 게시 상태는 Console 재확인 전 완료로 표시하지 않습니다.

| 항목 | 준비 값 |
| --- | --- |
| 앱 이름 | 실시간 영상 번역 |
| 패키지·Console 앱 ID | `com.hebi.livetranslate` · `4974215389776889403` |
| 기본 언어 | 한국어 `ko-KR` |
| 유형·가격 | 앱·무료 |
| 분류 | 도구 |
| 연락처 | asdlkj0104@gmail.com |
| 개인정보처리방침 | https://hebi10.github.io/LiveTranscribe-Android/privacy-policy.html |
| 대상 기기 | Android 10 이상, arm64-v8a |
| 초기 배포 | 내부 테스트 |
| 비공개 테스트 | 사용자 요청 시 검증된 내부 버전을 `alpha`로 승격 |

`listing-ko.json`이 제목·간단한 설명·전체 설명의 원본입니다. 이미지 업로드는 실제 Android 캡처를 검수하고 `assets/play-store/ko-KR/manifest.json`에 명시한 뒤에만 수행합니다. 드라이브의 2026-09-18 이미지에는 깨진 글리프와 근거 없는 통화 번역 문구가 있어 재사용하지 않습니다.

## 심사 접근 안내

기본 오프라인 음성 인식·번역에는 로그인, 유료 구독, 클라우드 API 키 또는 서버 계정이 필요하지 않습니다. 개발 중인 온라인 자막은 매 세션 동의 후 중계 서버를 거쳐 OpenAI에 연결합니다. 앱 로그인과 개인 키 입력이 없고 공식 앱·기기 확인에 Play Integrity를 사용합니다. 광고 제거 구독은 운영 검증 게이트웨이가 준비되어야 구매할 수 있습니다.

1. 앱을 열고 동영상 음성 또는 마이크 입력을 선택합니다.
2. 음성 권한을 허용합니다. 팝업·버블 사용 시 다른 앱 위 표시 권한도 허용합니다.
3. 앱의 모델 준비를 눌러 약 2.12GB의 고정된 음성 인식·번역 모델을 받습니다. 네트워크와 저장 공간이 필요합니다.
4. 준비 완료 후 번역 시작을 누릅니다. 동영상 음성 모드는 Android의 화면 공유 확인을 진행합니다.
5. 시스템 알림이나 앱의 종료 버튼으로 중지합니다.

캡처 차단 앱, DRM 콘텐츠, 일부 기기는 내부 소리를 제공하지 않을 수 있습니다. 마이크 입력으로도 기능을 확인할 수 있습니다. 모델 준비 전 UI 캡처는 실제 모델 추론 성공의 증거가 아닙니다.

## 정책 신고와 확인 범위

| 신고 | 소스에서 확인한 내용 | Console 상태·남은 확인 |
| --- | --- | --- |
| 광고 | Google Mobile Ads 및 UMP 코드, 유휴 홈에서만 조건부 표시 | 최초 광고 없음 저장 기록은 과거 상태; 운영 광고 설정과 Console 신고 일치 여부 재검토 필요 |
| 앱 액세스 | 핵심 번역에 로그인·결제 없음, 선택적 광고 제거 구독은 서버 검증 | 기존 접근 제한 없음 기록 유지 여부 확인; 심사 시 모델 준비 안내 제공 |
| 개인정보처리방침 | 앱 내 고정 외부 링크, 공개 HTML 원본 | 공개 방침 URL 저장 완료 |
| 계정 삭제 | 앱 계정·회원가입 없음 | 계정 생성 없음 |
| 마이크 | 사용자가 시작한 음성 인식 입력 | 실행 중 알림·중지 경로 설명 |
| 화면 캡처 | MediaProjection으로 허용된 동영상의 소리 사용 | `mediaProjection` 전경 서비스 사용 사례 설명·실제 시연 영상 첨부 |
| 마이크 전경 서비스 | 사용자가 시작한 마이크 음성의 연속 자막 | `microphone` 사용 사례 설명·실제 시연 영상 첨부 |
| 다른 앱 위 표시 | 사용자 선택 팝업·버블 자막 | 필수 기능·명시적 권한 요청 설명 |
| 정부 앱 | 정부 기관·정부 서비스 기능 없음 | 정부 앱 아님 저장 완료 |
| 금융 기능 | 해당 기능 없음 | 금융 기능 없음 저장 완료 |
| 건강 기능 | 해당 기능 없음 | 건강 기능 없음 저장 완료 |
| 뉴스 | 뉴스 발행 기능 없음 | 별도 신고 완료를 의미하지 않음 |
| 아동 대상 | 성인·일반 도구를 기준으로 준비 | 미완료: 실제 대상 연령을 확인하고 최종 신고 |
| 콘텐츠 등급 | 사용자 음성을 번역하는 도구 | 미완료: 실제 Console 질문에 맞춰 답하고 산출 등급 수신 |
| 스토어 설정 | 도구 분류·공개 문의 이메일 준비 | 도구 분류와 문의 이메일 저장 완료, 문구·이미지 업로드는 미완료 |
| 판매자 상태 | 무료 다운로드, 선택 광고 및 인앱 구독 준비 | 미확정: 실제 상업 활동 및 EEA·UK 배포 범위를 확인해야 함 |

오프라인 엔진은 음성·인식문·번역문을 로컬에서 처리합니다. 선택적 기록은 앱 내부 비백업 저장소에 최대 500개 보관합니다. 모델 다운로드, 광고·동의 SDK, 구매 토큰 검증과 공개 정책 페이지의 접속 정보는 실제 처리 및 보관 정책과 Play 정의를 대조합니다. 정적 검사는 전체 SDK 통신·실기기 패킷 검증을 대체하지 않습니다.

OpenAI 기능을 공개하기 전에는 선택한 오디오가 중계 서버를 거쳐 OpenAI로 전송되는 흐름, 무결성 증명과 임시 설치 식별자, 기존 저장 키 삭제, 중계와 API 보존 정책을 데이터 보안과 앱 액세스 설명에 반영합니다. 앱 내 고지와 동의, 포그라운드 서비스 동작 및 심사 접근 경로도 검증합니다. 현재 Console 신고와 등록정보는 별도 작업으로 검토합니다.

[Google의 Data Safety 공식 안내](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en)는 내부 테스트 트랙에만 활성인 앱은 해당 양식을 작성할 필요가 없다고 설명합니다. 현재는 내부 테스트를 준비하는 단계이므로 이 예외를 근거로 미확정 답변을 제출하지 않습니다. 비공개·공개 테스트 또는 프로덕션으로 확대하기 전에는 정확한 양식을 완료해야 합니다.

IP는 실제 처리 목적에 따라 분류하며, IP가 통신에 사용된다는 이유만으로 기기 ID나 위치를 일괄 선택하지 않습니다. [Hugging Face의 방침](https://huggingface.co/privacy)과 [다운로드 분석 문서](https://huggingface.co/docs/hub/publisher-analytics)는 접속 기록·해시 IP·국가·지역 등의 처리 가능성을 설명합니다. 해당 모델 다운로드에서의 실제 처리 범위가 미확인인 만큼 기기 ID·대략적 위치·일시적 처리 여부를 확정하지 않습니다. 사용자 요청 다운로드와 서비스 제공자에 관한 공유 예외도 수집 전체의 면제로 해석하지 않습니다.

판매자 여부는 [Google의 공식 판단 기준](https://support.google.com/googleplay/android-developer/answer/17594752)에 따라 수익 의도와 사업·직업 관련 활동 등을 확인해야 합니다. 무료 다운로드나 광고·구독 기능의 준비 여부만으로 판매자 또는 비판매자 상태를 단정하지 않습니다.

생성형 AI 정책의 생산성 도구 범위와 번역 기능 적용 여부도 실제 신고 화면과 공식 정책 기준으로 판단합니다. 공개형 챗봇·이미지 생성 기능으로 신고하지 않습니다. 공식 문서에 없는 예외를 임의로 확정하거나 사용하지 않는 신고 기능을 추가하지 않습니다.

## 서명 및 최초 업로드

사용자 승인에 따라 이전 직접 설치 APK와의 업데이트 호환성을 이어받지 않고, 이 앱 전용의 새 업로드 키를 최초 Play 배포 기준으로 준비했습니다. 이 키와 공개 인증서의 일치를 확인하고 `google-play` 환경에 다섯 서명 Secrets를 등록했습니다. 키 백업은 앱별 비공개 보관 위치에 저장하고 소유자 전용 접근을 확인했습니다. 키·암호·개인 보관 경로는 공개 저장소에 기록하지 않습니다.

이후 빌드는 준비한 업로드 키의 인증서를 `ANDROID_RELEASE_CERT_SHA256`에 고정해 검증합니다. 키가 없거나 지문이 다르면 중단하며, 디버그 키·다른 앱의 키·실행 중 임의 생성한 키로 대체하지 않습니다. 코드와 작업 로그의 "existing release signer"는 이제 이 명시적으로 준비한 업로드 서명자를 뜻하며, 이전 APK의 키 복구를 요구하는 의미가 아닙니다.

Play App Signing은 최초 AAB 업로드 과정에서 등록·확인합니다. 업로드 인증서와 Google Play가 설치본에 사용하는 앱 서명 인증서는 역할이 다르므로 각각 기록하고 확인합니다. 기존 APK 인증서 가져오기는 필요하지 않습니다. 이전 직접 설치 APK는 새 Play 설치본과 호환되는 업데이트로 취급하지 않으며, 직접 배포용 APK와 Play 설치본도 서명 방식에 따라 다를 수 있습니다.

개발자 정책 준수 선언·미국 수출법 동의를 거쳐 Console 앱 생성을 완료했습니다. 일반 API 작업은 매 실행마다 인증 후 실제 등록 AAB·APK가 있는지 조회해 판단합니다. 수동으로 GitHub 초기화 변수를 바꾸지 않습니다. 아래의 명시적 최초 `initialize`는 빈 앱에 내부 초안만 제출하는 별도 시도이며 영구 변수를 변경하지 않습니다. 등록 바이너리 조회 성공이 Play App Signing 인증서 일치·게시·실제 설치까지 입증하는 것은 아니므로 각각 별도로 확인합니다.

## 자동화 설정

프로젝트 `hebi-app-release-80847404`에 전용 서비스 계정 `play-livetranscribe@hebi-app-release-80847404.iam.gserviceaccount.com`과 전용 WIF 풀 `livetranscribe-github`·공급자 `github-main`을 준비했습니다. 서비스 계정의 JSON 키와 프로젝트 수준 역할은 만들거나 부여하지 않았습니다.

WIF는 저장소 이름·저장소 ID `1418497482`·소유자 ID `80847404`·`refs/heads/main`·`google-play` 환경을 함께 확인하도록 제한했습니다. 해당 저장소 ID의 principalSet에 이 서비스 계정의 `roles/iam.workloadIdentityUser`만 부여한 구성을 확인했습니다. GitHub에는 WIF 공급자와 서비스 계정 변수를 등록했습니다.

Play Console에서는 전용 서비스 계정이 이 앱에만 초대·활성화된 상태를 확인했습니다. 권한은 앱 정보·품질 정보 조회, 테스트 출시·테스트 트랙 관리, 스토어 등록정보 관리 및 그에 기본으로 포함되는 정책 신고 관리입니다. 계정 수준 권한, 프로덕션 출시, 관리자 및 재무 권한은 부여하지 않았습니다. 실제 Play API 접근 여부는 `check`에서 별도로 진단하며, 성공하더라도 최초 AAB·App Signing 등록이나 배포 완료로 판단하지 않습니다.

| 종류 | 이름 |
| --- | --- |
| 환경 | `google-play` 새 Play 빌드·서명·배포, `release-signing` 기존 수동 APK 경로 |
| 서명 Secrets | `ANDROID_RELEASE_KEYSTORE_BASE64`, `ANDROID_RELEASE_STORE_PASSWORD`, `ANDROID_RELEASE_KEY_ALIAS`, `ANDROID_RELEASE_KEY_PASSWORD`, `ANDROID_RELEASE_CERT_SHA256` |
| 등록한 Play Variables | `PLAY_WORKLOAD_IDENTITY_PROVIDER`, `PLAY_SERVICE_ACCOUNT` |
| 작업 내 자동 검증 입력 | `PLAY_CONSOLE_INITIALIZED` ← `steps.readiness.outputs.initialized` · 영구 저장하지 않음 |
| 선택적 대체 인증 | `PLAY_SERVICE_ACCOUNT_JSON` (현재 미사용·미등록) |

새 Play 워크플로의 `google-play` 환경은 main 브랜치만 허용하며, 준비한 새 업로드 키의 다섯 서명 Secrets를 등록했습니다. 기존 수동 APK 작업의 `release-signing` 환경에 있는 값은 전달되지 않으며, 그 환경에 새 키가 등록되었다고 가정하지 않습니다. 수동 APK 경로를 사용할 때도 별도로 main 제한과 서명 설정을 확인합니다. 인증 정보는 코드·출력·일반 문서에 기록하지 않습니다.

`Private Android APK`의 정확한 main 커밋 검증이 성공한 뒤 내부 배포를 진행합니다. 단기 인증 후 `inspect --require-binary`가 실제 등록 번들·APK 및 편집 정리를 확인한 경우에만 `initialized=true`를 해당 스텝 출력에 씁니다. 빈 목록, 트랙의 버전만 있는 상태, API 오류, 편집 정리 실패는 출력을 만들지 않아 이후 작업이 중단됩니다. 일반 배포·스토어 변경·비공개 승격은 이 실행의 출력만 기존 CLI 가드에 전달하며, 이전 GitHub 변수 값으로 대체하지 않습니다.

AAB·APK의 고정한 업로드 인증서, 모든 포함 네이티브 라이브러리의 ELF 정렬, APK ZIP 정렬, AAB의 16KB 설정을 검사합니다. 16KB 실기기 실행은 별도 검증 항목입니다. 버전 코드는 Play의 모든 트랙·APK·AAB보다 큰 값으로 할당하며 업로드 직전에 다시 확인합니다. 최초 `initialize`는 등록 바이너리 요구 검사를 건너뛰고 빌드 전·업로드 직전의 빈 목록을 확인하는 제한을 그대로 유지합니다.

업로드한 AAB에 대해 Play가 반환하는 SHA-256과 실제 업로드 파일의 SHA-256이 같아야 트랙 변경과 커밋을 진행합니다. API 커밋 후 새 편집에서 버전·트랙·등록정보를 다시 읽고, Console의 심사·게시 상태와 실제 테스터 설치도 별도로 확인합니다. 프로덕션 배포는 이 작업 범위에 포함하지 않습니다.

## Actions 실행

GitHub Actions의 `Play internal release`에서 `Run workflow`를 누르고 `main`을 선택합니다.

| 모드 | 동작 |
| --- | --- |
| `check` | 정확한 main 소스와 기존 검증을 확인하고, 단기 WIF 인증 후 이 앱의 번들·APK·트랙을 조회합니다. 미커밋 편집을 닫고 업로드·트랙 변경·배포 활성화는 하지 않습니다. |
| `build` | 고정한 업로드 키로 AAB·APK를 빌드·검증해 Actions 산출물에 보관합니다. Play에 제출하지 않습니다. 최초 Console 업로드용 AAB도 이 모드로 만듭니다. |
| `initialize` | 명시적으로 요청한 최초 AAB 제출입니다. 빌드 전과 업로드 직전의 번들·APK·모든 트랙 버전이 비어 있어야 하며, 고정 코드 14를 `internal`의 `draft`로만 제출·재조회합니다. 게시·App Signing 설정·초기화 변수 변경은 하지 않습니다. |
| `deploy` | 인증된 등록 바이너리 조회가 성공하면 현재 모든 Play 산출물보다 큰 버전 코드를 할당하고, 서명 빌드·검증 후 내부 테스트에 업로드·커밋·재조회합니다. 수동 변수 설정은 필요하지 않습니다. |

정상적인 main 빌드가 성공하면 기본 자동 배포 대상은 내부 테스트입니다. 다만 검증된 main 커밋 **제목**에 독립 토큰 `[initialize-play]`가 있으면 그 커밋의 정확한 검증 실행에 한해 `initialize`를 선택합니다. 커밋 본문에 있는 예시나 PR·포크·태그·다른 브랜치는 이 최초 제출을 시작하지 않습니다. 내부 초안이 이미 있거나 다른 산출물이 등록되면 재실행은 중단됩니다. 비공개 테스트는 `Play closed promotion`에서 명시적으로 실행하며, 이미 내부 테스트에 등록한 정확한 버전만 `alpha`로 승격합니다. 새 번들을 비공개·프로덕션으로 바로 업로드하지 않습니다.

[Google의 Edits 안내](https://developers.google.com/android-publisher/edits)는 최초 Console 업로드가 있는 기존 앱을 기준으로 설명합니다. 실제 이 앱의 [check 실행 #42495705657](https://github.com/hebi10/LiveTranscribe-Android/actions/runs/42495705657)에서는 WIF 인증과 편집 생성·번들·APK·트랙 조회가 성공했고 등록 버전은 없었습니다. 따라서 이전 보고서의 `requires_first_console_upload`는 빈 목록에 대한 클라이언트 안내였으며 Google가 업로드 요청을 거절한 결과가 아닙니다. 현재 출력은 중립적인 `requires_initial_upload`를 사용합니다. 명시적인 `initialize` 실행 #42500075887에서 최초 AAB 업로드·검증·초안 커밋이 실제로 성공했습니다. 이후 일반 작업은 인증된 등록 바이너리 조회 결과로 자동 판정합니다. App Signing 인증서·게시·실제 설치 검증은 이 판정과 별개입니다.

접근 진단이 HTTP 403·404로 실패하면 안전한 보고서에 상태 코드만 기록합니다. 이는 등록·권한·설정 검토의 근거이며, 해당 코드만으로 원인을 단정하지 않습니다. 최초 제출의 실패 보고서는 단계·HTTP 상태와 허용한 canonical 오류 상태만 기록합니다. 커밋 응답이나 재조회가 불확실하면 Console 확인 전 자동 재시도하지 않습니다. 보고서에는 토큰·원문 응답·서명키를 포함하지 않습니다. 최초 제출도 App Signing·약관 동의·키 교체 API를 호출하지 않습니다.

최초 제출 실행 #42497815200은 AAB 업로드·해시 확인·내부 초안 설정·검증을 통과했지만 최종 커밋에서 HTTP 400으로 중단됐습니다. 이후 [실행 #42500075887](https://github.com/hebi10/LiveTranscribe-Android/actions/runs/42500075887)은 새 inventory의 빈 상태를 확인하고 코드 14를 제출했습니다. 정확히 알려진 심사 보류 파라미터 금지 응답을 확인한 경우에만 같은 편집에서 해당 파라미터를 제외해 한 번 재시도했고, 커밋과 새 편집의 번들 해시·내부 초안 재조회까지 성공했습니다. 결과는 `initial_draft_committed_and_verified`, `reviewHoldParameterOmitted=true`이며 AAB SHA-256은 `515f1250fb1c3fd2d236dcb3a92021afa0374ee6905b97e68af3ccc60905da18`입니다. `ERROR_IF_IN_REVIEW`는 유지하며 업로드·검증을 반복하지 않습니다. 다른 오류나 불확실한 응답은 재시도하지 않습니다.

이 예외에서 Google의 자동 심사 동작이 적용되면 Console에 대기 중인 다른 변경도 심사로 전송될 수 있습니다. [Google의 동시 작업 안내](https://developers.google.com/android-publisher/concurrency-considerations)에 명시된 동작입니다. 내부 바이너리는 계속 `draft`로만 제출되며, 이 파라미터 예외를 일반 배포·비공개 승격·스토어 변경에 적용하지 않습니다.

## 공식 근거

- https://support.google.com/googleplay/android-developer/answer/10787469
- https://developers.google.com/android-publisher/edits
- https://developers.google.com/android-publisher/api-ref/rest/v3/edits.bundles/upload
- https://developers.google.com/android-publisher/api-ref/rest/v3/edits/commit
- https://developer.android.com/guide/practices/page-sizes
- https://developer.android.com/develop/background-work/services/fgs/service-types
- https://support.google.com/googleplay/android-developer/answer/14094294
- https://support.google.com/googleplay/android-developer/answer/17594752
- https://huggingface.co/privacy
- https://huggingface.co/docs/hub/publisher-analytics
- https://docs.github.com/en/pages/getting-started-with-github-pages/what-is-github-pages#data-collection

## 현재 상태

2026-11-08: PR #16으로 소스·스토어 문구·검증 자동화를 main에 반영했습니다. Python 113개, Android 단위 테스트·Lint·arm64 APK·실제 APK 16KB 정렬과 API35 계측 검증을 통과했습니다. 공개 방침은 GitHub Pages로 배포합니다. 등록용 이미지는 실제 화면 4장과 기존 앱 아이콘·배너로 구성하며, 시각 검수에서 중복된 개인정보 화면 캡처는 제외했습니다.

| 단계 | 확인 상태 |
| --- | --- |
| Console 앱 생성 | 완료: 실시간 영상 번역 · `com.hebi.livetranslate` |
| 기본 Console 신고·스토어 설정 | 개인정보처리방침 URL·로그인 제한 없음·광고 없음·정부 앱 아님·금융 및 건강 기능 없음·도구 분류·문의 이메일 저장 완료 |
| 마지막 Console 대시보드 확인 | 12개 중 7개 완료 확인, 남은 5개는 콘텐츠 등급·대상 연령·Data Safety·판매자 상태·스토어 등록정보. API 제출 이후 화면은 별도 확인 필요 |
| 남은 Console 등록 | 대상 연령·콘텐츠 등급·판매자 상태·스토어 문구 및 이미지 미완료, Data Safety는 내부 전용 예외 범위에서 미제출 유지 |
| 신규 업로드 서명자 | 준비·인증서 일치 확인·main 전용 환경의 Secrets 등록·소유자 전용 백업 확인 완료 |
| 전용 서비스 계정·WIF | Cloud 구성·GitHub 변수 등록·이 앱에 한정된 Play 계정 활성화와 권한 확인 완료, 실제 WIF·API 조회 성공 |
| Actions API 접근 진단 | 2026-11-09 확인: 실행 #42495705657의 WIF·편집 생성·번들·APK·트랙 조회 성공, 등록 버전 없음 |
| 최초 서명 AAB 빌드 | [실행 #42490409646](https://github.com/hebi10/LiveTranscribe-Android/actions/runs/42490409646) 성공: `1.3.1` · code `14` · `com.hebi.livetranslate`, 업로드 인증서 고정 검증과 AAB·APK 16KB 정렬 검사 통과 |
| 릴리스 파일 보관 | 검증된 AAB·APK ZIP의 소유자 전용 보관 확인 완료 |
| 최초 AAB API 제출 | [실행 #42500075887](https://github.com/hebi10/LiveTranscribe-Android/actions/runs/42500075887) 성공: 코드 14 · internal draft 커밋과 새 편집의 번들 해시·트랙 재조회 통과. 아직 게시된 버전은 아님 |
| Play App Signing·게시 확인 | 설치용 앱 서명 인증서와 Console 게시 상태는 별도 확인 필요 |
| 일반 API 작업의 등록 확인 | 인증된 `inspect --require-binary` 결과를 실행 중에만 전달하도록 구성, 수동 초기화 변수 설정 없음 · 실제 실행 검증은 별도 |
| 내부 테스트 준비 | 본인 테스터 목록 저장 완료, `1.3.1 (14)` AAB가 API로 접수된 미게시 내부 초안 |
| 내부 테스트 | API상 코드 14 초안 접수 확인, 완료 릴리스 제출·Console 게시·설치 가능 여부 확인 전 |

확인된 내부 테스트 주소는 https://play.google.com/apps/internaltest/4701453452188240193 입니다. 주소 확보나 서명 빌드·API 조회 성공은 배포 완료를 의미하지 않습니다. 최초 AAB 초안 접수는 확인됐으며, 패키지·업로드 및 앱 서명 인증서 확인, 완료 릴리스 제출·게시와 실제 테스터 설치 확인을 순서대로 마무리해야 합니다. 일반 API 작업도 매 실행의 인증된 바이너리 존재 확인을 통과해야 하며, CLI 가드는 그대로 유지합니다.
