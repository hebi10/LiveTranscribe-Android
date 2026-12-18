# 개인정보 보호 및 빌드 검증 — LIVE-005

## 온라인 자막 경계

- 기기는 세션마다 동의와 오디오 권한을 확인합니다. 자막 서버가 발급한 일회용 연결권으로만 WSS 전송을 시작합니다. 원문과 번역은 메모리에서 처리하며, 선택한 경우에만 확정된 번역 기록을 기기에 저장합니다. 기존 기기 기록과 용어집을 서버에 동기화하지 않습니다.
- Firebase 인증과 구매 검증은 오디오 경로에서 분리합니다. 운영 전 계정 삭제 처리 기한과 보관 근거, 수탁자와 국외 이전 고지, 문의·삭제 요청 페이지를 점검합니다. [지갑 구성](server/WALLET.md)과 [중계 구성](server/RELAY.md)을 함께 확인합니다.
- 음성·자막과 자격 증명이 로그·광고·결제 요청에 섞이지 않는지 확인합니다. 네트워크 사용은 승인한 목적과 도메인으로 제한합니다. 실제 SDK 통신과 OS 동작은 별도 실기기 확인 대상입니다.


## 빌드와 서명

일반 push/PR 빌드는 비밀 값 없이 검사하며 **TEST-ONLY debug** APK만 만듭니다. 이 APK의 패키지 ID는 `com.hebi.livetranslate.debug`이고 버전 이름에는 `-test-only`가 붙습니다. 정식 앱 업데이트에 사용하는 아티팩트가 아닙니다.

`main`에서 `workflow_dispatch`의 `publish_preview=true`를 선택하면, 검사에 통과한 같은 실행의 TEST-ONLY debug 아티팩트를 `v1.3.0-preview` GitHub prerelease로 게시할 수 있습니다. 공개 파일 이름은 `LiveTranslate-v1.3.0-arm64-preview-separate.apk`이며 SHA-256 파일을 함께 첨부합니다. 게시 작업만 `contents: write` 권한과 표준 GitHub 작업 토큰을 사용합니다. 일반 빌드와 PR 작업은 계속 읽기 권한이며, 별도 개인 키나 서명 secret을 프리뷰에 제공하지 않습니다.

이 프리뷰는 별도 설치용이며 운영 결제 및 온라인 자막을 사용할 수 없습니다.

게시 작업은 `main`에서 명시적으로 요청하고 일반 빌드가 통과해야 실행됩니다. `v1.3.0-preview` 태그는 현재 실행의 commit에 새로 만들며, 같은 태그가 이미 있으면 실패합니다. 기존 태그나 릴리스·첨부 파일을 덮어쓰지 않습니다. 태그 생성 후 게시 자체가 실패한 경우에도 다음 실행은 기존 태그를 자동 재사용하지 않습니다.

서명된 APK는 `main`에서 `workflow_dispatch`의 `build_release=true`로 명시적으로 요청해야 합니다. 별도 `signed-release` 작업은 일반 빌드 검사가 통과한 뒤 `release-signing` GitHub Environment의 기존 키 설정을 사용합니다. PR과 fork PR 작업에는 서명 비밀 값을 연결하지 않습니다. 필수 값이 없으면 실패하며 debug 키나 새 키로 대체하지 않습니다.

설정할 때는 다음 순서를 따릅니다.

1. **이전에 배포한 앱의 원래 개인 키와 인증서를 확보합니다.** 기존 APK에 `apksigner verify --print-certs previous.apk`를 실행해 서명 인증서 SHA-256을 확인합니다. 인증서 지문은 APK 파일이나 keystore 파일 자체의 SHA-256과 다릅니다. 기존 preview APK의 서명자는 이 작업에서 확인하지 않았습니다.
2. GitHub에 `release-signing` Environment를 만들고 배포 브랜치를 `main`으로 제한합니다. 키를 제공하기 전에 필요한 승인자와 보호 규칙을 설정합니다. 실제 보호 규칙은 저장소 관리자가 설정해야 하며 YAML만으로 강제되지 않습니다.
3. 해당 Environment에 아래 다섯 secret을 등록합니다. 원래 keystore의 base64 변환 값은 안전한 로컬 경로에서 준비해 로그나 저장소에 남기지 않습니다.

| Environment secret | 값 |
| --- | --- |
| `ANDROID_RELEASE_KEYSTORE_BASE64` | 기존 배포 키를 담은 keystore의 base64 |
| `ANDROID_RELEASE_STORE_PASSWORD` | 해당 keystore 암호 |
| `ANDROID_RELEASE_KEY_ALIAS` | 기존 배포 키의 alias |
| `ANDROID_RELEASE_KEY_PASSWORD` | 해당 개인 키의 암호 |
| `ANDROID_RELEASE_CERT_SHA256` | 기존 배포 APK 서명 인증서의 SHA-256 지문 |

4. `main`에서 서명 빌드를 요청합니다. 임시 keystore는 제한된 권한으로 새로 생성한 임시 파일에만 복원하고 기존 파일을 덮어쓰지 않습니다. `keytool`로 keystore 인증서를 확인하고, Gradle 서명 후 `apksigner`로 APK 서명과 같은 인증서 지문을 다시 확인한 경우에만 아티팩트를 업로드합니다. 임시 keystore는 성공·실패와 관계없이 정리합니다.
5. 업데이트 전에 기존 설치와 패키지 ID·서명 인증서가 같고 새 APK의 `versionCode`가 더 높은지 확인합니다. 서명 검증만으로 실기기 업데이트 성공이 증명되지는 않습니다.

원래 개인 키를 보유하지 않았다면 새 무작위 키를 만들어도 기존 설치의 정상 업데이트를 만들 수 없습니다. 인증서만으로 개인 키를 복구할 수도 없습니다. 이 변경은 키를 생성하거나 GitHub secret/보호 규칙을 실제로 등록하지 않습니다.

## 검증 방법과 미검증 범위

운영 배포와 실결제는 이 검증 절차에 포함하지 않습니다.

1. `python scripts/audit_privacy.py`와 `python -m unittest discover -s scripts -p 'test_*.py'`를 실행합니다.
2. `testDebugUnitTest`, `lintDebug`, `assembleDebug`를 실행합니다. 서명 설정을 제공한 명시적 릴리스에서는 `lintRelease`, `assembleRelease`를 실행합니다.
3. APK 권한과 `scripts/verify_apk_assets.py`로 로컬 AI 모델·라이브러리 미포함을 확인합니다. 네이티브 파일이 있으면 16KB 정렬을 검사하고 서명 검증도 유지합니다.
4. 서버 모의 테스트와 별개로 승인된 내부 테스트에서 라이선스 구매, 중복·재실행·환불, 일시정지, 중단, 잔액 소진 및 기존 기록 보존을 확인합니다.
5. 영어·일본어 음원별로 인식 후 번역 지연과 누락을 측정하고 사용량과 공급사 비용을 대조합니다.
