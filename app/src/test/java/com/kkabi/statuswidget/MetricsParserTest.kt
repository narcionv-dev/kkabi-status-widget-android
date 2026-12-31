package com.kkabi.statuswidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 골격용 최소 단위 테스트(까비 작성) — 실제 payload 모양·슬롯 경계·상태 판정·URL 정규화만 확인한다.
 * 샘플은 kkabi-remote-web ad22243 `worker/test/metrics.test.ts` 의 samplePayload 와 같은 값.
 * 추가 테스트 보강은 S21 Termux 몫.
 */
class MetricsParserTest {

    private val sampleJson = """
        {
          "updated_at": "2027-01-01T00:50:01+09:00",
          "slot": "night",
          "device": {"battery_pct": 82, "charging": true, "temp_c": 31.5},
          "worker": {"rss_mb": 45.2, "disk_free_mb": 12345.6, "log_bytes": 4096, "interval_seconds": 900},
          "queue": {"open": 1, "running": 0, "done": 12, "failed": 2},
          "flags": {"issue_queue": true, "mini_coder.max_tasks_per_day": 20},
          "ai": {"provider": "gemini", "configured": true, "groq": true, "openrouter": false},
          "ticker": {
            "morning": {"title": "아침", "news": "아침 뉴스", "schedule": "09:00 매장", "note": "우산 챙기기"},
            "day": {"title": "낮", "news": "낮 뉴스", "schedule": "점심", "note": ""},
            "evening": {"title": "저녁", "news": "저녁 뉴스", "schedule": "퇴근", "note": ""},
            "night": {"title": "밤", "news": "밤 뉴스", "schedule": "취침", "note": ""}
          }
        }
    """.trimIndent()

    @Test
    fun parsesSamplePayload() {
        val payload = parseMetrics(sampleJson)
        assertNotNull(payload)
        payload!!

        assertEquals("2027-01-01T00:50:01+09:00", payload.updatedAt)
        assertEquals(parseIsoEpochMs("2026-12-31T15:50:01Z"), payload.updatedAtEpochMs)
        assertEquals("night", payload.slot)

        assertEquals(82.0, payload.device.batteryPct!!, 0.0)
        assertEquals(true, payload.device.charging)
        assertEquals(31.5, payload.device.tempC!!, 0.0)

        assertEquals(45.2, payload.worker.rssMb!!, 0.0)
        assertEquals(12345.6, payload.worker.diskFreeMb!!, 0.0)
        assertEquals(4096L, payload.worker.logBytes)
        assertEquals(900, payload.worker.intervalSeconds)

        assertEquals(QueueCounts(open = 1, running = 0, done = 12, failed = 2), payload.queue)

        assertEquals(FlagValue.Bool(true), payload.flags["issue_queue"])
        assertEquals(FlagValue.Num(20), payload.flags["mini_coder.max_tasks_per_day"])

        assertEquals("gemini", payload.ai.provider)
        assertTrue(payload.ai.configured)
        assertTrue(payload.ai.groq)
        assertEquals(false, payload.ai.openrouter)

        assertEquals("아침 뉴스", payload.tickerFor(TimeSlot.MORNING).news)
        assertEquals("취침", payload.tickerFor(TimeSlot.NIGHT).schedule)
    }

    @Test
    fun toleratesMissingAndNullFields() {
        val json = """
            {
              "updated_at": "2027-01-01T07:00:00+09:00",
              "slot": "morning",
              "device": {"battery_pct": null, "charging": null, "temp_c": null},
              "worker": {"rss_mb": null, "disk_free_mb": null, "log_bytes": null, "interval_seconds": null},
              "queue": {},
              "flags": {},
              "ai": {},
              "ticker": {}
            }
        """.trimIndent()
        val payload = parseMetrics(json)!!
        assertNull(payload.device.batteryPct)
        assertNull(payload.device.charging)
        assertNull(payload.device.tempC)
        assertNull(payload.worker.rssMb)
        assertNull(payload.worker.diskFreeMb)
        assertNull(payload.worker.logBytes)
        assertNull(payload.worker.intervalSeconds)
        assertEquals(QueueCounts(), payload.queue)
        assertTrue(payload.flags.isEmpty())
        assertNull(payload.ai.provider)
        assertEquals(false, payload.ai.configured)
        assertEquals(TickerSlot.EMPTY, payload.tickerFor(TimeSlot.EVENING))

        // 최상위가 거의 비어도 예외 없이 기본값으로 파싱된다.
        val empty = parseMetrics("{}")
        assertNotNull(empty)
        assertEquals(OnlineStatus.OFFLINE, statusFor(empty, 1_800_000_000_000L))
    }

    @Test
    fun invalidOrErrorBodyReturnsNull() {
        assertNull(parseMetrics(""))
        assertNull(parseMetrics("not json"))
        assertNull(parseMetrics("[1,2,3]"))
        assertNull(parseMetrics("""{"ok":false,"error":"not_found","hint":"아직 없음"}"""))
    }

    @Test
    fun slotBoundariesMatchStatusMetrics() {
        assertEquals(TimeSlot.NIGHT, slotForHour(0))
        assertEquals(TimeSlot.NIGHT, slotForHour(5))
        assertEquals(TimeSlot.MORNING, slotForHour(6))
        assertEquals(TimeSlot.MORNING, slotForHour(10))
        assertEquals(TimeSlot.DAY, slotForHour(11))
        assertEquals(TimeSlot.DAY, slotForHour(18))
        assertEquals(TimeSlot.EVENING, slotForHour(19))
        assertEquals(TimeSlot.EVENING, slotForHour(23))
    }

    @Test
    fun slotUsesKst() {
        // 2027-01-01T00:30:00Z = 2027-01-01 09:30 KST → morning
        val epoch = parseIsoEpochMs("2027-01-01T00:30:00Z")!!
        assertEquals(TimeSlot.MORNING, slotForEpochMillis(epoch))
        // 2027-01-01T14:30:00Z = 23:30 KST → evening
        assertEquals(TimeSlot.EVENING, slotForEpochMillis(parseIsoEpochMs("2027-01-01T14:30:00Z")!!))
    }

    @Test
    fun statusThresholds() {
        val now = 1_800_000_000_000L
        assertEquals(OnlineStatus.OFFLINE, statusFor(null as Long?, now))
        assertEquals(OnlineStatus.ONLINE, statusFor(now, now))
        assertEquals(OnlineStatus.ONLINE, statusFor(now - 29 * 60 * 1000L, now))
        assertEquals(OnlineStatus.STALE, statusFor(now - 31 * 60 * 1000L, now))
        assertEquals(OnlineStatus.STALE, statusFor(now - 3 * 60 * 60 * 1000L, now))
        assertEquals(OnlineStatus.OFFLINE, statusFor(now - 3 * 60 * 60 * 1000L - 1, now))

        val payload = parseMetrics(sampleJson)!!
        val updated = payload.updatedAtEpochMs!!
        assertEquals(OnlineStatus.ONLINE, statusFor(payload, updated + 10 * 60 * 1000L))
        assertEquals(OnlineStatus.OFFLINE, statusFor(payload, updated + 4 * 60 * 60 * 1000L))
    }

    @Test
    fun tickerSummaryPicksSlotLinesAndSkipsBlanks() {
        val payload = parseMetrics(sampleJson)!!
        assertEquals("밤 뉴스\n취침", tickerSummary(payload, TimeSlot.NIGHT))
        assertEquals("아침 뉴스\n09:00 매장\n우산 챙기기", tickerSummary(payload, TimeSlot.MORNING))
        assertEquals("낮 뉴스\n점심", tickerSummary(payload, TimeSlot.DAY))
        assertEquals("밤 뉴스", tickerSummary(payload, TimeSlot.NIGHT, maxLines = 1))
    }

    @Test
    fun normalizesMetricsUrl() {
        assertEquals("https://relay.example.workers.dev/metrics", normalizeMetricsUrl("https://relay.example.workers.dev"))
        assertEquals("https://relay.example.workers.dev/metrics", normalizeMetricsUrl("  relay.example.workers.dev/  "))
        assertEquals("https://relay.example.workers.dev/metrics", normalizeMetricsUrl("https://Relay.Example.Workers.Dev/metrics/"))
        assertEquals("https://relay.example.workers.dev/metrics", normalizeMetricsUrl("https://relay.example.workers.dev/metrics?token=leak"))
        assertEquals("http://10.0.2.2:8787/metrics", normalizeMetricsUrl("http://10.0.2.2:8787"))
        assertEquals("https://relay.example.workers.dev/api/metrics", normalizeMetricsUrl("https://relay.example.workers.dev/api/"))

        assertNull(normalizeMetricsUrl(""))
        assertNull(normalizeMetricsUrl("   "))
        assertNull(normalizeMetricsUrl("ftp://example.com"))
        assertNull(normalizeMetricsUrl("https://"))
    }
}
