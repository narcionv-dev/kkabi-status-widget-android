package com.kkabi.statuswidget

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

/**
 * 위젯 `↑` 탭 → 실수 방지 확인 다이얼로그 Activity.
 *
 * - 투명·다이얼로그 테마, `exported="false"` · `excludeFromRecents="true"` · `noHistory="true"`.
 * - 원격 업데이트 토큰(`RELAY_TOKEN`)이 비어 있으면 요청을 보내지 않고 설정 화면([MainActivity]) 안내만 보여 준다.
 *   (읽기 토큰 `METRICS_READ_TOKEN` 으로 대신 호출하지 않는다 — Worker 는 `RELAY_TOKEN` 만 허용한다.)
 * - [업데이트] → 백그라운드 스레드에서 `POST /widget/update-apply` 1회 호출 후 결과를 `Toast` 로 표시하고 종료.
 * - 토큰·URL 원문은 로그·Toast 어디에도 남기지 않는다.
 */
class UpdateConfirmActivity : Activity() {

    private var inFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(true)
        setContentView(R.layout.activity_update_confirm)

        val repository = MetricsRepository(this)
        val messageView = findViewById<TextView>(R.id.update_dialog_message)
        val cancelButton = findViewById<Button>(R.id.update_dialog_cancel)
        val confirmButton = findViewById<Button>(R.id.update_dialog_confirm)

        val token = repository.updateToken.trim()
        if (token.isEmpty()) {
            // 토큰이 없으면 요청 0회 — 설정 화면으로 바로 이동할 수 있게 안내한다.
            messageView.text = getString(R.string.update_dialog_no_token_message)
            cancelButton.text = getString(R.string.btn_close)
            cancelButton.setOnClickListener { finish() }
            confirmButton.text = getString(R.string.btn_open_settings)
            confirmButton.setOnClickListener {
                val intent = Intent(this, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_FOCUS_UPDATE_TOKEN, true)
                }
                startActivity(intent)
                finish()
            }
            return
        }

        messageView.text = getString(R.string.update_dialog_message)
        cancelButton.text = getString(R.string.btn_cancel)
        cancelButton.setOnClickListener { finish() }
        confirmButton.text = getString(R.string.btn_update)
        confirmButton.setOnClickListener { requestUpdateOnce(repository, token) }
    }

    /** [업데이트] — 백그라운드에서 1회 요청하고 결과 Toast 후 Activity 는 이미 닫힌다. */
    private fun requestUpdateOnce(repository: MetricsRepository, token: String) {
        if (inFlight) return
        inFlight = true
        val appContext = applicationContext
        val metricsUrl = repository.baseUrl
        val mainHandler = Handler(Looper.getMainLooper())
        try {
            Thread({
                val outcome = WidgetUpdateClient().apply(metricsUrl = metricsUrl, relayToken = token)
                mainHandler.post {
                    Toast.makeText(appContext, outcome.message, Toast.LENGTH_LONG).show()
                }
            }, THREAD_NAME).start()
        } catch (_: Throwable) {
            Toast.makeText(appContext, WidgetUpdateClient.MSG_FAILED, Toast.LENGTH_LONG).show()
        } finally {
            finish()
        }
    }

    companion object {
        private const val THREAD_NAME = "widget-update-request"
    }
}
