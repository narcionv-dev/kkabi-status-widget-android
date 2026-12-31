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
- 오류: 토큰 틀림 `401 {"ok":false,"error":"unauthorized"}`, 아직 지표 없음 `404 {"ok":false,"error":"not_found",...}`, 저장소 오류 `503`.
- KST 시간대 슬롯 경계는 서버 `status_metrics.py slot_for_hour` 와 같다: `morning` 06~11 · `day` 11~19 · `evening` 19~24 · `night` 00~06.
- 상태 판정(앱): `updated_at` 이 30분 이내 `ONLINE`, 3시간 이내 `STALE`, 그 밖/없음 `OFFLINE`.

## 모듈

- `app/src/main/java/com/kkabi/statuswidget/MetricsModels.kt` — payload·슬롯·상태·결과 모델
- `MetricsParser.kt` — `org.json` 방어적 파싱, KST 슬롯 선택(`slotForHour`/`slotForEpochMillis`/`tickerSummary`), 상태 판정(`statusFor`), URL 정규화(`normalizeMetricsUrl`)
- `MetricsRepository.kt` — `HttpURLConnection`(timeout 8초, `Bearer`), `MODE_PRIVATE` SharedPreferences(`base_url`·`read_token`·`last_json`·`last_fetched_at`·`last_error`), 한글 오류 메시지
- `MainActivity.kt` — 다크 테마 설정·미리보기 화면(스크롤)

## 빌드

```bash
./gradlew testDebugUnitTest assembleDebug
```

CI 정의는 `ci/ci.yml`에 준비돼 있다. `.github/workflows/ci.yml`로 옮겨 push하면 push/PR마다 JDK 17 + Android SDK 35 + Gradle 8.9로
같은 명령을 돌리고 `app/build/outputs/apk/debug/app-debug.apk`를 아티팩트로 올린다.
(까비의 GitHub App 토큰에는 `workflows` 권한이 없어 워크플로 파일 push가 거절됨 — GitHub 웹 UI나 권한 있는 토큰으로 등록 필요.)

로컬 검증(2027-01-01, JDK 17 + Android SDK 35 + Gradle 8.9): `testDebugUnitTest` 8/8 통과, `assembleDebug` 성공
(APK 849,664바이트, `com.kkabi.statuswidget` 0.1.0-skeleton, 권한 `INTERNET`만, minSdk 26 / targetSdk 35).
