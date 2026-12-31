# 배포 전 화면 검사

UI 관련 PR은 API 35의 휴대폰·160% 확대·폴드 외부/내부 상태와 기존 API 29·36 검사를 실행한다. 스토어 캡처 전용 테스트는 자체 변경 PR에서 확인한다. 통합 후 같은 main SHA에서 전체 UI-GAP-07, Play current UI captures, Android responsive UI QA의 성공이 필요하다. 경로 필터로 생략된 경우 서명 전 해당 수동 검사만 실행한다. 다른 SHA, 진행 중, 실패, PR 전용 결과는 대체할 수 없다.

빌드, 내부 제출, 비공개 승격 모두 실제 KST 날짜와 소문자 영문·숫자·하이픈 2~48자의 식별자를 쓴다. 예시 2026-12-31-live-01.

내부 제출 실패 시 play-release.json의 stage, httpStatus, apiStatus, reason을 확인한다. commit 또는 readback 실패 시 현재 내부 버전과 번들 해시를 새 조회로 대조한다. 일치하더라도 실행을 성공으로 바꾸지 않는다. 게시 상태를 확인하기 전까지 다시 제출하지 않는다. 이전 버전 전용 자동 승격 4개는 Git 이력에 보존한다.
