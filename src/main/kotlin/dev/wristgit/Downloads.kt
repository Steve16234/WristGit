package dev.wristgit

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.widget.Toast

internal const val STORAGE_REQUEST = 108

internal class Downloads(private val activity: Activity, state: Bundle?) {
    private val manager get() = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val relay = RelayDownloader(activity)
    private var pending = state?.getString("download.url")?.let {
        Download(state.getString("download.name").orEmpty(), it)
    }
    private var pendingRelay: RelayDownload? = null

    fun save(state: Bundle) {
        pending?.let {
            state.putString("download.name", it.name)
            state.putString("download.url", it.url)
        }
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private fun needsStorage(): Boolean = Build.VERSION.SDK_INT in 23..28 &&
        activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    private fun requestStorage() {
        activity.requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), STORAGE_REQUEST)
    }

    fun start(file: Download) {
        if (!file.valid()) return toast("仅支持公开的 GitHub 文件下载")
        if (needsStorage()) {
            pending = file
            requestStorage()
            return
        }
        try {
            val name = file.filename()
            val request = DownloadManager.Request(Uri.parse(file.url))
                .setTitle(name)
                .setDescription(activity.getString(R.string.app_name))
                .addRequestHeader("User-Agent", "WristGit")
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            if (manager.enqueue(request) < 0) toast("无法创建下载任务")
            else toast("已加入系统下载 · $name")
        } catch (_: SecurityException) {
            toast("没有下载权限，请检查系统设置")
        } catch (_: RuntimeException) {
            toast("无法下载，请检查系统下载管理器和存储空间")
        }
    }

    fun permissionResult(granted: Boolean) {
        val file = pending
        val relayRequest = pendingRelay
        pending = null
        pendingRelay = null
        when {
            !granted -> toast("未获得写入下载目录的权限")
            file != null -> start(file)
            relayRequest != null -> relay.start(relayRequest)
        }
    }

    /** Download through the current route: the acceleration relay when it is enabled. */
    fun startRelay(request: RelayDownload) {
        if (!downloadUrlAllowed(request.url)) return toast("仅支持公开的 GitHub 下载地址")
        if (needsStorage()) {
            pendingRelay = request
            requestStorage()
            return
        }
        relay.start(request)
    }

    /** True while an in-app (relay) download is queued or running. */
    fun active(): Boolean = relay.active()

    fun shutdown() = relay.shutdown()

    fun recent(): List<Pair<String, String>> {
        val records = mutableListOf<Pair<String, String>>()
        manager.query(DownloadManager.Query())?.use { cursor ->
            val title = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
            val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val reason = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            val done = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val total = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            while (cursor.moveToNext()) {
                val progress = listOf(cursor.getLong(done), cursor.getLong(total))
                    .filter { it >= 0 }.joinToString(" / ") { bytesLabel(it) }
                val label = when (cursor.getInt(status)) {
                    DownloadManager.STATUS_SUCCESSFUL -> "已保存 · " + bytesLabel(cursor.getLong(done))
                    DownloadManager.STATUS_RUNNING -> "下载中 · $progress"
                    DownloadManager.STATUS_PAUSED -> "已暂停 · $progress"
                    DownloadManager.STATUS_FAILED -> when (val code = cursor.getInt(reason)) {
                        DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "同名文件已存在"
                        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "存储空间不足"
                        else -> "下载失败 · $code"
                    }
                    else -> "排队中"
                }
                records += cursor.getString(title).orEmpty() to label
            }
        }
        // The system lists downloads oldest first; show the latest 30 newest first.
        return (relay.recent() + records.takeLast(30).asReversed()).take(30)
    }
}
