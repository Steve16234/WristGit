package dev.wristgit

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * One short, actionable Chinese message for anything a page can fail with.
 * Raw system/HTTP text is rarely useful on a watch, so unknown errors get a
 * generic hint instead of the exception message.
 */
internal fun userMessage(error: Throwable): String {
    if (error is GitHub.Unauthorized) return "登录已失效，请重新登录"
    if (error is GitHub.NotFound) return "内容不存在或无权访问"
    if (error is ChangeFailure) return error.message.orEmpty().ifBlank { "请求未完成，请稍后重试" }
    if (error is IssueRejected) return error.message.orEmpty().ifBlank { "请求未完成，请稍后重试" }
    return when (error) {
        is UnknownHostException -> "无法连接网络，请检查网络后重试"
        is SocketTimeoutException -> "请求超时，请稍后重试"
        is ConnectException -> "无法连接服务器，请检查网络后重试"
        is SSLException -> "安全连接失败，请检查系统时间或网络"
        else -> {
            val raw = error.message.orEmpty().trim()
            when {
                raw.isEmpty() -> "请求失败，请稍后重试"
                raw.startsWith("GitHub HTTP ") -> httpMessage(raw.removePrefix("GitHub HTTP ").toIntOrNull())
                raw.any { it.code in 0x4e00..0x9fff } -> raw
                else -> "无法完成请求，请检查网络后重试"
            }
        }
    }
}

private fun httpMessage(code: Int?): String = when {
    code == 401 -> "登录已失效，请重新登录"
    code == 403 || code == 429 -> "访问受限，请稍后再试"
    code == 404 -> "内容不存在或无权访问"
    code == 409 -> "内容已变更，请刷新后重试"
    code == 422 -> "请求未通过校验，请检查输入"
    code != null && code in 500..599 -> "GitHub 服务暂时不可用，请稍后重试"
    code != null -> "请求失败（HTTP $code），请稍后重试"
    else -> "请求失败，请稍后重试"
}

/** Add a way out when a relay failure is what the user is looking at. */
internal fun errorHint(error: Throwable): String {
    val reason = userMessage(error)
    return if (GitHub.accelerationEnabled && error.message.orEmpty().contains("线路"))
        "$reason\n可在 设置 → GitHub 加速线路 中切换或关闭" else reason
}

/**
 * A write was clearly refused (4xx other than a timeout), so offering a retry
 * cannot duplicate it. Timeouts, disconnects and 5xx stay unconfirmed.
 */
internal fun definiteFailure(error: Throwable): Boolean {
    if (error is IssueRejected || error is GitHub.NotFound || error is GitHub.Unauthorized) return true
    val code = (error as? ChangeFailure)?.code ?: return false
    return code in 400..499 && code != 408
}
