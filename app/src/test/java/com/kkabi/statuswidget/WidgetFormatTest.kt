package com.kkabi.statuswidget

import org.junit.Assert.assertEquals
import org.junit.Test

/** 위젯 표시용 순수 포맷 함수 최소 단위 테스트(Android 의존성 없음). */
class WidgetFormatTest {

    @Test
    fun formatsMetricValuesForWidget() {
        assertEquals("82%", formatBatteryValue(DeviceMetrics(batteryPct = 82.0, charging = false)))
        assertEquals("82%⚡", formatBatteryValue(DeviceMetrics(batteryPct = 82.0, charging = true)))
        assertEquals("—", formatBatteryValue(null))

        assertEquals("45.2MB", formatMemoryValue(45.2))
        assertEquals("123MB", formatMemoryValue(123.4))
        assertEquals("—", formatMemoryValue(null))

        assertEquals("12.1GB", formatDiskValue(12345.6))
        assertEquals("123GB", formatDiskValue(125_952.0))
        assertEquals("512MB", formatDiskValue(512.0))
        assertEquals("—", formatDiskValue(null))

        assertEquals("1/0/2", formatQueueValue(QueueCounts(open = 1, running = 0, failed = 2)))
        assertEquals("—", formatQueueValue(null))

        assertEquals("ON", formatAiKeyValue(AiSummary(configured = true)))
        assertEquals("OFF", formatAiKeyValue(AiSummary(configured = false)))
        assertEquals("—", formatAiKeyValue(null))
    }

    @Test
    fun formatsTickerSummaryAndHourMinute() {
        val payload = parseMetrics(
            """
            {
              "updated_at": "2027-01-01T00:50:01+09:00",
              "ticker": {
                "morning": {"title": "아침", "news": "아침 뉴스", "schedule": "09:00 매장", "note": "우산 챙기기"},
                "night": {"title": "밤", "news": "밤 뉴스", "schedule": "취침", "note": ""}
              }
            }
            """.trimIndent(),
        )!!

        assertEquals("밤 뉴스 · 취침", formatWidgetTicker(payload, TimeSlot.NIGHT))
        assertEquals("밤 뉴스", formatWidgetTicker(payload, TimeSlot.NIGHT, maxLines = 1))
        assertEquals("아침 뉴스 · 09:00 매장", formatWidgetTicker(payload, TimeSlot.MORNING, maxLines = 2))
        assertEquals("", formatWidgetTicker(null, TimeSlot.NIGHT))
        assertEquals("", formatWidgetTicker(payload, TimeSlot.DAY))

        assertEquals("00:50", formatHourMinute(payload.updatedAtEpochMs))
        assertEquals(null, formatHourMinute(null))
        assertEquals(null, formatHourMinute(0L))
    }
}
