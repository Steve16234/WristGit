package dev.wristgit

import android.annotation.TargetApi
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.Executor
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** A newer GitHub release with its downloadable APK asset. */
internal data class UpdateInfo(
    val version: String,
    val title: String,
    val notes: String,
    val assetName: String,
    val assetUrl: String,
    val assetSize: Long
)

/** Numeric components of a version such as "v0.5.0" or "0.4.0-builtin"; suffixes are ignored. */
internal fun versionParts(value: String): List<Int>? {
    val clean = value.trim().removePrefix("v").removePrefix("V")
    if (clean.isEmpty()) return null
    val core = clean.substringBefore('-').substringBefore('+').substringBefore(' ')
    if (core.isEmpty()) return null
    val parts = core.split('.').map { part -> part.toIntOrNull() ?: return null }
    return parts.takeIf { it.isNotEmpty() && it.all { part -> part >= 0 } }
}

/** Compares two versions numerically; null when either cannot be parsed. */
internal fun compareVersions(left: String, right: String): Int? {
    val a = versionParts(left) ?: return null
    val b = versionParts(right) ?: return null
    for (i in 0 until maxOf(a.size, b.size)) {
        val x = a.getOrElse(i) { 0 }
        val y = b.getOrElse(i) { 0 }
        if (x != y) return x.compareTo(y)
    }
    return 0
}

/** True only when [latest] is a strictly newer version than [current]. */
internal fun isNewerVersion(latest: String, current: String): Boolean =
    (compareVersions(latest, current) ?: 0) > 0

private const val NOTES_LIMIT = 1200

/**
 * Update file server shipped with WristGit: the same host as the relay on a separate
 * port. It serves the release APKs CI uploads; the client pins its certificate and
 * falls back to the GitHub release asset when a download fails.
 */
internal object BuiltInUpdate {
    const val HOST = "154.222.27.191"
    const val PORT = 14313
    private const val FINGERPRINT = "cb562ad987811d5b8376e3a7161b7cb16342d36f85ceccce757a3c6c58f6de59"

    /** SHA-256 of the update server certificate, or null when this build has none. */
    fun fingerprint(): String? = FINGERPRINT.takeIf { it.matches(Regex("[0-9a-f]{64}")) }

    fun url(version: String): String? {
        val clean = version.trim()
        if (!clean.matches(Regex("[0-9A-Za-z][0-9A-Za-z._-]{0,63}"))) return null
        return "https://$HOST:$PORT/update/WristGit-$clean.apk"
    }
}

/** One place to fetch the update APK from; [pinned] means the built-in update server. */
internal data class UpdateSource(val url: String, val pinned: Boolean)

/** Built-in update server first, GitHub Releases as the fallback. */
internal fun updateDownloadSources(info: UpdateInfo): List<UpdateSource> {
    val sources = mutableListOf<UpdateSource>()
    if (BuiltInUpdate.fingerprint() != null) {
        BuiltInUpdate.url(info.version)?.let { sources.add(UpdateSource(it, pinned = true)) }
    }
    if (downloadUrlAllowed(info.assetUrl)) sources.add(UpdateSource(info.assetUrl, pinned = false))
    return sources
}

/**
 * Picks the APK asset from a GitHub release when it is newer than [currentVersion].
 * Drafts, prereleases, and releases without a directly downloadable APK return null.
 */
internal fun latestReleaseUpdate(release: JSONObject, currentVersion: String): UpdateInfo? {
    if (release.optBoolean("draft") || release.optBoolean("prerelease")) return null
    val tag = release.optString("tag_name").trim()
    if (tag.isEmpty() || !isNewerVersion(tag, currentVersion)) return null
    val assets = release.optJSONArray("assets") ?: return null
    var chosen: JSONObject? = null
    for (i in 0 until assets.length()) {
        val asset = assets.optJSONObject(i) ?: continue
        val name = asset.optString("name")
        val url = asset.optString("browser_download_url")
        if (!name.endsWith(".apk", ignoreCase = true)) continue
        if (!downloadUrlAllowed(url)) continue
        chosen = asset
        break
    }
    val asset = chosen ?: return null
    val version = tag.removePrefix("v").removePrefix("V")
    val notes = release.optString("body").trim()
    val limited = if (notes.length > NOTES_LIMIT) notes.take(NOTES_LIMIT).trimEnd() + "\n…" else notes
    return UpdateInfo(
        version = version,
        title = release.optString("name").trim().ifEmpty { str(R.string.update_title, version) },
        notes = limited,
        assetName = asset.optString("name"),
        assetUrl = asset.optString("browser_download_url"),
        assetSize = asset.optLong("size", -1)
    )
}

/**
 * Downloads an update APK into the app's private files directory, through the
 * configured route (the acceleration relay when enabled), and asks the system
 * installer to install it after the user confirms.
 */
internal class UpdateInstaller(private val activity: Activity, private val executor: Executor) {
    private val dir: File get() = File(activity.filesDir, "update")

    fun fileFor(info: UpdateInfo): File =
        File(dir, "WristGit-" + info.version.replace(Regex("[^0-9A-Za-z._-]"), "_") + ".apk")

    /** Download on [executor]; callbacks arrive on that worker thread. */
    fun download(info: UpdateInfo, onProgress: (Long, Long) -> Unit, onResult: (File?, String?) -> Unit) {
        executor.execute {
            val file = fileFor(info)
            val temp = File(dir, file.name + ".part")
            try {
                if (!dir.exists() && !dir.mkdirs()) throw IOException(str(R.string.s_0733))
                dir.listFiles()?.forEach { if (it != file && it != temp) it.delete() }
                if (temp.exists() && !temp.delete()) throw IOException(str(R.string.s_0734))
                val sources = updateDownloadSources(info)
                if (sources.isEmpty()) throw IOException(str(R.string.s_0735))
                var failure: String? = null
                var saved = false
                for (source in sources) {
                    try {
                        val length = fetch(source, temp, info.assetSize, onProgress)
                        if (length <= 0) throw IOException(str(R.string.s_0736))
                        if (info.assetSize > 0 && length != info.assetSize) throw IOException(str(R.string.s_0737))
                        failure = null
                        saved = true
                        break
                    } catch (e: Exception) {
                        failure = userMessage(e)
                        runCatching { if (temp.exists()) temp.delete() }
                    }
                }
                if (!saved) throw IOException(failure ?: str(R.string.s_0738))
                if (file.exists() && !file.delete()) throw IOException(str(R.string.s_0739))
                if (!temp.renameTo(file)) throw IOException(str(R.string.s_0739))
                onResult(file, null)
            } catch (e: Exception) {
                runCatching { if (temp.exists()) temp.delete() }
                onResult(null, userMessage(e))
            }
        }
    }

    /** Try one source; a failure leaves no partial file behind for the next source. */
    private fun fetch(source: UpdateSource, temp: File, expected: Long,
                      onProgress: (Long, Long) -> Unit): Long {
        if (source.pinned) {
            val pin = BuiltInUpdate.fingerprint() ?: throw IOException(str(R.string.s_0740))
            val connection = pinnedConnection(source.url, pin)
            try {
                return stream(connection, temp, expected, onProgress)
            } finally {
                connection.disconnect()
            }
        }
        openDownload(source.url, "").use { response ->
            return stream(response.connection, temp, expected, onProgress)
        }
    }

    private fun stream(connection: HttpURLConnection, temp: File, expected: Long,
                       onProgress: (Long, Long) -> Unit): Long {
        val code = connection.responseCode
        if (code != 200) throw IOException(downloadError(code))
        val total = connection.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: expected
        var done = 0L
        var last = 0L
        connection.inputStream.use { input ->
            FileOutputStream(temp).use { output ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    done += count
                    val now = System.currentTimeMillis()
                    if (now - last >= 200) {
                        last = now
                        onProgress(done, total)
                    }
                }
                output.flush()
            }
        }
        onProgress(done, total)
        return done
    }

    /** HTTPS to the fixed update host with the pinned certificate as the only trust anchor. */
    private fun pinnedConnection(url: String, pinHex: String): HttpsURLConnection {
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri == null || uri.scheme != "https" || uri.host != BuiltInUpdate.HOST ||
            uri.port != BuiltInUpdate.PORT || uri.rawUserInfo != null) {
            throw IOException(str(R.string.s_0741))
        }
        val expected = pinHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                throw CertificateException(str(R.string.s_0551))
            }
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val certificate = chain.firstOrNull() ?: throw CertificateException(str(R.string.s_0742))
                certificate.checkValidity()
                val actual = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
                if (!MessageDigest.isEqual(actual, expected)) {
                    throw CertificateException(str(R.string.s_0743))
                }
            }
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        val connection = URL(url).openConnection() as HttpsURLConnection
        connection.sslSocketFactory = LegacyTls.modernProtocols(context.socketFactory)
        // The pinned certificate authenticates the server; the host is a fixed IP literal.
        connection.hostnameVerifier = HostnameVerifier { _, _ -> true }
        connection.connectTimeout = 9000
        connection.readTimeout = 20000
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", "WristGit/0.6.4")
        return connection
    }

    /**
     * Commits a package-installer session. The system always asks the user to confirm.
     * [onFinished] receives true once the session was committed, false when the user
     * must fix a permission or the install could not start.
     */
    fun install(file: File, onMessage: (String) -> Unit, onFinished: (Boolean) -> Unit) {
        if (!file.exists() || file.length() <= 0) {
            onMessage(str(R.string.s_0744))
            onFinished(false)
            return
        }
        if (Build.VERSION.SDK_INT < 21) {
            installLegacy(file, onMessage, onFinished)
            return
        }
        installWithSession(file, onMessage, onFinished)
    }

    @TargetApi(21)
    private fun installWithSession(file: File, onMessage: (String) -> Unit, onFinished: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            onMessage(str(R.string.s_0745))
            runCatching {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.packageName)))
            }
            onFinished(false)
            return
        }
        val installer = activity.packageManager.packageInstaller
        val sessionId = try {
            installer.createSession(PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setSize(file.length()) })
        } catch (e: Exception) {
            onMessage(str(R.string.s_0746, (userMessage(e))))
            onFinished(false)
            return
        }
        executor.execute {
            try {
                installer.openSession(sessionId).use { session ->
                    session.openWrite("base.apk", 0, file.length()).use { output ->
                        FileInputStream(file).use { input -> input.copyTo(output) }
                        session.fsync(output)
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val pending = PendingIntent.getBroadcast(activity, sessionId,
                        Intent(activity, UpdateInstallReceiver::class.java), flags)
                    session.commit(pending.intentSender)
                }
                onMessage(str(R.string.s_0385))
                onFinished(true)
            } catch (e: Exception) {
                runCatching { installer.abandonSession(sessionId) }
                onMessage(str(R.string.s_0747, (userMessage(e))))
                onFinished(false)
            }
        }
    }

    /**
     * Android 4.4 has no PackageInstaller session API. Copy the APK into the shared Download
     * folder, where the system installer can read it (WRITE_EXTERNAL_STORAGE is granted at
     * install time on API 19-22), then open it with the package viewer.
     * Delete once minSdk >= 21.
     */
    private fun installLegacy(file: File, onMessage: (String) -> Unit, onFinished: (Boolean) -> Unit) {
        executor.execute {
            try {
                val folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!folder.exists() && !folder.mkdirs()) throw IOException(str(R.string.s_0580))
                val target = File(folder, file.name)
                file.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
                activity.runOnUiThread {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW)
                            .setDataAndType(Uri.fromFile(target), "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        activity.startActivity(intent)
                        onMessage(str(R.string.s_0385))
                        onFinished(true)
                    } catch (e: Exception) {
                        onMessage(str(R.string.s_0747, (userMessage(e))))
                        onFinished(false)
                    }
                }
            } catch (e: Exception) {
                onMessage(str(R.string.s_0747, (userMessage(e))))
                onFinished(false)
            }
        }
    }
}
