package com.kkabi.statuswidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 위젯 표시용 순수 포맷 함수 단위 테스트(Android 의존성 없음). */
class WidgetFormatTest {

    /** 실제 `GET /metrics` 응답 모양 — 뉴스 5개가 ` · ` 로 이어져 있고 헤드라인 안에 `전남·광주` 가 있다. */
    private val liveLikeJson = """
        {
          "updated_at": "2027-01-01T09:20:30+09:00",
          "slot": "morning",
          "device": {"battery_pct": null, "charging": null, "temp_c": null},
          "worker": {"rss_mb": 41.9, "disk_free_mb": 105750.5, "log_bytes": 245845, "interval_seconds": 900},
          "queue": {"open": 0, "running": 0, "done": 0, "failed": 0},
          "flags": {},
          "ai": {"provider": "gemini", "configured": true, "groq": false, "openrouter": true},
          "ticker": {
            "morning": {
              "title": "아침",
              "news": "롯데百 \"연말 카운트다운에 5만명\"…롯데월드타워서도 불꽃쇼(종합) · 설 연휴에 울주군립야영장 정상 운영…안전관리 강화 · [신년사] 정근식 서울교육감 \"선생님들 안심하고 가르치게 든든히 뒷받침\" · \"고향서도 꿈 이룰 수 있길\"…전남·광주 통합 첫 새해 기대 · [속보] 작년 무역수지 역대 최대 4천48억달러 흑자",
              "schedule": "",
              "note": ""
            },
            "night": {"title": "밤", "news": "밤 뉴스", "schedule": "취침", "note": ""}
          }
        }
    """.trimIndent()

    @Test
    fun formatsMetricValuesForWidget() {
        assertEquals("82%", formatBatteryValue(DeviceMetrics(batteryPct = 82.0, charging = false)))
        assertEquals("82%⚡", formatBatteryValue(DeviceMetrics(batteryPct = 82.0, charging = true)))
        assertEquals("—", formatBatteryValue(null))
        assertFalse(hasBatteryValue(null))
        assertFalse(hasBatteryValue(DeviceMetrics(batteryPct = null)))
        assertTrue(hasBatteryValue(DeviceMetrics(batteryPct = 82.0)))

        assertEquals("45.2MB", formatMemoryValue(45.2))
        assertEquals("123MB", formatMemoryValue(123.4))
        assertEquals("—", formatMemoryValue(null))
        assertEquals(MetricParts("41.9", "MB"), formatMemoryParts(41.9))
        assertEquals(MetricParts("123", "MB"), formatMemoryParts(123.4))
        assertNull(formatMemoryParts(null))

        assertEquals("12.1GB", formatDiskValue(12345.6))
        assertEquals("123GB", formatDiskValue(125_952.0))
        assertEquals("512MB", formatDiskValue(512.0))
        assertEquals("—", formatDiskValue(null))
        assertEquals(MetricParts("103", "GB"), formatDiskParts(105_750.5))
        assertEquals(MetricParts("12.1", "GB"), formatDiskParts(12345.6))
        assertNull(formatDiskParts(null))

        assertEquals("0/0/0", formatQueueValue(QueueCounts(open = 0, running = 0, failed = 0)))
        assertEquals("1/0/2", formatQueueValue(QueueCounts(open = 1, running = 0, failed = 2)))
        assertEquals("—", formatQueueValue(null))

        assertEquals("ON", formatAiKeyValue(AiSummary(configured = true)))
        assertEquals("OFF", formatAiKeyValue(AiSummary(configured = false)))
        assertEquals("—", formatAiKeyValue(null))
    }

    @Test
    fun formatsAiKeyValueAsCompactTokens() {
        // 라이브 값: Gemini + OpenRouter
        assertEquals(
            "G·OR",
            formatAiKeyValue(AiSummary(provider = "gemini", configured = true, groq = false, openrouter = true)),
        )
        assertEquals(
            "G·GR·OR",
            formatAiKeyValue(AiSummary(provider = "gemini", configured = true, groq = true, openrouter = true)),
        )
        assertEquals(
            "GR",
            formatAiKeyValue(AiSummary(provider = "groq", configured = true, groq = true, openrouter = false)),
        )
        // 켜져 있지만 제공자 단서가 없으면 ON
        assertEquals(
            "ON",
            formatAiKeyValue(AiSummary(provider = null, configured = true, groq = false, openrouter = false)),
        )
        // 꺼져 있으면 제공자 값과 무관하게 OFF
        assertEquals(
            "OFF",
            formatAiKeyValue(AiSummary(provider = "gemini", configured = false, groq = true, openrouter = true)),
        )
    }

    @Test
    fun splitsFiveNewsItemsKeepingInnerMiddleDot() {
        val payload = parseMetrics(liveLikeJson)!!
        val news = splitNewsItems(payload.tickerFor(TimeSlot.MORNING).news)

        assertEquals(5, news.size)
        assertEquals("롯데百 \"연말 카운트다운에 5만명\"…롯데월드타워서도 불꽃쇼(종합)", news[0])
        // 헤드라인 안의 `전남·광주`(공백 없는 ·)는 구분자로 쪼개지 않는다.
        assertEquals("\"고향서도 꿈 이룰 수 있길\"…전남·광주 통합 첫 새해 기대", news[3])
        assertEquals("[속보] 작년 무역수지 역대 최대 4천48억달러 흑자", news[4])
    }

    @Test
    fun splitNewsItemsCapsAtFiveAndHandlesEdgeCases() {
        val six = (1..6).joinToString(" · ") { "헤드라인 $it" }
        assertEquals(5, splitNewsItems(six).size)
        assertEquals(listOf("헤드라인 1", "헤드라인 2"), splitNewsItems("헤드라인 1 · 헤드라인 2"))
        assertEquals(listOf("한 줄 뉴스"), splitNewsItems("한 줄 뉴스"))
        assertEquals(listOf("가", "나"), splitNewsItems("  가\u00A0 ·  나 ·  · "))
        assertEquals(emptyList<String>(), splitNewsItems(""))
        assertEquals(emptyList<String>(), splitNewsItems("   ·  "))
        assertEquals(emptyList<String>(), splitNewsItems("헤드라인 1 · 헤드라인 2", maxNews = 0))
        assertEquals(2, splitNewsItems(six, maxNews = 2).size)
    }

    @Test
    fun scheduleIsHighlightedFirstAndNormalizedToOneLine() {
        val json = """
            {
              "updated_at": "2027-01-01T09:20:30+09:00",
              "ticker": {
                "morning": {
                  "news": "뉴스 하나 · 뉴스 둘",
                  "schedule": "  오늘 휴무: 승연·가빈  \n내일 휴무: 현석",
                  "note": "메모는 위젯에 표시하지 않음"
                }
              }
            }
        """.trimIndent()
        val payload = parseMetrics(json)!!

        val content = buildTickerContent(payload, TimeSlot.MORNING)
        assertEquals("오늘 휴무: 승연·가빈", content.schedule)
        // 오른쪽 '휴무 · 일정' 카드용 다줄 목록 — 최대 6줄까지 유지한다.
        assertEquals(listOf("오늘 휴무: 승연·가빈", "내일 휴무: 현석"), content.scheduleLines)
        assertEquals(6, normalizeScheduleLines((1..8).joinToString("\n") { "일정 $it" }).size)
        assertEquals(listOf("뉴스 하나", "뉴스 둘"), content.news)
        assertFalse(content.isEmpty)

        // 레거시 한 줄 요약도 휴무일정이 맨 앞.
        assertEquals("오늘 휴무: 승연·가빈 · 뉴스 하나 · 뉴스 둘", formatWidgetTicker(payload, TimeSlot.MORNING))
        assertEquals("오늘 휴무: 승연·가빈 · 뉴스 하나", formatWidgetTicker(payload, TimeSlot.MORNING, maxLines = 1))
        assertEquals("", formatWidgetTicker(payload, TimeSlot.DAY))
        assertEquals("", formatWidgetTicker(null, TimeSlot.MORNING))

        // 스케줄만 있어도 내용이 있는 것으로 본다.
        val scheduleOnly = MetricsPayload(
            ticker = mapOf("morning" to TickerSlot(schedule = "오늘 휴무: 승연")),
        )
        val scheduleContent = buildTickerContent(scheduleOnly, TimeSlot.MORNING)
        assertEquals("오늘 휴무: 승연", scheduleContent.schedule)
        assertTrue(scheduleContent.news.isEmpty())
        assertFalse(scheduleContent.isEmpty)
    }

    @Test
    fun errorNeverOverwritesCachedNewsOrSchedule() {
        val payload = parseMetrics(liveLikeJson)!!
        val model = buildWidgetTickerModel(
            payload = payload,
            slot = TimeSlot.MORNING,
            configured = true,
            lastError = "네트워크 오류 — 연결을 확인하세요",
            refreshing = false,
        )

        // 캐시된 뉴스 5개는 그대로 보이고
        assertEquals(5, model.news.size)
        assertEquals(TickerPlaceholder.NONE, model.placeholder)
        assertFalse(model.placeholder == TickerPlaceholder.NO_NEWS)
        // 오류는 별도 경고 배지로만 분리된다.
        assertTrue(model.showError)
        assertEquals("네트워크 오류 — 연결을 확인하세요", model.error)

        // 갱신 중이어도 캐시 뉴스는 그대로다.
        val refreshingModel = buildWidgetTickerModel(
            payload = payload,
            slot = TimeSlot.MORNING,
            configured = true,
            lastError = null,
            refreshing = true,
        )
        assertEquals(5, refreshingModel.news.size)
        assertTrue(refreshingModel.refreshing)
        assertNull(refreshingModel.error)
    }

    @Test
    fun namedEmptyStatesWhenNoNewsOrNoCache() {
        val emptyPayload = parseMetrics("""{"updated_at":"2027-01-01T09:20:30+09:00","ticker":{}}""")!!

        // 받은 지표는 있지만 뉴스·일정이 비어 있을 때
        val noNews = buildWidgetTickerModel(emptyPayload, TimeSlot.MORNING, configured = true, lastError = null)
        assertEquals(TickerPlaceholder.NO_NEWS, noNews.placeholder)
        assertTrue(noNews.news.isEmpty())
        assertFalse(noNews.hasSchedule)

        // 설정 전
        val notConfigured = buildWidgetTickerModel(null, TimeSlot.MORNING, configured = false, lastError = null)
        assertEquals(TickerPlaceholder.NOT_CONFIGURED, notConfigured.placeholder)

        // 캐시 없음 + 갱신 중
        val loading = buildWidgetTickerModel(null, TimeSlot.MORNING, configured = true, lastError = null, refreshing = true)
        assertEquals(TickerPlaceholder.LOADING, loading.placeholder)

        // 캐시 없음 + 오류 → 상태 문구 + 하단 오류 배지
        val noData = buildWidgetTickerModel(
            null,
            TimeSlot.MORNING,
            configured = true,
            lastError = "시간 초과 — 연결을 확인하세요",
        )
        assertEquals(TickerPlaceholder.NO_DATA, noData.placeholder)
        assertEquals("시간 초과 — 연결을 확인하세요", noData.error)

        // 캐시 없음 + 오류 없음
        val tap = buildWidgetTickerModel(null, TimeSlot.MORNING, configured = true, lastError = "  ")
        assertEquals(TickerPlaceholder.TAP_TO_REFRESH, tap.placeholder)
        assertNull(tap.error)
    }

    @Test
    fun formatsUpdatedLabelAndHourMinute() {
        val payload = parseMetrics(liveLikeJson)!!
        assertEquals("09:20", formatHourMinute(payload.updatedAtEpochMs))
        assertEquals(null, formatHourMinute(null))
        assertEquals(null, formatHourMinute(0L))

        assertEquals("09:20", formatUpdatedLabel(payload.updatedAtEpochMs, 0L, refreshing = false, refreshingText = "갱신 중…"))
        assertEquals("갱신 중…", formatUpdatedLabel(payload.updatedAtEpochMs, 0L, refreshing = true, refreshingText = "갱신 중…"))
        // payload 시각이 없으면 마지막 성공 시각으로 폴백
        assertEquals(
            formatHourMinute(payload.updatedAtEpochMs),
            formatUpdatedLabel(null, payload.updatedAtEpochMs!!, refreshing = false, refreshingText = "갱신 중…"),
        )
        assertEquals("—", formatUpdatedLabel(null, 0L, refreshing = false, refreshingText = "갱신 중…"))
    }
}
