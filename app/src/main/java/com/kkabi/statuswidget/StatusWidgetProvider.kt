package com.kkabi.statuswidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 4×2 다크 벤토 그리드 홈 화면 위젯 (4×3 세로 확장 가능).
 *
 * - 캐시된 `GET /metrics` 결과(SharedPreferences)를 [RemoteViews] 로 즉시 그린다.
 * - 상단 헤더: 상태 점(ONLINE/STALE/OFFLINE) · `S21 상태` · KST 슬롯 배지 · 갱신 시각 `HH:mm` · 원격 업데이트 `↑`(확인창) · 새로고침 `↻`(터치 36dp).
 * - 중단 벤토 칩: 메모리(RSS) · 디스크 여유 · 큐 · AI 키, 배터리는 값이 있을 때만 표시.
 * - 상태 요약 라인(v0.2.3): 주니어 신문 발행 상태(news_status) · GitHub 열린 PR/CI(gh_status).
 *   선택 필드라 값이 null 이면 각각(둘 다 없으면 행 전체) GONE 으로 숨긴다.
 * - 지하철 한 줄 스트립(v0.2.6): 지금 시간대 출퇴근 구간(자동 05:00~13:59 출근 · 14:00~04:59 퇴근)으로
 *   접근 중인 열차 1~2편(서울 열린데이터광장 realtimePosition). API 키가 비어 있으면 설정 안내만 표시하고
 *   네트워크 호출을 하지 않는다. 지하철 갱신 실패는 캐시를 유지한 채 `⚠` 만 붙이고 S21 지표 갱신을 막지 않는다.
 * - 하단 2단 카드: 왼쪽 실시간 뉴스 최대 5줄 · 오른쪽 `휴무 · 일정`(최대 6줄, 없으면 흐린 자리표시 문구로 항상 표시).
 * - 오류가 나도 캐시된 뉴스·일정은 절대 덮지 않고, 오류는 하단 좌측 작은 경고 배지에만 띄운다.
 *   v0.2.7 부터 마지막 정상 데이터가 1시간 이내면 백그라운드 자동 갱신의 1회 일시적 DNS·타임아웃 실패는
 *   이 경고를 숨기고, 연속 2회 이상 실패·수동 `↻` 실패는 즉시 표시한다.
 * - 수동 새로고침·주기 갱신은 `goAsync()` + 백그라운드 스레드로 네트워크를 처리해 ANR 없이 갱신한다.
 */
class StatusWidgetProvider : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_REFRESH -> handleManualRefresh(context)
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        // 캐시로 즉시 그리고, 설정돼 있으면 백그라운드에서 새로 받는다.
        for (appWidgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(appWidgetId, buildWidgetViews(context))
        }
        if (isAnyConfigured(context)) {
            fetchAndUpdateAsync(context, manual = false)
        }
    }

    /** 사용자가 위젯 크기를 바꾸면(예: 4×2 → 4×3) 바로 다시 그려 여백을 맞춘다. */
    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        appWidgetManager.updateAppWidget(appWidgetId, buildWidgetViews(context))
    }

    private fun handleManualRefresh(context: Context) {
        val appContext = context.applicationContext
        if (!isAnyConfigured(appContext)) {
            // 설정 전이면 네트워크 호출 없이 안내 문구만 최신 상태로 갱신한다.
            updateAllWidgets(appContext)
            return
        }
        // 탭 즉시 "갱신 중…" 피드백을 보여 주고 백그라운드에서 가져온다.
        // (캐시된 지표·뉴스·일정은 그대로 두고 헤더 시각만 갱신 중으로 바꾼다.)
        updateAllWidgets(appContext, refreshing = true)
        fetchAndUpdateAsync(appContext, manual = true)
    }

    /**
     * `goAsync()` 로 리시버 수명을 연장한 뒤 백그라운드 스레드에서 `/metrics` 와 지하철 실시간 위치를 가져와
     * 위젯을 다시 그린다. 두 요청은 서로 독립적이라 어느 하나가 실패·지연돼도 다른 하나의 갱신을 막지 않는다.
     * 어느 경로에서도 [android.content.BroadcastReceiver.PendingResult.finish] 를 반드시 호출한다.
     */
    private fun fetchAndUpdateAsync(context: Context, manual: Boolean = false) {
        if (!refreshInFlight.compareAndSet(false, true)) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        try {
            Thread({
                try {
                    if (MetricsRepository(appContext).isConfigured()) {
                        try {
                            MetricsRepository(appContext).fetchBlocking(manual = manual)
                        } catch (_: Throwable) {
                            // 캐시는 유지하고 아래에서 오류/캐시 상태로 다시 그린다.
                        }
                        try {
                            updateAllWidgets(appContext)
                        } catch (_: Throwable) {
                            // 런처/위젯 호스트 예외로 리시버가 죽지 않게 한다.
                        }
                    }
                    if (SubwayRepository(appContext).isConfigured()) {
                        try {
                            SubwayRepository(appContext).fetchBlocking()
                        } catch (_: Throwable) {
                            // 지하철 실패는 기존 캐시를 유지한 채 ⚠ 표시만 한다 — S21 지표와 무관.
                        }
                        try {
                            updateAllWidgets(appContext)
                        } catch (_: Throwable) {
                        }
                    }
                } finally {
                    refreshInFlight.set(false)
                    try {
                        pendingResult?.finish()
                    } catch (_: Throwable) {
                    }
                }
            }, THREAD_NAME).start()
        } catch (_: Throwable) {
            refreshInFlight.set(false)
            try {
                pendingResult?.finish()
            } catch (_: Throwable) {
            }
            updateAllWidgets(appContext)
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.kkabi.statuswidget.action.REFRESH"

        private const val THREAD_NAME = "status-widget-refresh"
        private const val REQUEST_CODE_MAIN = 100
        private const val REQUEST_CODE_REFRESH = 101
        private const val REQUEST_CODE_UPDATE = 102

        private val refreshInFlight = AtomicBoolean(false)

        private val NEWS_VIEW_IDS = intArrayOf(
            R.id.widget_news_1,
            R.id.widget_news_2,
            R.id.widget_news_3,
            R.id.widget_news_4,
            R.id.widget_news_5,
        )

        /** S21 지표나 지하철(서울 API 키) 중 하나라도 설정돼 있는지. */
        private fun isAnyConfigured(context: Context): Boolean =
            MetricsRepository(context).isConfigured() || SubwayRepository(context).isConfigured()

        /** 홈 화면의 모든 [StatusWidgetProvider] 위젯을 같은 내용으로 갱신한다. */
        fun updateAllWidgets(context: Context, refreshing: Boolean = false) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext) ?: return
            val component = ComponentName(appContext, StatusWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            val views = buildWidgetViews(appContext, refreshing)
            for (id in ids) {
                manager.updateAppWidget(id, views)
            }
        }

        private fun buildWidgetViews(context: Context, refreshing: Boolean = false): RemoteViews {
            val appContext = context.applicationContext
            val repository = MetricsRepository(appContext)
            val now = System.currentTimeMillis()
            val slot = currentSlot(now)
            val views = RemoteViews(appContext.packageName, R.layout.widget_status)

            views.setTextViewText(R.id.widget_slot_badge, slot.label)
            views.setOnClickPendingIntent(R.id.widget_root, mainPendingIntent(appContext))
            views.setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPendingIntent(appContext))
            views.setOnClickPendingIntent(R.id.widget_update_btn, updatePendingIntent(appContext))

            val configured = repository.isConfigured()
            val payload = if (configured) repository.loadCachedPayload() else null
            // 마지막 정상 데이터 1시간 이내의 백그라운드 1회 일시적 DNS·타임아웃 실패는 경고를 숨긴다(v0.2.7).
            val lastError = if (configured) repository.visibleError(now) else null

            val status = if (configured) statusFor(payload, now) else OnlineStatus.OFFLINE
            views.setImageViewResource(
                R.id.widget_status_dot,
                when (status) {
                    OnlineStatus.ONLINE -> R.drawable.widget_dot_online
                    OnlineStatus.STALE -> R.drawable.widget_dot_stale
                    OnlineStatus.OFFLINE -> R.drawable.widget_dot_offline
                },
            )

            // ---- 벤토 지표 칩 -------------------------------------------------
            val memory = formatMemoryParts(payload?.worker?.rssMb)
            views.setTextViewText(R.id.widget_memory_value, memory?.value ?: WIDGET_EMPTY_VALUE)
            views.setTextViewText(R.id.widget_memory_unit, memory?.unit ?: "")

            val disk = formatDiskParts(payload?.worker?.diskFreeMb)
            views.setTextViewText(R.id.widget_disk_value, disk?.value ?: WIDGET_EMPTY_VALUE)
            views.setTextViewText(R.id.widget_disk_unit, disk?.unit ?: "")

            views.setTextViewText(R.id.widget_queue_value, formatQueueValue(payload?.queue))
            views.setTextViewText(R.id.widget_ai_value, formatAiKeyValue(payload?.ai))

            val aiColor = when {
                payload == null -> R.color.widget_text_primary
                payload.ai.configured -> R.color.widget_accent
                else -> R.color.widget_warn
            }
            views.setTextColor(R.id.widget_ai_value, appContext.getColor(aiColor))

            // 배터리는 값이 null이면 큰 빈칸을 차지하지 않게 칩 자체를 숨긴다.
            val device = payload?.device
            if (device != null && hasBatteryValue(device)) {
                views.setViewVisibility(R.id.widget_chip_battery, View.VISIBLE)
                views.setTextViewText(R.id.widget_battery_value, formatBatteryValue(device))
            } else {
                views.setViewVisibility(R.id.widget_chip_battery, View.GONE)
            }

            // ---- 상태 요약 라인: 주니어 신문 · GitHub PR/CI ----------------------
            // 선택 필드(news_status · gh_status)가 없거나 null 이면 깔끔하게 숨긴다(GONE).
            val statusModel = buildWidgetStatusModel(payload)
            if (statusModel.isEmpty) {
                views.setViewVisibility(R.id.widget_status_strip, View.GONE)
            } else {
                views.setViewVisibility(R.id.widget_status_strip, View.VISIBLE)
                if (statusModel.news != null) {
                    views.setViewVisibility(R.id.widget_news_status, View.VISIBLE)
                    views.setTextViewText(R.id.widget_news_status, statusModel.news)
                    views.setTextColor(
                        R.id.widget_news_status,
                        appContext.getColor(statusToneColor(statusModel.newsTone)),
                    )
                } else {
                    views.setViewVisibility(R.id.widget_news_status, View.GONE)
                }
                if (statusModel.gh != null) {
                    views.setViewVisibility(R.id.widget_gh_status, View.VISIBLE)
                    views.setTextViewText(R.id.widget_gh_status, statusModel.gh)
                    views.setTextColor(
                        R.id.widget_gh_status,
                        appContext.getColor(statusToneColor(statusModel.ghTone)),
                    )
                } else {
                    views.setViewVisibility(R.id.widget_gh_status, View.GONE)
                }
            }

            // ---- 지하철 한 줄 스트립(v0.2.6): 출퇴근 접근 열차 1~2편(위치+상태+N전) ----------
            // API 키가 없으면 네트워크 호출 없이 안내 문구, 실패 시 캐시 유지 + ⚠.
            val subwayModel = SubwayRepository(appContext).loadStripModel(now, refreshing)
            views.setTextViewText(R.id.widget_subway, subwayModel.text)
            views.setTextColor(
                R.id.widget_subway,
                appContext.getColor(
                    when (subwayModel.tone) {
                        SubwayTone.NORMAL -> R.color.widget_text_secondary
                        SubwayTone.MUTED -> R.color.widget_text_muted
                        SubwayTone.WARN -> R.color.widget_warn
                    },
                ),
            )

            // ---- 하단 뉴스 · 휴무일정 티커 카드 --------------------------------
            val ticker = buildWidgetTickerModel(
                payload = payload,
                slot = slot,
                configured = configured,
                lastError = lastError,
                refreshing = refreshing,
            )

            // 오른쪽 `휴무 · 일정` 카드는 항상 보인다 — 일정이 없으면 흐린 자리표시 문구를 보여 준다.
            views.setViewVisibility(R.id.widget_schedule_row, View.VISIBLE)
            val scheduleText = ticker.scheduleLines.takeIf { it.isNotEmpty() }?.joinToString("\n")
                ?: ticker.schedule.takeIf { it.isNotEmpty() }
            if (scheduleText != null) {
                views.setTextViewText(R.id.widget_schedule, scheduleText)
                views.setTextColor(R.id.widget_schedule, appContext.getColor(R.color.widget_text_primary))
            } else {
                views.setTextViewText(R.id.widget_schedule, appContext.getString(R.string.widget_schedule_empty))
                views.setTextColor(R.id.widget_schedule, appContext.getColor(R.color.widget_text_muted))
            }

            // 실시간 뉴스는 줄마다 하나씩, 최대 5줄.
            for (index in NEWS_VIEW_IDS.indices) {
                val line = ticker.news.getOrNull(index)
                val viewId = NEWS_VIEW_IDS[index]
                if (line != null) {
                    views.setViewVisibility(viewId, View.VISIBLE)
                    views.setTextViewText(viewId, line)
                } else {
                    views.setViewVisibility(viewId, View.GONE)
                }
            }

            // 뉴스·일정이 없을 때만 이름 붙은 상태 문구를 보여 준다.
            // 일정만 있는 경우에도 왼쪽 뉴스 카드가 빈 채로 남지 않게 '아직 뉴스 없음'을 띄운다.
            val placeholderText = when {
                ticker.placeholder != TickerPlaceholder.NONE -> when (ticker.placeholder) {
                    TickerPlaceholder.NO_NEWS -> appContext.getString(R.string.widget_no_news)
                    TickerPlaceholder.NOT_CONFIGURED -> appContext.getString(R.string.widget_not_configured)
                    TickerPlaceholder.TAP_TO_REFRESH -> appContext.getString(R.string.widget_tap_to_refresh)
                    TickerPlaceholder.LOADING -> appContext.getString(R.string.widget_loading)
                    TickerPlaceholder.NO_DATA -> appContext.getString(R.string.widget_no_data)
                    TickerPlaceholder.NONE -> null
                }
                ticker.news.isEmpty() -> appContext.getString(R.string.widget_no_news)
                else -> null
            }
            if (placeholderText != null) {
                views.setViewVisibility(R.id.widget_ticker_empty, View.VISIBLE)
                views.setTextViewText(R.id.widget_ticker_empty, placeholderText)
                val placeholderColor = when (ticker.placeholder) {
                    TickerPlaceholder.NOT_CONFIGURED, TickerPlaceholder.LOADING -> R.color.widget_accent
                    else -> R.color.widget_text_secondary
                }
                views.setTextColor(R.id.widget_ticker_empty, appContext.getColor(placeholderColor))
            } else {
                views.setViewVisibility(R.id.widget_ticker_empty, View.GONE)
            }

            // 오류는 하단 좌측 작은 경고 배지에만 — 캐시 뉴스·일정은 위에서 그대로 그렸다.
            if (ticker.showError) {
                views.setViewVisibility(R.id.widget_error, View.VISIBLE)
                views.setTextViewText(
                    R.id.widget_error,
                    appContext.getString(R.string.widget_error_badge, ticker.error.orEmpty()),
                )
            } else {
                views.setViewVisibility(R.id.widget_error, View.GONE)
            }

            // ---- 헤더 갱신 시각 ------------------------------------------------
            val updatedText = if (configured) {
                formatUpdatedLabel(
                    updatedAtEpochMs = payload?.updatedAtEpochMs,
                    lastFetchedAt = repository.lastFetchedAt,
                    refreshing = refreshing,
                    refreshingText = appContext.getString(R.string.widget_refreshing),
                )
            } else {
                WIDGET_EMPTY_VALUE
            }
            views.setTextViewText(R.id.widget_updated, updatedText)
            val updatedColor = when {
                refreshing -> R.color.widget_accent
                else -> R.color.widget_text_muted
            }
            views.setTextColor(R.id.widget_updated, appContext.getColor(updatedColor))

            return views
        }

        private fun statusToneColor(tone: StatusTone): Int = when (tone) {
            StatusTone.OK -> R.color.widget_accent
            StatusTone.WARN -> R.color.widget_warn
            StatusTone.NEUTRAL -> R.color.widget_text_secondary
            StatusTone.MUTED -> R.color.widget_text_muted
        }

        private fun mainPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(
                context,
                REQUEST_CODE_MAIN,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun refreshPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, StatusWidgetProvider::class.java).apply {
                action = ACTION_REFRESH
            }
            return PendingIntent.getBroadcast(
                context,
                REQUEST_CODE_REFRESH,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        /** 위젯 `↑` → 실수 방지 확인 다이얼로그([UpdateConfirmActivity], exported=false). */
        private fun updatePendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, UpdateConfirmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(
                context,
                REQUEST_CODE_UPDATE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
