package com.kkabi.statuswidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // ---- v0.2.3 선택 필드 news_status · gh_status ----------------------------

    /** 8필드 최소 payload 에 선택 필드를 마지막 두 자리로만 붙여 만든다. */
    private fun jsonWithStatus(news: String? = null, gh: String? = null): String = buildString {
        append("{\"updated_at\":\"2027-01-01T09:20:30+09:00\",\"slot\":\"morning\",\"device\":{},\"worker\":{},")
        append("\"queue\":{},\"flags\":{},\"ai\":{},\"ticker\":{}")
        if (news != null) append(",\"news_status\":$news")
        if (gh != null) append(",\"gh_status\":$gh")
        append("}")
    }

    @Test
    fun parsesOptionalNewsAndGhStatus() {
        // Worker 테스트의 sampleNewsStatus() · sampleGhStatus() 와 같은 값.
        val json = jsonWithStatus(
            news = """{"date":"2027-01-01","issue":366,"state":"published","pr":104}""",
            gh = """{"open_prs":1,"ci_ok":3,"ci_fail":0,"ci_pending":1}""",
        )
        val payload = parseMetrics(json)!!
        assertEquals(NewsStatus("2027-01-01", 366, NewsState.PUBLISHED, 104), payload.newsStatus)
        assertEquals(GhStatus(openPrs = 1, ciOk = 3, ciFail = 0, ciPending = 1), payload.ghStatus)
    }

    @Test
    fun optionalStatusFieldsAreBackwardCompatibleWithEightFieldPayload() {
        // 옛 서버: 두 필드가 아예 없어도 그대로 파싱되고 null 로 남는다.
        val legacy = parseMetrics(sampleJson)!!
        assertNull(legacy.newsStatus)
        assertNull(legacy.ghStatus)

        // 명시적 null(Worker 가 null 을 저장한 경우)도 같다.
        val explicitNull = parseMetrics(jsonWithStatus(news = "null", gh = "null"))!!
        assertNull(explicitNull.newsStatus)
        assertNull(explicitNull.ghStatus)

        // 배열·문자열 같은 잘못된 타입도 예외 없이 null.
        val wrongTypes = parseMetrics(jsonWithStatus(news = "\"published\"", gh = "[]"))!!
        assertNull(wrongTypes.newsStatus)
        assertNull(wrongTypes.ghStatus)

        // 한쪽만 있어도 다른 쪽은 null.
        val onlyNews = parseMetrics(
            jsonWithStatus(news = """{"date":null,"issue":null,"state":"pending","pr":null}"""),
        )!!
        assertEquals(NewsStatus(null, null, NewsState.PENDING, null), onlyNews.newsStatus)
        assertNull(onlyNews.ghStatus)
    }

    @Test
    fun parsesEveryNewsStateAndFallsBackToUnknown() {
        val states = mapOf(
            "published" to NewsState.PUBLISHED,
            "pr_open" to NewsState.PR_OPEN,
            "draft" to NewsState.DRAFT,
            "pending" to NewsState.PENDING,
            "unknown" to NewsState.UNKNOWN,
        )
        for ((key, expected) in states) {
            val news = parseMetrics(
                jsonWithStatus(news = """{"date":"2027-01-01","issue":366,"state":"$key","pr":9}"""),
            )!!.newsStatus!!
            assertEquals(expected, news.state)
            assertEquals("2027-01-01", news.date)
            assertEquals(366, news.issue ?: -1)
            assertEquals(9, news.pr ?: -1)
        }
        // 계약 밖 state·누락·null·다른 타입은 UNKNOWN 으로 흡수한다.
        assertEquals(
            NewsState.UNKNOWN,
            parseMetrics(jsonWithStatus(news = """{"state":"weird"}"""))!!.newsStatus!!.state,
        )
        assertEquals(NewsState.UNKNOWN, parseMetrics(jsonWithStatus(news = "{}"))!!.newsStatus!!.state)
        assertEquals(
            NewsState.UNKNOWN,
            parseMetrics(jsonWithStatus(news = """{"state":null}"""))!!.newsStatus!!.state,
        )
        assertEquals(
            NewsState.UNKNOWN,
            parseMetrics(jsonWithStatus(news = """{"state":1}"""))!!.newsStatus!!.state,
        )
    }

    @Test
    fun newsStatusDropsOutOfRangeOrMalformedValues() {
        val news = parseMetrics(
            jsonWithStatus(news = """{"date":"2027-1-1","issue":-1,"state":"published","pr":0}"""),
        )!!.newsStatus!!
        assertNull(news.date)
        assertNull(news.issue)
        assertNull(news.pr)
        assertEquals(NewsState.PUBLISHED, news.state)

        val fractional = parseMetrics(
            jsonWithStatus(news = """{"date":"2027-01-01","issue":1.5,"state":"draft","pr":"12"}"""),
        )!!.newsStatus!!
        assertNull(fractional.issue)
        // 숫자 문자열은 계약 밖이지만 방어적으로 정수로 읽는다.
        assertEquals(12, fractional.pr ?: -1)

        val tooBig = parseMetrics(
            jsonWithStatus(news = """{"date":"2027-01-01","issue":100000,"state":"published","pr":1000000}"""),
        )!!.newsStatus!!
        assertNull(tooBig.issue)
        assertNull(tooBig.pr)
    }

    @Test
    fun parsesGhStatusValuesAndNulls() {
        val full = parseMetrics(
            jsonWithStatus(gh = """{"open_prs":2,"ci_ok":3,"ci_fail":1,"ci_pending":0}"""),
        )!!.ghStatus!!
        assertEquals(GhStatus(openPrs = 2, ciOk = 3, ciFail = 1, ciPending = 0), full)
        assertTrue(full.hasAnyValue)

        // 일부 조회 실패 — 실패한 쪽만 null 로 온다.
        val partial = parseMetrics(
            jsonWithStatus(gh = """{"open_prs":null,"ci_ok":4,"ci_fail":0,"ci_pending":null}"""),
        )!!.ghStatus!!
        assertEquals(GhStatus(openPrs = null, ciOk = 4, ciFail = 0, ciPending = null), partial)

        // Worker 계약상 전부 null 인 객체도 객체 자체는 유지한다(표시 여부는 formatGhStatus 가 정한다).
        val allNull = parseMetrics(
            jsonWithStatus(gh = """{"open_prs":null,"ci_ok":null,"ci_fail":null,"ci_pending":null}"""),
        )!!.ghStatus!!
        assertEquals(GhStatus(), allNull)
        assertFalse(allNull.hasAnyValue)

        // 범위 밖·비정수·다른 타입은 필드별 null.
        val weird = parseMetrics(
            jsonWithStatus(gh = """{"open_prs":-1,"ci_ok":1001,"ci_fail":1.5,"ci_pending":"x"}"""),
        )!!.ghStatus!!
        assertEquals(GhStatus(), weird)
    }
}
