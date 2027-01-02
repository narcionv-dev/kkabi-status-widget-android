package com.kkabi.statuswidget

import org.json.JSONObject
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/**
 * 서울 열린데이터광장 실시간 열차 위치 정보 API 호스트(HTTP — v0.2.7).
 * 이 도메인 하나만 `network_security_config.xml` 에서 평문 HTTP 를 허용한다(나머지는 HTTPS 전용).
 * 서울 API 는 HTTPS 가 타임아웃되고 HTTP 가 200 을 돌려준다.
 */
const val SUBWAY_API_HOST: String = "http://swopenapi.seoul.go.kr"

/** 한 번 조회로 받는 열차 위치 최대 행 수(`0/100/{호선명}`). */
const val SUBWAY_MAX_ROWS: Int = 100

/** 위젯 한 줄에 보여 주는 접근 열차 수 — 가장 가까운 1~2편. */
const val MAX_SUBWAY_WIDGET_ARRIVALS: Int = 2

/**
 * 자동 모드 시간 경계(v0.2.9, KST · 분 단위 0~1439):
 * - 08:30 ~ 09:59: 표시 · 출근(`창동 → 명동`)
 * - 10:00 ~ 20:29: 숨김(`View.GONE`) + 지하철 API 호출 생략 (근무시간 숨김)
 * - 20:30 ~ 21:59: 표시 · 퇴근(`명동 → 창동`)
 * - 22:00 ~ 다음 날 08:29: 숨김(`View.GONE`) + 지하철 API 호출 생략 (야간 숨김)
 */
const val AUTO_MORNING_START_MINUTE: Int = 8 * 60 + 30
const val AUTO_MORNING_END_MINUTE: Int = 9 * 60 + 59
const val AUTO_WORK_START_MINUTE: Int = 10 * 60
const val AUTO_WORK_END_MINUTE: Int = 20 * 60 + 29
const val AUTO_EVENING_START_MINUTE: Int = 20 * 60 + 30
const val AUTO_EVENING_END_MINUTE: Int = 21 * 60 + 59
private const val MINUTES_PER_DAY: Int = 24 * 60

/** API 키가 비어 있을 때 위젯 스트립에 보여 주는 안내(네트워크 호출 없음). */
const val SUBWAY_EMPTY_KEY_TEXT: String = "🚇 지하철: 설정에서 서울 API 키 입력"

private const val SUBWAY_API_PATH = "/api/subway"
private const val SUBWAY_SERVICE = "realtimePosition"
private const val SUBWAY_SEP = " · "

private val SUBWAY_PAREN_GROUP = Regex("\\([^)]*\\)")
private val SUBWAY_INNER_WHITESPACE = Regex("\\s+")

/**
 * 수도권 전철 4호선 정거장 순서 (북쪽 진접 → 남쪽 오이도, 2026년 기준 53개역).
 * 목록에 있는 `풍양`(407) · `과천정보타운`(440)은 개통 예정역이지만, 없더라도 이 역들보다 바깥 구간의
 * 역 수 계산에만 영향을 주고 창동·명동 구간 계산에는 영향이 없다.
 */
val LINE4_STATIONS: List<String> = listOf(
    "진접", "오남", "풍양", "별내별가람", "불암산", "상계", "노원",
    "창동", "쌍문", "수유", "미아", "미아사거리", "길음", "성신여대입구", "한성대입구",
    "혜화", "동대문", "동대문역사문화공원", "충무로", "명동", "회현", "서울역", "숙대입구",
    "삼각지", "신용산", "이촌", "동작", "총신대입구", "사당", "남태령", "선바위", "경마공원",
    "대공원", "과천", "정부과천청사", "과천정보타운", "인덕원", "평촌", "범계", "금정", "산본",
    "수리산", "대야미", "반월", "상록수", "한대앞", "중앙", "고잔", "초지", "안산", "신길온천",
    "정왕", "오이도",
)

/** 역명 비교용 키 — 괄호 부가명·공백·끝의 `역` 을 뗀다. 예: `수유(강북구청)` → `수유`, `서울역` → `서울`. */
private fun stationKey(name: String): String =
    name.replace(SUBWAY_PAREN_GROUP, "").replace(SUBWAY_INNER_WHITESPACE, "").trimEnd('역')

private val LINE4_STATION_INDEX: Map<String, Int> = HashMap<String, Int>().apply {
    LINE4_STATIONS.forEachIndexed { index, name -> put(stationKey(name), index) }
    // 옛 이름·다른 표기 별칭
    put("당고개", line4IndexOf("불암산"))
    put("이수", line4IndexOf("총신대입구"))
    put("능길", line4IndexOf("신길온천"))
}

private fun line4IndexOf(name: String): Int = LINE4_STATIONS.indexOf(name)

/**
 * 4호선 정거장 순서에서 [stationName] 의 인덱스(진접 = 0, 오이도 = 마지막).
 * 괄호 부가명(`수유(강북구청)`)·`역` 접미·옛 이름(`당고개` = `불암산`, `이수` = `총신대입구`)을 인식한다.
 * 4호선 역이 아니면 null.
 */
fun line4StationIndex(stationName: String): Int? {
    val key = stationKey(stationName.trim())
    LINE4_STATION_INDEX[key]?.let { return it }
    // `창동종착` 처럼 끝에 종착이 붙은 종착역 표기
    if (key.endsWith("종착")) return LINE4_STATION_INDEX[key.removeSuffix("종착")]
    return null
}

// --------------------------------------------------------------------------- 요청 URL

/**
 * 서울시 실시간 열차 위치 정보 URL.
 * `http://swopenapi.seoul.go.kr/api/subway/{KEY}/json/realtimePosition/0/100/{호선명}`
 * 호선명은 UTF-8 로 퍼센트 인코딩한다(`4호선` → `4%ED%98%B8%EC%84%A0`). 키나 호선명이 비면 null.
 * 이 URL(키 포함)은 로그·오류 메시지·캐시에 절대 남기지 않는다(요청에만 쓴다).
 */
fun buildSubwayUrl(apiKey: String, lineName: String): String? {
    val key = apiKey.trim()
    val line = lineName.trim()
    if (key.isEmpty() || line.isEmpty()) return null
    val encodedLine = URLEncoder.encode(line, Charsets.UTF_8.name())
    return "$SUBWAY_API_HOST$SUBWAY_API_PATH/$key/json/$SUBWAY_SERVICE/0/$SUBWAY_MAX_ROWS/$encodedLine"
}

// --------------------------------------------------------------------------- 응답 파싱

/**
 * `realtimePosition` JSON 응답을 [SubwayResponse] 로 분류한다. 절대 예외를 내지 않는다.
 *
 * - `realtimePositionList` 배열이 있으면 각 행을 [SubwayPosition] 으로 옮겨 [SubwayResponseKind.OK].
 * - 배열이 없고 오류 코드가 `INFO-200` 이면 [SubwayResponseKind.EMPTY](위치 정보 없음).
 * - `INFO-100`/`ERROR-100` 또는 오류 상태 401/403 이면 [SubwayResponseKind.INVALID_KEY].
 * - 그 밖의 오류 코드·오류 상태는 [SubwayResponseKind.API_ERROR], JSON 이 아니면 [SubwayResponseKind.MALFORMED].
 * 서울 API 는 오류를 `errorMessage` 객체로 주지만, 일부 경로는 `RESULT` 객체를 쓰므로 둘 다 읽는다.
 */
fun parseSubwayResponse(json: String?): SubwayResponse {
    val text = json?.trim().orEmpty()
    if (text.isEmpty()) return SubwayResponse(SubwayResponseKind.MALFORMED)
    val root = try {
        JSONObject(text)
    } catch (_: Exception) {
        return SubwayResponse(SubwayResponseKind.MALFORMED)
    }

    val list = try {
        root.optJSONArray("realtimePositionList")
    } catch (_: Exception) {
        null
    }
    if (list != null) {
        val positions = ArrayList<SubwayPosition>(list.length())
        for (i in 0 until list.length()) {
            val row = list.optJSONObject(i) ?: continue
            positions.add(parseSubwayPosition(row))
        }
        return SubwayResponse(SubwayResponseKind.OK, positions)
    }

    val errorObj = root.optJSONObject("errorMessage") ?: root.optJSONObject("RESULT")
    val code = errorObj?.let { subwayJsonString(it, "code") ?: subwayJsonString(it, "CODE") }.orEmpty().trim()
    val status = errorObj?.let { subwayJsonInt(it, "status") }
    return when {
        code == "INFO-200" -> SubwayResponse(SubwayResponseKind.EMPTY)
        code == "INFO-100" || code == "ERROR-100" || status == 401 || status == 403 ->
            SubwayResponse(SubwayResponseKind.INVALID_KEY)
        code.isNotEmpty() && code != "INFO-000" -> SubwayResponse(SubwayResponseKind.API_ERROR)
        status != null && status != 200 -> SubwayResponse(SubwayResponseKind.API_ERROR)
        else -> SubwayResponse(SubwayResponseKind.MALFORMED)
    }
}

private fun parseSubwayPosition(row: JSONObject): SubwayPosition = SubwayPosition(
    subwayId = subwayJsonString(row, "subwayId").orEmpty(),
    subwayName = subwayJsonString(row, "subwayNm").orEmpty(),
    stationName = subwayJsonString(row, "statnNm").orEmpty(),
    trainNo = subwayJsonString(row, "trainNo").orEmpty(),
    directionCode = subwayJsonString(row, "updnLine").orEmpty(),
    destination = subwayJsonString(row, "statnTnm").orEmpty(),
    trainStatus = subwayJsonString(row, "trainSttus").orEmpty(),
    receivedAt = subwayJsonString(row, "recptnDt").orEmpty(),
)

private fun subwayJsonString(obj: JSONObject, key: String): String? {
    if (!obj.has(key) || obj.isNull(key)) return null
    return try {
        obj.optString(key, "").trim()
    } catch (_: Exception) {
        null
    }
}

private fun subwayJsonInt(obj: JSONObject, key: String): Int? {
    if (!obj.has(key) || obj.isNull(key)) return null
    return try {
        when (val value = obj.opt(key)) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        }
    } catch (_: Exception) {
        null
    }
}

// --------------------------------------------------------------------------- 방면 필터 · N전 계산

/** `trainSttus` 코드 → 표시용 상태. `0` 진입 · `1` 도착 · `2` 출발 · `3` 전역출발, 그 밖은 빈 문자열. */
fun trainStatusLabel(status: String): String = when (status.trim()) {
    "0" -> "진입"
    "1" -> "도착"
    "2" -> "출발"
    "3" -> "전역출발"
    else -> ""
}

/**
 * 지금 시간대 구간([leg])의 승차역([boardingStation])으로 **접근 중인 열차**만 골라 가까운 순으로
 * 앞의 [maxCount]편을 돌려준다.
 *
 * - 방면: 출근(창동→명동) = `updnLine == "1"`(하행), 승차역보다 북쪽(작은 인덱스)에서 오는 열차.
 *         퇴근(명동→창동) = `updnLine == "0"`(상행), 승차역보다 남쪽(큰 인덱스)에서 오는 열차.
 * - 이미 승차역을 지나간 열차(하행: 큰 인덱스 / 상행: 작은 인덱스)는 뺀다.
 * - 승차역에 진입(`0`)·도착(`1`)한 열차는 `0전`(`N전` 없음)으로 포함하고,
 *   승차역에서 이미 출발(`2`)·전역출발(`3`)한 열차는 뺀다.
 * - 종착역(`statnTnm`)이 구간 목적지([destinationStation], 출근=명동 · 퇴근=창동)까지 닿지 않는 열차
 *   (예: 창동역 하행 `창동행`, 명동역 상행 `충무로행`)는 뺀다 — 타고 목적지까지 갈 수 없기 때문이다.
 *   종착역을 4호선 역으로 해석할 수 없거나 [destinationStation] 이 비면 승차역을 지나는 조건으로 대신한다.
 * - 4호선 역 순서에 없는 역(다른 노선 등)의 열차는 `N전` 을 셀 수 없으므로 뺀다.
 */
fun filterApproachingTrains(
    positions: List<SubwayPosition>,
    lineName: String,
    leg: CommuteLeg,
    boardingStation: String,
    destinationStation: String = "",
    maxCount: Int = MAX_SUBWAY_WIDGET_ARRIVALS,
): List<ApproachingTrain> {
    if (maxCount <= 0) return emptyList()
    val line = lineName.trim()
    val boardIdx = line4StationIndex(boardingStation) ?: return emptyList()
    val destStationIdx = line4StationIndex(destinationStation)
    val picked = ArrayList<ApproachingTrain>()
    for (position in positions) {
        val rowLine = position.subwayName.trim()
        if (line.isNotEmpty() && rowLine.isNotEmpty() && rowLine != line) continue
        if (position.directionCode.trim() != leg.directionCode) continue
        val idx = line4StationIndex(position.stationName) ?: continue
        val status = position.trainStatus.trim()
        val atBoardingStation = idx == boardIdx
        if (atBoardingStation && status != "0" && status != "1") continue // 이미 출발한 열차
        val onApproachSide = when (leg) {
            CommuteLeg.MORNING -> idx <= boardIdx   // 하행: 북쪽에서 남쪽으로
            CommuteLeg.EVENING -> idx >= boardIdx   // 상행: 남쪽에서 북쪽으로
        }
        if (!onApproachSide) continue

        val trainDestIdx = line4StationIndex(position.destination)
        if (trainDestIdx != null) {
            val reachesDestination = if (destStationIdx != null) {
                when (leg) {
                    CommuteLeg.MORNING -> trainDestIdx >= destStationIdx   // 명동까지 가는 열차
                    CommuteLeg.EVENING -> trainDestIdx <= destStationIdx   // 창동까지 가는 열차
                }
            } else {
                when (leg) {
                    CommuteLeg.MORNING -> trainDestIdx > boardIdx
                    CommuteLeg.EVENING -> trainDestIdx < boardIdx
                }
            }
            if (!reachesDestination) continue
        }
        picked.add(
            ApproachingTrain(
                position = position,
                stopsAway = abs(boardIdx - idx),
                statusLabel = trainStatusLabel(status),
                destination = position.destination.trim(),
            ),
        )
    }
    return picked.sortedBy { it.stopsAway }.take(maxCount)
}

/**
 * 접근 열차 한 조각.
 * - 승차역에 진입/도착(`0전`): `창동 진입` · `창동 도착`
 * - `N전`: 첫 번째(가장 가까운) 열차는 상태를 붙여 `노원 출발(1전)`, 다음 열차부터는 `상계(2전)`.
 */
fun formatApproachingTrainChip(train: ApproachingTrain, includeStatus: Boolean = true): String {
    val station = train.position.stationName.trim()
    if (train.stopsAway <= 0) {
        return if (train.statusLabel.isEmpty()) station else "$station ${train.statusLabel}"
    }
    val distance = "(${train.stopsAway}전)"
    return if (includeStatus && train.statusLabel.isNotEmpty()) {
        "$station ${train.statusLabel}$distance"
    } else {
        "$station$distance"
    }
}

// --------------------------------------------------------------------------- 자동 출퇴근 · 설정 정규화

/**
 * KST 분 단위 시각(0~1439)으로 자동 모드의 지하철 표시 상태를 정한다(v0.2.9).
 * - 08:30 ~ 09:59: 출근 표시
 * - 10:00 ~ 20:29: 근무시간 숨김
 * - 20:30 ~ 21:59: 퇴근 표시
 * - 22:00 ~ 다음 날 08:29: 야간 숨김
 */
fun resolveAutoSubwayDisplay(minuteOfDay: Int): SubwayDisplayState {
    val minute = ((minuteOfDay % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
    return when {
        minute in AUTO_MORNING_START_MINUTE..AUTO_MORNING_END_MINUTE ->
            SubwayDisplayState(visible = true, leg = CommuteLeg.MORNING)
        minute in AUTO_WORK_START_MINUTE..AUTO_WORK_END_MINUTE ->
            SubwayDisplayState(visible = false, hiddenReason = SubwayHiddenReason.WORK_HOURS)
        minute in AUTO_EVENING_START_MINUTE..AUTO_EVENING_END_MINUTE ->
            SubwayDisplayState(visible = true, leg = CommuteLeg.EVENING)
        else ->
            SubwayDisplayState(visible = false, hiddenReason = SubwayHiddenReason.NIGHT_OFF_HOURS)
    }
}

/**
 * 지금 시각·모드·오늘 휴무 일정으로 지하철 스트립 표시 상태를 정한다(v0.2.9).
 *
 * - 수동 출근/퇴근 고정 모드는 시간·휴무 조건과 무관하게 항상 표시한다.
 * - 자동 모드에서 오늘(`오늘(...)`) 휴무 명단에 [myName] 이 정확히 있으면 그날 하루 종일 숨김(휴무 우선).
 *   [myName] 이 비어 있으면 휴무 체크를 하지 않는다.
 * - 그 밖에는 KST 시간 경계(08:30~09:59 출근 · 10:00~20:29 숨김 · 20:30~21:59 퇴근 · 22:00~08:29 야간 숨김)를 따른다.
 */
fun resolveSubwayDisplay(
    mode: CommuteMode,
    nowMs: Long,
    myName: String = "",
    todaySchedule: String? = null,
    zone: ZoneId = KST,
): SubwayDisplayState {
    return when (mode) {
        CommuteMode.MORNING -> SubwayDisplayState(visible = true, leg = CommuteLeg.MORNING)
        CommuteMode.EVENING -> SubwayDisplayState(visible = true, leg = CommuteLeg.EVENING)
        CommuteMode.AUTO -> {
            if (isOffToday(todaySchedule, myName)) {
                SubwayDisplayState(visible = false, hiddenReason = SubwayHiddenReason.DAY_OFF)
            } else {
                val time = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalTime()
                resolveAutoSubwayDisplay(time.hour * 60 + time.minute)
            }
        }
    }
}

/**
 * 설정 화면 입력을 정리한다. 빈 역·빈 호선명은 기본값(창동/명동/4호선)으로 채운다.
 * 호선명이 너무 길거나 URL 예약 문자(`/`, `?`, `#`)가 있으면 null(저장하지 않음).
 */
fun normalizeSubwayConfig(
    mode: CommuteMode,
    rawLineName: String,
    rawMorningFrom: String,
    rawMorningTo: String,
    rawEveningFrom: String,
    rawEveningTo: String,
): SubwayConfig? {
    val lineName = rawLineName.trim().replace(SUBWAY_INNER_WHITESPACE, " ")
        .ifEmpty { SubwayConfig.DEFAULT_LINE_NAME }
    if (lineName.length > 12 || lineName.any { it == '/' || it == '?' || it == '#' }) return null
    return SubwayConfig(
        mode = mode,
        lineName = lineName,
        morningFrom = cleanSubwayStation(rawMorningFrom, SubwayConfig.DEFAULT_MORNING_FROM),
        morningTo = cleanSubwayStation(rawMorningTo, SubwayConfig.DEFAULT_MORNING_TO),
        eveningFrom = cleanSubwayStation(rawEveningFrom, SubwayConfig.DEFAULT_EVENING_FROM),
        eveningTo = cleanSubwayStation(rawEveningTo, SubwayConfig.DEFAULT_EVENING_TO),
    )
}

private fun cleanSubwayStation(raw: String, default: String): String {
    val cleaned = raw.trim().replace(SUBWAY_INNER_WHITESPACE, " ").take(20)
    return cleaned.ifEmpty { default }
}

// --------------------------------------------------------------------------- 위젯 한 줄 스트립

/**
 * 위젯 지하철 한 줄 모델을 만든다.
 *
 * - 자동 모드 숨김 시간대(10:00~20:29 · 22:00~08:29)·오늘 휴무([isOffToday])면 [SubwayStripModel.visible] = false 모델을 돌려
 *   위젯에서 스트립을 `View.GONE` 으로 숨긴다(텍스트는 빈 문자열).
 * - API 키 없음 → `🚇 지하철: 설정에서 서울 API 키 입력`(네트워크 호출 없음, 흐림).
 * - 지금 시간대 구간(자동 전환)의 캐시 위치 응답에서 접근 열차 1~2편:
 *   `🚇 창동→명동 · 노원 출발(1전) · 상계(2전)` / `🚇 명동→창동 · 회현 도착(1전) · 서울역(2전)`
 * - 접근 열차가 없으면 `🚇 창동→명동 · 접근 열차 없음`(흐림).
 * - 캐시가 있는데 마지막 요청이 실패했으면 캐시 문구를 유지하고 끝에 ` · ⚠`(앰버)만 붙인다.
 * - 캐시 없이 실패했으면 `🚇 창동→명동 · ⚠ 연결 오류`(앰버), 캐시 없고 실패도 없으면 대기 문구(흐림).
 */
fun buildSubwayStripModel(
    apiKeyConfigured: Boolean,
    config: SubwayConfig,
    nowMs: Long,
    refreshing: Boolean = false,
    cachedJson: String? = null,
    lastError: String? = null,
    myName: String = "",
    todaySchedule: String? = null,
): SubwayStripModel {
    val display = resolveSubwayDisplay(config.mode, nowMs, myName, todaySchedule)
    val leg = display.leg
    if (!display.visible || leg == null) {
        return SubwayStripModel(
            text = "",
            tone = SubwayTone.MUTED,
            hasKey = apiKeyConfigured,
            visible = false,
            hiddenReason = display.hiddenReason,
        )
    }
    if (!apiKeyConfigured) {
        return SubwayStripModel(SUBWAY_EMPTY_KEY_TEXT, SubwayTone.MUTED, hasKey = false)
    }
    val route = "🚇 " + config.routeLabel(leg)
    val error = lastError?.trim()?.takeIf { it.isNotEmpty() }
    val response = cachedJson?.let { parseSubwayResponse(it) }
    val trains = if (response != null &&
        (response.kind == SubwayResponseKind.OK || response.kind == SubwayResponseKind.EMPTY)
    ) {
        filterApproachingTrains(
            positions = response.positions,
            lineName = config.lineName,
            leg = leg,
            boardingStation = config.stationFor(leg),
            destinationStation = config.destinationFor(leg),
        )
    } else {
        null
    }

    if (trains != null) {
        if (trains.isNotEmpty()) {
            val body = trains.mapIndexed { index, train ->
                formatApproachingTrainChip(train, includeStatus = index == 0)
            }.joinToString(SUBWAY_SEP)
            return if (error != null) {
                SubwayStripModel("$route$SUBWAY_SEP$body$SUBWAY_SEP⚠", SubwayTone.WARN, hasKey = true)
            } else {
                SubwayStripModel("$route$SUBWAY_SEP$body", SubwayTone.NORMAL, hasKey = true)
            }
        }
        val emptyText = "$route${SUBWAY_SEP}접근 열차 없음"
        return if (error != null) {
            SubwayStripModel("$emptyText$SUBWAY_SEP⚠", SubwayTone.WARN, hasKey = true)
        } else {
            SubwayStripModel(emptyText, SubwayTone.MUTED, hasKey = true)
        }
    }

    if (error != null) {
        return SubwayStripModel("$route$SUBWAY_SEP⚠ $error", SubwayTone.WARN, hasKey = true)
    }
    val waiting = if (refreshing) "불러오는 중…" else "정보 없음"
    return SubwayStripModel("$route$SUBWAY_SEP$waiting", SubwayTone.MUTED, hasKey = true)
}
