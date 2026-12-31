package com.kkabi.statuswidget

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * `GET /metrics` 호출과 설정·마지막 응답 저장.
 *
 * - 설정·캐시는 `MODE_PRIVATE` SharedPreferences 에만 둔다(백업 제외: allowBackup=false).
 *   키: base_url · read_token · last_json · last_fetched_at · last_error
 * - 토큰은 Authorization 헤더에만 넣고 로그·URL·오류 메시지에 절대 남기지 않는다.
 * - HttpURLConnection, connect/read timeout 각 8초.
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

    /** 마지막 성공 응답을 받은 시각(epoch ms), 없으면 0. */
    val lastFetchedAt: Long
        get() = prefs.getLong(KEY_LAST_FETCHED_AT, 0L)

    /** 마지막 실패 메시지(짧은 한글), 성공하면 null. */
    val lastError: String?
        get() = prefs.getString(KEY_LAST_ERROR, null)

    /** 마지막 성공 응답 본문(JSON). */
    val lastJson: String?
        get() = prefs.getString(KEY_LAST_JSON, null)

    /**
     * 입력을 정리해 저장한다.
     * @return 정규화된 `/metrics` 주소, 주소가 형식에 맞지 않으면 null(저장하지 않음).
     */
    fun saveConfig(rawUrl: String, rawToken: String): String? {
        val normalized = normalizeMetricsUrl(rawUrl) ?: return null
        prefs.edit()
            .putString(KEY_BASE_URL, normalized)
            .putString(KEY_READ_TOKEN, rawToken.trim())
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
            callback(recordFailure(FetchOutcome.failure(FetchError.NOT_CONFIGURED, "Worker 주소를 먼저 입력하세요")))
            return
        }
        val token = readToken.trim()
        if (token.isEmpty()) {
            callback(recordFailure(FetchOutcome.failure(FetchError.NOT_CONFIGURED, "읽기 토큰을 먼저 입력하세요")))
            return
        }
        Thread({ callback(fetchBlocking(url, token)) }, "metrics-fetch").start()
    }

    /**
     * 동기 호출 — 반드시 백그라운드 스레드에서 부른다(위젯 goAsync 등).
     * 성공하면 last_json·last_fetched_at 을 갱신하고 last_error 를 지운다.
     * 실패하면 last_error 만 남기고 마지막 성공 본문은 유지한다.
     */
    fun fetchBlocking(
        url: String = normalizeMetricsUrl(baseUrl).orEmpty(),
        token: String = readToken.trim(),
    ): FetchOutcome {
        val normalized = normalizeMetricsUrl(url)
            ?: return recordFailure(FetchOutcome.failure(FetchError.INVALID_URL, "Worker 주소 형식이 올바르지 않습니다"))
        if (token.isEmpty()) {
            return recordFailure(FetchOutcome.failure(FetchError.NOT_CONFIGURED, "읽기 토큰을 먼저 입력하세요"))
        }

        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(normalized).openConnection() as HttpURLConnection).apply {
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
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val payload = parseMetrics(body)
                if (payload == null) {
                    recordFailure(FetchOutcome.failure(FetchError.PARSE, "응답 해석 실패 — /metrics JSON 형식이 아닙니다", code))
                } else {
                    recordSuccess(body)
                    FetchOutcome.success(payload, code)
                }
            } else {
                recordFailure(FetchOutcome.failure(errorForHttp(code), messageForHttp(code), code))
            }
        } catch (e: SocketTimeoutException) {
            recordFailure(FetchOutcome.failure(FetchError.TIMEOUT, "시간 초과 — 연결을 확인하세요"))
        } catch (e: UnknownHostException) {
            recordFailure(FetchOutcome.failure(FetchError.NETWORK, "주소를 찾을 수 없습니다 — Worker 주소를 확인하세요"))
        } catch (e: IOException) {
            recordFailure(FetchOutcome.failure(FetchError.NETWORK, "네트워크 오류 — 연결을 확인하세요"))
        } catch (e: Exception) {
            recordFailure(FetchOutcome.failure(FetchError.NETWORK, "요청에 실패했습니다"))
        } finally {
            connection?.disconnect()
        }
    }

    private fun recordSuccess(body: String) {
        prefs.edit()
            .putString(KEY_LAST_JSON, body)
            .putLong(KEY_LAST_FETCHED_AT, System.currentTimeMillis())
            .putString(KEY_LAST_ERROR, null)
            .apply()
    }

    private fun recordFailure(outcome: FetchOutcome): FetchOutcome {
        prefs.edit().putString(KEY_LAST_ERROR, outcome.message).apply()
        return outcome
    }

    companion object {
        const val PREFS_NAME = "kkabi_status_widget_prefs"
        const val KEY_BASE_URL = "base_url"
        const val KEY_READ_TOKEN = "read_token"
        const val KEY_LAST_JSON = "last_json"
        const val KEY_LAST_FETCHED_AT = "last_fetched_at"
        const val KEY_LAST_ERROR = "last_error"

        const val TIMEOUT_MS = 8_000
        private const val HTTP_OK = 200

        private fun errorForHttp(code: Int): FetchError = when (code) {
            401, 403 -> FetchError.UNAUTHORIZED
            404 -> FetchError.NOT_FOUND
            else -> FetchError.HTTP_ERROR
        }

        /** 짧은 한글 안내 — 서버 원문 대신 상태 코드를 뜻으로 옮긴다. */
        fun messageForHttp(code: Int): String = when (code) {
            401 -> "인증 실패(HTTP 401) — 읽기 토큰을 확인하세요"
            403 -> "접근 거부(HTTP 403) — 이 토큰으로는 읽을 수 없습니다"
            404 -> "지표 없음(HTTP 404) — S21이 아직 /metrics에 올리지 않았습니다"
            405 -> "허용되지 않는 요청(HTTP 405)"
            413 -> "요청 본문이 너무 큽니다(HTTP 413)"
            429 -> "요청이 너무 많습니다(HTTP 429) — 잠시 뒤 다시 시도하세요"
            in 500..599 -> "Worker 오류(HTTP $code) — 잠시 뒤 다시 시도하세요"
            else -> "요청 실패(HTTP $code)"
        }
    }
}
