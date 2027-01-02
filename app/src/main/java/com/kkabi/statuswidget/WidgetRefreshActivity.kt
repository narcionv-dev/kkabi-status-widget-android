package com.kkabi.statuswidget

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * 위젯 헤더 `↻` 새로고침 전용 투명 Activity (v0.2.8).
 *
 * - 기존에는 `↻` PendingIntent 가 백그라운드 BroadcastReceiver(`goAsync()`)로 떠서 Samsung One UI 등에서
 *   백그라운드 DNS·네트워크 제한으로 `UnknownHostException`(DNS 오류)이 났다 — 앱 안 `지금 새로고침` 은 정상.
 * - 그래서 `↻` 를 누르면 아주 짧게 투명 포그라운드 Activity 를 띄워 앱 안 새로고침과 같은 조건에서
 *   `/metrics`(manual=true) + 지하철(숨김 시간대·오늘 휴무면 생략)을 요청하고, 위젯을 다시 그린 뒤 바로 닫는다.
 * - `exported="false"` · `excludeFromRecents="true"` · `noHistory="true"` · 투명 테마 · 별도 taskAffinity —
 *   위젯 PendingIntent 로만 열 수 있고 화면 전환·깜빡임 없이 홈 화면 위에 머문다.
 * - 네트워크가 끝나지 않아도 [REFRESH_TIMEOUT_MS] 안에 반드시 `finish()` 한다.
 * - 토큰·URL·API 키 원문은 로그·Toast 어디에도 남기지 않는다.
 */
class WidgetRefreshActivity : Activity() {

    private var inFlight = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val timeoutRunnable = Runnable {
        if (!isFinishing && !isDestroyed) finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        if (intent?.action != ACTION_WIDGET_REFRESH) {
            // 위젯 PendingIntent(exported=false) 로만 들어온다 — 그 밖의 실행은 아무것도 하지 않고 닫는다.
            finish()
            return
        }
        startRefresh()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_WIDGET_REFRESH && !inFlight) startRefresh()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(timeoutRunnable)
        super.onDestroy()
    }

    private fun startRefresh() {
        if (inFlight) return
        inFlight = true
        val appContext = applicationContext
        val repository = MetricsRepository(appContext)
        if (!repository.isConfigured() && !SubwayRepository(appContext).isConfigured()) {
            // 설정 전이면 네트워크 호출 없이 안내 문구만 최신 상태로 갱신하고 닫는다.
            StatusWidgetProvider.updateAllWidgets(appContext)
            finish()
            return
        }
        // 탭 즉시 "갱신 중…" 피드백 (기존 지표·뉴스·일정 캐시는 그대로).
        StatusWidgetProvider.updateAllWidgets(appContext, refreshing = true)

        // 네트워크가 끝나지 않아도 이 시간 안에 반드시 Activity 를 닫는다(타임아웃 8초).
        mainHandler.postDelayed(timeoutRunnable, REFRESH_TIMEOUT_MS)

        try {
            Thread({
                val result = try {
                    WidgetRefreshRunner.refreshBlocking(appContext, manual = true)
                } catch (_: Throwable) {
                    null
                }
                mainHandler.post {
                    if (!isFinishing && !isDestroyed) {
                        if (result != null) {
                            refreshToastMessage(result)?.let { message ->
                                Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                        finish()
                    }
                }
            }, THREAD_NAME).start()
        } catch (_: Throwable) {
            StatusWidgetProvider.updateAllWidgets(appContext)
            if (!isFinishing && !isDestroyed) finish()
        }
    }

    companion object {
        /** `↻` PendingIntent 전용 액션 — exported=false 라 위젯 PendingIntent 만 보낼 수 있다. */
        const val ACTION_WIDGET_REFRESH = "com.kkabi.statuswidget.action.WIDGET_REFRESH"

        /** Activity 최대 유지 시간 — 네트워크 타임아웃(8초) 안에 반드시 finish 한다. */
        const val REFRESH_TIMEOUT_MS = 8_000L

        private const val THREAD_NAME = "widget-refresh-activity"
    }
}
