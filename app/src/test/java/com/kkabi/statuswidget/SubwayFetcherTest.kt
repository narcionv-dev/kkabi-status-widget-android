package com.kkabi.statuswidget

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 지하철 실시간 위치(`realtimePosition`) 요청 재시도(`UnknownHostException`·`SocketTimeoutException` 1회 재시도) ·
 * API 키 오류/빈 응답 처리 · 실패 시 기존 캐시 유지([SubwayCoordinator]) · 빈 키 요청 0회 단위 테스트.
 */
class SubwayFetcherTest {

    private val positionJson = """
        {"errorMessage":{"status":200,"code":"INFO-000","message":"정상 처리되었습니다."},
         "realtimePositionList":[
           {"subwayId":"1004","subwayNm":"4호선","statnNm":"노원","trainNo":"4258","updnLine":"1","statnTnm":"사당","trainSttus":"2","recptnDt":"2027-01-04 08:10:00"},
           {"subwayId":"1004","subwayNm":"4호선","statnNm":"상계","trainNo":"4260","updnLine":"1","statnTnm":"오이도","trainSttus":"1","recptnDt":"2027-01-04 08:10:00"},
           {"subwayId":"1004","subwayNm":"4호선","statnNm":"회현","trainNo":"4123","updnLine":"0","statnTnm":"당고개","trainSttus":"1","recptnDt":"2027-01-04 08:10:00"},
           {"subwayId":"1004","subwayNm":"4호선","statnNm":"서울역","trainNo":"4125","updnLine":"0","statnTnm":"진접","trainSttus":"2","recptnDt":"2027-01-04 08:10:00"}
         ]}
    """.trimIndent()

    private val emptyJson =
        """{"errorMessage":{"status":200,"code":"INFO-200","message":"해당하는 데이터가 없습니다."}}"""

    private val invalidKeyJson =
        """{"errorMessage":{"status":200,"code":"INFO-100","message":"인증키가 유효하지 않습니다."}}"""

    private class Harness {
        val sleeps = mutableListOf<Long>()
        var calls = 0
        val fetcher = SubwayFetcher(sleep = { sleeps += it })

        fun execute(step: (Int) -> String): SubwayFetchExecution =
            fetcher.execute {
                calls++
                step(calls)
            }
    }

    private fun kst(hour: Int, minute: Int = 0): Long =
        ZonedDateTime.of(2027, 1, 4, hour, minute, 0, 0, KST).toInstant().toEpochMilli()

    // ---- 재시도 ------------------------------------------------------------

    @Test
    fun retriesOnceAfterUnknownHostThenSucceeds() {
        val h = Harness()
        val execution = h.execute { attempt ->
            if (attempt == 1) throw UnknownHostException("swopenapi.seoul.go.kr")
            positionJson
        }
        assertTrue(execution.outcome.ok)
        assertNull(execution.outcome.error)
        assertEquals(listOf("4258", "4260", "4123", "4125"), execution.outcome.positions.map { it.trainNo })
        assertEquals(positionJson, execution.body)
        assertEquals(2, h.calls)
        assertEquals(listOf(1_500L), h.sleeps)
        assertEquals(1_500L, SubwayFetcher.DEFAULT_RETRY_DELAY_MS)
    }

    @Test
    fun retriesOnceAfterSocketTimeoutThenSucceeds() {
        val h = Harness()
        val execution = h.execute { attempt ->
            if (attempt == 1) throw SocketTimeoutException("connect timed out")
            positionJson
        }
        assertTrue(execution.outcome.ok)
        assertEquals(200, execution.outcome.httpCode)
        assertEquals("노원", execution.outcome.positions.first().stationName)
        assertEquals(2, h.calls)
        assertEquals(listOf(1_500L), h.sleeps)
    }

    @Test
    fun unknownHostTwiceFailsWithShortNetworkLabelAfterTwoAttempts() {
        val h = Harness()
        val execution = h.execute { throw UnknownHostException("swopenapi.seoul.go.kr") }
        assertFalse(execution.outcome.ok)
        assertEquals(SubwayFetchError.NETWORK, execution.outcome.error)
        assertEquals("연결 오류", execution.outcome.message)
        assertEquals(2, h.calls)
        assertEquals(listOf(1_500L), h.sleeps)
    }

    @Test
    fun socketTimeoutTwiceFailsWithShortTimeoutLabelAfterTwoAttempts() {
        val h = Harness()
        val execution = h.execute { throw SocketTimeoutException("Read timed out") }
        assertFalse(execution.outcome.ok)
        assertEquals(SubwayFetchError.TIMEOUT, execution.outcome.error)
        assertEquals("시간 초과", execution.outcome.message)
        assertEquals(2, h.calls)
        assertEquals(listOf(1_500L), h.sleeps)
    }

    // ---- 재시도하지 않는 실패 ------------------------------------------------

    @Test
    fun httpErrorsDoNotRetryAndUseShortLabels() {
        val unauthorized = Harness()
        val r401 = unauthorized.execute { throw HttpStatusException(401) }
        assertFalse(r401.outcome.ok)
        assertEquals(SubwayFetchError.HTTP_ERROR, r401.outcome.error)
        assertEquals("API 키 확인", r401.outcome.message)
        assertEquals(401, r401.outcome.httpCode)
        assertEquals(1, unauthorized.calls)
        assertTrue(unauthorized.sleeps.isEmpty())

        val server = Harness()
        val r500 = server.execute { throw HttpStatusException(500) }
        assertEquals(SubwayFetchError.HTTP_ERROR, r500.outcome.error)
        assertEquals("서버 오류", r500.outcome.message)
        assertEquals(1, server.calls)
        assertTrue(server.sleeps.isEmpty())

        val rate = Harness()
        val r429 = rate.execute { throw HttpStatusException(429) }
        assertEquals("요청 한도 초과", r429.outcome.message)
        assertEquals(1, rate.calls)
    }

    @Test
    fun invalidKeyIsNotRetried() {
        // HTTP 200 + errorMessage INFO-100
        val bodyHarness = Harness()
        val bodyResult = bodyHarness.execute { invalidKeyJson }
        assertFalse(bodyResult.outcome.ok)
        assertEquals(SubwayFetchError.INVALID_KEY, bodyResult.outcome.error)
        assertEquals("API 키 확인", bodyResult.outcome.message)
        assertEquals(1, bodyHarness.calls)
        assertTrue(bodyHarness.sleeps.isEmpty())

        // 비정상 HTTP 코드의 본문이 인증키 오류인 경우
        val exHarness = Harness()
        val exResult = exHarness.execute { throw SubwayInvalidKeyException() }
        assertEquals(SubwayFetchError.INVALID_KEY, exResult.outcome.error)
        assertEquals("API 키 확인", exResult.outcome.message)
        assertEquals(1, exHarness.calls)
        assertTrue(exHarness.sleeps.isEmpty())
    }

    @Test
    fun malformedOrApiErrorBodyIsNotRetried() {
        val parseHarness = Harness()
        val parseResult = parseHarness.execute { "<html>bad gateway</html>" }
        assertFalse(parseResult.outcome.ok)
        assertEquals(SubwayFetchError.PARSE, parseResult.outcome.error)
        assertEquals("응답 오류", parseResult.outcome.message)
        assertEquals(1, parseHarness.calls)

        val apiHarness = Harness()
        val apiResult = apiHarness.execute { """{"errorMessage":{"status":500,"code":"ERROR-300","message":"필수 값 누락"}}""" }
        assertEquals(SubwayFetchError.HTTP_ERROR, apiResult.outcome.error)
        assertEquals("서버 오류", apiResult.outcome.message)
        assertEquals(1, apiHarness.calls)
    }

    @Test
    fun emptyInfo200IsSuccessWithoutPositions() {
        val h = Harness()
        val execution = h.execute { emptyJson }
        assertTrue(execution.outcome.ok)
        assertTrue(execution.outcome.positions.isEmpty())
        assertEquals(emptyJson, execution.body)
        assertEquals(1, h.calls)
    }

    @Test
    fun otherIoExceptionDoesNotRetry() {
        val h = Harness()
        val execution = h.execute { throw IOException("connection reset") }
        assertFalse(execution.outcome.ok)
        assertEquals(SubwayFetchError.NETWORK, execution.outcome.error)
        assertEquals("연결 오류", execution.outcome.message)
        assertEquals(1, h.calls)
        assertTrue(h.sleeps.isEmpty())
    }

    @Test
    fun errorMessagesNeverContainApiKeyOrUrl() {
        val secretKey = "abcdef1234567890SECRET"
        val secretUrl = "https://swopenapi.seoul.go.kr/api/subway/$secretKey/json/realtimePosition/0/100/4%ED%98%B8%EC%84%A0"
        val h = Harness()
        val execution = h.execute { throw UnknownHostException(secretUrl) }
        assertFalse(execution.outcome.message.contains(secretKey))
        assertFalse(execution.outcome.message.contains("swopenapi"))
        assertFalse(execution.outcome.message.contains("http"))
    }

    // ---- 실패 시 기존 캐시 유지 ([SubwayCoordinator] + 가짜 캐시) -----------------

    private class FakeCache : SubwayCache {
        var json: String? = null
        var line: String? = null
        var fetchedAt: Long? = null
        var error: String? = null
        var errorLine: String? = null

        override fun saveSuccess(lineName: String, body: String, fetchedAtMs: Long) {
            json = body
            line = lineName
            fetchedAt = fetchedAtMs
            error = null
            errorLine = null
        }

        override fun saveError(lineName: String, message: String) {
            error = message
            errorLine = lineName
        }

        fun stripModel(config: SubwayConfig, apiKey: String, nowMs: Long): SubwayStripModel =
            buildSubwayStripModel(
                apiKeyConfigured = apiKey.isNotBlank(),
                config = config,
                nowMs = nowMs,
                cachedJson = json?.takeIf { line == config.lineName },
                lastError = error?.takeIf { errorLine == config.lineName },
            )
    }

    @Test
    fun emptyKeyMakesZeroRequestsAndLeavesCacheUntouched() {
        val cache = FakeCache()
        var requests = 0
        val result = SubwayCoordinator().refresh(
            apiKey = "  ",
            config = SubwayConfig(),
            cache = cache,
            request = {
                requests++
                positionJson
            },
        )
        assertTrue(result.keyMissing)
        assertEquals(0, result.attemptedLines)
        assertEquals(0, requests)
        assertNull(cache.json)
        assertNull(cache.error)
    }

    @Test
    fun successRequestsLineOnceAndCachesBodyWithLineName() {
        val cache = FakeCache()
        val requestedLines = mutableListOf<String>()
        val coordinator = SubwayCoordinator(now = { 1_700_000_000_000L })
        val result = coordinator.refresh(
            apiKey = "KEY",
            config = SubwayConfig(),
            cache = cache,
            request = { line ->
                requestedLines += line
                positionJson
            },
        )
        assertEquals(listOf("4호선"), requestedLines)
        assertEquals(1, result.attemptedLines)
        assertEquals(1, result.succeededLines)
        assertEquals(0, result.failedLines)
        assertEquals("4호선", cache.line)
        assertEquals(positionJson, cache.json)
        assertEquals(1_700_000_000_000L, cache.fetchedAt)
        assertNull(cache.error)
    }

    @Test
    fun networkFailureKeepsPreviousCacheAndAddsWarningThenNextSuccessClearsIt() {
        val cache = FakeCache()
        val config = SubwayConfig()
        val morningNow = kst(8)
        val sleepLog = mutableListOf<Long>()
        val failingFetcher = SubwayFetcher(sleep = { sleepLog += it })
        var clock = 1_700_000_000_000L

        // 1) 첫 성공 — 캐시 저장, 출근·퇴근 모두 같은 응답에서 고른다
        val first = SubwayCoordinator(failingFetcher, now = { clock }).refresh("KEY", config, cache) { positionJson }
        assertEquals(1, first.succeededLines)
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", cache.stripModel(config, "KEY", morningNow).text)
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전)", cache.stripModel(config, "KEY", kst(15)).text)
        val cachedAt = cache.fetchedAt

        // 2) 다음 갱신에서 네트워크 실패(DNS 2회) — 캐시는 그대로, 오류 라벨만 붙는다
        clock = 1_700_001_800_000L
        val failed = SubwayCoordinator(failingFetcher, now = { clock }).refresh("KEY", config, cache) {
            throw UnknownHostException("swopenapi.seoul.go.kr")
        }
        assertEquals(0, failed.succeededLines)
        assertEquals(1, failed.failedLines)
        assertEquals(positionJson, cache.json)
        assertEquals(cachedAt, cache.fetchedAt) // 시각도 그대로
        assertEquals("연결 오류", cache.error)
        assertEquals(listOf(1_500L), sleepLog) // 1회만 재시도

        val staleMorning = cache.stripModel(config, "KEY", morningNow)
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전) · ⚠", staleMorning.text)
        assertEquals(SubwayTone.WARN, staleMorning.tone)
        val staleEvening = cache.stripModel(config, "KEY", kst(15))
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전) · ⚠", staleEvening.text)
        assertEquals(SubwayTone.WARN, staleEvening.tone)

        // 3) 다음 갱신 성공 — 오류가 지워지고 정상 문구로 돌아온다
        val recovered = SubwayCoordinator(failingFetcher, now = { clock }).refresh("KEY", config, cache) { positionJson }
        assertEquals(1, recovered.succeededLines)
        assertNull(cache.error)
        val fresh = cache.stripModel(config, "KEY", morningNow)
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", fresh.text)
        assertEquals(SubwayTone.NORMAL, fresh.tone)
    }

    @Test
    fun failureBeforeAnyCacheShowsShortErrorLabelWithoutCachedText() {
        val cache = FakeCache()
        val config = SubwayConfig()
        val result = SubwayCoordinator().refresh("KEY", config, cache) {
            throw IOException("connection reset")
        }
        assertEquals(0, result.succeededLines)
        assertEquals(1, result.failedLines)
        val model = cache.stripModel(config, "KEY", kst(8))
        assertEquals("🚇 창동→명동 · ⚠ 연결 오류", model.text)
        assertEquals(SubwayTone.WARN, model.tone)
        assertNull(cache.json)
    }

    @Test
    fun timeoutFailureUsesTimeoutLabelInCache() {
        val cache = FakeCache()
        val config = SubwayConfig()
        SubwayCoordinator().refresh("KEY", config, cache) { throw SocketTimeoutException("Read timed out") }
        assertEquals("시간 초과", cache.error)
        assertEquals("4호선", cache.errorLine)
        assertEquals("🚇 창동→명동 · ⚠ 시간 초과", cache.stripModel(config, "KEY", kst(8)).text)
    }

    @Test
    fun cacheFromAnotherLineIsIgnoredAfterLineChange() {
        val cache = FakeCache()
        cache.saveSuccess("2호선", positionJson, 1_700_000_000_000L)
        // 설정 호선은 4호선 — 2호선 캐시는 섞이지 않는다.
        val model = cache.stripModel(SubwayConfig(), "KEY", kst(8))
        assertEquals("🚇 창동→명동 · 정보 없음", model.text)

        cache.saveError("2호선", "연결 오류")
        assertEquals("🚇 창동→명동 · 정보 없음", cache.stripModel(SubwayConfig(), "KEY", kst(8)).text)
    }
}
