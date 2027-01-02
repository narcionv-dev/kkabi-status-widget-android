package com.kkabi.statuswidget

/**
 * `/dinner/` 휴무 일정 문자열에서 **오늘(`오늘(...)`) 구간의 휴무 명단**만 뽑는 순수 함수 (v0.2.8).
 *
 * 실제 `/dinner/` 자동 휴무표 형식(서버 `status_metrics.py` `dinner_schedule_text`):
 * `오늘(1/2) 휴무 승연·가빈 · 현석 경영자회의 · 민균 반차 · 메모 신정 | 내일(1/3) 휴무 현석·호년`
 *
 * - ` | ` 로 나눈 하루 블록 중 **`오늘` 로 시작하는 블록만** 본다 — `내일(...)` 블록은 절대 포함하지 않는다.
 * - `휴무` 키워드 뒤 명단을 `·`, `,`, `/`, `、`, `;`, `:`, 공백 등 구분자로 토큰을 나눠 **정확 일치**만 본다
 *   (부분 문자열 오탐 방지: `민` ≠ `민균`).
 * - `메모 ...` 항목은 휴무 명단이 아니므로 그 앞에서 멈춘다.
 */

/** 하루 블록 구분자(` | `) — 앞뒤 공백은 있어도 없어도 된다. */
private val OFF_DAY_SEPARATOR = Regex("\\s*\\|\\s*")

/** 휴무 명단 토큰 구분자 — `·`, `,`, `/`, `、`, `;`, `:`, 공백. */
private val OFF_NAME_SEPARATOR = Regex("[·,，/、;:\\s]+")

/** `오늘(1/2)` 같은 오늘 블록 머리말 — 괄호 날짜는 있어도 없어도 된다. */
private val TODAY_HEADER = Regex("^오늘\\s*(?:\\([^)]*\\))?")

private const val OFF_KEYWORD = "휴무"
private const val MEMO_TOKEN = "메모"
private const val NONE_TOKEN = "없음"
private const val TOMORROW_MARKER = "내일"
private const val TODAY_MARKER = "오늘"

/**
 * 휴무 일정 문자열에서 **오늘(`오늘(...)`) 블록의 휴무 명단 토큰 집합**을 돌려준다.
 * 일정이 비었거나 `오늘` 블록·`휴무` 키워드가 없으면 빈 집합.
 */
fun parseTodayOffNames(schedule: String?): Set<String> {
    val text = schedule
        ?.replace('\u00A0', ' ')
        ?.replace("\r\n", "\n")
        ?.replace('\r', '\n')
        ?.trim()
        .orEmpty()
    if (text.isEmpty()) return emptySet()
    val names = LinkedHashSet<String>()
    for (block in text.split(OFF_DAY_SEPARATOR)) {
        val trimmed = block.trim()
        // `내일(...)` 블록은 절대 포함하지 않는다 — `오늘` 로 시작하는 블록만 본다.
        val header = TODAY_HEADER.find(trimmed) ?: continue
        val body = trimmed.substring(header.range.last + 1)
        val keywordIndex = body.indexOf(OFF_KEYWORD)
        if (keywordIndex < 0) continue
        var listPart = body.substring(keywordIndex + OFF_KEYWORD.length)
        // 다른 구분자로 이어진 `내일(...)` 이 같은 블록에 들어와도 그 앞에서 멈춘다.
        val tomorrowIndex = listPart.indexOf(TOMORROW_MARKER)
        if (tomorrowIndex >= 0) listPart = listPart.substring(0, tomorrowIndex)
        for (raw in listPart.split(OFF_NAME_SEPARATOR)) {
            val token = raw.trim().trim('.', ',', ':', ';', '-', '—', '(', ')')
            if (token == MEMO_TOKEN) break // `메모 신정` 부터는 휴무 명단이 아니다.
            if (token.isEmpty() || token == NONE_TOKEN) continue
            names.add(token)
        }
    }
    return names
}

/**
 * 오늘(`오늘(...)`) 휴무 명단에 [myName] 이 **정확히** 있으면 true.
 * [myName] 이 비어 있으면 휴무 체크를 하지 않으므로 항상 false.
 */
fun isOffToday(schedule: String?, myName: String): Boolean {
    val name = myName.trim()
    if (name.isEmpty()) return false
    return name in parseTodayOffNames(schedule)
}

/**
 * payload 의 ticker 에서 오늘 휴무 일정 문자열을 고른다 — 지금 슬롯 우선,
 * 지금 슬롯에 `오늘` 블록이 없으면 `오늘` 블록이 있는 다른 슬롯의 일정을 쓴다.
 */
fun pickTodaySchedule(payload: MetricsPayload?, slot: TimeSlot): String? {
    if (payload == null) return null
    val current = payload.tickerFor(slot).schedule
    if (current.contains(TODAY_MARKER)) return current
    return payload.ticker.values.firstOrNull { it.schedule.contains(TODAY_MARKER) }?.schedule
        ?: current.takeIf { it.isNotBlank() }
}
