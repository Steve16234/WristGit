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
    if (error is GitHub.Unauthorized) return str(R.string.s_0228)
    if (error is GitHub.NotFound) return str(R.string.s_0265)
    if (error is ChangeFailure) return error.message.orEmpty().ifBlank { str(R.string.s_0266) }
    if (error is IssueRejected) return error.message.orEmpty().ifBlank { str(R.string.s_0266) }
    return when (error) {
        is UnknownHostException -> str(R.string.s_0267)
        is SocketTimeoutException -> str(R.string.s_0268)
        is ConnectException -> str(R.string.s_0269)
        is SSLException -> str(R.string.s_0270)
        else -> {
            val raw = error.message.orEmpty().trim()
            when {
                raw.isEmpty() -> str(R.string.s_0271)
                raw.startsWith("GitHub HTTP ") -> httpMessage(raw.removePrefix("GitHub HTTP ").toIntOrNull())
                raw.any { it.code in 0x4e00..0x9fff } -> raw
                else -> str(R.string.s_0272)
            }
        }
    }
}

private fun httpMessage(code: Int?): String = when {
    code == 401 -> str(R.string.s_0228)
    code == 403 || code == 429 -> str(R.string.s_0273)
    code == 404 -> str(R.string.s_0265)
    code == 409 -> str(R.string.s_0274)
    code == 422 -> str(R.string.s_0275)
    code != null && code in 500..599 -> str(R.string.s_0276)
    code != null -> str(R.string.s_0277, code)
    else -> str(R.string.s_0271)
}

/** Add a way out when a relay failure is what the user is looking at. */
internal fun errorHint(error: Throwable): String {
    val reason = userMessage(error)
    return if (GitHub.accelerationEnabled && error.message.orEmpty().contains(str(R.string.s_0278)))
        str(R.string.s_0279, reason) else reason
}

/**
 * A write was clearly refused (4xx other than a timeout), so offering a retry
 * cannot duplicate it. Timeouts, disconnects and 5xx stay unconfirmed.
 */
internal fun definiteFailure(error: Throwable): Boolean {
    if (error is ReviewNotSent) return true
    if (error is IssueRejected || error is GitHub.NotFound || error is GitHub.Unauthorized) return true
    val code = (error as? ChangeFailure)?.code ?: return false
    return code in 400..499 && code != 408
}
