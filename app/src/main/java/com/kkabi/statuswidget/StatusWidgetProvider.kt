package com.kkabi.statuswidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 4×2 다크 카드 홈 화면 위젯(S26 Ultra 감성).
 *
 * - 캐시된 `GET /metrics` 결과(SharedPreferences)를 [RemoteViews] 로 즉시 그린다.
 * - 헤더: 상태 점(ONLINE/STALE/OFFLINE) · `S21 상태` · 현재 KST 슬롯 배지 · 수동 새로고침(↻).
 * - 지표 한 줄: 배터리 % · 메모리(RSS) · 디스크 여유 · 큐(열림/진행/실패) · AI 키 상태.
 * - 하단: 현재 시간대 ticker 요약 + 마지막 갱신 HH:mm.
 * - 수동 새로고침·주기 갱신은 `goAsync()` + 백그라운드 스레드로 네트워크를 처리해 ANR 없이 갱신한다.
 * - 설정 전에는 안내 문구를, 오류 시에는 마지막 캐시와 오류를 보여 주며 크래시하지 않는다.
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
        if (MetricsRepository(context).isConfigured()) {
            fetchAndUpdateAsync(context)
        }
    }

    private fun handleManualRefresh(context: Context) {
        val appContext = context.applicationContext
        val repository = MetricsRepository(appContext)
        if (!repository.isConfigured()) {
            // 설정 전이면 네트워크 호출 없이 안내 문구만 최신 상태로 갱신한다.
            updateAllWidgets(appContext)
            return
        }
        // 탭 즉시 "갱신 중…" 피드백을 보여 주고 백그라운드에서 가져온다.
        updateAllWidgets(appContext, refreshing = true)
        fetchAndUpdateAsync(appContext)
    }

    /**
     * `goAsync()` 로 리시버 수명을 연장한 뒤 백그라운드 스레드에서 `/metrics` 를 가져와 위젯을 다시 그린다.
     * 어느 경로에서도 [android.content.BroadcastReceiver.PendingResult.finish] 를 반드시 호출한다.
     */
    private fun fetchAndUpdateAsync(context: Context) {
        if (!refreshInFlight.compareAndSet(false, true)) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        try {
            Thread({
                try {
                    try {
                        MetricsRepository(appContext).fetchBlocking()
                    } catch (_: Throwable) {
                        // 캐시는 유지하고 아래에서 오류/캐시 상태로 다시 그린다.
                    }
                    try {
                        updateAllWidgets(appContext)
                    } catch (_: Throwable) {
                        // 런처/위젯 호스트 예외로 리시버가 죽지 않게 한다.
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

        private val refreshInFlight = AtomicBoolean(false)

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

            val configured = repository.isConfigured()
            if (!configured) {
                views.setImageViewResource(R.id.widget_status_dot, R.drawable.widget_dot_offline)
                setEmptyMetrics(views, appContext)
                views.setTextViewText(
                    R.id.widget_ticker,
                    appContext.getString(R.string.widget_not_configured),
                )
                views.setTextColor(R.id.widget_ticker, appContext.getColor(R.color.widget_accent))
                views.setTextViewText(R.id.widget_updated, WIDGET_EMPTY_VALUE)
                views.setTextColor(
                    R.id.widget_updated,
                    appContext.getColor(R.color.widget_text_muted),
                )
                return views
            }

            val payload = repository.loadCachedPayload()
            val lastError = repository.lastError?.takeIf { it.isNotBlank() }
            val status = statusFor(payload, now)
            views.setImageViewResource(
                R.id.widget_status_dot,
                when (status) {
                    OnlineStatus.ONLINE -> R.drawable.widget_dot_online
                    OnlineStatus.STALE -> R.drawable.widget_dot_stale
                    OnlineStatus.OFFLINE -> R.drawable.widget_dot_offline
                },
            )

            views.setTextViewText(R.id.widget_battery_value, formatBatteryValue(payload?.device))
            views.setTextViewText(R.id.widget_memory_value, formatMemoryValue(payload?.worker?.rssMb))
            views.setTextViewText(R.id.widget_disk_value, formatDiskValue(payload?.worker?.diskFreeMb))
            views.setTextViewText(R.id.widget_queue_value, formatQueueValue(payload?.queue))
            views.setTextViewText(R.id.widget_ai_value, formatAiKeyValue(payload?.ai))
            val aiColor = when {
                payload == null -> R.color.widget_text_primary
                payload.ai.configured -> R.color.widget_ok
                else -> R.color.widget_err
            }
            views.setTextColor(R.id.widget_ai_value, appContext.getColor(aiColor))

            val tickerText: String
            val tickerColor: Int
            when {
                lastError != null && payload != null -> {
                    tickerText = "⚠ $lastError"
                    tickerColor = R.color.widget_warn
                }
                payload != null -> {
                    val summary = formatWidgetTicker(payload, slot, maxLines = 2)
                    tickerText = summary.ifEmpty { appContext.getString(R.string.widget_no_ticker) }
                    tickerColor = if (summary.isEmpty()) R.color.widget_text_muted else R.color.widget_text_secondary
                }
                refreshing -> {
                    tickerText = appContext.getString(R.string.widget_loading)
                    tickerColor = R.color.widget_accent
                }
                lastError != null -> {
                    tickerText = "⚠ $lastError"
                    tickerColor = R.color.widget_warn
                }
                else -> {
                    tickerText = appContext.getString(R.string.widget_tap_to_refresh)
                    tickerColor = R.color.widget_text_muted
                }
            }
            views.setTextViewText(R.id.widget_ticker, tickerText)
            views.setTextColor(R.id.widget_ticker, appContext.getColor(tickerColor))

            val updatedText = if (refreshing) {
                appContext.getString(R.string.widget_refreshing)
            } else {
                val stamp = formatHourMinute(payload?.updatedAtEpochMs)
                    ?: formatHourMinute(repository.lastFetchedAt)
                if (stamp != null) {
                    appContext.getString(R.string.widget_last_updated, stamp)
                } else {
                    WIDGET_EMPTY_VALUE
                }
            }
            views.setTextViewText(R.id.widget_updated, updatedText)
            views.setTextColor(
                R.id.widget_updated,
                appContext.getColor(if (refreshing) R.color.widget_accent else R.color.widget_text_muted),
            )
            return views
        }

        private fun setEmptyMetrics(views: RemoteViews, context: Context) {
            views.setTextViewText(R.id.widget_battery_value, WIDGET_EMPTY_VALUE)
            views.setTextViewText(R.id.widget_memory_value, WIDGET_EMPTY_VALUE)
            views.setTextViewText(R.id.widget_disk_value, WIDGET_EMPTY_VALUE)
            views.setTextViewText(R.id.widget_queue_value, WIDGET_EMPTY_VALUE)
            views.setTextViewText(R.id.widget_ai_value, WIDGET_EMPTY_VALUE)
            views.setTextColor(
                R.id.widget_ai_value,
                context.getColor(R.color.widget_text_primary),
            )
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
    }
}
