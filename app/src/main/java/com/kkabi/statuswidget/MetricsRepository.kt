package com.kkabi.statuswidget

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL

/**
 * `GET /metrics` 호출과 설정·마지막 응답 저장.
 *
 * - 설정·캐시는 `MODE_PRIVATE` SharedPreferences 에만 둔다(백업 제외: allowBackup=false).
 *   키: base_url · read_token · update_token · last_json · last_fetched_at · last_error ·
 *       consecutive_failures · last_failure_transient · last_failure_manual
 * - 토큰은 Authorization 헤더에만 넣고 로그·URL·오류 메시지에 절대 남기지 않는다.
 * - HttpURLConnection, connect/read timeout 각 8초.
 * - DNS 실패·연결 시간 초과는 [MetricsFetcher] 가 1.5초·3초 간격으로 최대 2회 다시 시도한다(v0.2.7).
 * - 마지막 정상 데이터가 1시간 이내면 백그라운드 자동 갱신의 1회 일시적 DNS·타임아웃 실패는
 *   위젯 하단 경고 배지에서 숨긴다([visibleError], 연속 2회 이상 실패·수동 새로고침 실패는 즉시 표시).
 */
class MetricsRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 정규화된 Worker 주소(예: `https://xxx.workers.dev/metrics`). */
    var baseUrl: String
        get() = prefs.getString(KEY_BASE_URL, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_BASE_URL, value).apply()
        }

    /** 읽기 토큰 — Worker의 `METRICS_READ_TOKEN`(미설정 시 RELAY_TOKEN). 로그 출력 금지. */
    var readToken: String
        get() = prefs.getString(KEY_READ_TOKEN, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_READ_TOKEN, value).apply()
        }

    /**
     * 원격 업데이트 토큰 — Worker의 `RELAY_TOKEN`. 위젯 `↑` 의 `POST /widget/update-apply` 인증에만 쓴다.
     * 읽기 토큰(`METRICS_READ_TOKEN`)과 별개이며, 비어 있으면 위젯 `↑` 는 요청 없이 설정 안내만 보여 준다.
     * 로그·오류 메시지 출력 금지.
     */
    var updateToken: String
        get() = prefs.getString(KEY_UPDATE_TOKEN, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_UPDATE_TOKEN, value.trim()).apply()
        }

    /** 마지막 성공 응답을 받은 시각(epoch ms), 없으면 0. */
    val lastFetchedAt: Long
        get() = prefs.getLong(KEY_LAST_FETCHED_AT, 0L)

    /** 마지막 실패 메시지(짧은 한글), 성공하면 null. */
    val lastError: String?
        get() = prefs.getString(KEY_LAST_ERROR, null)

    /** 마지막 성공 응답 본문(JSON). */
    val lastJson: String?
        get() = prefs.getString(KEY_LAST_JSON, null)

    /** 연속 실패 횟수 — 성공하면 0으로 돌아간다. */
    val consecutiveFailures: Int
        get() = prefs.getInt(KEY_CONSECUTIVE_FAILURES, 0)

    /** 마지막 실패가 일시적 DNS·타임아웃 실패였는지. */
    val lastFailureTransient: Boolean
        get() = prefs.getBoolean(KEY_LAST_FAILURE_TRANSIENT, false)

    /** 마지막 실패가 수동 새로고침(↻)에서 났는지. */
    val lastFailureManual: Boolean
        get() = prefs.getBoolean(KEY_LAST_FAILURE_MANUAL, false)

    /**
     * 위젯 하단 경고 배지에 보여 줄 오류 — 숨겨야 하면 null.
     * 마지막 정상 데이터([lastFetchedAt])가 1시간 이내이고, 백그라운드 자동 갱신의 1회 일시적 DNS·타임아웃 실패이면 숨긴다.
     * 연속 2회 이상 실패·수동 `↻` 새로고침 실패·그 밖의 오류·1시간 넘은 데이터는 즉시 보여 준다.
     */
    fun visibleError(nowMs: Long = System.currentTimeMillis()): String? {
        val message = lastError?.takeIf { it.isNotBlank() } ?: return null
        return if (shouldShowWidgetError(
                lastError = message,
                lastFetchedAt = lastFetchedAt,
                consecutiveFailures = consecutiveFailures,
                lastFailureTransient = lastFailureTransient,
                lastFailureManual = lastFailureManual,
                nowMs = nowMs,
            )
        ) {
            message
        } else {
            null
        }
    }

    /**
     * 입력을 정리해 저장한다.
     * @return 정규화된 `/metrics` 주소, 주소가 형식에 맞지 않으면 null(저장하지 않음).
     */
    fun saveConfig(rawUrl: String, rawToken: String, rawUpdateToken: String): String? {
        val normalized = normalizeMetricsUrl(rawUrl) ?: return null
        prefs.edit()
            .putString(KEY_BASE_URL, normalized)
            .putString(KEY_READ_TOKEN, rawToken.trim())
            .putString(KEY_UPDATE_TOKEN, rawUpdateToken.trim())
            .apply()
        return normalized
    }

    /** 마지막 성공 응답을 파싱해 돌려준다(없거나 깨졌으면 null). */
    fun loadCachedPayload(): MetricsPayload? = lastJson?.let { parseMetrics(it) }

    /** 주소와 토큰이 모두 들어 있는지. */
    fun isConfigured(): Boolean =
        normalizeMetricsUrl(baseUrl) != null && readToken.isNotBlank()

    /**
     * 저장된 설정으로 백그라운드 스레드에서 새로고침한다.
     * 결과는 [callback] 으로 온다 — 호출 스레드는 작업 스레드이므로 화면에서는 runOnUiThread 로 받는다.
     */
    fun refreshAsync(callback: (FetchOutcome) -> Unit) {
        val url = normalizeMetricsUrl(baseUrl)
        if (url == null) {
            callback(recordFailure(FetchOutcome.failure(FetchError.NOT_CONFIGURED, "Worker 주소를 먼저 입력하세요"), manual = false))
            return
        }
        val token = readToken.trim()
        if (token.isEmpty()) {
            callback(recordFailure(FetchOutcome.failure(FetchError.NOT_CONFIGURED, "읽기 토큰을 먼저 입력하세요"), manual = false))
            return
        }
        Thread({ callback(fetchBlocking(url, token, manual = false)) }, "metrics-fetch").start()
    }

    /**
     * 동기 호출 — 반드시 백그라운드 스레드에서 부른다(위젯 goAsync 등).
     * 성공하면 last_json·last_fetched_at 을 갱신하고 last_error 를 지운다.
     * 실패하면 last_error 만 남기고 마지막 성공 본문은 유지한다.
     * [manual] 은 사용자가 직접 누른 새로고침(↻·설정 화면)인지 — 수동 실패는 경고를 숨기지 않는다.
     */
    fun fetchBlocking(
        url: String = normalizeMetricsUrl(baseUrl).orEmpty(),
        token: String = readToken.trim(),
        manual: Boolean = false,
    ): FetchOutcome {
        val normalized = normalizeMetricsUrl(url)
            ?: return recordFailure(FetchOutcome.failure(FetchError.INVALID_URL, "Worker 주소 형식이 올바르지 않습니다"), manual)
        if (token.isEmpty()) {
            return recordFailure(FetchOutcome.failure(FetchError.NOT_CONFIGURED, "읽기 토큰을 먼저 입력하세요"), manual)
        }

        val execution = MetricsFetcher().execute { executeOnce(normalized, token) }
        if (!execution.outcome.ok) {
            return recordFailure(execution.outcome, manual)
        }
        recordSuccess(execution.body.orEmpty())
        return execution.outcome
    }

    /**
     * HTTP GET 한 번 — 200이면 본문을 돌려주고, 다른 응답 코드면 [HttpStatusException] 을 던진다.
     * 연결·읽기 예외는 그대로 전파해 [MetricsFetcher] 가 재시도 여부를 판단하게 한다.
     */
    private fun executeOnce(normalizedUrl: String, token: String): String {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(normalizedUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            if (code == HTTP_OK) {
                return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            throw HttpStatusException(code)
        } finally {
            connection?.disconnect()
        }
    }

    private fun recordSuccess(body: String) {
        prefs.edit()
            .putString(KEY_LAST_JSON, body)
            .putLong(KEY_LAST_FETCHED_AT, System.currentTimeMillis())
            .putString(KEY_LAST_ERROR, null)
            .putInt(KEY_CONSECUTIVE_FAILURES, 0)
            .putBoolean(KEY_LAST_FAILURE_TRANSIENT, false)
            .putBoolean(KEY_LAST_FAILURE_MANUAL, false)
            .apply()
    }

    private fun recordFailure(outcome: FetchOutcome, manual: Boolean = false): FetchOutcome {
        prefs.edit()
            .putString(KEY_LAST_ERROR, outcome.message)
            .putInt(KEY_CONSECUTIVE_FAILURES, consecutiveFailures + 1)
            .putBoolean(KEY_LAST_FAILURE_TRANSIENT, outcome.transient)
            .putBoolean(KEY_LAST_FAILURE_MANUAL, manual)
            .apply()
        return outcome
    }

    companion object {
        const val PREFS_NAME = "kkabi_status_widget_prefs"
        const val KEY_BASE_URL = "base_url"
        const val KEY_READ_TOKEN = "read_token"
        const val KEY_UPDATE_TOKEN = "update_token"
        const val KEY_LAST_JSON = "last_json"
        const val KEY_LAST_FETCHED_AT = "last_fetched_at"
        const val KEY_LAST_ERROR = "last_error"
        private const val KEY_CONSECUTIVE_FAILURES = "consecutive_failures"
        private const val KEY_LAST_FAILURE_TRANSIENT = "last_failure_transient"
        private const val KEY_LAST_FAILURE_MANUAL = "last_failure_manual"

        const val TIMEOUT_MS = 8_000
        private const val HTTP_OK = 200

        /** 짧은 한글 안내 — 서버 원문 대신 상태 코드를 뜻으로 옮긴다. 구현은 [MetricsFetcher] 에 둔다. */
        fun messageForHttp(code: Int): String = MetricsFetcher.messageForHttp(code)
    }
}
