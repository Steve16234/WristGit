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
        if (Build.VERSION.SDK_INT >= 23) {
            activity.requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), STORAGE_REQUEST)
        }
    }

    fun start(file: Download) {
        if (!file.valid()) return toast(str(R.string.s_0252))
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
            if (manager.enqueue(request) < 0) toast(str(R.string.s_0253))
            else toast(str(R.string.s_0254, name))
        } catch (_: SecurityException) {
            toast(str(R.string.s_0255))
        } catch (_: RuntimeException) {
            toast(str(R.string.s_0256))
        }
    }

    fun permissionResult(granted: Boolean) {
        val file = pending
        val relayRequest = pendingRelay
        pending = null
        pendingRelay = null
        when {
            !granted -> toast(str(R.string.s_0257))
            file != null -> start(file)
            relayRequest != null -> relay.start(relayRequest)
        }
    }

    /** Download through the current route: the acceleration relay when it is enabled. */
    fun startRelay(request: RelayDownload) {
        if (!downloadUrlAllowed(request.url)) return toast(str(R.string.s_0258))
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
                    DownloadManager.STATUS_SUCCESSFUL -> str(R.string.s_0259) + bytesLabel(cursor.getLong(done))
                    DownloadManager.STATUS_RUNNING -> str(R.string.s_0260, progress)
                    DownloadManager.STATUS_PAUSED -> str(R.string.s_0261, progress)
                    DownloadManager.STATUS_FAILED -> when (val code = cursor.getInt(reason)) {
                        DownloadManager.ERROR_FILE_ALREADY_EXISTS -> str(R.string.s_0262)
                        DownloadManager.ERROR_INSUFFICIENT_SPACE -> str(R.string.s_0263)
                        else -> str(R.string.s_0264, code)
                    }
                    else -> str(R.string.s_0013)
                }
                records += cursor.getString(title).orEmpty() to label
            }
        }
        // The system lists downloads oldest first; show the latest 30 newest first.
        return (relay.recent() + records.takeLast(30).asReversed()).take(30)
    }
}
