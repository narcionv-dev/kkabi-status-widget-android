package com.kkabi.statuswidget

/**
 * 지하철 실시간 열차 위치 한 줄 모델 (v0.2.6).
 *
 * - 서울 열린데이터광장 `realtimePosition`(실시간 열차 위치 정보) API 를
 *   `SubwayFetcher`/`SubwayRepository` 가 읽는다.
 * - 노선·구간 기본값은 까바님 출퇴근(수도권 4호선 창동 ↔ 명동). 앱 설정에서 모드·역·호선명·API 키를 바꿀 수 있다.
 * - API 키는 `MODE_PRIVATE` SharedPreferences 에만 저장하고 로그·오류·URL 출력에 남기지 않는다.
 */

/**
 * 지하철 표시 모드 — 자동(08:30~09:59 출근 · 10:00~20:29 숨김 · 20:30~21:59 퇴근 · 22:00~08:29 야간 숨김) · 출근 고정 · 퇴근 고정.
 * 출근/퇴근 고정은 시간·휴무 조건과 무관하게 항상 표시·갱신한다(테스트·임시 확인용, v0.2.8).
 */
enum class CommuteMode(val key: String, val label: String) {
    AUTO("auto", "자동"),
    MORNING("morning", "출근"),
    EVENING("evening", "퇴근");

    companion object {
        /** 계약 밖 문자열·누락은 [AUTO] 로 조용히 흡수한다. */
        fun fromKey(key: String?): CommuteMode =
            entries.firstOrNull { it.key == key?.trim()?.lowercase() } ?: AUTO
    }
}

/**
 * 출퇴근 구간과 열차 위치 API 의 방면 코드(`updnLine`) · 정거장 순서 방향.
 *
 * - 4호선 `updnLine`: `0` = 상행/내선(불암산·당고개·진접 방면), `1` = 하행/외선(사당·오이도·안산 방면).
 * - 출근 `창동 → 명동` = 하행(`1`), 승차역보다 **북쪽(작은 인덱스)** 에서 오는 열차.
 * - 퇴근 `명동 → 창동` = 상행(`0`), 승차역보다 **남쪽(큰 인덱스)** 에서 오는 열차.
 */
enum class CommuteLeg(
    val key: String,
    val label: String,
    val directionCode: String,
    val directionLabel: String,
) {
    MORNING("morning", "출근", "1", "하행"),
    EVENING("evening", "퇴근", "0", "상행"),
}

/** 지하철 설정 — 기본값은 4호선 `창동 → 명동`(출근) · `명동 → 창동`(퇴근). */
data class SubwayConfig(
    val mode: CommuteMode = CommuteMode.AUTO,
    /** 실시간 위치 API 조회에 넣는 호선명(예: `4호선`). */
    val lineName: String = DEFAULT_LINE_NAME,
    val morningFrom: String = DEFAULT_MORNING_FROM,
    val morningTo: String = DEFAULT_MORNING_TO,
    val eveningFrom: String = DEFAULT_EVENING_FROM,
    val eveningTo: String = DEFAULT_EVENING_TO,
) {
    /** [leg] 의 승차역(기준 역). */
    fun stationFor(leg: CommuteLeg): String = when (leg) {
        CommuteLeg.MORNING -> morningFrom
        CommuteLeg.EVENING -> eveningFrom
    }

    /** [leg] 의 방면 도착역(설정한 목적지, 표시용). */
    fun destinationFor(leg: CommuteLeg): String = when (leg) {
        CommuteLeg.MORNING -> morningTo
        CommuteLeg.EVENING -> eveningTo
    }

    /** 위젯에 보여 줄 구간 라벨. 예: `창동→명동`. */
    fun routeLabel(leg: CommuteLeg): String = "${stationFor(leg)}→${destinationFor(leg)}"

    companion object {
        const val DEFAULT_LINE_NAME: String = "4호선"
        const val DEFAULT_MORNING_FROM: String = "창동"
        const val DEFAULT_MORNING_TO: String = "명동"
        const val DEFAULT_EVENING_FROM: String = "명동"
        const val DEFAULT_EVENING_TO: String = "창동"
    }
}

/**
 * `realtimePosition` API `realtimePositionList` 한 행에서 필요한 필드만 추린 것.
 * - [stationName] `statnNm`: 열차가 지금 있는(진입/도착/출발한) 역
 * - [destination] `statnTnm`: 종착역
 * - [directionCode] `updnLine`: `0` 상행/내선 · `1` 하행/외선
 * - [trainStatus] `trainSttus`: `0` 진입 · `1` 도착 · `2` 출발 · `3` 전역출발
 */
data class SubwayPosition(
    val subwayId: String = "",
    val subwayName: String = "",
    val stationName: String = "",
    val trainNo: String = "",
    val directionCode: String = "",
    val destination: String = "",
    val trainStatus: String = "",
    val receivedAt: String = "",
)

/** 승차역까지 [stopsAway]정거장 남은 접근 열차 — 표시용으로 추린 결과. */
data class ApproachingTrain(
    val position: SubwayPosition,
    /** 0 = 승차역에 진입/도착, 1 이상 = 승차역까지 남은 정거장 수(`N전`). */
    val stopsAway: Int,
    /** `진입` · `도착` · `출발` · `전역출발`, 모르면 빈 문자열. */
    val statusLabel: String,
    /** 종착역(`statnTnm`) 원문. */
    val destination: String,
)

/** 서울 API 응답 분류. */
enum class SubwayResponseKind {
    /** 정상 — `realtimePositionList` 있음(빈 배열 가능). */
    OK,

    /** `INFO-200` — 해당 호선에 지금 위치 정보가 없음. */
    EMPTY,

    /** `INFO-100` 등 — API 키가 유효하지 않음. */
    INVALID_KEY,

    /** 그 밖의 서울 API 오류 코드(ERROR-*, INFO-1xx/3xx 등). */
    API_ERROR,

    /** JSON 이 아니거나 형식이 어긋남. */
    MALFORMED,
}

data class SubwayResponse(
    val kind: SubwayResponseKind,
    val positions: List<SubwayPosition> = emptyList(),
)

/** 지하철 요청 실패 원인 — 위젯에는 짧은 한글 상태 라벨로만 보여 준다. */
enum class SubwayFetchError {
    INVALID_KEY,
    HTTP_ERROR,
    NETWORK,
    TIMEOUT,
    PARSE,
}

/** 지하철 위치정보 1회 요청 결과 — 성공이면 [positions]. */
data class SubwayFetchOutcome(
    val ok: Boolean,
    val positions: List<SubwayPosition> = emptyList(),
    val error: SubwayFetchError? = null,
    val message: String = "",
    val httpCode: Int? = null,
)

/** 위젯 지하철 스트립 색조 — 트루 블랙 팔레트(보조 텍스트 · 흐림 · 앰버 경고). */
enum class SubwayTone { NORMAL, MUTED, WARN }

/** 자동 모드에서 지하철 스트립을 숨기는 사유(v0.2.9) — 설정 화면 미리보기 문구로 그대로 쓴다. */
enum class SubwayHiddenReason(val label: String) {
    WORK_HOURS("근무시간 중 숨김 (10:00~20:29)"),
    NIGHT_OFF_HOURS("야간 숨김 (22:00~08:29)"),
    DAY_OFF("오늘 휴무로 숨김"),
}

/** 지금 지하철 스트립 표시 상태 — 보이면 [leg], 숨기면 [hiddenReason]. */
data class SubwayDisplayState(
    val visible: Boolean,
    val leg: CommuteLeg? = null,
    val hiddenReason: SubwayHiddenReason? = null,
)

/** 위젯 지하철 한 줄 모델 — `text` 를 그대로 TextView 에 넣는다. */
data class SubwayStripModel(
    val text: String,
    val tone: SubwayTone = SubwayTone.MUTED,
    val hasKey: Boolean = false,
    /** false 이면 위젯에서 지하철 스트립을 `View.GONE` 으로 숨긴다(v0.2.9). */
    val visible: Boolean = true,
    /** 숨긴 사유 — 설정 화면 미리보기 문구에 쓴다. */
    val hiddenReason: SubwayHiddenReason? = null,
)

/**
 * 호선 위치 캐시 쓰기 — [SubwayCoordinator] 가 사용한다.
 * 성공([saveSuccess])하면 캐시 본문·호선명·시각을 바꾸고 오류를 지운다.
 * 실패([saveError])하면 기존 캐시(본문·시각)는 그대로 두고 오류 라벨만 남긴다.
 */
internal interface SubwayCache {
    fun saveSuccess(lineName: String, body: String, fetchedAtMs: Long)
    fun saveError(lineName: String, message: String)
}
