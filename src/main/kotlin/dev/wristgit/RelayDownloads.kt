package dev.wristgit

import android.app.Activity
import android.content.ContentValues
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** A file downloaded in-app, optionally through the acceleration relay. */
internal data class RelayDownload(
    val name: String,
    val url: String,
    val token: String = "",
    val size: Long = -1
)

/** Build the download for one Actions artifact; null when the API entry is unusable. */
internal fun artifactDownload(item: JSONObject, token: String): RelayDownload? {
    val url = item.optString("archive_download_url")
    if (url.isBlank() || !downloadUrlAllowed(url)) return null
    val name = item.optString("name").ifBlank { "artifact" }
    return RelayDownload(name + ".zip", url, token, item.optLong("size_in_bytes", -1))
}

internal fun downloadError(code: Int): String = when (code) {
    401 -> "登录已失效，请重新登录"
    403 -> "无权下载该文件"
    404 -> "文件不存在或已删除"
    410 -> "文件已过期"
    429 -> "请求过多，请稍后再试"
    else -> "下载失败（HTTP $code）"
}

/** An open download response; closing releases the connection and any relay bridge. */
internal class DownloadResponse(
    val connection: HttpURLConnection,
    private val handle: RoutedConnection
) : Closeable {
    override fun close() = handle.close()
}

/**
 * Opens [url] for a download, following up to five redirects. Every hop must be an
 * allowed GitHub host; the token is sent only to api.github.com on the first request
 * and is dropped after a redirect. When acceleration is enabled each hop prefers a
 * direct connection and falls back to the relay on transport failure. The caller
 * checks the final status code.
 */
internal fun openDownload(url: String, token: String): DownloadResponse {
    var current = url
    var bearer = token
    for (hop in 0..5) {
        if (!downloadUrlAllowed(current)) throw IOException("下载地址不受支持")
        val (handle, code) = openDownloadHop(current, bearer)
        if (code in setOf(301, 302, 303, 307, 308)) {
            val next: String
            try {
                val location = handle.connection.getHeaderField("Location") ?: throw IOException("下载地址无效")
                next = try { URL(URL(current), location).toString() } catch (_: Exception) {
                    throw IOException("下载地址无效")
                }
                if (hop == 5) throw IOException("重定向次数过多")
                if (!downloadUrlAllowed(next)) throw IOException("下载地址不受支持")
            } finally {
                handle.close()
            }
            current = next
            bearer = ""
            continue
        }
        return DownloadResponse(handle.connection, handle)
    }
    throw IOException("重定向次数过多")
}

private fun openDownloadHop(url: String, bearer: String): Pair<RoutedConnection, Int> {
    val target = URL(url)
    var failure: IOException? = null
    for (route in GitHub.routePlan(target.host, retryable = true)) {
        val handle = try {
            GitHub.open(target, route)
        } catch (e: IOException) {
            GitHub.recordRoute(target.host, route, false)
            failure = e
            continue
        }
        try {
            val connection = handle.connection
            connection.connectTimeout = if (route == Route.DIRECT && GitHub.accelerationEnabled) 4000 else 9000
            connection.readTimeout = 20000
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "WristGit/0.6.4")
            if (target.host == "api.github.com" && bearer.isNotEmpty()) {
                connection.setRequestProperty("Authorization", "Bearer $bearer")
                connection.setRequestProperty("Accept", "application/vnd.github+json")
            } else {
                connection.setRequestProperty("Accept", "*/*")
            }
            val code = connection.responseCode
            GitHub.recordRoute(target.host, route, true)
            return handle to code
        } catch (e: IOException) {
            val reason = handle.relayFailure
            handle.close()
            GitHub.recordRoute(target.host, route, false)
            failure = if (reason != null) IOException(reason, e) else e
        }
    }
    throw failure ?: IOException("下载失败，请稍后重试")
}

/**
 * Streams public GitHub downloads into the shared Download folder. When the
 * acceleration relay is enabled every hop uses the same route as the API; the
 * GitHub token is sent to api.github.com on the first request only and is never
 * forwarded after a redirect.
 */
internal class RelayDownloader(private val activity: Activity) {
    private class Task(val name: String, val size: Long) {
        @Volatile var state = "排队中"
        @Volatile var done = 0L
        @Volatile var total = -1L
        @Volatile var error: String? = null
    }

    private interface Target {
        fun write(input: InputStream, onRead: (Long) -> Unit)
        fun finish()
        fun abort()
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val tasks = java.util.Collections.synchronizedList(mutableListOf<Task>())

    fun active(): Boolean = synchronized(tasks) {
        tasks.any { it.state == "排队中" || it.state == "下载中" }
    }

    fun shutdown() {
        executor.shutdownNow()
    }

    fun recent(): List<Pair<String, String>> = synchronized(tasks) {
        val route = if (GitHub.accelerationEnabled) "加速模式" else "应用内下载"
        tasks.take(30).map { task ->
            val label = when {
                task.error != null -> "$route · 下载失败：${task.error}"
                task.state == "已保存" -> "$route · 已保存 · ${bytesLabel(task.done)}"
                task.state == "下载中" -> {
                    val total = if (task.total > 0) " / ${bytesLabel(task.total)}" else ""
                    "$route · 下载中 · ${bytesLabel(task.done)}$total"
                }
                else -> "$route · ${task.state}"
            }
            task.name to label
        }
    }

    fun start(request: RelayDownload) {
        val name = Download(request.name, request.url, request.size).filename()
        val task = Task(name, request.size)
        tasks.add(0, task)
        executor.execute { run(task, request) }
    }

    private fun run(task: Task, request: RelayDownload) {
        var target: Target? = null
        try {
            task.state = "下载中"
            openDownload(request.url, request.token).use { response ->
                val connection = response.connection
                val code = connection.responseCode
                if (code != 200) throw IOException(downloadError(code))
                val length = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1
                task.total = length.takeIf { it > 0 } ?: request.size
                target = openTarget(task.name, connection.contentType)
                val sink = target!!
                connection.inputStream.use { input -> sink.write(input) { task.done += it } }
                sink.finish()
            }
            if (task.total > 0) task.done = task.total
            task.state = "已保存"
            toast("已保存 · ${task.name}")
        } catch (e: Exception) {
            runCatching { target?.abort() }
            task.error = userMessage(e)
            task.state = "下载失败"
            toast("下载失败：${task.name}")
        }
    }

    private fun openTarget(name: String, contentType: String?): Target {
        val mime = contentType?.substringBefore(';')?.trim()
            ?.takeIf { it.isNotEmpty() && it != "application/octet-stream" } ?: mimeOf(name)
        return if (Build.VERSION.SDK_INT >= 29) mediaStoreTarget(name, mime) else fileTarget(name, mime)
    }

    private fun mediaStoreTarget(name: String, mime: String): Target {
        val resolver = activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("无法创建下载文件")
        val output = resolver.openOutputStream(uri) ?: throw IOException("无法创建下载文件")
        return object : Target {
            override fun write(input: InputStream, onRead: (Long) -> Unit) = copy(input, output, onRead)
            override fun finish() {
                output.close()
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            override fun abort() {
                runCatching { output.close() }
                runCatching { resolver.delete(uri, null, null) }
            }
        }
    }

    private fun fileTarget(name: String, mime: String): Target {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("无法访问下载目录")
        var file = File(dir, name)
        if (file.exists()) {
            val base = name.substringBeforeLast('.', name)
            val extension = if ('.' in name) "." + name.substringAfterLast('.') else ""
            var index = 1
            while (file.exists()) {
                file = File(dir, "$base ($index)$extension")
                index++
            }
        }
        val output = FileOutputStream(file)
        return object : Target {
            override fun write(input: InputStream, onRead: (Long) -> Unit) = copy(input, output, onRead)
            override fun finish() {
                output.close()
                MediaScannerConnection.scanFile(activity, arrayOf(file.absolutePath), arrayOf(mime), null)
            }
            override fun abort() {
                runCatching { output.close() }
                runCatching { file.delete() }
            }
        }
    }

    private fun copy(input: InputStream, output: OutputStream, onRead: (Long) -> Unit) {
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            onRead(count.toLong())
        }
        output.flush()
    }

    private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        "gz", "tgz" -> "application/gzip"
        "tar" -> "application/x-tar"
        "pdf" -> "application/pdf"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "txt", "md" -> "text/plain"
        else -> "application/octet-stream"
    }

    private fun toast(text: String) {
        activity.runOnUiThread { Toast.makeText(activity, text, Toast.LENGTH_LONG).show() }
    }
}
