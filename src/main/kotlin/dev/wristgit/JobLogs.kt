package dev.wristgit

import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URL

internal fun logPath(repo: String, job: Long, step: Int?): String {
    require(job > 0 && (step == null || step > 0))
    val suffix = if (step == null) "" else "/steps/$step"
    return "${repositoryPath(repo)}/actions/jobs/$job$suffix/logs"
}

internal fun trustedLogUrl(location: String): Boolean = runCatching {
    val uri = URI(location)
    uri.scheme == "https" && uri.rawUserInfo == null && uri.port in setOf(-1, 443) &&
        uri.fragment == null && isLogHost(uri.host.orEmpty())
}.getOrDefault(false)

internal data class JobLog(val text: String, val clipped: Boolean)

/** GitHub answered but refused or could not serve the log; do not retry on another route. */
private class LogRejected(message: String) : IOException(message)

private val ansi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
private val timePrefix = Regex("(?m)^\\d{4}-\\d\\d-\\d\\dT(\\d\\d:\\d\\d:\\d\\d)(?:\\.\\d+)?Z ")

// Keep the tail, where compiler errors and the final exit status usually appear.
internal fun readLog(input: InputStream, capacity: Int = 128 * 1024): JobLog {
    val bytes = ByteArray(capacity)
    var total = 0
    while (true) {
        val offset = total % capacity
        val count = input.read(bytes, offset, capacity - offset)
        if (count < 0) break
        total += count
        if (total > 12 * 1024 * 1024) throw LogRejected(str(R.string.s_0308))
    }
    val start = total % capacity
    val clipped = total > capacity
    val raw = if (clipped) bytes.copyOfRange(start, capacity) + bytes.copyOfRange(0, start)
        else bytes.copyOf(total)
    val text = raw.decodeToString().removePrefix("\uFEFF").replace("\r\n", "\n")
        .replace('\r', '\n').replace(ansi, "").replace(timePrefix, "$1 ")
    return JobLog(text, clipped)
}

internal fun fetchJobLog(route: RelayState, path: String, token: String): JobLog {
    if (!route.enabled || route.config == null) return requestJobLog(path, token, route::open)
    var failure: IOException? = null
    for (candidate in GitHub.routePlan("api.github.com", retryable = true)) {
        try {
            val log = requestJobLog(path, token) { url -> route.open(url, candidate) }
            GitHub.recordRoute("api.github.com", candidate, true)
            return log
        } catch (e: LogRejected) {
            GitHub.recordRoute("api.github.com", candidate, true)
            throw e
        } catch (e: IOException) {
            GitHub.recordRoute("api.github.com", candidate, false)
            failure = e
        }
    }
    throw failure ?: IOException(str(R.string.s_0309))
}

internal fun requestJobLog(path: String, token: String, open: (URL) -> RoutedConnection): JobLog {
    val location = open(URL("https://api.github.com$path")).use { handle ->
        with(handle.connection) {
            connectTimeout = 9000
            readTimeout = 15000
            useCaches = false
            instanceFollowRedirects = false
            setRequestProperty("User-Agent", "WristGit")
            setRequestProperty("Accept", "application/vnd.github+json")
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            when (responseCode) {
                200 -> return inputStream.use { readLog(it) }
                302 -> getHeaderField("Location") ?: throw LogRejected(str(R.string.s_0310))
                401, 403 -> throw LogRejected(str(R.string.s_0311))
                404, 410 -> throw LogRejected(str(R.string.s_0312))
                else -> throw LogRejected(str(R.string.s_0309))
            }
        }
    }
    if (!trustedLogUrl(location)) throw LogRejected(str(R.string.s_0313))
    // Signed storage links are short lived. Do not forward the GitHub token or follow further redirects.
    val handle = try {
        open(URL(location))
    } catch (_: IOException) {
        throw IOException(str(R.string.s_0314))
    }
    return handle.use {
        val download = handle.connection
        try {
            download.instanceFollowRedirects = false
            download.useCaches = false
            download.connectTimeout = 9000
            download.readTimeout = 15000
            if (download.responseCode != 200) throw IOException(str(R.string.s_0315))
            download.inputStream.use { stream -> readLog(stream) }
        } catch (error: LogRejected) {
            throw error
        } catch (error: IOException) {
            // Never display the signed storage URL embedded in transport exceptions.
            throw IOException(handle.relayFailure ?: str(R.string.s_0316))
        }
    }
}
