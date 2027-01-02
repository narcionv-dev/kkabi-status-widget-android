package com.kkabi.statuswidget

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 자동 출퇴근 시간대 전환(05:00~13:59 출근 · 14:00~04:59 퇴근) · 빈 API 키 안내 ·
 * 위젯 지하철 한 줄 스트립 포맷(접근 열차 없음 · 캐시 유지 + ⚠ 포함) 단위 테스트.
 */
class SubwayCommuteTest {

    /** 같은 응답 안에 출근(하행=1) · 퇴근(상행=0) 열차가 함께 들어 있다 — 시간대에 따라 골라 쓴다. */
    private val positionJson = """
        {
          "errorMessage": {"status": 200, "code": "INFO-000", "message": "정상 처리되었습니다.", "total": 6},
          "realtimePositionList": [
            {"subwayId":"1004","subwayNm":"4호선","statnNm":"노원","trainNo":"4258","updnLine":"1","statnTnm":"사당","trainSttus":"2","recptnDt":"2027-01-04 08:10:00"},
            {"subwayId":"1004","subwayNm":"4호선","statnNm":"상계","trainNo":"4260","updnLine":"1","statnTnm":"오이도","trainSttus":"1","recptnDt":"2027-01-04 08:10:00"},
            {"subwayId":"1004","subwayNm":"4호선","statnNm":"창동","trainNo":"4256","updnLine":"1","statnTnm":"창동","trainSttus":"0","recptnDt":"2027-01-04 08:10:00"},
            {"subwayId":"1004","subwayNm":"4호선","statnNm":"회현","trainNo":"4123","updnLine":"0","statnTnm":"당고개","trainSttus":"1","recptnDt":"2027-01-04 15:10:00"},
            {"subwayId":"1004","subwayNm":"4호선","statnNm":"서울역","trainNo":"4125","updnLine":"0","statnTnm":"진접","trainSttus":"2","recptnDt":"2027-01-04 15:10:00"},
            {"subwayId":"1004","subwayNm":"4호선","statnNm":"사당","trainNo":"4127","updnLine":"0","statnTnm":"창동","trainSttus":"2","recptnDt":"2027-01-04 15:10:00"}
          ]
        }
    """.trimIndent()

    private val upboundOnlyJson = """
        {"errorMessage":{"status":200,"code":"INFO-000"},
         "realtimePositionList":[
           {"subwayId":"1004","subwayNm":"4호선","statnNm":"회현","trainNo":"4123","updnLine":"0","statnTnm":"당고개","trainSttus":"1"}
         ]}
    """.trimIndent()

    private val emptyListJson =
        """{"errorMessage":{"status":200,"code":"INFO-000"},"realtimePositionList":[]}"""

    private fun kst(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, KST).toInstant().toEpochMilli()

    private fun strip(
        apiKeyConfigured: Boolean = true,
        config: SubwayConfig = SubwayConfig(),
        nowMs: Long,
        refreshing: Boolean = false,
        cachedJson: String? = null,
        lastError: String? = null,
    ): SubwayStripModel = buildSubwayStripModel(
        apiKeyConfigured = apiKeyConfigured,
        config = config,
        nowMs = nowMs,
        refreshing = refreshing,
        cachedJson = cachedJson,
        lastError = lastError,
    )

    // ---- 자동 출퇴근 시간대 ------------------------------------------------

    @Test
    fun autoModeSwitchesAt0500And1400Kst() {
        val mode = CommuteMode.AUTO
        assertEquals(CommuteLeg.MORNING, resolveCommuteLegForEpoch(mode, kst(2027, 1, 4, 5, 0)))
        assertEquals(CommuteLeg.MORNING, resolveCommuteLegForEpoch(mode, kst(2027, 1, 4, 8, 30)))
        assertEquals(CommuteLeg.MORNING, resolveCommuteLegForEpoch(mode, kst(2027, 1, 4, 13, 59)))
        assertEquals(CommuteLeg.EVENING, resolveCommuteLegForEpoch(mode, kst(2027, 1, 4, 14, 0)))
        assertEquals(CommuteLeg.EVENING, resolveCommuteLegForEpoch(mode, kst(2027, 1, 4, 23, 59)))
        assertEquals(CommuteLeg.EVENING, resolveCommuteLegForEpoch(mode, kst(2027, 1, 4, 0, 0)))
        assertEquals(CommuteLeg.EVENING, resolveCommuteLegForEpoch(mode, kst(2027, 1, 4, 4, 59)))

        for (hour in 5..13) assertEquals(CommuteLeg.MORNING, resolveCommuteLeg(CommuteMode.AUTO, hour))
        for (hour in listOf(0, 1, 2, 3, 4, 14, 15, 20, 23)) {
            assertEquals(CommuteLeg.EVENING, resolveCommuteLeg(CommuteMode.AUTO, hour))
        }
    }

    @Test
    fun manualMorningOrEveningIgnoresClock() {
        assertEquals(CommuteLeg.MORNING, resolveCommuteLegForEpoch(CommuteMode.MORNING, kst(2027, 1, 4, 22, 0)))
        assertEquals(CommuteLeg.MORNING, resolveCommuteLegForEpoch(CommuteMode.MORNING, kst(2027, 1, 4, 3, 0)))
        assertEquals(CommuteLeg.EVENING, resolveCommuteLegForEpoch(CommuteMode.EVENING, kst(2027, 1, 4, 8, 0)))
        assertEquals(CommuteLeg.EVENING, resolveCommuteLegForEpoch(CommuteMode.EVENING, kst(2027, 1, 4, 12, 59)))
        assertEquals(3, CommuteMode.entries.size) // 자동·출근·퇴근 3종
    }

    // ---- 빈 API 키 ----------------------------------------------------------

    @Test
    fun emptyApiKeyShowsGuidanceAndIgnoresCachedPositionEvenIfPresent() {
        val model = strip(
            apiKeyConfigured = false,
            nowMs = kst(2027, 1, 4, 8, 0),
            cachedJson = positionJson,
            lastError = "연결 오류",
        )
        assertEquals("🚇 지하철: 설정에서 서울 API 키 입력", model.text)
        assertEquals(SubwayTone.MUTED, model.tone)
        assertFalse(model.hasKey)
        assertEquals(SUBWAY_EMPTY_KEY_TEXT, model.text)
    }

    @Test
    fun emptyApiKeyGuidanceDoesNotDependOnTimeOfDay() {
        val morning = strip(apiKeyConfigured = false, nowMs = kst(2027, 1, 4, 8, 0))
        val evening = strip(apiKeyConfigured = false, nowMs = kst(2027, 1, 4, 19, 0))
        assertEquals("🚇 지하철: 설정에서 서울 API 키 입력", morning.text)
        assertEquals(morning.text, evening.text)
    }

    // ---- 정상 표시 ----------------------------------------------------------

    @Test
    fun morningStripShowsNearestDownboundTrainsToChangdong() {
        val model = strip(nowMs = kst(2027, 1, 4, 8, 0), cachedJson = positionJson)
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", model.text)
        assertEquals(SubwayTone.NORMAL, model.tone)
        assertTrue(model.hasKey)
        // 창동 종착(창동행)과 상행 열차는 끼지 않는다.
        assertFalse(model.text.contains("창동 진입"))
        assertFalse(model.text.contains("회현"))
    }

    @Test
    fun eveningStripShowsNearestUpboundTrainsToMyeongdong() {
        val model = strip(nowMs = kst(2027, 1, 4, 15, 0), cachedJson = positionJson)
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전)", model.text)
        assertEquals(SubwayTone.NORMAL, model.tone)
        // 사당(9전) 열차는 세 번째라 잘린다(창동까지 가는 열차라 필터는 통과).
        assertFalse(model.text.contains("사당"))
    }

    @Test
    fun sameCacheAutoSwitchesLegAt1400Kst() {
        val before = strip(nowMs = kst(2027, 1, 4, 13, 59), cachedJson = positionJson)
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", before.text)

        val after = strip(nowMs = kst(2027, 1, 4, 14, 0), cachedJson = positionJson)
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전)", after.text)
    }

    @Test
    fun manualModePinsLegRegardlessOfClock() {
        val morningFixed = strip(
            config = SubwayConfig(mode = CommuteMode.MORNING),
            nowMs = kst(2027, 1, 4, 20, 0),
            cachedJson = positionJson,
        )
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", morningFixed.text)

        val eveningFixed = strip(
            config = SubwayConfig(mode = CommuteMode.EVENING),
            nowMs = kst(2027, 1, 4, 8, 0),
            cachedJson = positionJson,
        )
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전)", eveningFixed.text)
    }

    @Test
    fun customDestinationAndLineNameAreApplied() {
        // 목적지를 사당까지로 바꾸면 사당까지 가는 열차(사당행·오이도행)만 남는다.
        val toSadang = strip(
            config = SubwayConfig(morningFrom = "창동", morningTo = "사당"),
            nowMs = kst(2027, 1, 4, 8, 0),
            cachedJson = positionJson,
        )
        assertEquals("🚇 창동→사당 · 노원 출발(1전) · 상계(2전)", toSadang.text)

        // 호선명을 바꾸면 4호선 행이 걸러져 접근 열차 없음.
        val otherLine = strip(
            config = SubwayConfig(lineName = "2호선"),
            nowMs = kst(2027, 1, 4, 8, 0),
            cachedJson = positionJson,
        )
        assertEquals("🚇 창동→명동 · 접근 열차 없음", otherLine.text)
        assertEquals(SubwayTone.MUTED, otherLine.tone)
    }

    @Test
    fun noApproachingTrainsShowsNamedEmptyMessage() {
        val emptyList = strip(nowMs = kst(2027, 1, 4, 8, 0), cachedJson = emptyListJson)
        assertEquals("🚇 창동→명동 · 접근 열차 없음", emptyList.text)
        assertEquals(SubwayTone.MUTED, emptyList.tone)
        assertTrue(emptyList.hasKey)

        // 출근 시간대인데 상행(퇴근 방면) 열차만 있는 경우
        val wrongDirection = strip(nowMs = kst(2027, 1, 4, 8, 0), cachedJson = upboundOnlyJson)
        assertEquals("🚇 창동→명동 · 접근 열차 없음", wrongDirection.text)
        assertEquals(SubwayTone.MUTED, wrongDirection.tone)
    }

    @Test
    fun firstLoadWithoutCacheShowsWaitingText() {
        val refreshing = strip(nowMs = kst(2027, 1, 4, 8, 0), refreshing = true)
        assertEquals("🚇 창동→명동 · 불러오는 중…", refreshing.text)
        assertEquals(SubwayTone.MUTED, refreshing.tone)

        val idle = strip(nowMs = kst(2027, 1, 4, 8, 0), refreshing = false)
        assertEquals("🚇 창동→명동 · 정보 없음", idle.text)
    }

    // ---- 실패 시 캐시 유지 + 짧은 상태 표기 -----------------------------------

    @Test
    fun failureWithCacheKeepsCachedTrainsAndAppendsWarning() {
        val model = strip(
            nowMs = kst(2027, 1, 4, 8, 0),
            cachedJson = positionJson,
            lastError = "연결 오류",
        )
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전) · ⚠", model.text)
        assertEquals(SubwayTone.WARN, model.tone)

        val evening = strip(
            nowMs = kst(2027, 1, 4, 15, 0),
            cachedJson = positionJson,
            lastError = "시간 초과",
        )
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전) · ⚠", evening.text)
        assertEquals(SubwayTone.WARN, evening.tone)
    }

    @Test
    fun failureWithEmptyCacheShowsShortErrorLabel() {
        val model = strip(nowMs = kst(2027, 1, 4, 8, 0), lastError = "API 키 확인")
        assertEquals("🚇 창동→명동 · ⚠ API 키 확인", model.text)
        assertEquals(SubwayTone.WARN, model.tone)
        assertTrue(model.hasKey)

        val timeout = strip(nowMs = kst(2027, 1, 4, 19, 0), lastError = "시간 초과")
        assertEquals("🚇 명동→창동 · ⚠ 시간 초과", timeout.text)
        assertEquals(SubwayTone.WARN, timeout.tone)
    }

    @Test
    fun failureWithCachedEmptyResultKeepsEmptyMessageAndWarning() {
        val model = strip(
            nowMs = kst(2027, 1, 4, 8, 0),
            cachedJson = emptyListJson,
            lastError = "연결 오류",
        )
        assertEquals("🚇 창동→명동 · 접근 열차 없음 · ⚠", model.text)
        assertEquals(SubwayTone.WARN, model.tone)
    }

    @Test
    fun failureLabelTakesPrecedenceOverWaitingWhenNoCache() {
        val model = strip(
            nowMs = kst(2027, 1, 4, 8, 0),
            refreshing = true,
            lastError = "응답 오류",
        )
        assertEquals("🚇 창동→명동 · ⚠ 응답 오류", model.text)
        assertEquals(SubwayTone.WARN, model.tone)
    }
}
