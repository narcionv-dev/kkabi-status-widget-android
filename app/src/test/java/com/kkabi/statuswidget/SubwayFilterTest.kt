package com.kkabi.statuswidget

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.2.9 근무시간·야간·휴무 필터 단위 테스트.
 *
 * - 자동 모드 시간 경계: 08:29(야간 숨김) · 08:30(출근) · 09:59(출근) · 10:00(숨김) · 20:29(숨김) ·
 *   20:30(퇴근) · 21:59(퇴근) · 22:00(야간 숨김)
 * - `오늘(...)` 휴무 블록만 파싱(내일 블록 절대 제외) · 정확 토큰 일치(부분 문자열 오탐 방지) · 빈 이름이면 미적용
 * - 수동 출근/퇴근 고정 모드는 12:00·오늘 휴무에도 항상 표시
 */
class SubwayFilterTest {

    private fun kst(hour: Int, minute: Int = 0): Long =
        ZonedDateTime.of(2027, 1, 2, hour, minute, 0, 0, KST).toInstant().toEpochMilli()

    private val briefSchedule = "오늘(1/2) 휴무 현석·호년 | 내일(1/3) 휴무 민균"

    private val positionJson = """
        {"errorMessage":{"status":200,"code":"INFO-000"},
         "realtimePositionList":[
           {"subwayId":"1004","subwayNm":"4호선","statnNm":"노원","trainNo":"4258","updnLine":"1","statnTnm":"사당","trainSttus":"2"},
           {"subwayId":"1004","subwayNm":"4호선","statnNm":"상계","trainNo":"4260","updnLine":"1","statnTnm":"오이도","trainSttus":"1"},
           {"subwayId":"1004","subwayNm":"4호선","statnNm":"회현","trainNo":"4123","updnLine":"0","statnTnm":"당고개","trainSttus":"1"}
         ]}
    """.trimIndent()

    private fun strip(
        config: SubwayConfig = SubwayConfig(),
        nowMs: Long,
        myName: String = "",
        todaySchedule: String? = null,
        cachedJson: String? = null,
    ): SubwayStripModel = buildSubwayStripModel(
        apiKeyConfigured = true,
        config = config,
        nowMs = nowMs,
        cachedJson = cachedJson,
        myName = myName,
        todaySchedule = todaySchedule,
    )

    // ---- 휴무 파싱 ----------------------------------------------------------

    @Test
    fun todayOffNamesParsesOnlyTodayBlockFromBriefExample() {
        assertEquals(setOf("현석", "호년"), parseTodayOffNames(briefSchedule))
        // 내일(1/3) 블록의 `민균` 은 오늘 명단에 없다.
        assertFalse(isOffToday(briefSchedule, "민균"))
        assertTrue(isOffToday(briefSchedule, "현석"))
        assertTrue(isOffToday(briefSchedule, "호년"))
    }

    @Test
    fun tomorrowBlockIsNeverIncluded() {
        // 오늘 블록이 없고 내일만 있는 일정
        val tomorrowOnly = "내일(1/3) 휴무 민균·현석"
        assertTrue(parseTodayOffNames(tomorrowOnly).isEmpty())
        assertFalse(isOffToday(tomorrowOnly, "민균"))
        // 줄바꿈·` · ` 로 이어진 내일 블록도 절대 포함하지 않는다.
        assertFalse(isOffToday("오늘(1/2) 휴무 현석\n내일(1/3) 휴무 민균", "민균"))
        assertFalse(isOffToday("오늘 휴무: 현석 · 내일 휴무: 민균", "민균"))
        assertEquals(setOf("현석"), parseTodayOffNames("오늘 휴무: 현석 · 내일 휴무: 민균"))
    }

    @Test
    fun exactTokenMatchPreventsSubstringFalsePositives() {
        val todayHasMin = "오늘(1/2) 휴무 민 | 내일(1/3) 휴무 호년"
        val todayHasMinGyun = "오늘(1/2) 휴무 민균 | 내일(1/3) 휴무 호년"
        // `민` 명단에 이름 `민균` 은 걸리지 않는다(반대 방향도).
        assertFalse(isOffToday(todayHasMin, "민균"))
        assertTrue(isOffToday(todayHasMin, "민"))
        assertFalse(isOffToday(todayHasMinGyun, "민"))
        assertTrue(isOffToday(todayHasMinGyun, "민균"))
    }

    @Test
    fun emptyNameDisablesDayOffCheck() {
        val todayHasMe = "오늘(1/2) 휴무 민균·현석 | 내일(1/3) 휴무 호년"
        assertFalse(isOffToday(todayHasMe, ""))
        assertFalse(isOffToday(todayHasMe, "   "))
        assertFalse(isOffToday(null, "민균"))
        assertFalse(isOffToday("", "민균"))

        // 빈 이름이면 12:00 은 근무시간 숨김(휴무 사유가 아니다), 09:00 은 출근 표시.
        val noon = strip(nowMs = kst(12, 0), myName = "", todaySchedule = todayHasMe)
        assertFalse(noon.visible)
        assertEquals(SubwayHiddenReason.WORK_HOURS, noon.hiddenReason)
        val morning = strip(nowMs = kst(9, 0), myName = "", todaySchedule = todayHasMe)
        assertTrue(morning.visible)
        assertEquals(SubwayTone.MUTED, morning.tone) // 캐시 없음 → 정보 없음 문구
    }

    @Test
    fun delimiterVariantsSplitOffNameTokens() {
        assertEquals(setOf("현석", "호년", "민균"), parseTodayOffNames("오늘(1/2) 휴무 현석, 호년 / 민균"))
        assertEquals(setOf("현석", "호년", "민균"), parseTodayOffNames("오늘(1/2) 휴무 현석 호년 민균"))
        assertEquals(setOf("현석", "호년"), parseTodayOffNames("오늘(1/2) 휴무 현석 · 호년"))
    }

    @Test
    fun memoItemIsNotPartOfOffNameList() {
        val schedule = "오늘(1/2) 휴무 승연·가빈 · 메모 신정 | 내일(1/3) 휴무 민균"
        assertEquals(setOf("승연", "가빈"), parseTodayOffNames(schedule))
        assertFalse(isOffToday(schedule, "신정"))
        assertFalse(isOffToday(schedule, "민균"))
    }

    @Test
    fun otherOffReasonNameInTodayBlockMatches() {
        // `오늘` 블록 안 `민균 반차` 처럼 사유가 붙은 이름도 오늘 휴무(부재) 명단이다.
        val schedule = "오늘(1/2) 휴무 현석 · 민균 반차 · 메모 신정 | 내일(1/3) 휴무 호년"
        assertTrue(isOffToday(schedule, "민균"))
        assertFalse(isOffToday(schedule, "신정"))
    }

    @Test
    fun allPresentAndEmptyOffBlockHaveNoNames() {
        assertTrue(parseTodayOffNames("오늘(1/2) 전원 출근 | 내일(1/3) 휴무 민균").isEmpty())
        assertTrue(parseTodayOffNames("오늘(1/2) 휴무 없음").isEmpty())
        assertTrue(parseTodayOffNames(null).isEmpty())
    }

    // ---- 필터 적용 · 숨김 사유 ------------------------------------------------

    @Test
    fun myNameInTomorrowBlockDoesNotHideToday() {
        // brief 예시 그대로: 민균의 이름은 내일 명단에만 있다 → 오늘은 근무시간(10:00)에만 숨고
        // 출근 시간대(08:30·09:59)에는 출근 스트립이 보인다.
        val morning = strip(nowMs = kst(9, 0), myName = "민균", todaySchedule = briefSchedule, cachedJson = positionJson)
        assertTrue(morning.visible)
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", morning.text)

        val at1030 = strip(nowMs = kst(10, 30), myName = "민균", todaySchedule = briefSchedule)
        assertFalse(at1030.visible)
        assertEquals(SubwayHiddenReason.WORK_HOURS, at1030.hiddenReason)

        val evening = strip(nowMs = kst(20, 30), myName = "민균", todaySchedule = briefSchedule, cachedJson = positionJson)
        assertTrue(evening.visible)
        assertEquals("🚇 명동→창동 · 회현 도착(1전)", evening.text)
    }

    @Test
    fun myNameInTodayBlockHidesAllDayWithDayOffReason() {
        val offToday = "오늘(1/2) 휴무 현석·민균 | 내일(1/3) 휴무 호년"
        // 출근 시간(08:30·09:59)·퇴근 시간(20:30)·근무시간(12:00)·야간(22:00·03:00) 모두 하루 종일 숨김
        for (nowMs in listOf(kst(8, 30), kst(9, 59), kst(12, 0), kst(20, 29), kst(20, 30), kst(22, 0), kst(3, 0))) {
            val model = strip(nowMs = nowMs, myName = "민균", todaySchedule = offToday, cachedJson = positionJson)
            assertFalse(model.visible)
            assertEquals(SubwayHiddenReason.DAY_OFF, model.hiddenReason)
            assertEquals("", model.text)
        }
        val state = resolveSubwayDisplay(CommuteMode.AUTO, kst(9, 30), myName = "민균", todaySchedule = offToday)
        assertFalse(state.visible)
        assertEquals(SubwayHiddenReason.DAY_OFF, state.hiddenReason)
        assertNull(state.leg)
    }

    @Test
    fun hiddenReasonsUseShortKoreanLabelsForSettingsPreview() {
        assertEquals("근무시간 중 숨김 (10:00~20:29)", SubwayHiddenReason.WORK_HOURS.label)
        assertEquals("야간 숨김 (22:00~08:29)", SubwayHiddenReason.NIGHT_OFF_HOURS.label)
        assertEquals("오늘 휴무로 숨김", SubwayHiddenReason.DAY_OFF.label)
        // 22:00~08:29 자동 모드 미리보기 = 야간 숨김 사유
        val night = strip(nowMs = kst(22, 0), cachedJson = positionJson)
        assertFalse(night.visible)
        assertEquals("야간 숨김 (22:00~08:29)", night.hiddenReason?.label)
        val nightBeforeDawn = strip(nowMs = kst(3, 0), cachedJson = positionJson)
        assertFalse(nightBeforeDawn.visible)
        assertEquals("야간 숨김 (22:00~08:29)", nightBeforeDawn.hiddenReason?.label)
    }

    @Test
    fun manualModesStayVisibleAtNoonAndOnDayOff() {
        val offToday = "오늘(1/2) 휴무 민균 | 내일(1/3) 휴무 호년"
        val morningConfig = SubwayConfig(mode = CommuteMode.MORNING)
        val eveningConfig = SubwayConfig(mode = CommuteMode.EVENING)

        val morningNoon = strip(
            config = morningConfig,
            nowMs = kst(12, 0),
            myName = "민균",
            todaySchedule = offToday,
            cachedJson = positionJson,
        )
        assertTrue(morningNoon.visible)
        assertEquals("🚇 창동→명동 · 노원 출발(1전) · 상계(2전)", morningNoon.text)

        val eveningNoon = strip(
            config = eveningConfig,
            nowMs = kst(12, 0),
            myName = "민균",
            todaySchedule = offToday,
            cachedJson = positionJson,
        )
        assertTrue(eveningNoon.visible)
        assertEquals("🚇 명동→창동 · 회현 도착(1전)", eveningNoon.text)

        // 시간 경계·휴무와 무관하게 항상 보인다.
        for (nowMs in listOf(kst(0, 0), kst(8, 29), kst(10, 0), kst(20, 29), kst(23, 59))) {
            assertEquals(
                CommuteLeg.MORNING,
                resolveSubwayDisplay(CommuteMode.MORNING, nowMs, "민균", offToday).leg,
            )
            assertTrue(resolveSubwayDisplay(CommuteMode.MORNING, nowMs, "민균", offToday).visible)
            assertEquals(
                CommuteLeg.EVENING,
                resolveSubwayDisplay(CommuteMode.EVENING, nowMs, "민균", offToday).leg,
            )
            assertTrue(resolveSubwayDisplay(CommuteMode.EVENING, nowMs, "민균", offToday).visible)
        }
    }

    // ---- payload 일정 선택 ---------------------------------------------------

    @Test
    fun pickTodaySchedulePrefersCurrentSlotThenAnySlotWithTodayBlock() {
        val payload = MetricsPayload(
            ticker = mapOf(
                "morning" to TickerSlot(schedule = "메모만 있음"),
                "evening" to TickerSlot(schedule = briefSchedule),
            ),
        )
        assertEquals(briefSchedule, pickTodaySchedule(payload, TimeSlot.EVENING))
        // 지금 슬롯(morning)에 `오늘` 블록이 없으면 `오늘` 블록이 있는 다른 슬롯 일정을 쓴다.
        assertEquals(briefSchedule, pickTodaySchedule(payload, TimeSlot.MORNING))
        assertNull(pickTodaySchedule(null, TimeSlot.DAY))
    }
}
