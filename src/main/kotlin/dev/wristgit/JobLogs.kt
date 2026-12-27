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

/** The log is not ready yet: its step is still running or the job has not finished. */
internal class LogPending(message: String) : IOException(message)

/** The log page was left or refreshed; stop downloading. */
internal class LogCancelled : IOException("已取消")

/** GitHub answered but refused or could not serve the log; do not retry on another route. */
private class LogRejected(message: String) : IOException(message)

private val ansi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
private val timePrefix = Regex("(?m)^\\d{4}-\\d\\d-\\d\\dT(\\d\\d:\\d\\d:\\d\\d)(?:\\.\\d+)?Z ")

// Keep the tail, where compiler errors and the final exit status usually appear.
internal fun readLog(
    input: InputStream,
    capacity: Int = 128 * 1024,
    clipped: Boolean = false,
    onProgress: ((JobLog) -> Unit)? = null,
    cancelled: () -> Boolean = { false },
    progressInterval: Long = 250_000_000L
): JobLog {
    require(capacity > 0)
    val bytes = ByteArray(capacity)
    var total = 0
    var lastProgress = 0L
    fun snapshot() = JobLog(cleanLog(bytes, total, capacity), clipped || total > capacity)
    while (true) {
        if (cancelled()) throw LogCancelled()
        val offset = total % capacity
        val count = input.read(bytes, offset, capacity - offset)
        if (count < 0) break
        total += count
        if (total > 12 * 1024 * 1024) throw LogRejected("日志超过 12 MB，请分步骤查看")
        if (onProgress != null && total > 0) {
            val now = System.nanoTime()
            if (lastProgress == 0L || now - lastProgress >= progressInterval) {
                lastProgress = now
                onProgress(snapshot())
            }
        }
    }
    return snapshot()
}

private fun cleanLog(bytes: ByteArray, total: Int, capacity: Int): String {
    val start = total % capacity
    val raw = if (total > capacity) bytes.copyOfRange(start, capacity) + bytes.copyOfRange(0, start)
        else bytes.copyOf(total)
    return raw.decodeToString().removePrefix("\uFEFF").replace("\r\n", "\n")
        .replace('\r', '\n').replace(ansi, "").replace(timePrefix, "$1 ")
}

internal fun fetchJobLog(
    route: RelayState, path: String, token: String,
    cancelled: () -> Boolean = { false },
    onProgress: (JobLog) -> Unit = {}
): JobLog {
    if (!route.enabled || route.config == null)
        return requestJobLogStream(path, token, route::open, cancelled = cancelled, onProgress = onProgress)
    var failure: IOException? = null
    for (candidate in GitHub.routePlan("api.github.com", retryable = true)) {
        if (cancelled()) throw LogCancelled()
        try {
            val log = requestJobLogStream(path, token, { url -> route.open(url, candidate) },
                cancelled = cancelled, onProgress = onProgress)
            GitHub.recordRoute("api.github.com", candidate, true)
            return log
        } catch (e: LogCancelled) {
            throw e
        } catch (e: LogPending) {
            GitHub.recordRoute("api.github.com", candidate, true)
            throw e
        } catch (e: LogRejected) {
            GitHub.recordRoute("api.github.com", candidate, true)
            throw e
        } catch (e: IOException) {
            GitHub.recordRoute("api.github.com", candidate, false)
            failure = e
        }
    }
    throw failure ?: IOException("暂时无法读取日志，请稍后重试")
}

internal fun requestJobLog(path: String, token: String, open: (URL) -> RoutedConnection): JobLog =
    requestJobLogStream(path, token, open)

internal fun requestJobLogStream(
    path: String, token: String, open: (URL) -> RoutedConnection,
    capacity: Int = 128 * 1024,
    cancelled: () -> Boolean = { false },
    onProgress: (JobLog) -> Unit = {},
    progressInterval: Long = 250_000_000L
): JobLog {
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
                200 -> return inputStream.use {
                    readLog(it, capacity, false, onProgress, cancelled, progressInterval)
                }
                302 -> getHeaderField("Location") ?: throw LogRejected("未收到日志地址")
                401, 403 -> throw LogRejected("请登录并检查 Actions 读取权限")
                404, 410 -> throw LogPending("日志尚未生成、已过期或无权访问")
                else -> throw LogRejected("暂时无法读取日志，请稍后重试")
            }
        }
    }
    if (!trustedLogUrl(location)) throw LogRejected("无法验证日志下载地址")
    // Signed storage links are short lived. Do not forward the GitHub token or follow further redirects.
    return fetchLogBlob(location, open, capacity, cancelled, onProgress, progressInterval)
}

private fun fetchLogBlob(
    location: String, open: (URL) -> RoutedConnection, capacity: Int,
    cancelled: () -> Boolean, onProgress: (JobLog) -> Unit, progressInterval: Long
): JobLog {
    var handle = openBlob(location, open, null)
    try {
        val first = handle.connection
        val code = try { first.responseCode } catch (error: IOException) {
            throw IOException(handle.relayFailure ?: "日志下载失败，请刷新重试")
        }
        if (code == 404 || code == 410) throw LogPending("日志尚未生成、已过期或无权访问")
        if (code != 200) throw IOException(handle.relayFailure ?: "日志下载失败，请刷新重试")
        // The headers already give the size. Small logs stream from this same response;
        // a large log is closed before its body and only its last window is requested.
        val total = first.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
        if (total > capacity) {
            handle.close()
            val start = total - capacity
            handle = openBlob(location, open, "bytes=$start-${total - 1}")
            val second = handle.connection
            val secondCode = try { second.responseCode } catch (error: IOException) {
                throw IOException(handle.relayFailure ?: "日志下载失败，请刷新重试")
            }
            return when (secondCode) {
                206 -> readBlob(handle, capacity, true, cancelled, onProgress, progressInterval)
                200 -> readBlob(handle, capacity, false, cancelled, onProgress, progressInterval)
                404, 410 -> throw LogPending("日志尚未生成、已过期或无权访问")
                else -> throw IOException(handle.relayFailure ?: "日志下载失败，请刷新重试")
            }
        }
        return readBlob(handle, capacity, false, cancelled, onProgress, progressInterval)
    } finally {
        handle.close()
    }
}

private fun openBlob(location: String, open: (URL) -> RoutedConnection, range: String?): RoutedConnection {
    val handle = try {
        open(URL(location))
    } catch (_: IOException) {
        throw IOException("无法建立日志连接，请检查网络和线路配置")
    }
    try {
        val download = handle.connection
        download.instanceFollowRedirects = false
        download.useCaches = false
        download.connectTimeout = 9000
        download.readTimeout = 15000
        download.setRequestProperty("Accept-Encoding", "identity")
        if (range != null) download.setRequestProperty("Range", range)
    } catch (error: Exception) {
        handle.close()
        throw error
    }
    return handle
}

private fun readBlob(
    handle: RoutedConnection, capacity: Int, clipped: Boolean,
    cancelled: () -> Boolean, onProgress: (JobLog) -> Unit, progressInterval: Long
): JobLog {
    return try {
        handle.connection.inputStream.use { stream ->
            readLog(stream, capacity, clipped, onProgress, cancelled, progressInterval)
        }
    } catch (error: LogRejected) {
        throw error
    } catch (error: LogCancelled) {
        throw error
    } catch (error: IOException) {
        // Never display the signed storage URL embedded in transport exceptions.
        throw IOException(handle.relayFailure ?: "日志下载失败，请刷新重试")
    }
}
