package com.kkabi.statuswidget

import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor

/** 위젯에 값이 없을 때 보여 주는 자리표시자. */
const val WIDGET_EMPTY_VALUE: String = "—"

/**
 * 위젯 표시용 순수 포맷 함수 모음 — Android 의존성이 없어 JVM 단위 테스트로 검증한다.
 * 값이 없거나 이상하면 예외 대신 [WIDGET_EMPTY_VALUE] 를 돌려준다.
 */
fun formatBatteryValue(device: DeviceMetrics?): String {
    val pct = device?.batteryPct?.takeIf { it.isFinite() && it >= 0.0 } ?: return WIDGET_EMPTY_VALUE
    val text = formatCompactNumber(pct) + "%"
    return if (device.charging == true) "$text⚡" else text
}

/** 메모리(RSS) — 100MB 미만은 소수 한 자리, 그 이상은 정수 MB로 짧게. */
fun formatMemoryValue(rssMb: Double?): String {
    if (rssMb == null || !rssMb.isFinite() || rssMb < 0.0) return WIDGET_EMPTY_VALUE
    return if (rssMb >= 100.0) {
        String.format(Locale.US, "%.0fMB", rssMb)
    } else {
        String.format(Locale.US, "%.1fMB", rssMb)
    }
}

/** 디스크 여유 — 1GB 이상은 GB(100GB 미만 소수 한 자리), 그 미만은 정수 MB. */
fun formatDiskValue(diskFreeMb: Double?): String {
    if (diskFreeMb == null || !diskFreeMb.isFinite() || diskFreeMb < 0.0) return WIDGET_EMPTY_VALUE
    if (diskFreeMb < 1024.0) return String.format(Locale.US, "%.0fMB", diskFreeMb)
    val gb = diskFreeMb / 1024.0
    return if (gb >= 100.0) {
        String.format(Locale.US, "%.0fGB", gb)
    } else {
        String.format(Locale.US, "%.1fGB", gb)
    }
}

/** 큐 건수 — `열림/진행/실패` 순서. */
fun formatQueueValue(queue: QueueCounts?): String {
    if (queue == null) return WIDGET_EMPTY_VALUE
    return "${queue.open}/${queue.running}/${queue.failed}"
}

/** AI 키 상태 — `ON` / `OFF`. */
fun formatAiKeyValue(ai: AiSummary?): String {
    if (ai == null) return WIDGET_EMPTY_VALUE
    return if (ai.configured) "ON" else "OFF"
}

/**
 * 지금 시간대의 ticker 를 위젯 한 줄용 요약으로 만든다.
 * `news → schedule → note` 최대 [maxLines]줄을 ` · ` 로 잇는다. 없으면 빈 문자열.
 */
fun formatWidgetTicker(
    payload: MetricsPayload?,
    slot: TimeSlot,
    maxLines: Int = 2,
): String = payload
    ?.let { data ->
        tickerSummary(data, slot, maxLines)
            .lineSequence()
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }
    .orEmpty()

/** epoch ms → KST `HH:mm`. 0 이하이거나 해석 불가면 null. */
fun formatHourMinute(epochMs: Long?): String? {
    if (epochMs == null || epochMs <= 0L) return null
    return try {
        HHMM_FORMAT.format(Instant.ofEpochMilli(epochMs))
    } catch (_: Exception) {
        null
    }
}

private fun formatCompactNumber(value: Double): String =
    if (value.isFinite() && value == floor(value)) value.toLong().toString()
    else String.format(Locale.US, "%.1f", value)

private val HHMM_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm").withZone(KST)
