package dev.wristgit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import java.util.concurrent.Executor

internal const val AVATAR_HOST = "avatars.githubusercontent.com"
private const val AVATAR_MAX_BYTES = 512 * 1024
private const val AVATAR_MIN_SIZE = 32
private const val AVATAR_MAX_SIZE = 512

/**
 * Validate a GitHub avatar URL and ask the CDN for the size the watch needs.
 * Only the public avatar host is accepted; avatars never carry a GitHub token.
 */
internal fun avatarRequestUrl(avatarUrl: String, size: Int = 128): String? {
    val raw = avatarUrl.trim()
    if (raw.isEmpty() || size !in AVATAR_MIN_SIZE..AVATAR_MAX_SIZE) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    if (uri.host?.lowercase() != AVATAR_HOST) return null
    if (uri.rawUserInfo != null || uri.fragment != null) return null
    if (uri.port != -1 && uri.port != 443) return null
    val base = raw.substringBefore('#')
    val path = base.substringBefore('?')
    val query = base.substringAfter('?', "").split('&')
        .filter { it.isNotEmpty() && !it.startsWith("s=", ignoreCase = true) }
    return path + "?" + (query + "s=$size").joinToString("&")
}

/** Public avatar URL for a login, used when the API response has no avatar_url. */
internal fun avatarForLogin(login: String, size: Int = 128): String? {
    val name = login.trim()
    if (!name.matches(Regex("[A-Za-z0-9-]{1,39}"))) return null
    if (size !in AVATAR_MIN_SIZE..AVATAR_MAX_SIZE) return null
    return "https://$AVATAR_HOST/$name?s=$size"
}

/**
 * Fetches public GitHub avatars from the avatar CDN through the configured route
 * (the acceleration relay when enabled). The request never carries a GitHub token.
 * Failures keep the placeholder letter.
 */
internal object Avatars {
    private val cache = LruCache<String, Bitmap>(16)

    /** Load on [pool]; [onLoaded] is called from the worker thread. */
    fun load(avatarUrl: String, pool: Executor, size: Int = 128, onLoaded: (Bitmap) -> Unit) {
        val request = avatarRequestUrl(avatarUrl, size) ?: return
        cache.get(request)?.let { onLoaded(it); return }
        pool.execute {
            val bitmap = runCatching { fetch(request) }.getOrNull() ?: return@execute
            cache.put(request, bitmap)
            onLoaded(bitmap)
        }
    }

    /**
     * Loads [avatarUrl] into [view]. Cache hits arrive while the page is still being built,
     * before the view is attached, so always post the bitmap to let it land after attach.
     */
    fun bind(view: ImageView, avatarUrl: String, pool: Executor, size: Int = 128) {
        load(avatarUrl, pool, size) { bitmap ->
            view.post { view.setImageBitmap(bitmap) }
        }
    }

    private fun fetch(url: String): Bitmap? {
        val target = URL(url)
        for (route in GitHub.routePlan(target.host, retryable = true)) {
            val handle = try {
                GitHub.open(target, route)
            } catch (_: IOException) {
                GitHub.recordRoute(target.host, route, false)
                continue
            }
            var released = false
            try {
                val connection = handle.connection
                connection.connectTimeout = if (route == Route.DIRECT && GitHub.accelerationEnabled) 4000 else 9000
                connection.readTimeout = 12000
                connection.useCaches = false
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("User-Agent", "WristGit/0.6.4")
                connection.setRequestProperty("Accept", "image/*")
                if (connection.responseCode != 200) { GitHub.recordRoute(target.host, route, true); return null }
                if (!connection.contentType.orEmpty().startsWith("image/")) { GitHub.recordRoute(target.host, route, true); return null }
                val bytes = connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        if (output.size() > AVATAR_MAX_BYTES) return null
                    }
                    output.toByteArray()
                }
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                GitHub.recordRoute(target.host, route, true)
                handle.release()
                released = true
                return bitmap
            } catch (_: IOException) {
                GitHub.recordRoute(target.host, route, false)
            } finally {
                if (!released) runCatching { handle.close() }
            }
        }
        return null
    }
}
