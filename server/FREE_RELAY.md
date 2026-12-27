# 무료 온라인 자막과 만화 번역 중계

공개 음성 자막은 개인 키, 회원 가입, Play 판정 없이 이용합니다. 이용자별 시간·횟수 한도는 없습니다. 운영자가 제공사 사용료를 부담합니다. 만화 번역과 구버전 음성 자막은 별도의 Play Integrity 검증 경로를 유지합니다.

## 로컬 검증

저장소 루트에서 Python 3.12를 사용합니다. 아래는 PowerShell 예시입니다. 가상환경은 저장소 밖에 만듭니다.

```powershell
python -m venv ..\live-relay-venv
..\live-relay-venv\Scripts\python.exe -m pip install -r server/requirements-free-relay.txt
..\live-relay-venv\Scripts\python.exe -B -m unittest discover -s server -p "test_*.py" -v
..\live-relay-venv\Scripts\python.exe -B -m unittest discover -s scripts -p "test_billing*.py"
```

중계 테스트는 로컬 HTTP와 WebSocket을 실제로 열고 Google의 토큰 해독 응답과 OpenAI 서버를 모의합니다. 실키, 실기기, 외부 API 호출, 결제가 필요 없습니다. 두 번째 테스트에서는 중계가 재사용하는 기존 인증 코드의 회귀 여부를 확인합니다.

서버만 실행하려면 다음 명령을 사용합니다. 기본 수신 주소는 `127.0.0.1:8080`입니다. 공개 자막은 기본적으로 꺼져 있습니다. 운영자 키가 없으면 형식이 맞는 발급 요청에도 HTTP 424를 반환하며 Google이나 OpenAI를 호출하지 않습니다.

```powershell
..\live-relay-venv\Scripts\python.exe -B server/free_relay.py
```

## 운영 준비

중계 이미지 빌드에는 `server/Dockerfile.relay`를 사용합니다. 빌드 컨텍스트에는 이 파일과 아래 1번의 여섯 파일만 포함합니다. 컨테이너는 Cloud Run에서 주입한 `PORT`를 사용하며 루트 권한 없이 실행합니다. 같은 폴더의 다른 Dockerfile은 구매 검증용입니다.

내부 테스트용 서명 빌드는 GitHub의 `google-play` 환경 변수 `CAPTION_RELAY_ORIGIN`과 `PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER`가 모두 필요합니다. 값이 누락되면 서명 작업에서 빌드를 중단합니다. 개발용 디버그 빌드에서는 설정을 생략하고 오프라인 기능과 미리보기를 검증할 수 있습니다.

1. `server/`의 `free_relay.py`, `free_protocol.py`, `comic_protocol.py`, `billing_gateway.py`, `billing_verify.py`, `requirements-free-relay.txt`를 함께 준비합니다. 기존 모듈에서는 Play Integrity 해독과 판정, 부하 제한 설정만 사용합니다. 구매 검증 서비스, 지갑, Firebase 계정은 연결하지 않습니다.
2. [Google 표준 요청 가이드](https://developer.android.com/google/play/integrity/standard)에 따라 앱과 연결된 Cloud 프로젝트에서 Play Integrity API를 준비합니다. 서버 전용 서비스 계정이 Google 메타데이터 서버에서 `playintegrity` 범위의 액세스 토큰을 얻을 수 있어야 합니다. 일반 로컬 환경에는 이 인증 경로가 없습니다.
3. `OPENAI_API_KEY`는 서버 실행 환경에만 비밀 관리 서비스를 통해 주입합니다. 앱, Gradle, 저장소, 이미지, 시작 명령에 키를 넣지 않습니다. [실시간 전사](https://developers.openai.com/api/docs/guides/realtime-transcription)와 [실시간 번역](https://developers.openai.com/api/docs/guides/realtime-translation)의 모델 접근 권한과 운영 비용을 각각 점검합니다.
4. **인스턴스 1개, 프로세스 1개**로 실행합니다. 메모리에만 보관하는 일회용 연결권과 중복 사용 방지 상태는 재시작 시 사라집니다. 별도 공유 저장소와 원자적 사용 처리를 마련하기 전에는 여러 인스턴스나 리비전에 요청을 분산하지 않습니다.
5. 외부 요청은 HTTPS와 WSS 종단을 통해서만 받습니다. 필요 시 격리된 내부망에서 `RELAY_BIND`와 `PORT`를 지정합니다. 프록시가 WebSocket 업그레이드, 최대 16,384자 인증 헤더, 26 KiB 프레임을 처리하도록 확인합니다. IP별 연결·요청 수, 헤더 수신 시간, 비용 알림을 별도 관리합니다.
6. Android 빌드에는 공개 HTTPS 원점 `CAPTION_RELAY_ORIGIN`과 연결된 프로젝트 번호 `PLAY_INTEGRITY_CLOUD_PROJECT_NUMBER`만 설정합니다. 원점은 경로·포트·인증 정보가 없는 HTTPS 도메인입니다. 기존 `/v1/free` 경로는 [앱·기기 판정](https://developer.android.com/google/play/integrity/verdicts)에서 Play가 인식하고 사용 권한을 확인한 `com.hebi.livetranslate`와 `MEETS_DEVICE_INTEGRITY` 기기만 허용합니다.
7. 새 앱보다 먼저 중계 서버를 배포합니다. 기존 비밀 참조·서비스 계정·네트워크 설정을 유지한 채 `PUBLIC_CAPTIONS_ENABLED=1`을 지정한 리비전에서만 공개 주소를 제공합니다. 공개 주소는 앱 밖에서도 호출될 수 있으므로 사용량과 제공사 청구액을 모니터링합니다. 활성화 전에는 새 주소가 404를 반환합니다. 새 앱은 이때 개인 키나 Play 인증으로 자동 전환하지 않습니다.

중계는 원본 음성, 자막, 말풍선 원문과 번역문을 파일이나 캐시에 저장하지 않습니다. 접근 로그와 프레임워크 로그를 끄며, 프록시·관측 도구에서도 본문, 인증 헤더, 설치 식별자, 음성, 자막, 오류 원문을 수집하지 않도록 별도로 설정해야 합니다. 제공사의 데이터 보관 조건은 별도 확인 대상입니다.

## 앱과 서버의 통신

### 공개 음성 자막

- `POST /v1/public/ticket`은 아래의 음성 요청과 같은 네 필드만 받습니다. 개인 키와 Play 증명은 보내지 않습니다. 연결권 발급 자체는 OpenAI를 호출하지 않습니다.
- `GET /v1/public/stream`의 WebSocket 연결에는 같은 프로세스의 임시 설치 ID와 발급 후 30초 이내의 일회용 연결권이 필요합니다. 검증된 설정과 허용된 음성 이벤트만 처리합니다. 만화·결제·구버전 연결권과 섞어 쓸 수 없습니다.
- 공개 경로의 중복 검사와 발급 부하 보호는 기존 경로에서 분리합니다. 각 경로의 서버 처리 한도는 분당 발급 시도 60회이며 전체 동시 처리 용량은 32개입니다. 공개 경로가 혼잡하면 일시 오류 503을 반환해 앱이 간격을 두고 다시 연결합니다. 제공사의 실제 사용량 한도 오류는 재시도하지 않습니다.
- 배포 후 공개 경로의 정상 발급과 한 번만 가능한 연결, 기존 경로의 증명 없는 요청 거부를 확인합니다. 자막 확인에는 별도로 동의받은 재생 음성을 사용합니다. 장애 시 단일 이전 리비전으로 트래픽을 복원합니다. 공개 경로를 끄면 새 앱의 공용 음성 자막도 중단됩니다.

### 기존 버전의 Play 인증 경로

- 음성 연결권 발급 거절은 403과 기존 `relay_auth` 응답을 유지합니다. `X-Relay-Recovery`에는 `app`(설치), `account`(라이선스), `device`(기기), `refresh`(시간·판정 누락 등), `request`(요청 불일치·재사용 등) 중 한 값만 담습니다. 진단 출력은 `ticket_denied`와 이 분류만 허용합니다. 원문·인증 응답·해시·식별자를 기록하지 않습니다.
- 앱은 일시적 판정 실패 또는 기존 서버의 분류 없는 403에 한해 새 발급기·nonce·증명으로 한 번만 다시 요청합니다. 대기 지시가 있거나 명시적인 설치·계정·기기·요청 거절이면 자동 재요청하지 않습니다. 거절 후 Google Play 자체 복구용 응답은 앱 메모리에만 최대 90초 동안 한 번 사용할 수 있습니다. 복구 후 사용자가 자막을 다시 시작하고 검증에 성공해야 음성을 전송합니다.
- `POST /v1/free/ticket`은 1,024바이트 이내 UTF-8 JSON과 단일 `X-Play-Integrity` 헤더를 받습니다. `task`는 `transcribe` 또는 `translate`, `language`는 `auto`, `en`, `ja`입니다. `installation`과 매 요청마다 바꾸는 `nonce`는 소문자 UUID v4입니다. 현재 앱의 설치 식별자는 프로세스를 다시 시작하면 바뀝니다.
- Play Integrity의 `requestHash`는 UTF-8 접두사 `livetranscribe-free-v1\nPOST\n/v1/free/ticket\n`과 전송한 본문 바이트를 그대로 이어 SHA-256으로 계산한 소문자 hex입니다. 검증에는 요청 시각, 패키지, 해시, 앱·기기 판정을 모두 사용합니다. 증명 지문과 승인한 nonce의 재사용은 150초간 차단합니다.
- 성공 응답에는 `ticket` 하나만 담습니다. 32바이트 난수에서 만든 43자 URL-safe 값이며 유효시간은 발급 후 30초입니다. `/v1/free/stream`의 WSS 업그레이드에 `Authorization: Bearer <ticket>`과 같은 `X-Installation-Id`를 보냅니다. 한 번 사용한 연결권은 복원하지 않습니다. 재접속 시 새 증명과 연결권을 발급받습니다.

### 두 음성 경로의 공통 규칙

- 첫 5초 안에 앱의 `session.update`가 승인된 작업과 일치해야 합니다. 같은 경로와 식별자로 재접속하면 새 설정을 확인한 후 이전 양방향 전송을 종료하고 제공사와 새 연결을 맺습니다. 이전 연결은 종료 코드 1008로 자동 재시도를 막습니다. 이전 음성은 재전송하지 않습니다.
- 전사는 `gpt-live-transcribe` 모델을 사용합니다. 앱의 `language` 힌트는 제공사의 `languages` 배열로 변환하며 자동 감지 시 생략합니다. 번역은 `gpt-realtime-translate`의 한국어 출력으로 고정합니다. 실제 입력은 `session.updated` 후 24 kHz, 모노, 리틀엔디언 PCM16을 Base64로 보냅니다. 전사의 commit·clear와 번역의 close 외 임의 명령을 허용하지 않습니다.
- 한국어 번역의 [자막 이벤트](https://developers.openai.com/api/reference/resources/realtime/translation-server-events/)에는 `type`, `delta`와 선택적인 프레임 위치 `elapsed_ms`만 전달합니다. 위치는 0부터 2,147,483,647까지의 정수만 허용하고, 없거나 잘못된 경우에도 본문은 보존합니다. 같은 위치의 여러 조각은 순서대로 이어 붙입니다. 앱은 이 값으로 지연 추세를 추정하며 개별 단어의 발화 시각으로 사용하지 않습니다. 기존 앱은 추가 필드를 무시하고 새 앱은 이전 중계와도 통신하지만 자동 동기화에는 시각을 전달하는 중계 배포가 필요합니다.
- 동시 설치 식별자는 32개, 증명 해독 시도는 프로세스당 분당 60회와 동시 8건으로 제한합니다. 프레임당 PCM은 최대 9,600바이트입니다. 초당 48,000바이트와 128개 이벤트를 기준으로 각각 2초분의 일시적인 지연을 허용합니다. 전사는 앱의 12초 단위 분할을 고려해 13초 안에 한 구간을 정리합니다. 30초간 입력이 없는 소켓을 종료합니다. 정상적인 연속 입력에는 총 이용 시간 상한이 없습니다. 프록시와 제공사의 연결 제한은 별도로 적용될 수 있습니다.

### 만화 말풍선 번역

사용자가 동의하면 앱이 기기에서 글자를 인식하고 번역할 대사만 보냅니다. 화면에 대사가 많으면 요청별 한도에 맞춰 순서대로 보냅니다. 긴 대사는 가급적 문장 또는 단어 경계에서 나누고, 모든 조각을 번역한 뒤 원래 위치에 표시합니다. 다음 묶음을 기다리는 동안에도 앞서 번역한 대사는 화면에 남습니다. 스크롤하면 이전 화면의 남은 요청을 취소합니다.

`POST /v1/free/comic`은 UTF-8 JSON 본문 최대 8 KiB와 단일 `X-Play-Integrity` 헤더를 받습니다. 별도 연결권이나 WebSocket은 사용하지 않습니다. 허용하는 필드는 다음 예시의 네 가지뿐입니다.

```json
{"installation":"12345678-1234-4123-8abc-0123456789ab","nonce":"87654321-4321-4321-bcde-9876543210ab","source":"ja","texts":["行こう！","待って。"]}
```

- `installation`, `nonce`는 자막과 같은 소문자 UUID v4입니다. 요청마다 새 `nonce`를 생성합니다. `requestHash`는 UTF-8 접두사 `livetranscribe-free-v1\nPOST\n/v1/free/comic\n`과 전송 본문 바이트를 이어 SHA-256으로 계산한 소문자 hex입니다. 위 예시를 줄바꿈 없이 보내면 `d62acb446f4d788314da43a8ef895edef38c31854be844b2918881b670ff1f7a`가 됩니다.
- `source`는 일본어 `ja`, 영어 `en`, 중국어 `zh` 중 하나입니다. `texts`는 비어 있지 않은 문자열 1~12개로 구성합니다. Android 문자열 길이와 같은 UTF-16 코드 단위로 각 180자, 합계 1,200자까지 받습니다. 이미지, 좌표, 모델 설정, 추가 필드, 중복 키는 허용하지 않습니다.
- 성공 응답은 `{"translations":["가자!","잠깐만."]}`처럼 원문 순서대로 한 항목당 최대 360자의 한국어 번역만 담습니다. 말풍선 번호가 빠지거나 순서가 다르면 전체 응답을 거부합니다. 제공사의 거절·미완료·오류 응답도 앱에 그대로 전달하지 않습니다.
- 자막과 만화는 증명과 nonce의 150초 재사용 차단, 분당 60회·동시 8건의 증명 해독 제한, 동시 설치 식별자 32개 한도를 공유합니다. 같은 설치 식별자로 자막을 사용 중이거나 번역이 진행 중이면 추가 번역을 거부합니다. 본문 수신은 4초, 증명 해독은 12초, 제공사 요청은 연결 4초를 포함해 12초로 제한합니다. 중계는 자동 재시도하지 않습니다. 같은 설치의 이전 만화 번역이 처리 중일 때만 429에 `X-Relay-Recovery: page_busy`를 붙입니다. 앱은 이 표시가 있고 대기 지시가 없을 때만 현재 화면을 한 번 다시 요청합니다. 같은 화면을 다시 인식했을 때의 중복 요청은 앱에서 걸러야 합니다.

중계는 요청 한 건마다 기존 운영자 키로 [GPT-6 Luna](https://developers.openai.com/api/docs/models/gpt-6-luna)의 Responses API를 한 번 호출합니다. 짧은 대사 번역에는 `reasoning.effort=none`을 사용합니다. 원문은 사용자 메시지에만 넣고, 대화 속 명령도 번역할 대사로 취급하도록 고정 지시를 사용합니다. [구조화된 출력](https://developers.openai.com/api/docs/guides/structured-outputs)에는 서버가 지정한 말풍선 번호만 허용합니다. 출력 한도는 2,048토큰이며 제공사 응답은 최대 64 KiB까지 읽습니다. 모델 권한과 처리 시간, 실제 대사 번역 품질은 승인된 환경에서 별도로 검증합니다.

OpenAI에 화면 캡처, 원본 설치 식별자, nonce, Play 증명을 보내지 않습니다. 설치 식별자를 해시해 [안전 식별자](https://developers.openai.com/api/docs/guides/safety-best-practices)로 사용합니다. `store=false`를 유지하고 [프롬프트 캐시](https://developers.openai.com/api/docs/guides/prompt-caching)는 `prompt_cache_options.mode=explicit`으로 설정합니다. 캐시 지점을 지정하지 않아 대사를 캐시에 쓰지 않습니다. 제공사의 남용 감시 등 별도 보관 조건은 [데이터 제어 정책](https://developers.openai.com/api/docs/guides/your-data)과 운영 계정 설정을 확인합니다.

## 장애 확인

오류 응답은 `{"type":"error","error":{"code":"relay_config"}}`와 같은 형식입니다. 제공사의 메시지 원문이나 합성 오디오를 앱에 전달하지 않습니다.

| 코드 | 점검 항목 |
|---|---|
| `relay_config` | 요청 형식, 운영자 키 누락·거부, 모델 설정, 오디오 규격 |
| `relay_auth` | Play 앱·기기 판정, 요청 해시, 연결권 만료·재사용, 식별자 불일치 |
| `relay_quota` | 처리량·동시 연결 수, 제공사 한도, 제공사의 재시도 대기 지시 |
| `relay_connection` | 네트워크 단절, 입력 중단, 시간 초과 |
| `relay_server` | 인증 서비스 또는 제공사 일시 장애 |
| `relay_upstream` | 예상하지 못한 제공사 응답이나 처리 실패 |

실환경에서는 별도 승인 후 Play 인증 실기기로 전사·번역, 망 전환, 동의 철회, 장시간 연결, 비용과 로그 비수집 여부를 확인합니다. 로컬 모의 테스트 결과만으로 운영 준비나 배포가 완료되지는 않습니다.
