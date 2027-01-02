package com.kkabi.statuswidget

import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor

/** 위젯에 값이 없을 때 보여 주는 자리표시자. */
const val WIDGET_EMPTY_VALUE: String = "—"

/** 위젯 하단 티커에 표시하는 실시간 뉴스 최대 줄 수. */
const val MAX_WIDGET_NEWS_ITEMS: Int = 5

/** 오른쪽 '휴무 · 일정' 카드에 표시하는 최대 줄 수. */
const val MAX_WIDGET_SCHEDULE_LINES: Int = 6

/** S21 `status_metrics`가 뉴스 헤드라인 5개를 잇는 구분자(` · `). */
private val NEWS_SEPARATOR = Regex("\\s+·\\s+")

/** `/dinner/` 자동 휴무표의 오늘/내일 구분자(` | `) — 앞뒤 공백은 있어도 없어도 된다. */
private val SCHEDULE_DAY_SEPARATOR = Regex("\\s*\\|\\s*")

/** `/dinner/` 자동 휴무표의 항목 구분자(` · `) — 이름 내부의 `승연·가빈`(공백 없음)은 쪼개지 않는다. */
private val SCHEDULE_ITEM_SEPARATOR = Regex("\\s+·\\s+")

private val WHITESPACE = Regex("\\s+")

private val DATE_KEY_PATTERN = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")

/** 숫자(큰 글씨)와 단위(작은 글씨)를 나눠 그리기 위한 표시 조각. */
data class MetricParts(val value: String, val unit: String = "")

/**
 * 위젯 표시용 순수 포맷 함수 모음 — Android 의존성이 없어 JVM 단위 테스트로 검증한다.
 * 값이 없거나 이상하면 예외 대신 [WIDGET_EMPTY_VALUE] 를 돌려준다.
 */
fun formatBatteryValue(device: DeviceMetrics?): String {
    val pct = device?.batteryPct?.takeIf { it.isFinite() && it >= 0.0 } ?: return WIDGET_EMPTY_VALUE
    val text = formatCompactNumber(pct) + "%"
    return if (device.charging == true) "$text⚡" else text
}

/** 배터리 값이 실제로 있을 때만 true — null이면 위젯에서 배터리 칩을 숨긴다. */
fun hasBatteryValue(device: DeviceMetrics?): Boolean =
    device?.batteryPct?.let { it.isFinite() && it >= 0.0 } == true

/** 메모리(RSS) — 100MB 미만은 소수 한 자리, 그 이상은 정수 MB로 짧게. */
fun formatMemoryParts(rssMb: Double?): MetricParts? {
    if (rssMb == null || !rssMb.isFinite() || rssMb < 0.0) return null
    val number = if (rssMb >= 100.0) {
        String.format(Locale.US, "%.0f", rssMb)
    } else {
        String.format(Locale.US, "%.1f", rssMb)
    }
    return MetricParts(number, "MB")
}

fun formatMemoryValue(rssMb: Double?): String =
    formatMemoryParts(rssMb)?.let { it.value + it.unit } ?: WIDGET_EMPTY_VALUE

/** 디스크 여유 — 1GB 이상은 GB(100GB 미만 소수 한 자리), 그 미만은 정수 MB. */
fun formatDiskParts(diskFreeMb: Double?): MetricParts? {
    if (diskFreeMb == null || !diskFreeMb.isFinite() || diskFreeMb < 0.0) return null
    if (diskFreeMb < 1024.0) {
        return MetricParts(String.format(Locale.US, "%.0f", diskFreeMb), "MB")
    }
    val gb = diskFreeMb / 1024.0
    val number = if (gb >= 100.0) {
        String.format(Locale.US, "%.0f", gb)
    } else {
        String.format(Locale.US, "%.1f", gb)
    }
    return MetricParts(number, "GB")
}

fun formatDiskValue(diskFreeMb: Double?): String =
    formatDiskParts(diskFreeMb)?.let { it.value + it.unit } ?: WIDGET_EMPTY_VALUE

/** 큐 건수 — `열림/진행/실패` 순서. */
fun formatQueueValue(queue: QueueCounts?): String {
    if (queue == null) return WIDGET_EMPTY_VALUE
    return "${queue.open}/${queue.running}/${queue.failed}"
}

/**
 * AI 키 상태 — 벤토 칩에 들어갈 간결한 토큰.
 * 예: Gemini+OpenRouter `G·OR`, Gemini+Groq+OpenRouter `G·GR·OR`.
 * 설정 안 됨이면 `OFF`, 켜져 있지만 제공자 정보가 없으면 `ON`.
 */
fun formatAiKeyValue(ai: AiSummary?): String {
    if (ai == null) return WIDGET_EMPTY_VALUE
    if (!ai.configured) return "OFF"
    val tokens = mutableListOf<String>()
    when (val provider = ai.provider?.trim()?.lowercase(Locale.US).orEmpty()) {
        "gemini" -> tokens.add("G")
        "groq" -> tokens.add("GR")
        "openrouter" -> tokens.add("OR")
        "" -> Unit
        else -> tokens.add(provider.uppercase(Locale.US).take(4))
    }
    if (ai.groq) tokens.add("GR")
    if (ai.openrouter) tokens.add("OR")
    val unique = tokens.distinct()
    return if (unique.isEmpty()) "ON" else unique.joinToString("·")
}

// --------------------------------------------------------------------------- 뉴스 · 휴무일정 티커

/**
 * `ticker.<slot>.news` 한 줄 문자열을 ` · ` 구분자로 분리해 앞의 [maxNews]개 헤드라인만 돌려준다.
 * 헤드라인 안의 붙임표(`전남·광주`처럼 공백 없는 `·`)는 구분자로 보지 않는다.
 */
fun splitNewsItems(news: String, maxNews: Int = MAX_WIDGET_NEWS_ITEMS): List<String> {
    if (maxNews <= 0) return emptyList()
    val text = news.replace('\u00A0', ' ').trim()
    if (text.isEmpty()) return emptyList()
    return text.split(NEWS_SEPARATOR)
        .map { it.trim() }
        .filter { item -> item.isNotEmpty() && item.any { ch -> ch != '·' && !ch.isWhitespace() } }
        .take(maxNews)
}

/**
 * 휴무일정을 비지 않은 줄만 공백 정리해 앞의 [maxLines]줄까지 돌려준다(최대 6줄).
 *
 * - 기존 수동 `schedule_file` 형식(줄바꿈 `\n` 으로 오는 여러 줄)은 그대로 호환한다.
 * - `/dinner/` 자동 휴무표는 한 줄로 온다:
 *   `오늘(1/1) 휴무 승연·가빈·현석·호년·형묵·도용 · 메모 신정 | 내일(1/2) 휴무 현석·호년·민주·춘옥·동희·종원`
 *   → ` | ` 로 오늘/내일 블록을, ` · ` 로 개별 항목(조퇴·반차·메모 등)을 나눠 줄바꿈으로 읽기 좋게 만든다.
 *   → `오늘(1/1) 휴무 승연·가빈·현석·호년·형묵·도용` / `메모 신정` / `내일(1/2) 휴무 …`
 */
fun normalizeScheduleLines(
    schedule: String,
    maxLines: Int = MAX_WIDGET_SCHEDULE_LINES,
): List<String> {
    if (maxLines <= 0) return emptyList()
    val text = schedule.replace('\u00A0', ' ').replace("\r\n", "\n").replace('\r', '\n').trim()
    if (text.isEmpty()) return emptyList()
    val lines = if (text.contains('\n')) {
        // 기존 수동 형식 — 줄바꿈을 그대로 줄로 쓴다.
        text.lineSequence()
            .map { it.trim().replace(WHITESPACE, " ") }
            .filter { it.isNotEmpty() }
            .toList()
    } else {
        // 한 줄 자동 형식 — ` | `(오늘/내일) → ` · `(항목) 순으로 나눠 각각 한 줄로 만든다.
        text.split(SCHEDULE_DAY_SEPARATOR)
            .flatMap { day -> day.split(SCHEDULE_ITEM_SEPARATOR) }
            .map { it.trim().replace(WHITESPACE, " ") }
            .filter { it.isNotEmpty() }
    }
    return lines.take(maxLines)
}

/** 휴무일정 1줄 요약 — 첫 번째 비지 않은 줄을 공백 정리해 돌려준다(없으면 빈 문자열). */
fun normalizeScheduleLine(schedule: String): String =
    normalizeScheduleLines(schedule, maxLines = 1).firstOrNull().orEmpty()

/** 위젯 카드에 그릴 내용 — 휴무일정(최대 6줄, 첫 줄 요약 포함) + 뉴스 최대 5줄. */
data class WidgetTickerContent(
    val schedule: String = "",
    val news: List<String> = emptyList(),
    val scheduleLines: List<String> = emptyList(),
) {
    val isEmpty: Boolean get() = schedule.isEmpty() && news.isEmpty()
}

/** payload·슬롯에서 위젯 티커 내용을 만든다. payload가 없으면 빈 내용. */
fun buildTickerContent(
    payload: MetricsPayload?,
    slot: TimeSlot,
    maxNews: Int = MAX_WIDGET_NEWS_ITEMS,
): WidgetTickerContent {
    val slotData = payload?.tickerFor(slot) ?: return WidgetTickerContent()
    val scheduleLines = normalizeScheduleLines(slotData.schedule)
    return WidgetTickerContent(
        schedule = scheduleLines.firstOrNull().orEmpty(),
        news = splitNewsItems(slotData.news, maxNews),
        scheduleLines = scheduleLines,
    )
}

/**
 * 지금 시간대의 ticker 를 한 문자열로 요약한다(레거시·미리보기용).
 * 휴무일정이 있으면 맨 앞에 두고, 뉴스는 최대 [maxLines]줄을 ` · ` 로 잇는다. 없으면 빈 문자열.
 */
fun formatWidgetTicker(
    payload: MetricsPayload?,
    slot: TimeSlot,
    maxLines: Int = MAX_WIDGET_NEWS_ITEMS,
): String {
    val content = buildTickerContent(payload, slot, maxNews = maxLines)
    return (listOf(content.schedule).filter { it.isNotEmpty() } + content.news)
        .joinToString(" · ")
}

/** 티커 카드에 뉴스·일정이 없을 때 대신 보여 줄 이름 붙은 상태. */
enum class TickerPlaceholder {
    NONE,
    NO_NEWS,
    NOT_CONFIGURED,
    TAP_TO_REFRESH,
    LOADING,
    NO_DATA,
}

/**
 * 위젯 하단 카드의 최종 상태.
 * 오류([error])는 캐시 뉴스·일정과 분리된 별도 배지이며, 캐시가 있으면 뉴스·일정을 절대 덮지 않는다.
 */
data class WidgetTickerModel(
    val schedule: String = "",
    val news: List<String> = emptyList(),
    val placeholder: TickerPlaceholder = TickerPlaceholder.NONE,
    val error: String? = null,
    val refreshing: Boolean = false,
    val scheduleLines: List<String> = emptyList(),
) {
    val hasSchedule: Boolean get() = schedule.isNotEmpty()
    val hasNews: Boolean get() = news.isNotEmpty()
    val showError: Boolean get() = error != null
}

/**
 * 위젯 티커 카드 상태를 만든다.
 * - 설정 전: 안내 상태만 (오류 배지 없음)
 * - 캐시 payload 있음: 뉴스·일정은 캐시 그대로 + 오류는 하단 배지에만
 * - 캐시 없음: 갱신 중/오류/탭 안내 상태 문구
 */
fun buildWidgetTickerModel(
    payload: MetricsPayload?,
    slot: TimeSlot,
    configured: Boolean,
    lastError: String?,
    refreshing: Boolean = false,
): WidgetTickerModel {
    if (!configured) {
        return WidgetTickerModel(placeholder = TickerPlaceholder.NOT_CONFIGURED)
    }
    val error = lastError?.trim()?.takeIf { it.isNotEmpty() }
    if (payload != null) {
        val content = buildTickerContent(payload, slot)
        return WidgetTickerModel(
            schedule = content.schedule,
            news = content.news,
            placeholder = if (content.isEmpty) TickerPlaceholder.NO_NEWS else TickerPlaceholder.NONE,
            error = error,
            refreshing = refreshing,
            scheduleLines = content.scheduleLines,
        )
    }
    val placeholder = when {
        refreshing -> TickerPlaceholder.LOADING
        error != null -> TickerPlaceholder.NO_DATA
        else -> TickerPlaceholder.TAP_TO_REFRESH
    }
    return WidgetTickerModel(
        placeholder = placeholder,
        error = error,
        refreshing = refreshing,
    )
}

// --------------------------------------------------------------------------- 오류 경고 표시 판정 (v0.2.7)

/** 마지막 정상 지표가 이 시간 이내면 백그라운드 1회 일시적 DNS·타임아웃 실패의 경고를 숨긴다. */
const val TRANSIENT_ERROR_SUPPRESS_WINDOW_MS: Long = 60 * 60 * 1000L

/**
 * 위젯 하단 경고 배지에 오류를 보여 줄지 판정한다(v0.2.7).
 * - 오류가 없으면 false.
 * - 수동 `↻` 새로고침 실패([lastFailureManual])는 즉시 표시(true).
 * - 연속 2회 이상 실패([consecutiveFailures] >= 2)는 즉시 표시(true).
 * - 일시적 DNS·타임아웃이 아닌 실패(HTTP·파싱·설정 오류)는 즉시 표시(true).
 * - 백그라운드 자동 갱신의 1회 일시적 DNS·타임아웃 실패는 마지막 정상 데이터([lastFetchedAt])가
 *   [TRANSIENT_ERROR_SUPPRESS_WINDOW_MS](1시간) 이내일 때만 숨긴다(false).
 */
fun shouldShowWidgetError(
    lastError: String?,
    lastFetchedAt: Long,
    consecutiveFailures: Int,
    lastFailureTransient: Boolean,
    lastFailureManual: Boolean,
    nowMs: Long,
): Boolean {
    if (lastError.isNullOrBlank()) return false
    if (lastFailureManual) return true
    if (consecutiveFailures >= 2) return true
    if (!lastFailureTransient) return true
    val age = nowMs - lastFetchedAt
    val freshData = lastFetchedAt > 0L && age in 0..TRANSIENT_ERROR_SUPPRESS_WINDOW_MS
    return !freshData
}

// --------------------------------------------------------------------------- 주니어 신문 · GitHub 상태

/** 상태 문구 색조 — 위젯 트루 블랙 팔레트(에메랄드 · 앰버 · 보조 텍스트 · 흐린 텍스트)에 대응. */
enum class StatusTone { OK, WARN, NEUTRAL, MUTED }

/** `2027-01-01` → `1/1`(앞자리 0 없이). null 이거나 `YYYY-MM-DD` 형식이 아니면 null. */
fun formatShortDateLabel(date: String?): String? {
    val match = DATE_KEY_PATTERN.matchEntire(date?.trim().orEmpty()) ?: return null
    val month = match.groupValues[2].toIntOrNull() ?: return null
    val day = match.groupValues[3].toIntOrNull() ?: return null
    if (month !in 1..12 || day !in 1..31) return null
    return "$month/$day"
}

/**
 * `news_status` → 위젯 요약 라인 문구. 값이 null 이면 null(위젯에서 GONE).
 * - published: `신문 ✓ 1/1 · 366호`
 * - pr_open: `신문 PR 열림 #9`
 * - draft: `신문 초안 366호`
 * - pending: `신문 대기 1/1`
 * - unknown: `신문 미확인`
 */
fun formatNewsStatus(news: NewsStatus?): String? {
    if (news == null) return null
    val date = formatShortDateLabel(news.date)
    val issue = news.issue?.let { "${it}호" }
    val (label, details) = when (news.state) {
        NewsState.PUBLISHED -> "신문 ✓" to listOfNotNull(date, issue)
        NewsState.PR_OPEN -> "신문 PR 열림" to listOfNotNull(news.pr?.let { "#$it" })
        NewsState.DRAFT -> "신문 초안" to listOfNotNull(issue)
        NewsState.PENDING -> "신문 대기" to listOfNotNull(date)
        NewsState.UNKNOWN -> "신문 미확인" to emptyList()
    }
    return if (details.isEmpty()) label else "$label ${details.joinToString(" · ")}"
}

/**
 * 최근 CI 결론 요약 — 0 은 생략하고 `✓성공 ✕실패 …대기` 순서.
 * 세 값이 모두 null 이면 null. 값은 있는데 모두 0 이면 `CI —`.
 */
fun formatCiSummary(ciOk: Int?, ciFail: Int?, ciPending: Int?): String? {
    if (ciOk == null && ciFail == null && ciPending == null) return null
    val tokens = mutableListOf<String>()
    (ciOk ?: 0).takeIf { it > 0 }?.let { tokens.add("✓$it") }
    (ciFail ?: 0).takeIf { it > 0 }?.let { tokens.add("✕$it") }
    (ciPending ?: 0).takeIf { it > 0 }?.let { tokens.add("…$it") }
    return if (tokens.isEmpty()) "CI —" else "CI " + tokens.joinToString(" ")
}

/**
 * `gh_status` → 위젯 요약 라인 문구. 값이 null 이거나 네 값이 모두 null 이면 null(위젯에서 GONE).
 * 예: `PR 1 · CI ✓3 …1`, `PR 2 · CI ✓3 ✕1`, `PR 0`, `CI ✕2`.
 */
fun formatGhStatus(gh: GhStatus?): String? {
    if (gh == null || !gh.hasAnyValue) return null
    val parts = mutableListOf<String>()
    gh.openPrs?.let { parts.add("PR $it") }
    formatCiSummary(gh.ciOk, gh.ciFail, gh.ciPending)?.let { parts.add(it) }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** 신문 상태 색조 — 발행 완료는 에메랄드, PR 열림(머지 대기)은 앰버, 나머지는 차분한 중성·흐림. */
fun newsStatusTone(news: NewsStatus?): StatusTone = when (news?.state) {
    NewsState.PUBLISHED -> StatusTone.OK
    NewsState.PR_OPEN -> StatusTone.WARN
    NewsState.DRAFT -> StatusTone.NEUTRAL
    NewsState.PENDING, NewsState.UNKNOWN, null -> StatusTone.MUTED
}

/** GitHub 상태 색조 — CI 실패가 있으면 앰버, 성공만 있으면 에메랄드, 아니면 중성·흐림. */
fun ghStatusTone(gh: GhStatus?): StatusTone {
    if (gh == null || !gh.hasAnyValue) return StatusTone.MUTED
    if ((gh.ciFail ?: 0) > 0) return StatusTone.WARN
    if ((gh.ciOk ?: 0) > 0) return StatusTone.OK
    return StatusTone.NEUTRAL
}

/** 위젯 요약 라인 내용 — 값이 null 인 쪽은 문구도 null 이고 위젯에서 GONE 된다. */
data class WidgetStatusModel(
    val news: String? = null,
    val gh: String? = null,
    val newsTone: StatusTone = StatusTone.MUTED,
    val ghTone: StatusTone = StatusTone.MUTED,
) {
    val isEmpty: Boolean get() = news == null && gh == null
}

/** payload 의 선택 필드(news_status · gh_status)를 위젯 요약 라인 모델로 만든다. */
fun buildWidgetStatusModel(payload: MetricsPayload?): WidgetStatusModel = WidgetStatusModel(
    news = formatNewsStatus(payload?.newsStatus),
    gh = formatGhStatus(payload?.ghStatus),
    newsTone = newsStatusTone(payload?.newsStatus),
    ghTone = ghStatusTone(payload?.ghStatus),
)

/** epoch ms → KST `HH:mm`. 0 이하이거나 해석 불가면 null. */
fun formatHourMinute(epochMs: Long?): String? {
    if (epochMs == null || epochMs <= 0L) return null
    return try {
        HHMM_FORMAT.format(Instant.ofEpochMilli(epochMs))
    } catch (_: Exception) {
        null
    }
}

/**
 * 헤더의 갱신 시각 라벨.
 * 갱신 중이면 [refreshingText], 아니면 payload 시각 → 마지막 성공 시각 순으로 `HH:mm`, 없으면 [WIDGET_EMPTY_VALUE].
 */
fun formatUpdatedLabel(
    updatedAtEpochMs: Long?,
    lastFetchedAt: Long,
    refreshing: Boolean,
    refreshingText: String,
): String {
    if (refreshing) return refreshingText
    val stamp = formatHourMinute(updatedAtEpochMs) ?: formatHourMinute(lastFetchedAt)
    return stamp ?: WIDGET_EMPTY_VALUE
}

private fun formatCompactNumber(value: Double): String =
    if (value.isFinite() && value == floor(value)) value.toLong().toString()
    else String.format(Locale.US, "%.1f", value)

private val HHMM_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm").withZone(KST)
