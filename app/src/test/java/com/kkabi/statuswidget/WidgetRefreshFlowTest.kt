package com.kkabi.statuswidget

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.2.8 `↻` 새로고침 DNS 오류 수정 회귀 방지 테스트.
 *
 * - `↻` PendingIntent 가 백그라운드 브로드캐스트가 아니라 투명 [WidgetRefreshActivity] (`exported=false`) 를 연다.
 * - Activity 는 8초 안에 반드시 finish 하고, 수동 새로고침(`manual = true`)으로 공용 실행기를 호출한다.
 * - 권한은 `INTERNET` 하나만 유지한다.
 */
class WidgetRefreshFlowTest {

    private fun projectFile(relative: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("테스트 대상 파일을 찾지 못했습니다: $relative")
    }

    @Test
    fun manifestDeclaresTransparentRefreshActivitySafely() {
        val manifest = projectFile("app/src/main/AndroidManifest.xml").readText()
        val block = Regex("<activity\\s+android:name=\"\\.WidgetRefreshActivity\"[\\s\\S]*?/>")
            .find(manifest)?.value
            ?: throw AssertionError("WidgetRefreshActivity 선언이 없습니다")
        assertTrue(block.contains("android:exported=\"false\""))
        assertTrue(block.contains("android:excludeFromRecents=\"true\""))
        assertTrue(block.contains("android:noHistory=\"true\""))
        assertTrue(block.contains("android:launchMode=\"singleTask\""))
        assertTrue(block.contains("android:taskAffinity=\"com.kkabi.statuswidget.refresh\""))
        assertTrue(block.contains("android:theme=\"@style/WidgetRefreshTheme\""))
        // 권한은 INTERNET 하나만 유지한다.
        assertEquals(1, Regex("<uses-permission\\b").findAll(manifest).count())
        assertTrue(manifest.contains("<uses-permission android:name=\"android.permission.INTERNET\" />"))
    }

    @Test
    fun refreshThemeIsTranslucentAndInvisible() {
        val themes = projectFile("app/src/main/res/values/themes.xml").readText()
        val block = Regex("<style name=\"WidgetRefreshTheme\"[\\s\\S]*?</style>").find(themes)?.value
            ?: throw AssertionError("WidgetRefreshTheme 이 없습니다")
        assertTrue(block.contains("Theme.Translucent.NoTitleBar"))
        assertTrue(block.contains("android:windowIsTranslucent\">true"))
        assertTrue(block.contains("android:windowBackground\">@android:color/transparent"))
        assertTrue(block.contains("android:backgroundDimEnabled\">false"))
    }

    @Test
    fun refreshPendingIntentTargetsActivityNotBroadcast() {
        val provider = projectFile("app/src/main/java/com/kkabi/statuswidget/StatusWidgetProvider.kt").readText()
        val block = Regex("private fun refreshPendingIntent\\(context: Context\\)[\\s\\S]*?\\n        \\}")
            .find(provider)?.value
            ?: throw AssertionError("refreshPendingIntent 가 없습니다")
        assertTrue(block.contains("WidgetRefreshActivity::class.java"))
        assertTrue(block.contains("WidgetRefreshActivity.ACTION_WIDGET_REFRESH"))
        assertTrue(block.contains("PendingIntent.getActivity("))
        assertFalse(block.contains("PendingIntent.getBroadcast("))
        assertFalse(block.contains("StatusWidgetProvider::class.java"))
    }

    @Test
    fun refreshActivityFinishesWithinTimeoutAndUsesManualRefresh() {
        val activity = projectFile("app/src/main/java/com/kkabi/statuswidget/WidgetRefreshActivity.kt").readText()
        assertTrue(activity.contains("const val ACTION_WIDGET_REFRESH = \"com.kkabi.statuswidget.action.WIDGET_REFRESH\""))
        val timeout = Regex("const val REFRESH_TIMEOUT_MS = ([0-9_]+)L").find(activity)
            ?: throw AssertionError("REFRESH_TIMEOUT_MS 가 없습니다")
        val timeoutMs = timeout.groupValues[1].replace("_", "").toLong()
        assertTrue("REFRESH_TIMEOUT_MS 는 8초 이하여야 합니다", timeoutMs in 1..8_000L)
        assertTrue(activity.contains("postDelayed(timeoutRunnable, REFRESH_TIMEOUT_MS)"))
        assertTrue(activity.contains("WidgetRefreshRunner.refreshBlocking(appContext, manual = true)"))
        assertTrue(activity.contains("finish()"))
        // 토큰·키 원문을 로그·Toast 로 남기지 않는다.
        assertFalse(activity.contains("Log."))
    }

    @Test
    fun refreshToastMessageIsConciseAndNeverLeaksSecrets() {
        assertEquals(
            WidgetRefreshRunner.MSG_REFRESH_DONE,
            refreshToastMessage(WidgetRefreshResult(metricsOutcome = FetchOutcome.success(MetricsPayload()))),
        )
        assertEquals(
            "일시적 DNS 지연 — 잠시 후 다시 시도하세요",
            refreshToastMessage(
                WidgetRefreshResult(
                    metricsOutcome = FetchOutcome.failure(FetchError.NETWORK, MetricsFetcher.MSG_DNS),
                ),
            ),
        )
        assertEquals(
            WidgetRefreshRunner.MSG_REFRESH_DONE,
            refreshToastMessage(WidgetRefreshResult(subwayAttempted = true)),
        )
        assertNull(refreshToastMessage(WidgetRefreshResult(subwaySkipped = true)))
        assertNull(refreshToastMessage(WidgetRefreshResult()))
    }
}
