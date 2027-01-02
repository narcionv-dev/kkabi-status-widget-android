package com.kkabi.statuswidget

import java.io.File
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 자동 출퇴근 시간대 전환(v0.2.9: 08:30~09:59 출근 · 10:00~20:29 숨김 · 20:30~21:59 퇴근 · 22:00~08:29 야간 숨김) ·
 * 빈 API 키 안내 · 위젯 지하철 한 줄 스트립 포맷(접근 열차 없음 · 캐시 유지 + ⚠ 포함) 단위 테스트.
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
        myName: String = "",
        todaySchedule: String? = null,
    ): SubwayStripModel = buildSubwayStripModel(
        apiKeyConfigured = apiKeyConfigured,
        config = config,
        nowMs = nowMs,
        refreshing = refreshing,
        cachedJson = cachedJson,
        lastError = lastError,
        myName = myName,
        todaySchedule = todaySchedule,
    )

    // ---- 자동 출퇴근 시간대 (v0.2.9) ---------------------------------------

    @Test
    fun autoModeBoundariesHideDuringWorkHoursAndAtNight() {
        val mode = CommuteMode.AUTO
        // 00:00·04:59·08:29 야간 숨김 / 08:30·09:59 출근 / 10:00·20:29 근무시간 숨김 /
        // 20:30·21:59 퇴근 / 22:00·23:59 야간 숨김
        fun state(hour: Int, minute: Int) = resolveSubwayDisplay(mode, kst(2027, 1, 4, hour, minute))

        assertFalse(state(0, 0).visible)
        assertEquals(SubwayHiddenReason.NIGHT_OFF_HOURS, state(0, 0).hiddenReason)
        assertNull(state(0, 0).leg)
        assertFalse(state(4, 59).visible)
        assertEquals(SubwayHiddenReason.NIGHT_OFF_HOURS, state(4, 59).hiddenReason)
        assertFalse(state(8, 29).visible)
        assertEquals(SubwayHiddenReason.NIGHT_OFF_HOURS, state(8, 29).hiddenReason)

        assertEquals(CommuteLeg.MORNING, state(8, 30).leg)
        assertTrue(state(8, 30).visible)
        assertEquals(CommuteLeg.MORNING, state(9, 59).leg)
        assertTrue(state(9, 59).visible)

        assertFalse(state(10, 0).visible)
        assertEquals(SubwayHiddenReason.WORK_HOURS, state(10, 0).hiddenReason)
        assertNull(state(10, 0).leg)
        assertFalse(state(20, 29).visible)
        assertEquals(SubwayHiddenReason.WORK_HOURS, state(20, 29).hiddenReason)

        assertEquals(CommuteLeg.EVENING, state(20, 30).leg)
        assertTrue(state(20, 30).visible)
        assertEquals(CommuteLeg.EVENING, state(21, 59).leg)
        assertTrue(state(21, 59).visible)

        assertFalse(state(22, 0).visible)
        assertEquals(SubwayHiddenReason.NIGHT_OFF_HOURS, state(22, 0).hiddenReason)
        assertNull(state(22, 0).leg)
        assertFalse(state(23, 59).visible)
        assertEquals(SubwayHiddenReason.NIGHT_OFF_HOURS, state(23, 59).hiddenReason)
    }

    @Test
    fun autoMinuteBoundariesCoverWholeDay() {
        // 분 단위 경계 그대로 — 08:29(509) 야간 숨김 · 08:30(510) 출근 · 09:59(599) 출근 ·
        // 10:00(600) 숨김 · 20:29(1229) 숨김 · 20:30(1230) 퇴근 · 21:59(1319) 퇴근 · 22:00(1320) 야간 숨김
        assertEquals(SubwayHiddenReason.NIGHT_OFF_HOURS, resolveAutoSubwayDisplay(8 * 60 + 29).hiddenReason)
        assertEquals(CommuteLeg.MORNING, resolveAutoSubwayDisplay(8 * 60 + 30).leg)
        assertEquals(CommuteLeg.MORNING, resolveAutoSubwayDisplay(9 * 60 + 59).leg)
        assertFalse(resolveAutoSubwayDisplay(10 * 60).visible)
        assertFalse(resolveAutoSubwayDisplay(20 * 60 + 29).visible)
        assertEquals(CommuteLeg.EVENING, resolveAutoSubwayDisplay(20 * 60 + 30).leg)
        assertEquals(CommuteLeg.EVENING, resolveAutoSubwayDisplay(21 * 60 + 59).leg)
        assertFalse(resolveAutoSubwayDisplay(22 * 60).visible)
        assertEquals(SubwayHiddenReason.NIGHT_OFF_HOURS, resolveAutoSubwayDisplay(22 * 60).hiddenReason)

        // 하루 중 표시 시간(출근 90분 + 퇴근 90분 = 180분), 근무시간 숨김 630분, 야간 숨김 630분
        val visibleMinutes = (0 until 24 * 60).count { resolveAutoSubwayDisplay(it).visible }
        assertEquals(180, visibleMinutes)
        val workHiddenMinutes = (0 until 24 * 60).count {
            resolveAutoSubwayDisplay(it).hiddenReason == SubwayHiddenReason.WORK_HOURS
        }
        assertEquals(630, workHiddenMinutes)
        val nightHiddenMinutes = (0 until 24 * 60).count {
            resolveAutoSubwayDisplay(it).hiddenReason == SubwayHiddenReason.NIGHT_OFF_HOURS
        }
        assertEquals(630, nightHiddenMinutes)
        assertEquals(24 * 60, visibleMinutes + workHiddenMinutes + nightHiddenMinutes)
    }

    @Test
    fun nightHoursSkipSubwayApiCallThroughShouldFetch() {
        // 22:00~08:29 은 표시 상태가 숨김 → SubwayRepository.shouldFetch 가 false 라 API 호출을 생략한다.
        val repository = File(System.getProperty("user.dir") ?: ".").absoluteFile.let { start ->
            var dir: File? = start
            while (dir != null) {
                val candidate = File(dir, "app/src/main/java/com/kkabi/statuswidget/SubwayRepository.kt")
                if (candidate.isFile) return@let candidate.readText()
                dir = dir.parentFile
            }
            throw AssertionError("SubwayRepository.kt 를 찾지 못했습니다")
        }
        assertTrue(repository.contains("resolveSubwayDisplay(config.mode, nowMs, myName, todaySchedule).visible"))
        for (minute in listOf(0, 8 * 60 + 29, 22 * 60, 23 * 60 + 59)) {
            assertEquals(SubwayHiddenReason.NIGHT_OFF_HOURS, resolveAutoSubwayDisplay(minute).hiddenReason)
            assertFalse(resolveAutoSubwayDisplay(minute).visible)
        }
        // 수동 고정(출근/퇴근)은 23:00 에도 표시 → API 호출 유지
        assertEquals(CommuteLeg.MORNING, resolveSubwayDisplay(CommuteMode.MORNING, kst(2027, 1, 4, 23, 0)).leg)
        assertEquals(CommuteLeg.EVENING, resolveSubwayDisplay(CommuteMode.EVENING, kst(2027, 1, 4, 23, 0)).leg)
        assertTrue(resolveSubwayDisplay(CommuteMode.MORNING, kst(2027, 1, 4, 23, 0)).visible)
        assertTrue(resolveSubwayDisplay(CommuteMode.EVENING, kst(2027, 1, 4, 23, 0)).visible)
    }

    @Test
    fun manualMorningOrEveningIgnoresClockAndDayOff() {
        val offToday = "오늘(1/4) 휴무 민균·현석 | 내일(1/5) 휴무 호년"
        // 수동 출근 고정 — 시간(22:30·23:00·03:00·12:00)과 오늘 휴무와 무관하게 항상 출근 표시
        assertEquals(
            CommuteLeg.MORNING,
            resolveSubwayDisplay(CommuteMode.MORNING, kst(2027, 1, 4, 22, 0)).leg,
        )
        assertEquals(
            CommuteLeg.MORNING,
            resolveSubwayDisplay(CommuteMode.MORNING, kst(2027, 1, 4, 3, 0)).leg,
        )
        val manualMorningAtNoon = resolveSubwayDisplay(
            CommuteMode.MORNING,
            kst(2027, 1, 4, 12, 0),
            myName = "민균",
            todaySchedule = offToday,
        )
        assertTrue(manualMorningAtNoon.visible)
        assertEquals(CommuteLeg.MORNING, manualMorningAtNoon.leg)

        // 수동 퇴근 고정 — 08:00·12:59·오늘 휴무에도 항상 퇴근 표시
        assertEquals(
            CommuteLeg.EVENING,
            resolveSubwayDisplay(CommuteMode.EVENING, kst(2027, 1, 4, 8, 0)).leg,
        )
        assertEquals(
            CommuteLeg.EVENING,
            resolveSubwayDisplay(CommuteMode.EVENING, kst(2027, 1, 4, 12, 59)).leg,
        )
        val manualEveningAtNoon = resolveSubwayDisplay(
            CommuteMode.EVENING,
            kst(2027, 1, 4, 12, 0),
            myName = "민균",
            todaySchedule = offToday,
        )
        assertTrue(manualEveningAtNoon.visible)
        assertEquals(CommuteLeg.EVENING, manualEveningAtNoon.leg)
        assertEquals(3, CommuteMode.entries.size) // 자동·출근·퇴근 3종
    }

    // ---- 빈 API 키 ----------------------------------------------------------

    @Test
    fun emptyApiKeyShowsGuidanceAndIgnoresCachedPositionEvenIfPresent() {
        val model = strip(
            apiKeyConfigured = false,
            nowMs = kst(2027, 1, 4, 9, 0),
            cachedJson = positionJson,
            lastError = "연결 오류",
        )
        assertEquals("🚇 지하철: 설정에서 서울 API 키 입력", model.text)
        assertEquals(SubwayTone.MUTED, model.tone)
        assertFalse(model.hasKey)
        assertTrue(model.visible)
        assertEquals(SUBWAY_EMPTY_KEY_TEXT, model.text)
    }

    @Test
    fun emptyApiKeyGuidanceDoesNotDependOnTimeOfDay() {
        val morning = strip(apiKeyConfigured = false, nowMs = kst(2027, 1, 4, 9, 0))
        val evening = strip(apiKeyConfigured = false, nowMs = kst(2027, 1, 4, 21, 0))
        assertEquals("🚇 지하철: 설정에서 서울 API 키 입력", morning.text)
        assertEquals(morning.text, evening.text)
    }

    // ---- 정상 표시 ----------------------------------------------------------

    @Test
    fun morningStripShowsNearestDownboundTrainsToChangdong() {
        val model = strip(nowMs = kst(2027, 1, 4, 9, 0), cachedJson = positionJson)
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", model.text)
        assertEquals(SubwayTone.NORMAL, model.tone)
        assertTrue(model.hasKey)
        assertTrue(model.visible)
        // 창동 종착(창동행)과 상행 열차는 끼지 않는다.
        assertFalse(model.text.contains("창동 진입"))
        assertFalse(model.text.contains("회현"))
    }

    @Test
    fun eveningStripShowsNearestUpboundTrainsToMyeongdong() {
        val model = strip(nowMs = kst(2027, 1, 4, 21, 0), cachedJson = positionJson)
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전)", model.text)
        assertEquals(SubwayTone.NORMAL, model.tone)
        // 사당(9전) 열차는 세 번째라 잘린다(창동까지 가는 열차라 필터는 통과).
        assertFalse(model.text.contains("사당"))
    }

    @Test
    fun sameCacheAutoSwitchesLegAtBoundariesAndHidesAt1000() {
        val before = strip(nowMs = kst(2027, 1, 4, 9, 59), cachedJson = positionJson)
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", before.text)
        assertTrue(before.visible)

        // 10:00 ~ 20:29 숨김 — 같은 캐시가 있어도 모델은 숨김
        val hiddenAt1000 = strip(nowMs = kst(2027, 1, 4, 10, 0), cachedJson = positionJson)
        assertFalse(hiddenAt1000.visible)
        assertEquals(SubwayHiddenReason.WORK_HOURS, hiddenAt1000.hiddenReason)
        assertEquals("", hiddenAt1000.text)

        val hiddenAt2029 = strip(nowMs = kst(2027, 1, 4, 20, 29), cachedJson = positionJson)
        assertFalse(hiddenAt2029.visible)
        assertEquals(SubwayHiddenReason.WORK_HOURS, hiddenAt2029.hiddenReason)

        // 20:30 ~ 21:59 퇴근 표시
        val after = strip(nowMs = kst(2027, 1, 4, 20, 30), cachedJson = positionJson)
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전)", after.text)
        assertTrue(after.visible)

        val at2159 = strip(nowMs = kst(2027, 1, 4, 21, 59), cachedJson = positionJson)
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전)", at2159.text)
        assertTrue(at2159.visible)

        // 22:00 ~ 08:29 야간 숨김 — 같은 캐시가 있어도 모델은 숨김
        val nightAt2200 = strip(nowMs = kst(2027, 1, 4, 22, 0), cachedJson = positionJson)
        assertFalse(nightAt2200.visible)
        assertEquals(SubwayHiddenReason.NIGHT_OFF_HOURS, nightAt2200.hiddenReason)
        assertEquals("", nightAt2200.text)
    }

    @Test
    fun manualModePinsLegRegardlessOfClock() {
        val morningFixed = strip(
            config = SubwayConfig(mode = CommuteMode.MORNING),
            nowMs = kst(2027, 1, 4, 20, 0),
            cachedJson = positionJson,
        )
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", morningFixed.text)
        assertTrue(morningFixed.visible)

        val eveningFixed = strip(
            config = SubwayConfig(mode = CommuteMode.EVENING),
            nowMs = kst(2027, 1, 4, 9, 0),
            cachedJson = positionJson,
        )
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전)", eveningFixed.text)
        assertTrue(eveningFixed.visible)
    }

    @Test
    fun customDestinationAndLineNameAreApplied() {
        // 목적지를 사당까지로 바꾸면 사당까지 가는 열차(사당행·오이도행)만 남는다.
        val toSadang = strip(
            config = SubwayConfig(morningFrom = "창동", morningTo = "사당"),
            nowMs = kst(2027, 1, 4, 9, 0),
            cachedJson = positionJson,
        )
        assertEquals("🚇 창동→사당 · 노원 출발(1전) · 상계(2전)", toSadang.text)

        // 호선명을 바꾸면 4호선 행이 걸러져 접근 열차 없음.
        val otherLine = strip(
            config = SubwayConfig(lineName = "2호선"),
            nowMs = kst(2027, 1, 4, 9, 0),
            cachedJson = positionJson,
        )
        assertEquals("🚇 창동→명동 · 접근 열차 없음", otherLine.text)
        assertEquals(SubwayTone.MUTED, otherLine.tone)
    }

    @Test
    fun noApproachingTrainsShowsNamedEmptyMessage() {
        val emptyList = strip(nowMs = kst(2027, 1, 4, 9, 0), cachedJson = emptyListJson)
        assertEquals("🚇 창동→명동 · 접근 열차 없음", emptyList.text)
        assertEquals(SubwayTone.MUTED, emptyList.tone)
        assertTrue(emptyList.hasKey)

        // 출근 시간대인데 상행(퇴근 방면) 열차만 있는 경우
        val wrongDirection = strip(nowMs = kst(2027, 1, 4, 9, 0), cachedJson = upboundOnlyJson)
        assertEquals("🚇 창동→명동 · 접근 열차 없음", wrongDirection.text)
        assertEquals(SubwayTone.MUTED, wrongDirection.tone)
    }

    @Test
    fun firstLoadWithoutCacheShowsWaitingText() {
        val refreshing = strip(nowMs = kst(2027, 1, 4, 9, 0), refreshing = true)
        assertEquals("🚇 창동→명동 · 불러오는 중…", refreshing.text)
        assertEquals(SubwayTone.MUTED, refreshing.tone)

        val idle = strip(nowMs = kst(2027, 1, 4, 9, 0), refreshing = false)
        assertEquals("🚇 창동→명동 · 정보 없음", idle.text)
    }

    // ---- 실패 시 캐시 유지 + 짧은 상태 표기 -----------------------------------

    @Test
    fun failureWithCacheKeepsCachedTrainsAndAppendsWarning() {
        val model = strip(
            nowMs = kst(2027, 1, 4, 9, 0),
            cachedJson = positionJson,
            lastError = "연결 오류",
        )
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전) · ⚠", model.text)
        assertEquals(SubwayTone.WARN, model.tone)

        val evening = strip(
            nowMs = kst(2027, 1, 4, 21, 0),
            cachedJson = positionJson,
            lastError = "시간 초과",
        )
        assertEquals("🚇 명동→창동 · 회현 도착(1전) · 서울역(2전) · ⚠", evening.text)
        assertEquals(SubwayTone.WARN, evening.tone)
    }

    @Test
    fun failureWithEmptyCacheShowsShortErrorLabel() {
        val model = strip(nowMs = kst(2027, 1, 4, 9, 0), lastError = "API 키 확인")
        assertEquals("🚇 창동→명동 · ⚠ API 키 확인", model.text)
        assertEquals(SubwayTone.WARN, model.tone)
        assertTrue(model.hasKey)

        val timeout = strip(nowMs = kst(2027, 1, 4, 21, 0), lastError = "시간 초과")
        assertEquals("🚇 명동→창동 · ⚠ 시간 초과", timeout.text)
        assertEquals(SubwayTone.WARN, timeout.tone)
    }

    @Test
    fun failureWithCachedEmptyResultKeepsEmptyMessageAndWarning() {
        val model = strip(
            nowMs = kst(2027, 1, 4, 9, 0),
            cachedJson = emptyListJson,
            lastError = "연결 오류",
        )
        assertEquals("🚇 창동→명동 · 접근 열차 없음 · ⚠", model.text)
        assertEquals(SubwayTone.WARN, model.tone)
    }

    @Test
    fun failureLabelTakesPrecedenceOverWaitingWhenNoCache() {
        val model = strip(
            nowMs = kst(2027, 1, 4, 9, 0),
            refreshing = true,
            lastError = "응답 오류",
        )
        assertEquals("🚇 창동→명동 · ⚠ 응답 오류", model.text)
        assertEquals(SubwayTone.WARN, model.tone)
    }
}
