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
 * `POST /widget/update-apply` 원격 업데이트 클라이언트 단위 테스트.
 *
 * - `202` → 완료 문구 · `429 retry_after_sec` → 쿨다운 초 포함 문구 · `401` → 인증 실패 문구(토큰·URL 미노출)
 * - 토큰 공백 → 요청 0회 & 설정 안내
 * - 요청 형식: `POST` · `…/widget/update-apply` · 본문 `{}` · `Authorization: Bearer <RELAY_TOKEN>`
 */
class WidgetUpdateClientTest {

    private val metricsUrl = "https://relay.example.workers.dev/metrics"
    private val relayToken = "relay-secret-token-123"

    /** 보낸 요청을 기록하고 준비된 응답(또는 예외)을 돌려주는 가짜 전송. */
    private class Harness {
        val requests = mutableListOf<UpdateRequest>()
        var respond: (UpdateRequest) -> UpdateHttpResponse = { UpdateHttpResponse(202) }

        val client = WidgetUpdateClient { request ->
            requests += request
            respond(request)
        }
    }

    @Test
    fun accepted202ReturnsQueuedMessage() {
        val h = Harness()
        h.respond = { UpdateHttpResponse(202, """{"ok":true,"queued":true,"cooldown_sec":60}""") }

        val outcome = h.client.apply(metricsUrl, relayToken)

        assertTrue(outcome.ok)
        assertEquals("S21 업데이트 요청 완료 (최대 60초 내 반영)", outcome.message)
        assertEquals(202, outcome.httpCode)
        assertEquals(1, h.requests.size)
    }

    @Test
    fun cooldown429IncludesRetryAfterSeconds() {
        val h = Harness()
        h.respond = {
            UpdateHttpResponse(429, """{"ok":false,"error":"cooldown","retry_after_sec":47}""", "47")
        }

        val outcome = h.client.apply(metricsUrl, relayToken)

        assertFalse(outcome.ok)
        assertEquals("잠시 후 다시 시도하세요 (47초 쿨다운)", outcome.message)
        assertEquals(429, outcome.httpCode)
    }

    @Test
    fun cooldown429FallsBackToRetryAfterHeader() {
        val outcome = evaluateUpdateResponse(429, body = "", retryAfterHeader = "12")

        assertFalse(outcome.ok)
        assertEquals("잠시 후 다시 시도하세요 (12초 쿨다운)", outcome.message)
    }

    @Test
    fun cooldown429WithoutRetryInfoUsesFixedMessage() {
        val outcome = evaluateUpdateResponse(429, body = "not-json", retryAfterHeader = null)

        assertFalse(outcome.ok)
        assertEquals(WidgetUpdateClient.MSG_TOO_MANY, outcome.message)
    }

    @Test
    fun unauthorized401ShowsTokenMessageWithoutLeakingSecrets() {
        val h = Harness()
        h.respond = { UpdateHttpResponse(401, """{"ok":false,"error":"unauthorized"}""") }

        val outcome = h.client.apply(metricsUrl, relayToken)

        assertFalse(outcome.ok)
        assertEquals("인증 실패 — RELAY_TOKEN을 확인하세요", outcome.message)
        assertEquals(401, outcome.httpCode)
        assertFalse(outcome.message.contains(relayToken))
        assertFalse(outcome.message.contains("workers.dev"))
    }

    @Test
    fun blankTokenSkipsRequestAndReturnsGuidance() {
        val h = Harness()

        val outcome = h.client.apply(metricsUrl, "   ")

        assertFalse(outcome.ok)
        assertTrue(outcome.needsToken)
        assertEquals(WidgetUpdateClient.MSG_NO_TOKEN, outcome.message)
        assertTrue(outcome.message.contains("RELAY_TOKEN"))
        assertEquals(0, h.requests.size)
    }

    @Test
    fun requestUsesPostPathJsonBodyAndBearerHeader() {
        val h = Harness()
        h.respond = { UpdateHttpResponse(202) }

        val outcome = h.client.apply(metricsUrl, "  $relayToken  ")

        assertTrue(outcome.ok)
        assertEquals(1, h.requests.size)
        val request = h.requests.single()
        assertEquals("POST", request.method)
        assertEquals("https://relay.example.workers.dev/widget/update-apply", request.url)
        assertEquals("{}", request.body)
        assertEquals("Bearer $relayToken", request.headers["Authorization"])
        assertEquals("application/json", request.headers["Content-Type"])
    }

    @Test
    fun updateApplyUrlKeepsBasePathPrefix() {
        assertEquals(
            "https://relay.example.workers.dev/widget/update-apply",
            updateApplyUrl("https://relay.example.workers.dev/metrics"),
        )
        assertEquals(
            "https://relay.example.workers.dev/widget/update-apply",
            updateApplyUrl("https://relay.example.workers.dev"),
        )
        assertEquals(
            "https://relay.example.workers.dev/relay/widget/update-apply",
            updateApplyUrl("https://relay.example.workers.dev/relay/metrics"),
        )
        assertNull(updateApplyUrl(""))
        assertNull(updateApplyUrl("   "))
    }

    @Test
    fun invalidWorkerUrlReturnsFixedMessageWithoutRequest() {
        val h = Harness()

        val outcome = h.client.apply("", relayToken)

        assertFalse(outcome.ok)
        assertEquals(WidgetUpdateClient.MSG_NO_URL, outcome.message)
        assertEquals(0, h.requests.size)
    }

    @Test
    fun httpErrorsUseConciseFixedMessages() {
        val h = Harness()
        h.respond = { UpdateHttpResponse(503, "<html>error</html>") }
        val outcome = h.client.apply(metricsUrl, relayToken)
        assertFalse(outcome.ok)
        assertEquals("Worker 오류(HTTP 503) — 잠시 후 다시 시도하세요", outcome.message)
        assertEquals(503, outcome.httpCode)
        assertFalse(outcome.message.contains("<html>"))

        assertEquals("요청 형식 오류(HTTP 400)", evaluateUpdateResponse(400).message)
        assertEquals("허용되지 않는 요청(HTTP 405)", evaluateUpdateResponse(405).message)
        assertEquals("요청 실패(HTTP 418)", evaluateUpdateResponse(418).message)
    }

    @Test
    fun networkExceptionsUseFixedMessagesWithoutLeakingSecrets() {
        val cases = listOf(
            UnknownHostException("relay.example.workers.dev") to WidgetUpdateClient.MSG_DNS,
            SocketTimeoutException("timeout") to WidgetUpdateClient.MSG_TIMEOUT,
            IOException("connection reset") to WidgetUpdateClient.MSG_NETWORK,
            IllegalStateException("boom") to WidgetUpdateClient.MSG_FAILED,
        )
        for ((error, expected) in cases) {
            val h = Harness()
            h.respond = { throw error }
            val outcome = h.client.apply(metricsUrl, relayToken)
            assertFalse(outcome.ok)
            assertEquals(expected, outcome.message)
            assertEquals(1, h.requests.size)
            assertFalse(outcome.message.contains(relayToken))
            assertFalse(outcome.message.contains("workers.dev"))
        }
    }
}
