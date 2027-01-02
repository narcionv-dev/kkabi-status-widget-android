package com.kkabi.statuswidget

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** 한 번의 지하철 위치 요청 실행 결과 — 성공하면 캐시에 저장할 원문 응답을 함께 돌려준다. */
internal data class SubwayFetchExecution(
    val outcome: SubwayFetchOutcome,
    val body: String? = null,
)

/** 서울 API 가 비정상 HTTP 코드의 본문 `errorMessage` 로 인증키 오류를 알릴 때. */
internal class SubwayInvalidKeyException : Exception("invalid subway api key")

/**
 * 지하철 실시간 열차 위치(`realtimePosition`) 요청 실행과 재시도 정책 — `MetricsFetcher` 와 같은 패턴.
 *
 * - 1차 요청이 [UnknownHostException]·[SocketTimeoutException] 이면 [retryDelayMs] 만큼 쉬었다가 정확히 1회 재시도한다.
 * - HTTP 응답 코드([HttpStatusException])·인증키 오류·응답 해석 실패는 재시도하지 않는다.
 * - 실패 문구는 짧은 상태 라벨(`API 키 확인` · `연결 오류` · `시간 초과` · `서버 오류` · `응답 오류`)뿐이며
 *   API 키·URL 원문은 로그·메시지 어디에도 남기지 않는다.
 * - 안드로이드 의존성이 없어 JVM 단위 테스트로 그대로 검증한다.
 */
internal class SubwayFetcher(
    private val retryDelayMs: Long = DEFAULT_RETRY_DELAY_MS,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {

    /**
     * [request] 는 HTTP 200 이면 응답 본문을 돌려주고, 다른 응답 코드면 [HttpStatusException] 을 던진다.
     * 연결·읽기 예외는 그대로 전파된다.
     */
    fun execute(request: () -> String): SubwayFetchExecution {
        var attempt = 0
        while (true) {
            attempt++
            try {
                val body = request()
                val response = parseSubwayResponse(body)
                return when (response.kind) {
                    SubwayResponseKind.OK, SubwayResponseKind.EMPTY -> SubwayFetchExecution(
                        SubwayFetchOutcome(
                            ok = true,
                            positions = response.positions,
                            message = "ok",
                            httpCode = HTTP_OK,
                        ),
                        body,
                    )
                    SubwayResponseKind.INVALID_KEY -> SubwayFetchExecution(
                        SubwayFetchOutcome(
                            ok = false,
                            error = SubwayFetchError.INVALID_KEY,
                            message = MSG_INVALID_KEY,
                            httpCode = HTTP_OK,
                        ),
                    )
                    SubwayResponseKind.API_ERROR -> SubwayFetchExecution(
                        SubwayFetchOutcome(
                            ok = false,
                            error = SubwayFetchError.HTTP_ERROR,
                            message = MSG_SERVER,
                            httpCode = HTTP_OK,
                        ),
                    )
                    SubwayResponseKind.MALFORMED -> SubwayFetchExecution(
                        SubwayFetchOutcome(
                            ok = false,
                            error = SubwayFetchError.PARSE,
                            message = MSG_PARSE,
                            httpCode = HTTP_OK,
                        ),
                    )
                }
            } catch (_: SubwayInvalidKeyException) {
                return SubwayFetchExecution(
                    SubwayFetchOutcome(
                        ok = false,
                        error = SubwayFetchError.INVALID_KEY,
                        message = MSG_INVALID_KEY,
                        httpCode = 401,
                    ),
                )
            } catch (e: HttpStatusException) {
                return SubwayFetchExecution(
                    SubwayFetchOutcome(
                        ok = false,
                        error = SubwayFetchError.HTTP_ERROR,
                        message = messageForHttp(e.code),
                        httpCode = e.code,
                    ),
                )
            } catch (_: SocketTimeoutException) {
                if (attempt >= MAX_ATTEMPTS) {
                    return SubwayFetchExecution(
                        SubwayFetchOutcome(ok = false, error = SubwayFetchError.TIMEOUT, message = MSG_TIMEOUT),
                    )
                }
                sleep(retryDelayMs)
            } catch (_: UnknownHostException) {
                if (attempt >= MAX_ATTEMPTS) {
                    return SubwayFetchExecution(
                        SubwayFetchOutcome(ok = false, error = SubwayFetchError.NETWORK, message = MSG_NETWORK),
                    )
                }
                sleep(retryDelayMs)
            } catch (_: IOException) {
                return SubwayFetchExecution(
                    SubwayFetchOutcome(ok = false, error = SubwayFetchError.NETWORK, message = MSG_NETWORK),
                )
            } catch (_: Exception) {
                return SubwayFetchExecution(
                    SubwayFetchOutcome(ok = false, error = SubwayFetchError.NETWORK, message = MSG_NETWORK),
                )
            }
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 2
        const val DEFAULT_RETRY_DELAY_MS = 1_500L
        const val HTTP_OK = 200

        /** 짧은 상태 라벨 — 위젯 스트립에서 `⚠ API 키 확인` 처럼 붙는다. 키·URL 원문 금지. */
        const val MSG_INVALID_KEY = "API 키 확인"
        const val MSG_NETWORK = "연결 오류"
        const val MSG_TIMEOUT = "시간 초과"
        const val MSG_SERVER = "서버 오류"
        const val MSG_PARSE = "응답 오류"
        const val MSG_RATE = "요청 한도 초과"

        fun messageForHttp(code: Int): String = when (code) {
            401, 403 -> MSG_INVALID_KEY
            429 -> MSG_RATE
            else -> MSG_SERVER
        }
    }
}

/** 지하철 위치 갱신 1회 요약 — 호선 요청 수 · 성공 · 실패. */
data class SubwayRefreshResult(
    val attemptedLines: Int = 0,
    val succeededLines: Int = 0,
    val failedLines: Int = 0,
    val keyMissing: Boolean = false,
)

/**
 * 호선 실시간 위치를 갱신하는 순수 조정자.
 *
 * - API 키가 비어 있으면 요청 0회로 끝난다(`keyMissing`).
 * - 위치 API 는 호선 단위 응답 하나에 상행·하행 모든 열차가 들어 있으므로 한 번만 요청한다.
 * - 성공하면 [SubwayCache.saveSuccess] 로 캐시를 바꾸고,
 *   실패하면 [SubwayCache.saveError] 로 오류만 남긴다 — 기존 캐시는 유지된다.
 */
internal class SubwayCoordinator(
    private val fetcher: SubwayFetcher = SubwayFetcher(),
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    fun refresh(
        apiKey: String,
        config: SubwayConfig,
        cache: SubwayCache,
        request: (lineName: String) -> String,
    ): SubwayRefreshResult {
        if (apiKey.trim().isEmpty()) {
            return SubwayRefreshResult(keyMissing = true)
        }
        val lineName = config.lineName.trim().ifEmpty { SubwayConfig.DEFAULT_LINE_NAME }
        val execution = fetcher.execute { request(lineName) }
        val outcome = execution.outcome
        return if (outcome.ok) {
            val body = execution.body.orEmpty()
            cache.saveSuccess(lineName, body, now())
            SubwayRefreshResult(attemptedLines = 1, succeededLines = 1)
        } else {
            cache.saveError(lineName, outcome.message)
            SubwayRefreshResult(attemptedLines = 1, failedLines = 1)
        }
    }
}
