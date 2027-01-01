package com.kkabi.statuswidget

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URL

/**
 * 위젯 `↑` 원격 업데이트 버튼이 호출하는 `POST {Worker}/widget/update-apply` 클라이언트.
 *
 * kkabi-remote-web `main` `75ed432`(PR #107) 계약:
 * - `POST /widget/update-apply` · 헤더 `Authorization: Bearer <RELAY_TOKEN>` · 본문 `{}` 1회
 * - `202` → 요청 접수 · `429 { retry_after_sec }` → 쿨다운 안내 · `401` → 인증 실패(RELAY_TOKEN 확인)
 * - `METRICS_READ_TOKEN`(읽기 토큰)으로는 인증되지 않으므로 별도 `RELAY_TOKEN`(원격 업데이트 토큰)만 쓴다.
 *   비어 있으면 요청을 보내지 않고 설정 안내를 돌려준다.
 * - 토큰·URL 원문은 로그·오류 메시지에 남기지 않는다. 안드로이드 의존성이 없어 JVM 단위 테스트로 그대로 검증한다.
 */

/** HTTP 응답 — 상태 코드·본문·`Retry-After` 헤더. */
internal data class UpdateHttpResponse(
    val code: Int,
    val body: String = "",
    val retryAfterHeader: String? = null,
)

/** 원격 업데이트 요청 1건 — 경로·메서드·본문(`{}`)·헤더가 고정이다. */
internal data class UpdateRequest(
    val url: String,
    val token: String,
    val method: String = "POST",
    val body: String = WidgetUpdateClient.UPDATE_APPLY_BODY,
) {
    val headers: Map<String, String>
        get() = mapOf(
            "Authorization" to "Bearer $token",
            "Content-Type" to "application/json",
            "Accept" to "application/json",
        )
}

/** 원격 업데이트 요청 1회의 결과 — [message] 를 그대로 Toast 로 보여 준다. */
internal data class UpdateOutcome(
    val ok: Boolean,
    val message: String,
    val httpCode: Int? = null,
    val needsToken: Boolean = false,
)

/**
 * `POST /widget/update-apply` 1회 실행.
 * [send] 는 실제 HTTP 전송을 대신하며 기본값은 [httpPost] 다(테스트에서는 가짜 전송을 주입한다).
 */
internal class WidgetUpdateClient(
    private val send: (UpdateRequest) -> UpdateHttpResponse = { request -> httpPost(request, TIMEOUT_MS) },
) {

    /** [metricsUrl] 은 저장된 Worker 주소(정규화된 `/metrics` URL)다. [relayToken] 은 `RELAY_TOKEN` 원문. */
    fun apply(metricsUrl: String, relayToken: String): UpdateOutcome {
        val token = relayToken.trim()
        if (token.isEmpty()) {
            return UpdateOutcome(ok = false, message = MSG_NO_TOKEN, needsToken = true)
        }
        val url = updateApplyUrl(metricsUrl)
            ?: return UpdateOutcome(ok = false, message = MSG_NO_URL)
        val request = UpdateRequest(url = url, token = token)
        return try {
            val response = send(request)
            evaluateUpdateResponse(response.code, response.body, response.retryAfterHeader)
        } catch (e: UnknownHostException) {
            UpdateOutcome(ok = false, message = MSG_DNS)
        } catch (e: SocketTimeoutException) {
            UpdateOutcome(ok = false, message = MSG_TIMEOUT)
        } catch (e: IOException) {
            UpdateOutcome(ok = false, message = MSG_NETWORK)
        } catch (e: Exception) {
            UpdateOutcome(ok = false, message = MSG_FAILED)
        }
    }

    companion object {
        const val HTTP_ACCEPTED = 202
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val TIMEOUT_MS = 8_000
        const val UPDATE_APPLY_BODY = "{}"
        const val UPDATE_APPLY_PATH = "/widget/update-apply"

        /** `202` 응답 — S21 이 최대 60초 안에 반영한다. */
        const val MSG_UPDATE_QUEUED = "S21 업데이트 요청 완료 (최대 60초 내 반영)"

        /** `401` 응답 — 읽기 토큰이 아니라 `RELAY_TOKEN` 이 필요하다. */
        const val MSG_UNAUTHORIZED = "인증 실패 — RELAY_TOKEN을 확인하세요"

        /** `429` 응답에 `retry_after_sec` 가 없을 때의 고정 문구. */
        const val MSG_TOO_MANY = "요청이 너무 많습니다(HTTP 429) — 잠시 후 다시 시도하세요"

        /** 쿨다운 안내 — 남은 초를 함께 보여 준다. */
        fun cooldownMessage(retryAfterSec: Int): String =
            "잠시 후 다시 시도하세요 (${retryAfterSec}초 쿨다운)"

        const val MSG_NO_TOKEN = "원격 업데이트 토큰이 비어 있습니다 — 앱에서 RELAY_TOKEN을 입력하세요"
        const val MSG_NO_URL = "Worker 주소를 먼저 입력하세요"
        const val MSG_DNS = "일시적 DNS 지연 — 잠시 후 다시 시도하세요"
        const val MSG_TIMEOUT = "연결 시간 초과 — 잠시 후 다시 시도하세요"
        const val MSG_NETWORK = "네트워크 오류 — 연결을 확인하세요"
        const val MSG_FAILED = "요청에 실패했습니다"
    }
}

/**
 * 저장된 Worker 주소(`https://host/basePath/metrics`)를 원격 업데이트 경로로 바꾼다.
 * 예: `https://xxx.workers.dev/metrics` → `https://xxx.workers.dev/widget/update-apply`
 *     `https://xxx.workers.dev/relay/metrics` → `https://xxx.workers.dev/relay/widget/update-apply`
 * 주소가 비었거나 형식이 틀리면 null.
 */
fun updateApplyUrl(metricsUrl: String): String? {
    val normalized = normalizeMetricsUrl(metricsUrl) ?: return null
    val base = normalized.removeSuffix("/metrics")
    return "$base${WidgetUpdateClient.UPDATE_APPLY_PATH}"
}

/** 실제 `HttpURLConnection` POST — connect/read timeout 각 [timeoutMs]. */
internal fun httpPost(request: UpdateRequest, timeoutMs: Int = WidgetUpdateClient.TIMEOUT_MS): UpdateHttpResponse {
    var connection: HttpURLConnection? = null
    try {
        connection = (URL(request.url).openConnection() as HttpURLConnection).apply {
            requestMethod = request.method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            useCaches = false
            instanceFollowRedirects = false
            doOutput = true
            for ((name, value) in request.headers) setRequestProperty(name, value)
        }
        val payload = request.body.toByteArray(Charsets.UTF_8)
        connection.setFixedLengthStreamingMode(payload.size)
        connection.outputStream.use { it.write(payload) }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        return UpdateHttpResponse(code, body, connection.getHeaderField("Retry-After"))
    } finally {
        connection?.disconnect()
    }
}

/** 응답 코드·본문 → 결과 문구. 서버 원문(예외·HTML·JSON 문자열)은 그대로 노출하지 않는다. */
internal fun evaluateUpdateResponse(
    code: Int,
    body: String? = null,
    retryAfterHeader: String? = null,
): UpdateOutcome = when (code) {
    WidgetUpdateClient.HTTP_ACCEPTED ->
        UpdateOutcome(ok = true, message = WidgetUpdateClient.MSG_UPDATE_QUEUED, httpCode = code)
    WidgetUpdateClient.HTTP_UNAUTHORIZED ->
        UpdateOutcome(ok = false, message = WidgetUpdateClient.MSG_UNAUTHORIZED, httpCode = code)
    WidgetUpdateClient.HTTP_TOO_MANY_REQUESTS -> {
        val retryAfterSec = parseRetryAfterSec(body, retryAfterHeader)
        val message = if (retryAfterSec != null) {
            WidgetUpdateClient.cooldownMessage(retryAfterSec)
        } else {
            WidgetUpdateClient.MSG_TOO_MANY
        }
        UpdateOutcome(ok = false, message = message, httpCode = code)
    }
    400 -> UpdateOutcome(ok = false, message = "요청 형식 오류(HTTP 400)", httpCode = code)
    405 -> UpdateOutcome(ok = false, message = "허용되지 않는 요청(HTTP 405)", httpCode = code)
    in 500..599 -> UpdateOutcome(ok = false, message = "Worker 오류(HTTP $code) — 잠시 후 다시 시도하세요", httpCode = code)
    else -> UpdateOutcome(ok = false, message = "요청 실패(HTTP $code)", httpCode = code)
}

/**
 * `429` 응답의 남은 쿨다운 초 — 본문 JSON `retry_after_sec`(정수) 우선, 없으면 `Retry-After` 헤더.
 * 해석할 수 없으면 null.
 */
internal fun parseRetryAfterSec(body: String?, retryAfterHeader: String?): Int? {
    val text = body?.trim().orEmpty()
    if (text.isNotEmpty()) {
        val fromBody = try {
            val json = JSONObject(text)
            if (json.has("retry_after_sec") && !json.isNull("retry_after_sec")) {
                json.optInt("retry_after_sec", -1).takeIf { it > 0 }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
        if (fromBody != null) return fromBody
    }
    return retryAfterHeader?.trim()?.toIntOrNull()?.takeIf { it > 0 }
}
