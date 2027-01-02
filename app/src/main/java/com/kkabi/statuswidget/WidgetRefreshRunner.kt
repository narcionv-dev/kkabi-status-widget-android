package com.kkabi.statuswidget

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/** 위젯 새로고침 1회 결과 — Activity 결과 Toast 문구 판단에 쓴다(v0.2.8). */
data class WidgetRefreshResult(
    val metricsOutcome: FetchOutcome? = null,
    val subwayAttempted: Boolean = false,
    val subwaySkipped: Boolean = false,
)

/**
 * 위젯 새로고침 공용 실행기 (v0.2.8).
 *
 * - `/metrics` 와 지하철 실시간 위치를 동기적으로 갱신하고 위젯을 다시 그린다 — 반드시 백그라운드 스레드에서 부른다.
 * - `/metrics` 가 설정돼 있으면 `fetchBlocking(manual)` — 실패해도 캐시와 기존 liveness 규칙을 지킨다.
 * - 지하철은 설정돼 있고 [SubwayRepository.shouldFetch] 가 true 일 때만 호출한다
 *   (자동 모드 숨김 시간대 10:00~20:29 · 22:00~08:29 · 오늘 휴무이면 호출 생략, 수동 출근/퇴근 고정은 항상 호출).
 * - 이미 다른 갱신이 진행 중이면 null 을 돌려준다(중복 요청 방지).
 */
object WidgetRefreshRunner {

    /** 결과 Toast 완료 문구 — 토큰·URL 원문은 절대 넣지 않는다. */
    const val MSG_REFRESH_DONE: String = "새로고침 완료"

    private val inFlight = AtomicBoolean(false)

    fun refreshBlocking(context: Context, manual: Boolean): WidgetRefreshResult? {
        if (!inFlight.compareAndSet(false, true)) return null
        val appContext = context.applicationContext
        try {
            val repository = MetricsRepository(appContext)
            var metricsOutcome: FetchOutcome? = null
            if (repository.isConfigured()) {
                metricsOutcome = try {
                    repository.fetchBlocking(manual = manual)
                } catch (_: Throwable) {
                    null
                }
                try {
                    StatusWidgetProvider.updateAllWidgets(appContext)
                } catch (_: Throwable) {
                }
            }

            val subwayRepository = SubwayRepository(appContext)
            var subwayAttempted = false
            var subwaySkipped = false
            if (subwayRepository.isConfigured()) {
                val nowMs = System.currentTimeMillis()
                val todaySchedule = pickTodaySchedule(repository.loadCachedPayload(), currentSlot(nowMs))
                if (subwayRepository.shouldFetch(nowMs, todaySchedule)) {
                    subwayAttempted = true
                    try {
                        subwayRepository.fetchBlocking()
                    } catch (_: Throwable) {
                        // 지하철 실패는 기존 캐시를 유지한 채 ⚠ 표시만 한다 — S21 지표와 무관.
                    }
                } else {
                    subwaySkipped = true
                }
                try {
                    StatusWidgetProvider.updateAllWidgets(appContext)
                } catch (_: Throwable) {
                }
            }
            return WidgetRefreshResult(
                metricsOutcome = metricsOutcome,
                subwayAttempted = subwayAttempted,
                subwaySkipped = subwaySkipped,
            )
        } finally {
            inFlight.set(false)
        }
    }
}

/**
 * 새로고침 결과를 짧은 Toast 문구로 바꾼다.
 * - 지표 요청이 있으면: 성공 → [WidgetRefreshRunner.MSG_REFRESH_DONE], 실패 → 짧은 한글 오류 문구.
 * - 지표 설정이 없고 지하철만 요청했으면 성공 시 [WidgetRefreshRunner.MSG_REFRESH_DONE].
 * - 아무 요청도 하지 않았으면(설정 전·숨김으로 생략) null.
 */
fun refreshToastMessage(result: WidgetRefreshResult): String? {
    val metrics = result.metricsOutcome
    if (metrics != null) {
        return if (metrics.ok) WidgetRefreshRunner.MSG_REFRESH_DONE else metrics.message.takeIf { it.isNotBlank() }
    }
    return if (result.subwayAttempted) WidgetRefreshRunner.MSG_REFRESH_DONE else null
}
