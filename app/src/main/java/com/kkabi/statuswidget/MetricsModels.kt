package com.kkabi.statuswidget

/**
 * `GET /metrics` 응답 모델 — kkabi-remote-web `main` d616de7 (PR #105)의
 * `worker/src/metrics.ts` / `tools/s21-worker/modules/status_metrics.py` 계약 그대로.
 *
 * 최상위 8필드 고정: updated_at · slot · device · worker · queue · flags · ai · ticker.
 * 선택 2필드(하위 호환·null/생략 가능): news_status(주니어 신문 발행 상태) · gh_status(열린 PR·CI 요약).
 * 하위 값은 null 일 수 있으므로(배터리 미지원 등) 모든 필드를 방어적으로 기본값 처리한다.
 */
data class DeviceMetrics(
    val batteryPct: Double? = null,
    val charging: Boolean? = null,
    val tempC: Double? = null,
)

data class WorkerMetrics(
    val rssMb: Double? = null,
    val diskFreeMb: Double? = null,
    val logBytes: Long? = null,
    val intervalSeconds: Int? = null,
)

data class QueueCounts(
    val open: Int = 0,
    val running: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
)

/** flags 값은 Worker 계약상 true/false 또는 정수만 허용된다. */
sealed class FlagValue {
    data class Bool(val value: Boolean) : FlagValue()
    data class Num(val value: Long) : FlagValue()
}

data class AiSummary(
    val provider: String? = null,
    val configured: Boolean = false,
    val groq: Boolean = false,
    val openrouter: Boolean = false,
)

/** ticker 한 슬롯(시간대)의 문구 — title·news·schedule·note, 빈 문자열 가능. */
data class TickerSlot(
    val title: String = "",
    val news: String = "",
    val schedule: String = "",
    val note: String = "",
) {
    companion object {
        val EMPTY = TickerSlot()
    }
}

/**
 * 주니어 신문 오늘 발행 상태 — Worker `news_status.state` 허용값과 1:1.
 * published(발행) · pr_open(PR 열림) · draft(초안/dry-run) · pending(아직 없음) · unknown(확인 불가).
 */
enum class NewsState(val key: String) {
    PUBLISHED("published"),
    PR_OPEN("pr_open"),
    DRAFT("draft"),
    PENDING("pending"),
    UNKNOWN("unknown");

    companion object {
        /** 계약 밖 문자열·누락도 [UNKNOWN] 으로 조용히 흡수한다. */
        fun fromKey(key: String?): NewsState =
            entries.firstOrNull { it.key == key?.trim()?.lowercase() } ?: UNKNOWN
    }
}

/** 주니어 신문 발행 상태(선택 모듈) — Worker `metrics.ts` `MetricsNewsStatus` 와 같은 필드. */
data class NewsStatus(
    val date: String? = null,
    val issue: Int? = null,
    val state: NewsState = NewsState.UNKNOWN,
    val pr: Int? = null,
)

/** 열린 PR · 최근 CI 결론 요약(선택 모듈) — Worker `metrics.ts` `MetricsGhStatus` 와 같은 필드. */
data class GhStatus(
    val openPrs: Int? = null,
    val ciOk: Int? = null,
    val ciFail: Int? = null,
    val ciPending: Int? = null,
) {
    /** 보여 줄 값이 하나라도 있는지 — 모두 null 이면 위젯에서 숨긴다. */
    val hasAnyValue: Boolean
        get() = openPrs != null || ciOk != null || ciFail != null || ciPending != null
}

data class MetricsPayload(
    val updatedAt: String = "",
    val updatedAtEpochMs: Long? = null,
    val slot: String? = null,
    val device: DeviceMetrics = DeviceMetrics(),
    val worker: WorkerMetrics = WorkerMetrics(),
    val queue: QueueCounts = QueueCounts(),
    val flags: Map<String, FlagValue> = emptyMap(),
    val ai: AiSummary = AiSummary(),
    val ticker: Map<String, TickerSlot> = emptyMap(),
    val newsStatus: NewsStatus? = null,
    val ghStatus: GhStatus? = null,
) {
    /** 지정 슬롯의 문구 — 없으면 빈 [TickerSlot]. */
    fun tickerFor(slot: TimeSlot): TickerSlot = ticker[slot.key] ?: TickerSlot.EMPTY
}

/**
 * KST 기준 4슬롯.
 * 경계는 서버 `status_metrics.py slot_for_hour` 와 같다:
 * morning 06~11 · day 11~19 · evening 19~24 · night 00~06.
 */
enum class TimeSlot(val key: String, val label: String) {
    MORNING("morning", "아침"),
    DAY("day", "낮"),
    EVENING("evening", "저녁"),
    NIGHT("night", "밤");

    companion object {
        fun fromKey(key: String?): TimeSlot? = entries.firstOrNull { it.key == key }
    }
}

/** S21 지표 신선도 — `updated_at` 기준 판정. */
enum class OnlineStatus(val label: String) {
    ONLINE("ONLINE"),
    STALE("STALE"),
    OFFLINE("OFFLINE"),
}

/** 실패 원인 구분 — 화면·위젯이 짧은 한글 메시지로 바꿔 보여 준다. */
enum class FetchError {
    NOT_CONFIGURED,
    INVALID_URL,
    UNAUTHORIZED,
    NOT_FOUND,
    HTTP_ERROR,
    NETWORK,
    TIMEOUT,
    PARSE,
}

/** `GET /metrics` 한 번의 결과. */
data class FetchOutcome(
    val ok: Boolean,
    val payload: MetricsPayload? = null,
    val error: FetchError? = null,
    val message: String = "",
    val httpCode: Int? = null,
    /** 자동 재시도 후에도 실패한 일시적 DNS·타임아웃 실패인지 — 백그라운드 1회 실패 경고 숨김 판단에 쓴다(v0.2.7). */
    val transient: Boolean = false,
) {
    companion object {
        fun success(payload: MetricsPayload, httpCode: Int = 200): FetchOutcome =
            FetchOutcome(ok = true, payload = payload, httpCode = httpCode, message = "ok")

        fun failure(
            error: FetchError,
            message: String,
            httpCode: Int? = null,
            transient: Boolean = false,
        ): FetchOutcome =
            FetchOutcome(ok = false, error = error, message = message, httpCode = httpCode, transient = transient)
    }
}
