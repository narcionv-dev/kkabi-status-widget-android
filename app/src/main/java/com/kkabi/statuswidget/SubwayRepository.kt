package com.kkabi.statuswidget

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

/**
 * 지하철 실시간 열차 위치(`realtimePosition`) 설정·캐시·요청 (v0.2.6).
 *
 * - 같은 `MODE_PRIVATE` SharedPreferences(`kkabi_status_widget_prefs`, allowBackup=false)에 저장한다.
 *   설정 키: `subway_api_key` · `subway_mode` · `subway_line_name` ·
 *            `subway_morning_from/to` · `subway_evening_from/to` · `subway_my_name`
 *   캐시 키: `subway_last_json` · `subway_last_line` · `subway_last_fetched_at`
 *            오류 키: `subway_last_error` · `subway_last_error_line`
 * - v0.2.9: 자동 모드 숨김 시간대(10:00~20:29 · 22:00~08:29)나 오늘(`오늘(...)`) 휴무(본인 이름 `subway_my_name` 정확 일치)이면
 *   [shouldFetch] 가 false 라 지하철 API 호출을 생략한다. 수동 출근/퇴근 고정은 항상 표시·갱신.
 * - 서울 API 키는 요청 URL 경로에만 넣고 로그·오류 메시지에 절대 남기지 않는다(캐시에는 응답 본문만 저장).
 * - 키가 비어 있으면 네트워크 호출 없이 안내 문구만 표시한다.
 * - `http://swopenapi.seoul.go.kr` 만 평문 HTTP 를 쓴다(v0.2.7) — `network_security_config.xml` 에서 이 도메인만 허용하고
 *   그 밖의 도메인은 HTTPS 전용(`usesCleartextTraffic="false"` 유지)이다.
 * - DNS 실패·연결 시간 초과는 [SubwayFetcher] 가 1.5초 뒤 정확히 1회 재시도한다.
 */
class SubwayRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(MetricsRepository.PREFS_NAME, Context.MODE_PRIVATE)
    private val coordinator = SubwayCoordinator()

    /** 서울 열린데이터광장 API 키. 로그·오류 출력 금지. */
    var apiKey: String
        get() = prefs.getString(KEY_SUBWAY_API_KEY, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_SUBWAY_API_KEY, value.trim()).apply()
        }

    /**
     * 본인 이름(휴무 확인용) — `오늘(...)` 휴무 명단에 이 이름이 정확히 있으면 지하철을 숨긴다(v0.2.8).
     * 기본값은 빈 문자열이며, 비어 있으면 휴무 체크를 하지 않는다.
     */
    var myName: String
        get() = prefs.getString(KEY_SUBWAY_MY_NAME, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_SUBWAY_MY_NAME, value.trim()).apply()
        }

    /** 저장된 지하철 설정 — 비어 있는 값은 기본값(창동/명동/4호선)으로 채운다. */
    val config: SubwayConfig
        get() = SubwayConfig(
            mode = CommuteMode.fromKey(prefs.getString(KEY_SUBWAY_MODE, null)),
            lineName = prefText(KEY_SUBWAY_LINE_NAME, SubwayConfig.DEFAULT_LINE_NAME),
            morningFrom = prefText(KEY_SUBWAY_MORNING_FROM, SubwayConfig.DEFAULT_MORNING_FROM),
            morningTo = prefText(KEY_SUBWAY_MORNING_TO, SubwayConfig.DEFAULT_MORNING_TO),
            eveningFrom = prefText(KEY_SUBWAY_EVENING_FROM, SubwayConfig.DEFAULT_EVENING_FROM),
            eveningTo = prefText(KEY_SUBWAY_EVENING_TO, SubwayConfig.DEFAULT_EVENING_TO),
        )

    /**
     * 설정을 정리해 저장한다. 호선명이 형식에 맞지 않으면 아무것도 저장하지 않고 false.
     * 호선명이 바뀌면 그 호선의 캐시·오류를 지운다.
     */
    fun saveConfig(rawApiKey: String, rawConfig: SubwayConfig, rawMyName: String = myName): Boolean {
        val normalized = normalizeSubwayConfig(
            mode = rawConfig.mode,
            rawLineName = rawConfig.lineName,
            rawMorningFrom = rawConfig.morningFrom,
            rawMorningTo = rawConfig.morningTo,
            rawEveningFrom = rawConfig.eveningFrom,
            rawEveningTo = rawConfig.eveningTo,
        ) ?: return false
        val old = config
        val editor = prefs.edit()
            .putString(KEY_SUBWAY_API_KEY, rawApiKey.trim())
            .putString(KEY_SUBWAY_MODE, normalized.mode.key)
            .putString(KEY_SUBWAY_LINE_NAME, normalized.lineName)
            .putString(KEY_SUBWAY_MORNING_FROM, normalized.morningFrom)
            .putString(KEY_SUBWAY_MORNING_TO, normalized.morningTo)
            .putString(KEY_SUBWAY_EVENING_FROM, normalized.eveningFrom)
            .putString(KEY_SUBWAY_EVENING_TO, normalized.eveningTo)
            .putString(KEY_SUBWAY_MY_NAME, rawMyName.trim())
        if (old.lineName != normalized.lineName) {
            editor.remove(KEY_LAST_JSON)
            editor.remove(KEY_LAST_LINE)
            editor.remove(KEY_LAST_FETCHED_AT)
            editor.remove(KEY_LAST_ERROR)
            editor.remove(KEY_LAST_ERROR_LINE)
        }
        editor.apply()
        return true
    }

    /** API 키가 들어 있는지 — 비어 있으면 네트워크 호출 없이 안내 문구만 보여 준다. */
    fun isConfigured(): Boolean = apiKey.isNotBlank()

    /**
     * 백그라운드 스레드에서 호선 실시간 열차 위치를 갱신한다.
     * 키가 비어 있으면 요청하지 않는다. 실패해도 기존 캐시는 그대로 남긴다.
     */
    fun fetchBlocking(): SubwayRefreshResult {
        val key = apiKey.trim()
        if (key.isEmpty()) return SubwayRefreshResult(keyMissing = true)
        val current = config
        return coordinator.refresh(key, current, cache) { lineName -> executeOnce(key, lineName) }
    }

    /**
     * 지금 지하철 API 를 호출할지(v0.2.9).
     * API 키가 비었거나, 자동 모드 숨김 시간대(10:00~20:29 · 22:00~08:29)·오늘(`오늘(...)`) 휴무이면 false — 호출을 생략해
     * 배터리·데이터를 아낀다. 수동 출근/퇴근 고정 모드는 시간·휴무와 무관하게 항상 true.
     */
    fun shouldFetch(nowMs: Long = System.currentTimeMillis(), todaySchedule: String? = null): Boolean {
        if (apiKey.isBlank()) return false
        return resolveSubwayDisplay(config.mode, nowMs, myName, todaySchedule).visible
    }

    /** 위젯 스트립과 같은 한 줄 모델을 만든다(설정 화면의 지하철 미리보기에도 쓴다). */
    fun loadStripModel(
        nowMs: Long = System.currentTimeMillis(),
        refreshing: Boolean = false,
        todaySchedule: String? = null,
    ): SubwayStripModel {
        val current = config
        return buildSubwayStripModel(
            apiKeyConfigured = apiKey.isNotBlank(),
            config = current,
            nowMs = nowMs,
            refreshing = refreshing,
            cachedJson = cachedJsonForLine(current),
            lastError = lastErrorForLine(current),
            myName = myName,
            todaySchedule = todaySchedule,
        )
    }

    /** 마지막으로 이 호선 응답을 성공적으로 받은 시각(epoch ms), 없으면 0. */
    val lastFetchedAt: Long
        get() = prefs.getLong(KEY_LAST_FETCHED_AT, 0L)

    private fun prefText(key: String, default: String): String =
        prefs.getString(key, null)?.trim()?.takeIf { it.isNotEmpty() } ?: default

    /** 지금 설정한 호선과 같은 응답의 캐시 JSON 만 돌려준다(호선을 바꾼 뒤 옛 캐시가 섞이지 않게). */
    private fun cachedJsonForLine(current: SubwayConfig): String? {
        if (prefs.getString(KEY_LAST_LINE, null)?.trim() != current.lineName) return null
        return prefs.getString(KEY_LAST_JSON, null)
    }

    /** 지금 설정한 호선에 대한 마지막 실패 라벨만 돌려준다. */
    private fun lastErrorForLine(current: SubwayConfig): String? {
        if (prefs.getString(KEY_LAST_ERROR_LINE, null)?.trim() != current.lineName) return null
        return prefs.getString(KEY_LAST_ERROR, null)
    }

    /**
     * HTTP GET 한 번. 200 이면 본문을 돌려주고, 다른 응답 코드면 본문의 `errorMessage` 가
     * 인증키 오류일 때만 [SubwayInvalidKeyException], 그 밖에는 [HttpStatusException] 을 던진다.
     * 연결·읽기 예외는 그대로 전파해 [SubwayFetcher] 가 재시도 여부를 판단한다.
     */
    private fun executeOnce(apiKey: String, lineName: String): String {
        val url = buildSubwayUrl(apiKey, lineName) ?: throw HttpStatusException(HTTP_BAD_REQUEST)
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code == HTTP_OK) return body
            if (parseSubwayResponse(body).kind == SubwayResponseKind.INVALID_KEY) {
                throw SubwayInvalidKeyException()
            }
            throw HttpStatusException(code)
        } finally {
            connection?.disconnect()
        }
    }

    private val cache = object : SubwayCache {
        override fun saveSuccess(lineName: String, body: String, fetchedAtMs: Long) {
            prefs.edit()
                .putString(KEY_LAST_JSON, body)
                .putString(KEY_LAST_LINE, lineName)
                .putLong(KEY_LAST_FETCHED_AT, fetchedAtMs)
                .remove(KEY_LAST_ERROR)
                .remove(KEY_LAST_ERROR_LINE)
                .apply()
        }

        override fun saveError(lineName: String, message: String) {
            // 기존 캐시(본문·호선명·시각)는 건드리지 않고 오류 라벨만 남긴다.
            prefs.edit()
                .putString(KEY_LAST_ERROR, message)
                .putString(KEY_LAST_ERROR_LINE, lineName)
                .apply()
        }
    }

    companion object {
        const val KEY_SUBWAY_API_KEY = "subway_api_key"
        const val KEY_SUBWAY_MODE = "subway_mode"
        const val KEY_SUBWAY_LINE_NAME = "subway_line_name"
        const val KEY_SUBWAY_MORNING_FROM = "subway_morning_from"
        const val KEY_SUBWAY_MORNING_TO = "subway_morning_to"
        const val KEY_SUBWAY_EVENING_FROM = "subway_evening_from"
        const val KEY_SUBWAY_EVENING_TO = "subway_evening_to"
        const val KEY_SUBWAY_MY_NAME = "subway_my_name"

        private const val KEY_LAST_JSON = "subway_last_json"
        private const val KEY_LAST_LINE = "subway_last_line"
        private const val KEY_LAST_FETCHED_AT = "subway_last_fetched_at"
        private const val KEY_LAST_ERROR = "subway_last_error"
        private const val KEY_LAST_ERROR_LINE = "subway_last_error_line"

        const val TIMEOUT_MS = 8_000
        private const val HTTP_OK = 200
        private const val HTTP_BAD_REQUEST = 400
    }
}
