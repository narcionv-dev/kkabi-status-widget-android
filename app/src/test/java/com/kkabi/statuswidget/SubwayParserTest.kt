package com.kkabi.statuswidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 서울 열린데이터광장 `realtimePosition`(실시간 열차 위치) 파서 · `updnLine` 0/1 방면 필터 ·
 * 4호선 정거장 순서 기반 `N전` 계산 · `trainSttus` 상태 · HTTPS URL · 설정 정규화 단위 테스트.
 *
 * 샘플 JSON 은 공식 명세의 필드(`subwayId` · `subwayNm` · `statnNm` · `trainNo` · `updnLine` ·
 * `statnTnm` · `trainSttus` · `recptnDt` · `errorMessage`)를 그대로 쓴다.
 */
class SubwayParserTest {

    /** 4호선 실시간 위치 응답 모양 — 출근(하행=1)·퇴근(상행=0), 종착역, 다른 노선이 섞여 있다. */
    private val positionJson = """
        {
          "errorMessage": {"status": 200, "code": "INFO-000", "message": "정상 처리되었습니다.", "total": 12},
          "realtimePositionList": [
            {"subwayId":"1004","subwayNm":"4호선","statnId":"1004000411","statnNm":"노원","trainNo":"4258","lastRecptnDt":"20270104","recptnDt":"2027-01-04 08:10:00","updnLine":"1","statnTnm":"사당","trainSttus":"2","directAt":"0","lstcarAt":"0"},
            {"subwayId":"1004","subwayNm":"4호선","statnId":"1004000410","statnNm":"상계","trainNo":"4260","lastRecptnDt":"20270104","recptnDt":"2027-01-04 08:10:00","updnLine":"1","statnTnm":"오이도","trainSttus":"1","directAt":"0","lstcarAt":"0"},
            {"subwayId":"1004","subwayNm":"4호선","statnId":"1004000412","statnNm":"창동","trainNo":"4256","lastRecptnDt":"20270104","recptnDt":"2027-01-04 08:10:00","updnLine":"1","statnTnm":"창동","trainSttus":"0","directAt":"0","lstcarAt":"0"},
            {"subwayId":"1004","subwayNm":"4호선","statnId":"1004000413","statnNm":"쌍문","trainNo":"4270","lastRecptnDt":"20270104","recptnDt":"2027-01-04 08:10:00","updnLine":"1","statnTnm":"사당","trainSttus":"99","directAt":"0","lstcarAt":"0"},
            {"subwayId":"1004","subwayNm":"4호선","statnId":"1004000412","statnNm":"창동","trainNo":"4101","lastRecptnDt":"20270104","recptnDt":"2027-01-04 08:10:00","updnLine":"0","statnTnm":"진접","trainSttus":"1","directAt":"0","lstcarAt":"0"},
            {"subwayId":"1001","subwayNm":"1호선","statnId":"1001000412","statnNm":"창동","trainNo":"1012","lastRecptnDt":"20270104","recptnDt":"2027-01-04 08:10:00","updnLine":"1","statnTnm":"인천","trainSttus":"2","directAt":"0","lstcarAt":"0"},
            {"subwayId":"1004","subwayNm":"4호선","statnId":"1004000420","statnNm":"회현","trainNo":"4123","lastRecptnDt":"20270104","recptnDt":"2027-01-04 08:10:00","updnLine":"0","statnTnm":"당고개","trainSttus":"1","directAt":"0","lstcarAt":"0"},
            {"subwayId":"1004","subwayNm":"4호선","statnId":"1004000421","statnNm":"서울역","trainNo":"4125","lastRecptnDt":"20270104","recptnDt":"2027-01-04 08:10:00","updnLine":"0","statnTnm":"진접","trainSttus":"2","directAt":"0","lstcarAt":"0"}
          ]
        }
    """.trimIndent()

    @Test
    fun parsesRealtimePositionListResponse() {
        val response = parseSubwayResponse(positionJson)
        assertEquals(SubwayResponseKind.OK, response.kind)
        assertEquals(8, response.positions.size)
        val row = response.positions[0]
        assertEquals("1004", row.subwayId)
        assertEquals("4호선", row.subwayName)
        assertEquals("노원", row.stationName)
        assertEquals("4258", row.trainNo)
        assertEquals("1", row.directionCode)
        assertEquals("사당", row.destination)
        assertEquals("2", row.trainStatus)
        assertEquals("2027-01-04 08:10:00", row.receivedAt)
    }

    // ---- updnLine 0/1 방면 필터 ------------------------------------------------

    @Test
    fun morningTakesOnlyDownboundTrainsNorthOfChangdong() {
        val response = parseSubwayResponse(positionJson)
        val trains = filterApproachingTrains(
            positions = response.positions,
            lineName = "4호선",
            leg = CommuteLeg.MORNING, // 창동→명동, updnLine == "1" (하행)
            boardingStation = "창동",
            destinationStation = "명동",
        )
        // 노원(1전, 출발) · 상계(2전) 만 남는다.
        // 창동 종착(4256, 창동행) · 이미 지나간 쌍문(4270) · 상행(4101) · 1호선(1012) 은 빠진다.
        assertEquals(listOf("4258", "4260"), trains.map { it.position.trainNo })
        assertEquals(listOf(1, 2), trains.map { it.stopsAway })
        assertEquals(listOf("출발", "도착"), trains.map { it.statusLabel })
        assertEquals(
            listOf("노원 출발(1전)", "상계(2전)"),
            trains.mapIndexed { index, train -> formatApproachingTrainChip(train, includeStatus = index == 0) },
        )
        assertTrue(trains.none { it.position.trainNo == "4256" }) // 창동 종착
        assertTrue(trains.none { it.position.trainNo == "4270" }) // 이미 남쪽
        assertTrue(trains.none { it.position.subwayName == "1호선" })
        // 종착역 statnTnm 은 모델에 그대로 남는다.
        assertEquals(listOf("사당", "오이도"), trains.map { it.destination })
    }

    @Test
    fun eveningTakesOnlyUpboundTrainsSouthOfMyeongdong() {
        val response = parseSubwayResponse(positionJson)
        val trains = filterApproachingTrains(
            positions = response.positions,
            lineName = "4호선",
            leg = CommuteLeg.EVENING, // 명동→창동, updnLine == "0" (상행)
            boardingStation = "명동",
            destinationStation = "창동",
        )
        // 회현(1전, 도착) · 서울역(2전). 하행 열차·당고개/진접 방면 상행만 남는다.
        assertEquals(listOf("4123", "4125"), trains.map { it.position.trainNo })
        assertEquals(listOf(1, 2), trains.map { it.stopsAway })
        assertEquals(listOf("도착", "출발"), trains.map { it.statusLabel })
        assertEquals(
            listOf("회현 도착(1전)", "서울역(2전)"),
            trains.mapIndexed { index, train -> formatApproachingTrainChip(train, includeStatus = index == 0) },
        )
    }

    @Test
    fun trainAtBoardingStationIsNearestAndDepartedTrainIsExcluded() {
        val positions = listOf(
            position(station = "창동", trainNo = "1", direction = "1", status = "0", destination = "사당"), // 진입 → 포함(0전)
            position(station = "노원", trainNo = "2", direction = "1", status = "2", destination = "사당"), // 1전
            position(station = "창동", trainNo = "3", direction = "1", status = "2", destination = "사당"), // 승차역 출발 → 제외
            position(station = "창동", trainNo = "4", direction = "1", status = "3", destination = "사당"), // 전역출발도 제외
        )
        val trains = filterApproachingTrains(positions, "4호선", CommuteLeg.MORNING, "창동", "명동")
        assertEquals(listOf("1", "2"), trains.map { it.position.trainNo })
        assertEquals(listOf(0, 1), trains.map { it.stopsAway })
        assertEquals("창동 진입", formatApproachingTrainChip(trains[0], includeStatus = true))
        assertEquals("노원(1전)", formatApproachingTrainChip(trains[1], includeStatus = false))
        // 대안 예시 모양: `창동 진입 · 노원(1전)`
        assertEquals(
            "🚇 창동→명동 · 창동 진입 · 노원(1전)",
            buildSubwayStripModel(
                apiKeyConfigured = true,
                config = SubwayConfig(),
                nowMs = kstMs(hour = 9),
                cachedJson = responseJson(positions),
            ).text,
        )

        // 퇴근도 같은 규칙 — 명동 진입(0전) → 회현(1전), 명동에서 출발한 열차는 제외
        val eveningPositions = listOf(
            position(station = "명동", trainNo = "10", direction = "0", status = "1", destination = "창동"),
            position(station = "회현", trainNo = "11", direction = "0", status = "2", destination = "진접"),
            position(station = "명동", trainNo = "12", direction = "0", status = "2", destination = "창동"),
        )
        val evening = filterApproachingTrains(eveningPositions, "4호선", CommuteLeg.EVENING, "명동", "창동")
        assertEquals(listOf("10", "11"), evening.map { it.position.trainNo })
        assertEquals("명동 도착", formatApproachingTrainChip(evening[0], includeStatus = true))
        assertEquals("회현(1전)", formatApproachingTrainChip(evening[1], includeStatus = false))
    }

    @Test
    fun trainTerminatingAtOrBeforeBoardingStationIsExcludedByStatnTnm() {
        // 출근(창동→명동): 하행인데 종착역이 창동/노원/쌍문이면 명동까지 못 간다 → 제외
        val morning = listOf(
            position(station = "노원", trainNo = "A", direction = "1", status = "2", destination = "창동"),
            position(station = "상계", trainNo = "B", direction = "1", status = "2", destination = "노원"),
            position(station = "노원", trainNo = "B2", direction = "1", status = "2", destination = "쌍문"),
            position(station = "불암산", trainNo = "C", direction = "1", status = "3", destination = "사당"),
            position(station = "진접", trainNo = "D", direction = "1", status = "2", destination = "오이도"),
        )
        val morningTrains = filterApproachingTrains(morning, "4호선", CommuteLeg.MORNING, "창동", "명동")
        assertEquals(listOf("C", "D"), morningTrains.map { it.position.trainNo })
        assertEquals(listOf(3, 7), morningTrains.map { it.stopsAway })
        // 종착역이 목적지(명동)여도 목적지까지 가므로 포함된다.
        val toMyeongdong = position(station = "상계", trainNo = "D2", direction = "1", status = "2", destination = "명동")
        assertTrue(filterApproachingTrains(listOf(toMyeongdong), "4호선", CommuteLeg.MORNING, "창동", "명동").isNotEmpty())

        // 퇴근(명동→창동): 상행인데 종착역이 명동/충무로면 창동까지 못 간다 → 제외
        val evening = listOf(
            position(station = "회현", trainNo = "E", direction = "0", status = "2", destination = "명동"),
            position(station = "서울역", trainNo = "F", direction = "0", status = "2", destination = "충무로"),
            position(station = "숙대입구", trainNo = "G", direction = "0", status = "2", destination = "창동"),
            position(station = "사당", trainNo = "H", direction = "0", status = "2", destination = "진접"),
        )
        val eveningTrains = filterApproachingTrains(evening, "4호선", CommuteLeg.EVENING, "명동", "창동")
        assertEquals(listOf("G", "H"), eveningTrains.map { it.position.trainNo })
        assertEquals(listOf(3, 9), eveningTrains.map { it.stopsAway })
        // `창동종착` 처럼 끝에 종착이 붙은 종착역도 창동으로 읽는다.
        val changdongTerminus = listOf(
            position(station = "회현", trainNo = "I", direction = "0", status = "2", destination = "창동종착"),
            position(station = "회현", trainNo = "J", direction = "0", status = "2", destination = "충무로종착"),
        )
        assertEquals(
            listOf("I"),
            filterApproachingTrains(changdongTerminus, "4호선", CommuteLeg.EVENING, "명동", "창동").map { it.position.trainNo },
        )
    }

    @Test
    fun filterCapsAtTwoAndHandlesUnknownStationsAndEmptyInput() {
        val positions = listOf(
            position(station = "불암산", trainNo = "1", direction = "1", status = "3", destination = "사당"), // 3전
            position(station = "상계", trainNo = "2", direction = "1", status = "2", destination = "사당"), // 2전
            position(station = "노원", trainNo = "3", direction = "1", status = "2", destination = "사당"), // 1전
        )
        assertEquals(listOf("3", "2"), filterApproachingTrains(positions, "4호선", CommuteLeg.MORNING, "창동", "명동").map { it.position.trainNo })
        assertEquals(3, filterApproachingTrains(positions, "4호선", CommuteLeg.MORNING, "창동", "명동", maxCount = 3).size)
        assertTrue(filterApproachingTrains(positions, "4호선", CommuteLeg.MORNING, "창동", "명동", maxCount = 0).isEmpty())
        // 4호선 역이 아닌 승차역 → 계산 불가
        assertTrue(filterApproachingTrains(positions, "4호선", CommuteLeg.MORNING, "강남", "명동").isEmpty())
        // 4호선 역 순서에 없는 역의 열차는 뺀다
        val unknown = listOf(position(station = "강남", trainNo = "9", direction = "1", status = "2", destination = "사당"))
        assertTrue(filterApproachingTrains(unknown, "4호선", CommuteLeg.MORNING, "창동", "명동").isEmpty())
        // 다른 호선명 행은 뺀다
        val otherLine = listOf(position(station = "노원", trainNo = "8", direction = "1", status = "2", destination = "사당", lineName = "2호선"))
        assertTrue(filterApproachingTrains(otherLine, "4호선", CommuteLeg.MORNING, "창동", "명동").isEmpty())
        assertTrue(filterApproachingTrains(emptyList(), "4호선", CommuteLeg.MORNING, "창동", "명동").isEmpty())
    }

    // ---- 4호선 정거장 순서 · N전 ------------------------------------------------

    @Test
    fun line4StationOrderMatchesRealSubwayLine4() {
        // 북쪽(진접) → 남쪽(오이도) — 창동 7, 명동 19
        val changdong = line4StationIndex("창동")!!
        val myeongdong = line4StationIndex("명동")!!
        assertEquals(7, changdong)
        assertEquals(19, myeongdong)
        assertEquals(6, line4StationIndex("노원"))
        assertEquals(5, line4StationIndex("상계"))
        assertEquals(4, line4StationIndex("불암산"))
        assertEquals(20, line4StationIndex("회현"))
        assertEquals(21, line4StationIndex("서울역"))
        assertEquals(22, line4StationIndex("숙대입구"))
        assertEquals(23, line4StationIndex("삼각지"))
        assertEquals(24, line4StationIndex("신용산"))
        assertEquals(25, line4StationIndex("이촌"))
        assertEquals(26, line4StationIndex("동작"))
        assertEquals(27, line4StationIndex("총신대입구(이수)"))
        assertEquals(28, line4StationIndex("사당"))
        assertTrue(line4StationIndex("진접")!! < line4StationIndex("오남")!!)
        assertTrue(line4StationIndex("오남")!! < line4StationIndex("별내별가람")!!)
        assertTrue(line4StationIndex("별내별가람")!! < line4StationIndex("불암산")!!)
        assertTrue(line4StationIndex("불암산")!! < line4StationIndex("상계")!!)
        assertTrue(line4StationIndex("상계")!! < line4StationIndex("노원")!!)
        assertTrue(line4StationIndex("노원")!! < changdong)
        // 창동에서 명동까지: 쌍문(1) 수유(2) 미아(3) 미아사거리(4) 길음(5) 성신여대입구(6) 한성대입구(7) 혜화(8) 동대문(9) 동대문역사문화공원(10) 충무로(11) 명동(12)
        assertEquals(12, myeongdong - changdong)
        for (name in listOf("쌍문", "수유", "미아", "미아사거리", "길음", "성신여대입구", "한성대입구", "혜화", "동대문", "동대문역사문화공원", "충무로")) {
            val idx = line4StationIndex(name)
            assertNotNull("4호선 역 누락: $name", idx)
            assertTrue(idx!! in (changdong + 1) until myeongdong)
        }
        // 명동보다 남쪽: 회현 서울역 숙대입구 삼각지 신용산 이촌 동작 총신대입구 사당
        for (name in listOf("회현", "서울역", "숙대입구", "삼각지", "신용산", "이촌", "동작", "총신대입구", "사당")) {
            val idx = line4StationIndex(name)
            assertNotNull("4호선 역 누락: $name", idx)
            assertTrue(idx!! > myeongdong)
        }
        // 남쪽 끝은 오이도
        assertEquals(LINE4_STATIONS.lastIndex, line4StationIndex("오이도"))
        assertEquals(52, LINE4_STATIONS.size - 1)
    }

    @Test
    fun stationAliasesAndParentheticalNamesResolveToSameIndex() {
        assertEquals(line4StationIndex("불암산"), line4StationIndex("당고개"))
        assertEquals(line4StationIndex("총신대입구"), line4StationIndex("총신대입구(이수)"))
        assertEquals(line4StationIndex("총신대입구"), line4StationIndex("이수"))
        assertEquals(line4StationIndex("수유"), line4StationIndex("수유(강북구청)"))
        assertEquals(line4StationIndex("미아"), line4StationIndex("미아(서울사이버대학)"))
        assertEquals(line4StationIndex("성신여대입구"), line4StationIndex("성신여대입구(돈암)"))
        assertEquals(line4StationIndex("혜화"), line4StationIndex("혜화(마로니에공원)"))
        assertEquals(line4StationIndex("명동"), line4StationIndex("명동(우리금융타운)"))
        assertEquals(line4StationIndex("회현"), line4StationIndex("회현(남대문시장)"))
        assertEquals(line4StationIndex("서울역"), line4StationIndex("서울역"))
        assertEquals(line4StationIndex("서울역"), line4StationIndex("서울"))
        assertEquals(line4StationIndex("신길온천"), line4StationIndex("능길"))
        assertEquals(line4StationIndex("창동"), line4StationIndex("창동역"))
        assertNull(line4StationIndex("강남"))
        assertNull(line4StationIndex(""))
        assertFalse(line4StationIndex("창동")!! == line4StationIndex("명동")!!)
    }

    @Test
    fun trainStatusCodesMapToKoreanLabels() {
        assertEquals("진입", trainStatusLabel("0"))
        assertEquals("도착", trainStatusLabel("1"))
        assertEquals("출발", trainStatusLabel("2"))
        assertEquals("전역출발", trainStatusLabel("3"))
        assertEquals("", trainStatusLabel("99"))
        assertEquals("", trainStatusLabel(""))
        assertEquals("도착", trainStatusLabel(" 1 "))
    }

    @Test
    fun nStopsAwayCountsFromKnownStationsToBoardingStation() {
        // 출근: 회현(20)이 아니라 창동(7) 보다 북쪽 — 진접(0)=7전, 불암산(4)=3전, 상계(5)=2전, 노원(6)=1전
        val morningPositions = listOf(
            position(station = "진접", trainNo = "m1", direction = "1", status = "2", destination = "오이도"),
            position(station = "불암산", trainNo = "m2", direction = "1", status = "3", destination = "사당"),
            position(station = "상계", trainNo = "m3", direction = "1", status = "2", destination = "사당"),
            position(station = "노원", trainNo = "m4", direction = "1", status = "2", destination = "사당"),
        )
        val morningAll = filterApproachingTrains(morningPositions, "4호선", CommuteLeg.MORNING, "창동", "명동", maxCount = 4)
        assertEquals(listOf("m4", "m3", "m2", "m1"), morningAll.map { it.position.trainNo })
        assertEquals(listOf(1, 2, 3, 7), morningAll.map { it.stopsAway })

        // 퇴근: 명동(19) 보다 남쪽 — 회현(20)=1전, 서울역(21)=2전, 동작(26)=7전, 사당(28)=9전, 오이도(52)=33전
        val eveningPositions = listOf(
            position(station = "오이도", trainNo = "e5", direction = "0", status = "2", destination = "진접"),
            position(station = "사당", trainNo = "e4", direction = "0", status = "2", destination = "당고개"),
            position(station = "동작", trainNo = "e3", direction = "0", status = "3", destination = "진접"),
            position(station = "서울역", trainNo = "e2", direction = "0", status = "1", destination = "불암산"),
            position(station = "회현", trainNo = "e1", direction = "0", status = "2", destination = "창동"),
        )
        val eveningAll = filterApproachingTrains(eveningPositions, "4호선", CommuteLeg.EVENING, "명동", "창동", maxCount = 5)
        assertEquals(listOf("e1", "e2", "e3", "e4", "e5"), eveningAll.map { it.position.trainNo })
        assertEquals(listOf(1, 2, 7, 9, 33), eveningAll.map { it.stopsAway })
    }

    // ---- 응답 분류 · URL · 설정 ------------------------------------------------

    @Test
    fun classifiesApiErrorResponses() {
        assertEquals(
            SubwayResponseKind.INVALID_KEY,
            parseSubwayResponse("""{"errorMessage":{"status":200,"code":"INFO-100","message":"인증키가 유효하지 않습니다."}}""").kind,
        )
        assertEquals(
            SubwayResponseKind.INVALID_KEY,
            parseSubwayResponse("""{"errorMessage":{"status":401,"code":"ERROR-300","message":"인증 실패"}}""").kind,
        )
        assertEquals(
            SubwayResponseKind.EMPTY,
            parseSubwayResponse("""{"errorMessage":{"status":200,"code":"INFO-200","message":"해당하는 데이터가 없습니다."}}""").kind,
        )
        assertEquals(
            SubwayResponseKind.EMPTY,
            parseSubwayResponse("""{"RESULT":{"CODE":"INFO-200","MESSAGE":"해당하는 데이터가 없습니다."}}""").kind,
        )
        assertEquals(
            SubwayResponseKind.API_ERROR,
            parseSubwayResponse("""{"errorMessage":{"status":500,"code":"ERROR-300","message":"필수 값 누락"}}""").kind,
        )
        assertEquals(SubwayResponseKind.API_ERROR, parseSubwayResponse("""{"errorMessage":{"status":500,"code":"ERROR-500"}}""").kind)
        assertEquals(SubwayResponseKind.MALFORMED, parseSubwayResponse("<html>bad gateway</html>").kind)
        assertEquals(SubwayResponseKind.MALFORMED, parseSubwayResponse("").kind)
        assertEquals(SubwayResponseKind.MALFORMED, parseSubwayResponse(null).kind)
        assertEquals(SubwayResponseKind.MALFORMED, parseSubwayResponse("{}").kind)
        // 빈 배열은 정상 응답(위치 정보 없음)이다.
        val emptyList = parseSubwayResponse("""{"errorMessage":{"status":200,"code":"INFO-000"},"realtimePositionList":[]}""")
        assertEquals(SubwayResponseKind.OK, emptyList.kind)
        assertTrue(emptyList.positions.isEmpty())
    }

    @Test
    fun buildsHttpUrlWithPercentEncodedLineName() {
        assertEquals(
            "http://swopenapi.seoul.go.kr/api/subway/KEY123/json/realtimePosition/0/100/4%ED%98%B8%EC%84%A0",
            buildSubwayUrl("KEY123", "4호선"),
        )
        assertEquals(
            "http://swopenapi.seoul.go.kr/api/subway/KEY123/json/realtimePosition/0/100/4%ED%98%B8%EC%84%A0",
            buildSubwayUrl("  KEY123  ", " 4호선 "),
        )
        // 서울 API 는 HTTPS 타임아웃·HTTP 200 이라 이 도메인만 HTTP 를 쓴다(v0.2.7).
        assertTrue(buildSubwayUrl("KEY123", "4호선")!!.startsWith("http://swopenapi.seoul.go.kr/"))
        assertNull(buildSubwayUrl("", "4호선"))
        assertNull(buildSubwayUrl("KEY123", "  "))
        assertEquals(100, SUBWAY_MAX_ROWS)
        assertEquals(2, MAX_SUBWAY_WIDGET_ARRIVALS)
    }

    @Test
    fun normalizesSubwayConfigDefaultsAndRejectsBadLineName() {
        val defaults = normalizeSubwayConfig(CommuteMode.AUTO, " ", " ", "", "", "  ")
        assertNotNull(defaults)
        assertEquals(SubwayConfig(), defaults)
        assertEquals("4호선", defaults!!.lineName)

        val custom = normalizeSubwayConfig(CommuteMode.EVENING, " 4호선 ", " 창동 ", "명동", "명동", "창동 ")
        assertEquals(
            SubwayConfig(
                mode = CommuteMode.EVENING,
                lineName = "4호선",
                morningFrom = "창동",
                morningTo = "명동",
                eveningFrom = "명동",
                eveningTo = "창동",
            ),
            custom,
        )
        assertNull(normalizeSubwayConfig(CommuteMode.AUTO, "4호선/2호선", "창동", "명동", "명동", "창동"))
        assertNull(normalizeSubwayConfig(CommuteMode.AUTO, "4호선?x", "창동", "명동", "명동", "창동"))
        assertNull(normalizeSubwayConfig(CommuteMode.AUTO, "1234567890123", "창동", "명동", "명동", "창동"))

        assertEquals(CommuteMode.AUTO, CommuteMode.fromKey(null))
        assertEquals(CommuteMode.AUTO, CommuteMode.fromKey("bogus"))
        assertEquals(CommuteMode.MORNING, CommuteMode.fromKey(" morning "))
        assertEquals(CommuteMode.EVENING, CommuteMode.fromKey("EVENING"))
    }

    @Test
    fun defaultConfigMatchesChakbaCommute() {
        val config = SubwayConfig()
        assertEquals("4호선", config.lineName)
        assertEquals("창동", config.stationFor(CommuteLeg.MORNING))
        assertEquals("명동", config.destinationFor(CommuteLeg.MORNING))
        assertEquals("창동→명동", config.routeLabel(CommuteLeg.MORNING))
        assertEquals("명동", config.stationFor(CommuteLeg.EVENING))
        assertEquals("창동", config.destinationFor(CommuteLeg.EVENING))
        assertEquals("명동→창동", config.routeLabel(CommuteLeg.EVENING))
        // 4호선 updnLine: 출근 창동→명동 = 1(하행), 퇴근 명동→창동 = 0(상행)
        assertEquals("1", CommuteLeg.MORNING.directionCode)
        assertEquals("0", CommuteLeg.EVENING.directionCode)
        assertEquals("하행", CommuteLeg.MORNING.directionLabel)
        assertEquals("상행", CommuteLeg.EVENING.directionLabel)
        assertFalse(CommuteLeg.MORNING.directionCode == CommuteLeg.EVENING.directionCode)
    }

    // ---- 도우미 ----------------------------------------------------------------

    private fun kstMs(hour: Int, minute: Int = 0): Long =
        java.time.ZonedDateTime.of(2027, 1, 4, hour, minute, 0, 0, KST).toInstant().toEpochMilli()

    private fun position(
        station: String,
        trainNo: String = "1",
        direction: String = "1",
        status: String = "2",
        destination: String = "사당",
        lineName: String = "4호선",
    ): SubwayPosition = SubwayPosition(
        subwayId = if (lineName == "4호선") "1004" else "1002",
        subwayName = lineName,
        stationName = station,
        trainNo = trainNo,
        directionCode = direction,
        destination = destination,
        trainStatus = status,
        receivedAt = "2027-01-04 08:10:00",
    )

    private fun responseJson(positions: List<SubwayPosition>): String {
        val rows = positions.joinToString(",") { p ->
            """{"subwayId":"${p.subwayId}","subwayNm":"${p.subwayName}","statnNm":"${p.stationName}","trainNo":"${p.trainNo}","updnLine":"${p.directionCode}","statnTnm":"${p.destination}","trainSttus":"${p.trainStatus}","recptnDt":"${p.receivedAt}"}"""
        }
        return """{"errorMessage":{"status":200,"code":"INFO-000","message":"정상 처리되었습니다."},"realtimePositionList":[$rows]}"""
    }
}
