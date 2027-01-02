package com.kkabi.statuswidget

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.floor

/**
 * 최소 설정·미리보기 화면(골격).
 * - Worker 주소·읽기 토큰·원격 업데이트 토큰(RELAY_TOKEN, 선택) 입력/저장 → GET /metrics 새로고침
 * - 지하철(v0.2.6): 서울 API 키(textPassword)·모드(자동/출근/퇴근)·출퇴근 역·호선명·본인 이름(휴무 확인용, v0.2.8) 저장 → 실시간 열차 위치 갱신
 * - v0.2.9: 자동 모드 숨김 시간대(10:00~20:29 · 22:00~08:29)·오늘 휴무이면 지하철을 숨기고 API 호출을 생략하며,
 *   미리보기에 숨김 사유(`근무시간 중 숨김 (10:00~20:29)` / `야간 숨김 (22:00~08:29)` / `오늘 휴무로 숨김`)를 짧게 보여 준다.
 * - 현재 상태(ONLINE/STALE/OFFLINE)·마지막 갱신·오류·수치 미리보기
 * 다크 테마 XML View, 순수 android.app.Activity (AndroidX·Compose 없음).
 */
class MainActivity : Activity() {

    private lateinit var repository: MetricsRepository
    private lateinit var subwayRepository: SubwayRepository
    private lateinit var urlInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var updateTokenInput: EditText
    private lateinit var subwayApiKeyInput: EditText
    private lateinit var subwayModeGroup: RadioGroup
    private lateinit var subwayMorningFromInput: EditText
    private lateinit var subwayMorningToInput: EditText
    private lateinit var subwayEveningFromInput: EditText
    private lateinit var subwayEveningToInput: EditText
    private lateinit var subwayLineNameInput: EditText
    private lateinit var myNameInput: EditText
    private lateinit var statusBadge: TextView
    private lateinit var statusLine: TextView
    private lateinit var detailView: TextView
    private lateinit var saveButton: Button
    private lateinit var refreshButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyEdgeToEdgeInsets()

        repository = MetricsRepository(this)
        subwayRepository = SubwayRepository(this)
        urlInput = findViewById(R.id.worker_url)
        tokenInput = findViewById(R.id.read_token)
        updateTokenInput = findViewById(R.id.update_token)
        subwayApiKeyInput = findViewById(R.id.subway_api_key)
        subwayModeGroup = findViewById(R.id.subway_mode_group)
        subwayMorningFromInput = findViewById(R.id.subway_morning_from)
        subwayMorningToInput = findViewById(R.id.subway_morning_to)
        subwayEveningFromInput = findViewById(R.id.subway_evening_from)
        subwayEveningToInput = findViewById(R.id.subway_evening_to)
        subwayLineNameInput = findViewById(R.id.subway_line_name)
        myNameInput = findViewById(R.id.my_name)
        statusBadge = findViewById(R.id.status_badge)
        statusLine = findViewById(R.id.status_line)
        detailView = findViewById(R.id.detail_view)
        saveButton = findViewById(R.id.button_save)
        refreshButton = findViewById(R.id.button_refresh)

        urlInput.setText(repository.baseUrl)
        tokenInput.setText(repository.readToken)
        updateTokenInput.setText(repository.updateToken)
        renderSubwayFields(subwayRepository.config, subwayRepository.apiKey, subwayRepository.myName)

        saveButton.setOnClickListener { onSaveClicked() }
        refreshButton.setOnClickListener { onRefreshClicked() }

        render(repository.loadCachedPayload())
        // 위젯 ↑ → 설정 안내를 거쳐 들어온 경우 원격 업데이트 토큰 칸으로 바로 이동한다.
        if (intent?.getBooleanExtra(EXTRA_FOCUS_UPDATE_TOKEN, false) == true) {
            updateTokenInput.requestFocus()
        }
    }

    /**
     * Android 15(edge-to-edge 강제)에서 상단 제목이 상태바 시계와 겹치지 않게
     * systemBars inset 만큼 루트 콘텐츠 패딩을 더한다. AndroidX 없이 순수 프레임워크 API만 쓴다.
     */
    @Suppress("DEPRECATION")
    private fun applyEdgeToEdgeInsets() {
        val root = findViewById<View>(R.id.main_root)
        val content = findViewById<View>(R.id.main_content)
        val baseLeft = content.paddingLeft
        val baseTop = content.paddingTop
        val baseRight = content.paddingRight
        val baseBottom = content.paddingBottom

        // 모든 버전에서 같은 방식(콘텐츠가 시스템 바 뒤까지 그리고, inset 만큼 패딩)으로 맞춘다.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
        }
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        root.setOnApplyWindowInsetsListener { _, insets ->
            val left: Int
            val top: Int
            val right: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                left = bars.left
                top = bars.top
                right = bars.right
                bottom = bars.bottom
            } else {
                @Suppress("DEPRECATION")
                left = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                top = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                right = insets.systemWindowInsetRight
                @Suppress("DEPRECATION")
                bottom = insets.systemWindowInsetBottom
            }
            content.setPadding(
                baseLeft + left,
                baseTop + top,
                baseRight + right,
                baseBottom + bottom,
            )
            insets
        }
        root.requestApplyInsets()
    }

    private fun onSaveClicked() {
        val mode = when (subwayModeGroup.checkedRadioButtonId) {
            R.id.subway_mode_morning -> CommuteMode.MORNING
            R.id.subway_mode_evening -> CommuteMode.EVENING
            else -> CommuteMode.AUTO
        }
        val subwayConfig = normalizeSubwayConfig(
            mode = mode,
            rawLineName = subwayLineNameInput.text.toString(),
            rawMorningFrom = subwayMorningFromInput.text.toString(),
            rawMorningTo = subwayMorningToInput.text.toString(),
            rawEveningFrom = subwayEveningFromInput.text.toString(),
            rawEveningTo = subwayEveningToInput.text.toString(),
        )
        if (subwayConfig == null) {
            statusLine.text = getString(R.string.subway_invalid_line)
            return
        }
        val normalized = repository.saveConfig(
            urlInput.text.toString(),
            tokenInput.text.toString(),
            updateTokenInput.text.toString(),
        )
        if (normalized == null) {
            statusLine.text = getString(R.string.invalid_url)
            return
        }
        subwayRepository.saveConfig(subwayApiKeyInput.text.toString(), subwayConfig, myNameInput.text.toString())
        urlInput.setText(normalized)
        renderSubwayFields(subwayRepository.config, subwayRepository.apiKey, subwayRepository.myName)
        StatusWidgetProvider.updateAllWidgets(this)
        refresh()
    }

    /** 저장된 지하철 설정·키·본인 이름을 입력칸에 채운다(정규화된 값 반영용). */
    private fun renderSubwayFields(config: SubwayConfig, apiKey: String, myName: String) {
        subwayApiKeyInput.setText(apiKey)
        subwayMorningFromInput.setText(config.morningFrom)
        subwayMorningToInput.setText(config.morningTo)
        subwayEveningFromInput.setText(config.eveningFrom)
        subwayEveningToInput.setText(config.eveningTo)
        subwayLineNameInput.setText(config.lineName)
        myNameInput.setText(myName)
        subwayModeGroup.check(
            when (config.mode) {
                CommuteMode.AUTO -> R.id.subway_mode_auto
                CommuteMode.MORNING -> R.id.subway_mode_morning
                CommuteMode.EVENING -> R.id.subway_mode_evening
            },
        )
    }

    private fun onRefreshClicked() {
        if (!repository.isConfigured()) {
            statusLine.text = getString(R.string.not_configured)
            return
        }
        refresh()
    }

    private fun refresh() {
        setBusy(true)
        statusLine.text = getString(R.string.loading)
        val appContext = applicationContext
        val metricsConfigured = repository.isConfigured()
        try {
            // S21 지표와 지하철은 서로 독립적으로 갱신한다 — 지하철 실패가 지표 갱신을 막지 않는다.
            Thread({
                val outcome: FetchOutcome? = if (metricsConfigured) {
                    try {
                        repository.fetchBlocking(manual = true)
                    } catch (_: Throwable) {
                        FetchOutcome.failure(FetchError.NETWORK, MetricsFetcher.MSG_NETWORK)
                    }
                } else {
                    null
                }
                val nowMs = System.currentTimeMillis()
                val todaySchedule = pickTodaySchedule(repository.loadCachedPayload(), currentSlot(nowMs))
                // v0.2.9: 자동 모드 숨김 시간대(10:00~20:29 · 22:00~08:29)·오늘 휴무이면 지하철 API 호출을 생략한다.
                if (SubwayRepository(appContext).shouldFetch(nowMs, todaySchedule)) {
                    try {
                        SubwayRepository(appContext).fetchBlocking()
                    } catch (_: Throwable) {
                    }
                }
                try {
                    StatusWidgetProvider.updateAllWidgets(appContext)
                } catch (_: Throwable) {
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    setBusy(false)
                    when {
                        outcome == null -> {
                            statusLine.text = getString(R.string.not_configured)
                            render(repository.loadCachedPayload())
                        }
                        outcome.ok && outcome.payload != null -> render(outcome.payload)
                        else -> render(repository.loadCachedPayload(), errorOverride = outcome.message)
                    }
                }
            }, REFRESH_THREAD_NAME).start()
        } catch (_: Throwable) {
            setBusy(false)
            statusLine.text = getString(R.string.not_configured)
        }
    }

    private fun setBusy(busy: Boolean) {
        saveButton.isEnabled = !busy
        refreshButton.isEnabled = !busy
    }

    private fun render(payload: MetricsPayload?, errorOverride: String? = null) {
        val now = System.currentTimeMillis()
        val lastError = errorOverride ?: repository.lastError
        val todaySchedule = pickTodaySchedule(payload, currentSlot(now))
        val subwayModel = subwayRepository.loadStripModel(now, false, todaySchedule)
        // v0.2.9: 숨김 시간대·오늘 휴무이면 위젯에서는 지하철이 GONE — 미리보기에는 숨김 사유만 짧게 보여 준다.
        val subwayLine = if (subwayModel.visible) {
            subwayModel.text
        } else {
            "🚇 지하철: " + subwayModel.hiddenReason?.label.orEmpty()
        }
        if (payload == null) {
            statusBadge.text = "S21 —"
            detailView.text = getString(R.string.empty_detail) + "\n\n" + subwayLine
            statusLine.text = lastError ?: "마지막 성공 갱신: —"
            return
        }
        val status = statusFor(payload, now)
        statusBadge.text = "S21 ${status.label}"
        statusLine.text = buildString {
            append("마지막 갱신: ").append(formatTime(repository.lastFetchedAt))
            append("  ·  지표 시각: ").append(payload.updatedAt.ifBlank { "—" })
            if (!lastError.isNullOrBlank()) append("\n최근 오류: ").append(lastError)
        }
        detailView.text = buildDetail(payload, now) + "\n\n" + subwayLine
    }

    private fun buildDetail(payload: MetricsPayload, now: Long): String {
        val sb = StringBuilder()

        val device = payload.device
        sb.append("배터리   ").append(device.batteryPct?.let { formatNumber(it) + "%" } ?: "—")
        if (device.charging == true) sb.append("  ⚡충전 중")
        device.tempC?.let { sb.append("  ").append(formatNumber(it)).append("℃") }
        sb.append('\n')

        sb.append("RAM      ").append(payload.worker.rssMb?.let { formatNumber(it) + " MB" } ?: "—").append('\n')
        sb.append("디스크   ").append(payload.worker.diskFreeMb?.let { formatMegabytes(it) } ?: "—").append('\n')
        sb.append("로그     ").append(payload.worker.logBytes?.let { formatBytes(it) } ?: "—").append('\n')
        sb.append("간격     ").append(payload.worker.intervalSeconds?.let { "${it}초" } ?: "—").append('\n')

        val q = payload.queue
        sb.append("큐       대기 ").append(q.open).append(" · 진행 ").append(q.running)
            .append(" · 완료 ").append(q.done).append(" · 실패 ").append(q.failed).append('\n')

        sb.append("AI       ").append(payload.ai.provider ?: "—")
            .append(" · ").append(if (payload.ai.configured) "키 ON" else "키 OFF")
            .append(" · groq ").append(onOff(payload.ai.groq))
            .append(" · openrouter ").append(onOff(payload.ai.openrouter)).append('\n')

        payload.newsStatus?.let { news ->
            sb.append("신문     ").append(formatNewsStatus(news) ?: "—").append('\n')
        }
        payload.ghStatus?.let { gh ->
            sb.append("GitHub   ").append(formatGhStatus(gh) ?: "—").append('\n')
        }

        sb.append("플래그   ").append(if (payload.flags.isEmpty()) "—" else "${payload.flags.size}개").append('\n')

        val slot = currentSlot(now)
        val lines = tickerLines(payload.tickerFor(slot))
        sb.append('\n').append("지금 시간대 · ").append(slot.label).append(" (").append(slot.key).append(")\n")
        sb.append(if (lines.isEmpty()) "  (문구 없음)" else lines.joinToString("\n") { "  $it" })

        sb.append("\n\n다른 시간대\n")
        for (other in TimeSlot.entries) {
            if (other == slot) continue
            val first = tickerLines(payload.tickerFor(other), maxLines = 1).firstOrNull() ?: "(없음)"
            sb.append("  ").append(other.label).append(" · ").append(first).append('\n')
        }

        if (payload.flags.isNotEmpty()) {
            sb.append("\n플래그 값\n")
            for ((key, value) in payload.flags) {
                val text = when (value) {
                    is FlagValue.Bool -> value.value.toString()
                    is FlagValue.Num -> value.value.toString()
                }
                sb.append("  ").append(key).append(" = ").append(text).append('\n')
            }
        }
        return sb.toString().trimEnd()
    }

    private fun onOff(value: Boolean): String = if (value) "ON" else "OFF"

    private fun formatNumber(value: Double): String =
        if (value.isFinite() && value == floor(value)) value.toLong().toString()
        else String.format(Locale.US, "%.1f", value)

    private fun formatMegabytes(mb: Double): String =
        if (mb >= 1024.0) String.format(Locale.US, "%.1f GB", mb / 1024.0) else formatNumber(mb) + " MB"

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun formatTime(epochMs: Long): String =
        if (epochMs <= 0L) "—" else TIME_FORMAT.format(Instant.ofEpochMilli(epochMs))

    companion object {
        /** 설정 화면을 열 때 원격 업데이트 토큰 입력칸으로 포커스를 옮기는 extra. */
        const val EXTRA_FOCUS_UPDATE_TOKEN = "focus_update_token"

        private val TIME_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(KST)

        private const val REFRESH_THREAD_NAME = "settings-refresh"
    }
}
