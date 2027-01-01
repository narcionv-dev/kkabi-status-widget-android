package com.kkabi.statuswidget

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** 한 번의 `/metrics` 실행 결과 — 성공하면 캐시에 저장할 본문을 함께 돌려준다. */
internal data class FetchExecution(val outcome: FetchOutcome, val body: String? = null)

/** HTTP 응답이 200이 아닐 때 — 응답 코드를 받았으므로 재시도하지 않는다. */
internal class HttpStatusException(val code: Int) : Exception("HTTP $code")

/**
 * `/metrics` 요청 실행과 재시도 정책.
 *
 * - 1차 요청이 [UnknownHostException]·[SocketTimeoutException] 이면 [retryDelayMs] 만큼 기다렸다가 정확히 1회 재시도한다.
 * - 401·403·404·5xx 등 HTTP 응답 코드([HttpStatusException])나 다른 IOException 은 재시도하지 않는다.
 * - 2회 모두 실패하면 원인별 한글 안내를 돌려준다. 토큰·주소 원문은 로그·메시지에 남기지 않는다.
 * - 안드로이드 의존성이 없어 JVM 단위 테스트에서 그대로 검증한다([MetricsRepository.fetchBlocking] 이 사용).
 */
internal class MetricsFetcher(
    private val retryDelayMs: Long = DEFAULT_RETRY_DELAY_MS,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {

    /**
     * [request] 는 200이면 응답 본문을 돌려주고, 다른 응답 코드면 [HttpStatusException] 을 던진다.
     * 연결·읽기 중 던져지는 예외는 그대로 전파된다.
     */
    fun execute(request: () -> String): FetchExecution {
        var attempt = 0
        while (true) {
            attempt++
            try {
                val body = request()
                val payload = parseMetrics(body)
                return if (payload == null) {
                    FetchExecution(FetchOutcome.failure(FetchError.PARSE, MSG_PARSE, HTTP_OK), body)
                } else {
                    FetchExecution(FetchOutcome.success(payload, HTTP_OK), body)
                }
            } catch (e: HttpStatusException) {
                return FetchExecution(FetchOutcome.failure(errorForHttp(e.code), messageForHttp(e.code), e.code))
            } catch (e: SocketTimeoutException) {
                if (attempt >= MAX_ATTEMPTS) {
                    return FetchExecution(FetchOutcome.failure(FetchError.TIMEOUT, MSG_TIMEOUT))
                }
                sleep(retryDelayMs)
            } catch (e: UnknownHostException) {
                if (attempt >= MAX_ATTEMPTS) {
                    return FetchExecution(FetchOutcome.failure(FetchError.NETWORK, MSG_DNS))
                }
                sleep(retryDelayMs)
            } catch (e: IOException) {
                return FetchExecution(FetchOutcome.failure(FetchError.NETWORK, MSG_NETWORK))
            } catch (e: Exception) {
                return FetchExecution(FetchOutcome.failure(FetchError.NETWORK, MSG_FAILED))
            }
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 2
        const val DEFAULT_RETRY_DELAY_MS = 1_500L
        const val HTTP_OK = 200

        /** 2회 모두 DNS 실패했을 때의 안내. */
        const val MSG_DNS = "일시적 DNS 지연 — 잠시 후 다시 시도하세요"

        /** 2회 모두 연결 시간 초과했을 때의 안내. */
        const val MSG_TIMEOUT = "연결 시간 초과 — 잠시 후 다시 시도하세요"

        const val MSG_NETWORK = "네트워크 오류 — 연결을 확인하세요"
        const val MSG_FAILED = "요청에 실패했습니다"
        const val MSG_PARSE = "응답 해석 실패 — /metrics JSON 형식이 아닙니다"

        fun errorForHttp(code: Int): FetchError = when (code) {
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
