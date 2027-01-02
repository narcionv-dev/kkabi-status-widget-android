# kkabi-status-widget-android

S26 Ultra용 초경량 홈 화면 상태 위젯 앱(APK). `narcionv-dev/kkabi-remote-web`의 `GET /metrics` JSON을 읽어
S21(Termux) 상태와 시간대별 뉴스·일정 문구를 보여 준다. 순수 Kotlin + XML View(Compose·AndroidX 없음), 권한 `INTERNET` 하나.

## 지금 상태 — 골격(까비 작성)

| 영역 | 상태 | 담당 |
| --- | --- | --- |
| 저장소·Gradle 골격(minSdk 26 / targetSdk 35, 순수 Kotlin, `INTERNET`만) | 완료 | 까비 |
| 데이터 계층 — `MetricsModels.kt` · `MetricsParser.kt` · `MetricsRepository.kt` | 완료 | 까비 |
| 최소 설정 화면 `MainActivity.kt` (Worker 주소·토큰 입력/저장/새로고침) | 완료 | 까비 |
| CI 정의 (테스트 + debug APK + aapt2 badging) | `ci/ci.yml`에 준비 — `.github/workflows/ci.yml`로 push는 GitHub App `workflows` 권한 없어 보류 | 까비 → 워크플로 권한 있는 경로로 등록 |
| 최소 단위 테스트 `MetricsParserTest.kt` | 골격만 | 까비 → 보강 S21 |
| 홈 화면 위젯 `StatusWidgetProvider.kt` · `res/layout/widget_status.xml` · 런처 아이콘 | **미구현 (남김)** | 까바님 측 |
| 추가 단위 테스트 보강 · README 상세 설정 가이드 | **미작성 (남김)** | S21 Termux |

## `GET /metrics` 계약 (kkabi-remote-web `main` `ad22243`, PR #96 기준)

- 요청: `GET {Worker}/metrics`, 헤더 `Authorization: Bearer <METRICS_READ_TOKEN>` (미설정 시 `RELAY_TOKEN`), `Accept: application/json`.
  토큰은 URL 쿼리에 넣지 않는다.
- 응답 최상위 8필드 고정: `updated_at`(ISO 8601 KST) · `slot` · `device` · `worker` · `queue` · `flags` · `ai` · `ticker`.
  - `device`: `battery_pct` · `charging` · `temp_c` (null 가능)
  - `worker`: `rss_mb` · `disk_free_mb` · `log_bytes` · `interval_seconds` (null 가능)
  - `queue`: `open` · `running` · `done` · `failed` (정수)
  - `flags`: `{이름: true|false|정수}` (bool/int만, 최대 32개)
  - `ai`: `provider`(null 가능) · `configured` · `groq` · `openrouter`
  - `ticker`: `morning`·`day`·`evening`·`night` 각각 `{title, news, schedule, note}` (빈 문자열 가능)
  - 선택 2필드(생략·null 허용, `kkabi-remote-web` `d616de7` PR #105 기준 · 기존 8필드 서버와 하위 호환):
    - `news_status`: `{date: "YYYY-MM-DD"|null, issue: 0~99999|null, state: "published"|"pr_open"|"draft"|"pending"|"unknown", pr: 1~999999|null}` — 주니어 신문 오늘 발행 상태
    - `gh_status`: `{open_prs, ci_ok, ci_fail, ci_pending: 0~1000|null}` — 열린 PR 수 · 최근 CI 결론(성공/실패/대기) 요약
    - 위젯은 아래 `신문 ✓ 1/1 · 366호` / `PR 1 · CI ✓3 …1` 처럼 한 줄 상태 스트립으로 보여 주고, 값이 `null` 이면 그 부분(둘 다 없으면 줄 전체)을 숨긴다.
  - `ticker.<slot>.schedule` 이 한 줄이면 ` | `(오늘/내일) → ` · `(개별 항목) 순으로 나눠 줄바꿈으로 표시한다(`/dinner/` 자동 휴무표 형식). 기존 `\n` 줄바꿈 형식도 그대로 호환.
- 오류: 토큰 틀림 `401 {"ok":false,"error":"unauthorized"}`, 아직 지표 없음 `404 {"ok":false,"error":"not_found",...}`, 저장소 오류 `503`.
- KST 시간대 슬롯 경계는 서버 `status_metrics.py slot_for_hour` 와 같다: `morning` 06~11 · `day` 11~19 · `evening` 19~24 · `night` 00~06.
- 상태 판정(앱): `updated_at` 이 30분 이내 `ONLINE`, 3시간 이내 `STALE`, 그 밖/없음 `OFFLINE`.

## 모듈

- `app/src/main/java/com/kkabi/statuswidget/MetricsModels.kt` — payload·슬롯·상태·결과 모델
- `MetricsParser.kt` — `org.json` 방어적 파싱, KST 슬롯 선택(`slotForHour`/`slotForEpochMillis`/`tickerSummary`), 상태 판정(`statusFor`), URL 정규화(`normalizeMetricsUrl`)
- `MetricsRepository.kt` — `HttpURLConnection`(timeout 8초, `Bearer`), `MODE_PRIVATE` SharedPreferences(`base_url`·`read_token`·`last_json`·`last_fetched_at`·`last_error`), 한글 오류 메시지
- `MetricsFetcher.kt` — 요청 1회 실행 + `UnknownHostException`·`SocketTimeoutException` 이면 1.5초·3초 간격으로 **최대 2회** 재시도(총 3회, v0.2.7). HTTP 응답 코드(401·403·404·5xx)는 재시도하지 않는다. 모두 실패하면 `일시적 DNS 지연 — 잠시 후 다시 시도하세요` / `연결 시간 초과 — 잠시 후 다시 시도하세요`
- `MainActivity.kt` — 다크 테마 설정·미리보기 화면(스크롤)
- `UpdateConfirmActivity.kt` · `WidgetUpdateClient.kt` (v0.2.5) — 위젯 헤더 `↑` 버튼으로 `POST /widget/update-apply` 고정 명령 요청(확인창 후 1회, 선택 입력 `RELAY_TOKEN` 필요 · 60초 쿨다운)
- `SubwayModels.kt` · `SubwayParser.kt` · `SubwayFetcher.kt` · `SubwayRepository.kt` (v0.2.6) — 서울 열린데이터광장 `realtimePosition`(실시간 열차 위치)로 출퇴근 지하철 한 줄 스트립
  - 출근 `창동→명동` = `updnLine == "1"`(하행), 퇴근 `명동→창동` = `updnLine == "0"`(상행). 자동 전환(v0.2.9): `08:30~09:59` 출근 · `10:00~20:29` 숨김 · `20:30~21:59` 퇴근 · `22:00~08:29` 숨김(KST)
  - v0.2.9 야간 숨김: 자동 모드는 `22:00~08:29`에도 지하철 스트립 `View.GONE` + 지하철 API 호출 생략(사유 `야간 숨김 (22:00~08:29)`)
  - v0.2.8 근무시간·휴무 필터: 자동 모드는 `10:00~20:29` 지하철 스트립 `View.GONE` + 지하철 API 호출 생략. `/metrics` ticker 의 `/dinner/` 휴무 일정에서 `오늘(...)` 블록만 파싱해 설정의 `본인 이름(휴무 확인용, 기본 "")` 과 정확 토큰 일치하면 하루 종일 숨김(`내일(...)` 블록은 절대 포함 안 함 · 부분 문자열 오탐 방지). 수동 `출근`/`퇴근` 고정 모드는 시간·휴무와 무관하게 항상 표시·갱신. 설정 미리보기에 숨김 사유(`근무시간 중 숨김 (10:00~20:29)` / `야간 숨김 (22:00~08:29)` / `오늘 휴무로 숨김`) 표시
  - 4호선 실제 정거장 순서로 승차역까지 `N전` 계산 + `trainSttus`(`0` 진입 · `1` 도착 · `2` 출발 · `3` 전역출발), 종착역 `statnTnm` 이 목적지까지 닿지 않는 열차는 제외
  - 위젯 한 줄 예: `🚇 창동→명동 · 노원 출발(1전) · 상계(2전)` · 키가 비면 `🚇 지하철: 설정에서 서울 API 키 입력`(네트워크 호출 없음)
  - API 키는 설정 화면 `textPassword` 입력 → `MODE_PRIVATE` SharedPreferences, DNS/타임아웃 1회 재시도, 실패 시 캐시 유지 + `⚠`
  - v0.2.7: 서울 API 는 HTTPS 타임아웃·HTTP 200 이 확인되어 `http://swopenapi.seoul.go.kr` 를 쓴다. `res/xml/network_security_config.xml` 이 이 도메인 하나만 평문 HTTP 로 허용하고 나머지 도메인은 HTTPS 전용(`usesCleartextTraffic="false"` 유지)
- 위젯 하단 경고 배지(v0.2.7) — 마지막 정상 지표(`last_fetched_at`)가 1시간 이내면 백그라운드 자동 갱신의 1회 일시적 DNS·타임아웃 실패는 숨긴다. 연속 2회 이상 실패 또는 수동 `↻` 새로고침 실패는 즉시 표시(`shouldShowWidgetError` / `MetricsRepository.visibleError`)
- 위젯 `↻` 새로고침(v0.2.8) — 백그라운드 BroadcastReceiver(`goAsync`) 대신 투명 `WidgetRefreshActivity`(`exported=false` · `noHistory=true` · `excludeFromRecents=true` · 별도 `taskAffinity` · `Theme.Translucent.NoTitleBar`, 8초 안에 `finish()`)를 잠깐 띄워 포그라운드 상태에서 `WidgetRefreshRunner.refreshBlocking(manual = true)` 를 실행한다. Samsung One UI 백그라운드 DNS·네트워크 제한으로 `↻` 탭 시 `UnknownHostException` 이 나던 문제 수정. 권한은 `INTERNET` 하나만 유지

## 빌드

```bash
./gradlew testDebugUnitTest assembleDebug
```

CI 정의는 `ci/ci.yml`에 준비돼 있다. `.github/workflows/ci.yml`로 옮겨 push하면 push/PR마다 JDK 17 + Android SDK 35 + Gradle 8.9로
같은 명령을 돌리고 `app/build/outputs/apk/debug/app-debug.apk`를 아티팩트로 올린다.
(까비의 GitHub App 토큰에는 `workflows` 권한이 없어 워크플로 파일 push가 거절됨 — GitHub 웹 UI나 권한 있는 토큰으로 등록 필요.)

로컬 검증(2027-01-01, JDK 17 + Android SDK 35 + Gradle 8.9): `testDebugUnitTest` 8/8 통과, `assembleDebug` 성공
(APK 849,664바이트, `com.kkabi.statuswidget` 0.1.0-skeleton, 권한 `INTERNET`만, minSdk 26 / targetSdk 35).
