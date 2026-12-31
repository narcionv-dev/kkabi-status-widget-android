package com.kkabi.statuswidget

import org.json.JSONObject
import java.net.URI
import java.net.URISyntaxException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId

/** KST 고정 시간대 — 슬롯 판정과 시각 표시는 휴대폰 설정과 무관하게 KST 기준. */
val KST: ZoneId = ZoneId.of("Asia/Seoul")

/** `updated_at` 이 지금보다 이만큼 이내면 ONLINE — S21 push 주기 900초의 2배. */
const val ONLINE_MAX_AGE_MS: Long = 30 * 60 * 1000L

/** `updated_at` 이 지금보다 이만큼 이내면 STALE — 넘으면 OFFLINE. */
const val STALE_MAX_AGE_MS: Long = 3 * 60 * 60 * 1000L

private val SLOT_KEYS = setOf("morning", "day", "evening", "night")

// --------------------------------------------------------------------------- 파싱

/**
 * `GET /metrics` JSON 문자열을 [MetricsPayload] 로 바꾼다.
 * JSON 이 아니거나, 객체가 아니거나, `ok:false` 오류 본문이면 null.
 * 필드가 빠지거나 null 이어도 기본값으로 채워 절대 예외를 내지 않는다.
 */
fun parseMetrics(json: String): MetricsPayload? {
    if (json.isBlank()) return null
    val root = try {
        JSONObject(json)
    } catch (e: Exception) {
        return null
    }
    // 오류 본문({"ok":false,"error":"not_found"})은 지표가 아니다.
    if (root.has("ok") && !root.isNull("ok") && root.opt("ok") == false) return null

    val updatedAt = root.optStringOrEmpty("updated_at")
    val slot = root.optStringOrEmpty("slot").takeIf { it in SLOT_KEYS }

    val deviceObj = root.optJSONObject("device")
    val device = if (deviceObj == null) DeviceMetrics() else DeviceMetrics(
        batteryPct = deviceObj.optDoubleOrNull("battery_pct"),
        charging = deviceObj.optBooleanOrNull("charging"),
        tempC = deviceObj.optDoubleOrNull("temp_c"),
    )

    val workerObj = root.optJSONObject("worker")
    val worker = if (workerObj == null) WorkerMetrics() else WorkerMetrics(
        rssMb = workerObj.optDoubleOrNull("rss_mb"),
        diskFreeMb = workerObj.optDoubleOrNull("disk_free_mb"),
        logBytes = workerObj.optLongOrNull("log_bytes"),
        intervalSeconds = workerObj.optLongOrNull("interval_seconds")?.toInt(),
    )

    val queueObj = root.optJSONObject("queue")
    val queue = if (queueObj == null) QueueCounts() else QueueCounts(
        open = queueObj.optIntOrZero("open"),
        running = queueObj.optIntOrZero("running"),
        done = queueObj.optIntOrZero("done"),
        failed = queueObj.optIntOrZero("failed"),
    )

    val flags = LinkedHashMap<String, FlagValue>()
    root.optJSONObject("flags")?.let { obj ->
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (obj.isNull(key)) continue
            when (val value = obj.opt(key)) {
                is Boolean -> flags[key] = FlagValue.Bool(value)
                is Number -> flags[key] = FlagValue.Num(value.toLong())
            }
        }
    }

    val aiObj = root.optJSONObject("ai")
    val ai = if (aiObj == null) AiSummary() else AiSummary(
        provider = aiObj.optStringOrEmpty("provider").takeIf { it.isNotEmpty() },
        configured = aiObj.optBooleanOrNull("configured") ?: false,
        groq = aiObj.optBooleanOrNull("groq") ?: false,
        openrouter = aiObj.optBooleanOrNull("openrouter") ?: false,
    )

    val ticker = LinkedHashMap<String, TickerSlot>()
    root.optJSONObject("ticker")?.let { tickerObj ->
        for (slotKey in SLOT_KEYS) {
            val entry = tickerObj.optJSONObject(slotKey) ?: continue
            ticker[slotKey] = TickerSlot(
                title = entry.optStringOrEmpty("title"),
                news = entry.optStringOrEmpty("news"),
                schedule = entry.optStringOrEmpty("schedule"),
                note = entry.optStringOrEmpty("note"),
            )
        }
    }

    return MetricsPayload(
        updatedAt = updatedAt,
        updatedAtEpochMs = parseIsoEpochMs(updatedAt),
        slot = slot,
        device = device,
        worker = worker,
        queue = queue,
        flags = flags,
        ai = ai,
        ticker = ticker,
    )
}

/** ISO 8601 문자열(`2027-01-01T00:50:01+09:00`, `...Z`) → epoch ms. 해석 불가면 null. */
fun parseIsoEpochMs(iso: String?): Long? {
    val text = iso?.trim().orEmpty()
    if (text.isEmpty()) return null
    return try {
        OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (e: Exception) {
        try {
            Instant.parse(text).toEpochMilli()
        } catch (e2: Exception) {
            null
        }
    }
}

private fun JSONObject.optStringOrEmpty(key: String): String {
    if (!has(key) || isNull(key)) return ""
    return optString(key, "")
}

private fun JSONObject.optDoubleOrNull(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val value = opt(key) ?: return null
    return when (value) {
        is Number -> value.toDouble().takeIf { it.isFinite() }
        is String -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
}

private fun JSONObject.optBooleanOrNull(key: String): Boolean? {
    if (!has(key) || isNull(key)) return null
    return opt(key) as? Boolean
}

private fun JSONObject.optLongOrNull(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    val value = opt(key) ?: return null
    return when (value) {
        is Number -> value.toLong()
        is String -> value.toLongOrNull()
        else -> null
    }
}

private fun JSONObject.optIntOrZero(key: String): Int = (optLongOrNull(key) ?: 0L).toInt()

// --------------------------------------------------------------------------- 시간대 슬롯 (순수 함수)

/**
 * KST 시(0~23) → 시간대 슬롯.
 * 서버 `status_metrics.py slot_for_hour` 와 같은 경계: 06/11/19/24.
 */
fun slotForHour(hour: Int): TimeSlot {
    require(hour in 0..23) { "hour must be 0..23" }
    return when (hour) {
        in 6..10 -> TimeSlot.MORNING
        in 11..18 -> TimeSlot.DAY
        in 19..23 -> TimeSlot.EVENING
        else -> TimeSlot.NIGHT
    }
}

/** epoch ms → KST 기준 시간대 슬롯. */
fun slotForEpochMillis(epochMs: Long, zone: ZoneId = KST): TimeSlot =
    slotForHour(Instant.ofEpochMilli(epochMs).atZone(zone).hour)

/** 지금(KST)의 시간대 슬롯. */
fun currentSlot(nowMs: Long = System.currentTimeMillis()): TimeSlot = slotForEpochMillis(nowMs)

/** 슬롯 문구에서 빈 줄을 빼고 최대 [maxLines] 줄만 뽑는다 — news → schedule → note 순. */
fun tickerLines(slot: TickerSlot, maxLines: Int = 3): List<String> =
    listOf(slot.news, slot.schedule, slot.note)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .take(maxLines.coerceAtLeast(0))

/** 지정 슬롯의 ticker 요약 문자열(줄바꿈으로 이어 붙임). */
fun tickerSummary(
    payload: MetricsPayload,
    slot: TimeSlot = currentSlot(),
    maxLines: Int = 3,
): String = tickerLines(payload.tickerFor(slot), maxLines).joinToString("\n")

// --------------------------------------------------------------------------- 상태 판정 (순수 함수)

/**
 * `updated_at` 과 지금 시각으로 ONLINE / STALE / OFFLINE 을 정한다.
 * - updated_at 이 없거나 해석 불가 → OFFLINE
 * - 30분 이내 → ONLINE (서버 시계가 조금 앞서도 ONLINE)
 * - 3시간 이내 → STALE
 * - 그보다 오래 → OFFLINE
 */
fun statusFor(updatedAtEpochMs: Long?, nowMs: Long): OnlineStatus {
    if (updatedAtEpochMs == null) return OnlineStatus.OFFLINE
    val age = nowMs - updatedAtEpochMs
    return when {
        age <= ONLINE_MAX_AGE_MS -> OnlineStatus.ONLINE
        age <= STALE_MAX_AGE_MS -> OnlineStatus.STALE
        else -> OnlineStatus.OFFLINE
    }
}

fun statusFor(payload: MetricsPayload?, nowMs: Long): OnlineStatus =
    statusFor(payload?.updatedAtEpochMs, nowMs)

// --------------------------------------------------------------------------- URL 정규화 (순수 함수)

/**
 * 사용자가 넣은 Worker 주소를 `GET /metrics` 주소로 정리한다.
 * - 앞뒤 공백 제거, 스킴이 없으면 `https://` 를 붙인다.
 * - 스킴은 http/https 만 허용, 호스트는 소문자.
 * - 경로 끝에 `/metrics` 가 없으면 붙인다(끝 슬래시 정리, 쿼리·조각은 버림).
 * - 해석 불가면 null. 토큰은 URL 이 아니라 Authorization 헤더에만 쓴다.
 */
fun normalizeMetricsUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
    val uri = try {
        URI(withScheme)
    } catch (e: URISyntaxException) {
        return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    if (scheme != "https" && scheme != "http") return null
    val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
    val port = if (uri.port > 0) ":${uri.port}" else ""
    val basePath = (uri.rawPath ?: "").trimEnd('/')
    val path = if (basePath.endsWith("/metrics")) basePath else "$basePath/metrics"
    return "$scheme://$host$port$path"
}
