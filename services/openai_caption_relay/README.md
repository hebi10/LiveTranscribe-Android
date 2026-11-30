# LiveTranscribe OpenAI 자막 릴레이

Android 앱에서 시작한 세션의 PCM 오디오를 OpenAI에 스트리밍하고 자막 이벤트만 앱에 반환합니다. `translate`는 `gpt-realtime-translate`의 한국어 번역을, `transcribe`는 `gpt-live-transcribe`의 원문 음성 인식을 사용합니다. 한국어 번역 세션의 원문 언어는 OpenAI가 자동 감지합니다.

## 운영자 설치

Node.js 24 이상과 npm이 필요합니다. 프로덕션에서는 비권한 전용 서비스 계정으로 실행하고, 운영자가 관리하는 OpenAI 프로젝트의 전용 키를 서비스 비밀 저장소에서 `OPENAI_API_KEY`로 주입합니다. 사용자 휴대폰에는 이 키를 등록할 필요가 없습니다.

1. 서비스 디렉터리에서 `npm ci --ignore-scripts`로 잠금 파일에 기록된 의존성을 설치합니다.
2. `LT_RELAY_STATE_DIR`를 서비스 계정의 영속적인 전용 디렉터리로 설정합니다. POSIX 권한은 디렉터리 `0700`, DB 파일 `0600`입니다. 기본값은 서비스 계정 홈의 `.livetranscribe-relay`입니다. Windows에서 운영할 때는 해당 경로와 코드 출력 경로의 ACL을 같은 계정으로 제한합니다.
3. `npm start`로 릴레이를 실행합니다. 기본 리스닝 주소는 `127.0.0.1:8080`이고 `LT_RELAY_PORT`로 포트만 변경할 수 있습니다.
4. 같은 호스트의 TLS 역방향 프록시에서 `/v1/pair`와 WebSocket 업그레이드를 포함하는 `/v1/stream`을 연결합니다. WebSocket의 쿼리 파라미터와 `Authorization` 헤더를 보존하고, 앱에서 신뢰할 수 있는 인증서를 사용합니다. 프록시의 요청 본문·인증 헤더·WebSocket 메시지 기록과 캡처를 끕니다. 프록시의 WebSocket 제한 시간은 릴레이 세션보다 길게 설정합니다. 호스트의 릴레이 포트를 외부에 개방하지 않습니다. 프록시에서 내부 테스트 사용자 네트워크에 접근을 제한하고, 페어링 요청 빈도도 제한합니다.

## 기기 연결과 해제

운영자 쉘에서 릴레이와 같은 계정·상태 디렉터리로 실행합니다. 계정 ID는 내부에서 일관되게 관리하는 문자·숫자·`_.@-` 조합으로 지정합니다.

```sh
node cli.mjs issue tester-01 /operator/private/pair-tester-01.code
node cli.mjs revoke tester-01
```

`issue`는 아직 존재하지 않는 지정 파일에 코드를 쓰고 터미널에는 상태 문구만 표시합니다. 코드는 대소문자를 구분하는 16자리이며 10분 동안 한 번 사용할 수 있습니다. 사용한 코드는 30일 유효한 기기 토큰으로 교환됩니다. 같은 계정의 새 연결은 이전 기기 토큰을 대체합니다. `revoke`는 기기 토큰과 미사용 코드를 해제합니다. 앱에서 연결을 해제하면 현재 토큰과 그 토큰을 사용 중인 릴레이 세션이 종료됩니다.

## 앱과 릴레이의 계약

| 요청 | 입력 | 성공 응답 |
| --- | --- | --- |
| `POST /v1/pair` | JSON `{"code":"..."}` | HTTP 200과 `{"token":"..."}` |
| `DELETE /v1/pair` | `Authorization: Bearer <token>` | HTTP 204 |
| `WSS /v1/stream?task=translate\|transcribe&language=auto\|en\|ja` | 동일한 Bearer 헤더 | 준비 시 `{"type":"ready"}` |

앱은 준비 이벤트 이후 16kHz 모노 PCM16 리틀엔디언 오디오를 최대 6,400바이트의 짝수 길이 바이너리 프레임으로 보냅니다. 릴레이가 연속적으로 24kHz로 리샘플링합니다. `{"type":"finish"}`는 입력 종료를 알리고, 릴레이는 번역 3초 또는 음성 인식 8초의 여유 시간 안에서 남은 자막을 받습니다. 번역은 OpenAI의 종료 확인까지 기다립니다. 음성 인식은 릴레이가 음량과 무음 길이로 발화 경계를 나누고 각 발화를 명시적으로 확정합니다. 연속 오디오는 약 12초마다 나눕니다. 샘플 값이 모두 0인 구간은 발화로 확정하지 않습니다. 종료 시 남은 입력의 확정 응답과 모든 발화 ID의 처리 완료를 기다리며, 제한 시간 안에 확인을 받지 못하면 오류를 반환합니다.

- `{"type":"delta","text":"..."}`는 번역 자막입니다.
- `{"type":"delta","text":"...","id":"..."}`와 `{"type":"final","text":"...","id":"..."}`는 원문 자막 조각과 확정 자막입니다.
- `{"type":"closed"}`는 정상 종료입니다. `{"type":"error","code":"..."}`는 `auth` · `quota` · `connection` · `config` · `upstream` 중 하나입니다.

## 제한과 데이터

- 계정별 동시 세션 1개, 준비 후 경과 시간 기준 최대 30분, UTC 기준 일일 오디오 60분입니다. 전송된 무음도 오디오 사용량에 포함합니다. 자막 릴레이 인스턴스마다 동시 세션을 32개로 제한합니다.
- SQLite에는 해시된 계정 식별자, 해시된 페어링 코드와 기기 토큰, 만료·세션 임대·일일 사용량 정보만 남깁니다. 운영자 키는 서비스 환경에서만 읽습니다. 릴레이는 오디오나 자막을 디스크에 저장하거나 진단 로그에 쓰지 않습니다. OpenAI가 제공하는 데이터 보존 설정은 해당 API 프로젝트의 설정을 따릅니다.
- OpenAI 연결 대상은 두 공식 WebSocket 경로로 고정하고 리디렉션을 따르지 않습니다. 업스트림에는 계정의 해시를 `OpenAI-Safety-Identifier`로 보냅니다.
- `npm test`는 로컬 모의 업스트림에서 동작합니다. 실제 API 결제, 음성 인식 품질, 기기 연결, TLS 프록시는 별도 환경에서 확인해야 합니다.

[OpenAI 실시간 번역](https://developers.openai.com/api/docs/guides/realtime-translation) · [실시간 음성 인식](https://developers.openai.com/api/docs/guides/realtime-transcription) · [Realtime 이벤트](https://developers.openai.com/api/reference/resources/realtime/client-events) · [API 데이터 보존](https://developers.openai.com/api/docs/guides/your-data)
