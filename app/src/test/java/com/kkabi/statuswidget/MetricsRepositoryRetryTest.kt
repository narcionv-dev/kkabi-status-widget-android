package com.kkabi.statuswidget

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `MetricsRepository` 의 `/metrics` 요청 경로(DNS·연결 시간 초과 2회 재시도) 단위 테스트.
 *
 * 네트워크 대신 요청 람다를 주입하고, 대기는 sleep 람다로 가로채 실제로 기다리지 않는다.
 * - `UnknownHostException`/`SocketTimeoutException` → 1.5초 · 3초 간격으로 최대 2회 재시도(총 3회)
 * - HTTP 응답 코드(401·403·404·5xx) → 재시도 없이 1회 종료
 * - 모두 실패 시 원인별 한글 안내 문구 + `transient` 표시(DNS·타임아웃만 true)
 */
class MetricsRepositoryRetryTest {

    private val okJson =
        """{"updated_at":"2027-01-01T13:00:00+09:00","slot":"day","ticker":{"day":{"title":"낮"}}}"""

    /** 호출 횟수를 세고, 대기 시간을 기록하는 테스트용 실행기. */
    private class Harness {
        val sleeps = mutableListOf<Long>()
        var calls = 0
        val fetcher = MetricsFetcher(sleep = { sleeps += it })

        fun execute(step: (Int) -> String): FetchExecution =
            fetcher.execute {
                calls++
                step(calls)
            }
    }

    @Test
    fun retriesAfterUnknownHostThenSucceeds() {
        val h = Harness()
        val execution = h.execute { attempt ->
            if (attempt == 1) throw UnknownHostException("metrics.example.workers.dev")
            okJson
        }

        assertTrue(execution.outcome.ok)
        assertNull(execution.outcome.error)
        assertFalse(execution.outcome.transient)
        assertEquals("day", execution.outcome.payload?.slot)
        assertEquals(okJson, execution.body)
        assertEquals(2, h.calls)
        assertEquals(listOf(1_500L), h.sleeps)
        assertEquals(1_500L, MetricsFetcher.DEFAULT_RETRY_DELAY_MS)
    }

    @Test
    fun retriesAfterSocketTimeoutThenSucceeds() {
        val h = Harness()
        val execution = h.execute { attempt ->
            if (attempt == 1) throw SocketTimeoutException("connect timed out")
            okJson
        }

        assertTrue(execution.outcome.ok)
        assertEquals(200, execution.outcome.httpCode)
        assertEquals("day", execution.outcome.payload?.slot)
        assertEquals(2, h.calls)
        assertEquals(listOf(1_500L), h.sleeps)
    }

    @Test
    fun retriesTwiceAtOnePointFiveAndThreeSecondsThenSucceedsOnThirdAttempt() {
        assertEquals(3, MetricsFetcher.MAX_ATTEMPTS)
        assertEquals(listOf(1_500L, 3_000L), MetricsFetcher.DEFAULT_RETRY_DELAYS_MS)

        val dnsHarness = Harness()
        val dnsExecution = dnsHarness.execute { attempt ->
            if (attempt <= 2) throw UnknownHostException("metrics.example.workers.dev")
            okJson
        }
        assertTrue(dnsExecution.outcome.ok)
        assertEquals(3, dnsHarness.calls)
        assertEquals(listOf(1_500L, 3_000L), dnsHarness.sleeps)

        val timeoutHarness = Harness()
        val timeoutExecution = timeoutHarness.execute { attempt ->
            if (attempt <= 2) throw SocketTimeoutException("Read timed out")
            okJson
        }
        assertTrue(timeoutExecution.outcome.ok)
        assertEquals(3, timeoutHarness.calls)
        assertEquals(listOf(1_500L, 3_000L), timeoutHarness.sleeps)
    }

    @Test
    fun unknownHostAllAttemptsFailsWithTransientDnsMessageAfterThreeAttempts() {
        val h = Harness()
        val execution = h.execute { throw UnknownHostException("metrics.example.workers.dev") }

        assertFalse(execution.outcome.ok)
        assertEquals(FetchError.NETWORK, execution.outcome.error)
        assertEquals("일시적 DNS 지연 — 잠시 후 다시 시도하세요", execution.outcome.message)
        assertTrue(execution.outcome.message.contains("일시적 DNS 지연"))
        assertTrue(execution.outcome.transient)
        assertEquals(3, h.calls)
        assertEquals(listOf(1_500L, 3_000L), h.sleeps)
    }

    @Test
    fun socketTimeoutAllAttemptsFailsWithTransientTimeoutMessageAfterThreeAttempts() {
        val h = Harness()
        val execution = h.execute { throw SocketTimeoutException("Read timed out") }

        assertFalse(execution.outcome.ok)
        assertEquals(FetchError.TIMEOUT, execution.outcome.error)
        assertEquals("연결 시간 초과 — 잠시 후 다시 시도하세요", execution.outcome.message)
        assertTrue(execution.outcome.message.contains("연결 시간 초과"))
        assertTrue(execution.outcome.transient)
        assertEquals(3, h.calls)
        assertEquals(listOf(1_500L, 3_000L), h.sleeps)
    }

    @Test
    fun http401DoesNotRetry() {
        val h = Harness()
        val execution = h.execute { throw HttpStatusException(401) }

        assertFalse(execution.outcome.ok)
        assertEquals(FetchError.UNAUTHORIZED, execution.outcome.error)
        assertEquals(401, execution.outcome.httpCode)
        assertEquals(MetricsFetcher.messageForHttp(401), execution.outcome.message)
        assertFalse(execution.outcome.transient)
        assertEquals(1, h.calls)
        assertTrue(h.sleeps.isEmpty())
    }

    @Test
    fun http403DoesNotRetry() {
        val h = Harness()
        val execution = h.execute { throw HttpStatusException(403) }

        assertFalse(execution.outcome.ok)
        assertEquals(FetchError.UNAUTHORIZED, execution.outcome.error)
        assertEquals(403, execution.outcome.httpCode)
        assertEquals(1, h.calls)
        assertTrue(h.sleeps.isEmpty())
    }

    @Test
    fun http404DoesNotRetry() {
        val h = Harness()
        val execution = h.execute { throw HttpStatusException(404) }

        assertFalse(execution.outcome.ok)
        assertEquals(FetchError.NOT_FOUND, execution.outcome.error)
        assertEquals(404, execution.outcome.httpCode)
        assertEquals(MetricsFetcher.messageForHttp(404), execution.outcome.message)
        assertEquals(1, h.calls)
        assertTrue(h.sleeps.isEmpty())
    }

    @Test
    fun http503DoesNotRetry() {
        val h = Harness()
        val execution = h.execute { throw HttpStatusException(503) }

        assertFalse(execution.outcome.ok)
        assertEquals(FetchError.HTTP_ERROR, execution.outcome.error)
        assertEquals(503, execution.outcome.httpCode)
        assertEquals(1, h.calls)
        assertTrue(h.sleeps.isEmpty())
    }

    @Test
    fun otherIoExceptionDoesNotRetryAndIsNotTransient() {
        val h = Harness()
        val execution = h.execute { throw IOException("connection reset") }

        assertFalse(execution.outcome.ok)
        assertEquals(FetchError.NETWORK, execution.outcome.error)
        assertEquals("네트워크 오류 — 연결을 확인하세요", execution.outcome.message)
        assertFalse(execution.outcome.transient)
        assertEquals(1, h.calls)
        assertTrue(h.sleeps.isEmpty())
    }

    @Test
    fun parseFailureIsNotTransientAndNotRetried() {
        val h = Harness()
        val execution = h.execute { "<html>bad gateway</html>" }

        assertFalse(execution.outcome.ok)
        assertEquals(FetchError.PARSE, execution.outcome.error)
        assertFalse(execution.outcome.transient)
        assertEquals(1, h.calls)
        assertTrue(h.sleeps.isEmpty())
    }

    @Test
    fun errorMessagesNeverContainUrlOrToken() {
        val secretToken = "tok-secret-1234567890"
        val secretUrl = "https://metrics.example.workers.dev/metrics"
        val h = Harness()
        val execution = h.execute { throw UnknownHostException("$secretUrl?token=$secretToken") }

        assertFalse(execution.outcome.message.contains(secretToken))
        assertFalse(execution.outcome.message.contains(secretUrl))
    }
}
