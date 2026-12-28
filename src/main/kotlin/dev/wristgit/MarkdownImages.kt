package dev.wristgit

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import io.noties.markwon.image.ImageItem
import io.noties.markwon.image.SchemeHandler
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

private const val MAX_IMAGE_BYTES = 3 * 1024 * 1024
private const val MAX_IMAGE_REDIRECTS = 4
private const val IMAGE_USER_AGENT = "WristGit/0.6.7"
private const val IMAGE_CACHE_BYTES = 6 * 1024 * 1024

/** Decoded images stay in memory so reopening a preview does not download them again. */
private val imageCache = WeightedLruCache<String, Bitmap>(IMAGE_CACHE_BYTES) { it.byteCount }

private val ipv4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

/** Daemon pool shared by Markwon image plugins; never creates a thread pool per preview. */
internal val markdownImagePool: ExecutorService by lazy {
    Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "wristgit-md-image").apply { isDaemon = true }
    }
}

/** Rejects loopback, local names and bare IP literals so markdown images cannot probe local hosts. */
internal fun imageHostAllowed(host: String): Boolean {
    if (host.isEmpty() || host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return false
    if (host.startsWith("[") || host.contains(':') || ipv4.matches(host)) return false
    return host.contains('.')
}

private val githubWebPath = Regex("^/([^/]+)/([^/]+)/(?:raw|blob)/(.+)$")

/** GitHub READMEs often reference repo files with site-relative paths such as /owner/repo/raw/main/a.png. */
private fun rewriteGithubWebPath(base: String?, value: String): String? {
    if (base == null || !value.startsWith("/") || value.startsWith("//")) return null
    val baseHost = runCatching { URI(base).host?.lowercase() }.getOrNull()
    if (baseHost !in setOf("raw.githubusercontent.com", "github.com")) return null
    val path = value.substringBefore('?').substringBefore('#')
    val match = githubWebPath.matchEntire(path) ?: return null
    val query = value.substringAfter('?', "").takeIf { '?' in value }?.let { "?$it" }.orEmpty()
    val rest = match.groupValues[3]
    return "https://raw.githubusercontent.com/${match.groupValues[1]}/${match.groupValues[2]}/$rest$query"
}

/**
 * Resolves a markdown image destination against [base] and keeps only HTTPS URLs.
 * GitHub blob/raw page URLs and site-relative repo paths are rewritten to raw.githubusercontent.com.
 */
internal fun markdownImageUrl(base: String?, destination: String): String? {
    val trimmed = destination.trim()
    if (trimmed.isEmpty()) return null
    val value = (rewriteGithubWebPath(base, trimmed) ?: trimmed).replace(" ", "%20")
    val parsed = try { URI(value) } catch (_: Exception) { return null }
    val resolved = try {
        if (parsed.isAbsolute) parsed else if (base != null) URI(base).resolve(parsed) else return null
    } catch (_: Exception) {
        return null
    }
    if (!resolved.scheme.equals("https", ignoreCase = true)) return null
    if (resolved.rawUserInfo != null) return null
    if (resolved.port != -1 && resolved.port != 443) return null
    val host = resolved.host?.lowercase() ?: return null
    if (!imageHostAllowed(host)) return null
    val rawPath = resolved.rawPath ?: return null
    if (rawPath.isEmpty()) return null
    val query = resolved.rawQuery
    if (host == "github.com") {
        val parts = rawPath.trimStart('/').split('/')
        if (parts.size >= 5 && parts[0].isNotEmpty() && parts[1].isNotEmpty() &&
            (parts[2] == "blob" || parts[2] == "raw") && parts[3].isNotEmpty()) {
            val path = "/" + parts[0] + "/" + parts[1] + "/" + parts.drop(3).joinToString("/")
            return "https://raw.githubusercontent.com$path" + (query?.let { "?$it" } ?: "")
        }
    }
    return resolved.toASCIIString()
}

private val htmlImageTag = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)
private val htmlEntity = Regex("&#(?:x([0-9a-fA-F]+)|([0-9]+));")

private fun decodeHtmlAttribute(value: String): String {
    if ('&' !in value) return value
    return htmlEntity.replace(
        value.replace("&amp;", "&").replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&lt;", "<").replace("&gt;", ">")
    ) { match ->
        val code = match.groupValues[1].takeIf { it.isNotEmpty() }?.toIntOrNull(16)
            ?: match.groupValues[2].toIntOrNull()
        if (code != null && code in 32..0x10ffff && code !in 0xd800..0xdfff) String(Character.toChars(code))
        else match.value
    }
}

private fun htmlAttribute(tag: String, name: String): String? {
    val match = Regex("\\s" + name + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))",
        RegexOption.IGNORE_CASE).find(tag) ?: return null
    return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: ""
}

/**
 * Markwon has no HTML plugin, so raw <img> tags used by many READMEs are dropped.
 * Turn them into standalone Markdown images; blank lines also detach them from surrounding
 * HTML blocks so the Markdown parser actually visits the generated image.
 */
internal fun markdownHtmlImages(text: String): String {
    if (!text.contains("<img", ignoreCase = true)) return text
    return htmlImageTag.replace(text) { match ->
        val tag = match.value
        val src = decodeHtmlAttribute(htmlAttribute(tag, "src").orEmpty()).trim()
        if (src.isEmpty()) return@replace ""
        val alt = decodeHtmlAttribute(htmlAttribute(tag, "alt").orEmpty())
            .replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]")
            .replace("\r", " ").replace("\n", " ")
        val destination = if (src.any { it.isWhitespace() || it in "()<>\"" }) {
            "<" + src.replace("<", "%3C").replace(">", "%3E").replace("\"", "%22") + ">"
        } else src
        "\n\n![$alt]($destination)\n\n"
    }
}

/** Stops the inherited Markwon network handler from bypassing the relay/direct routing. */
internal class MarkdownImageHandler(
    private val resources: Resources,
    private val maxWidthPx: Int
) : SchemeHandler() {
    override fun supportedSchemes(): Collection<String> = listOf("https")

    override fun handle(source: String, uri: Uri): ImageItem {
        val url = markdownImageUrl(null, source) ?: throw IOException(str(R.string.s_0441))
        val bitmap = imageCache.get(url) ?: decodeImage(readImageBytes(url), maxWidthPx, maxWidthPx * 3)
            ?.also { imageCache.put(url, it) }
            ?: throw IOException(str(R.string.s_0442))
        return ImageItem.withResult(BitmapDrawable(resources, bitmap))
    }
}

private fun readImageBytes(start: String): ByteArray {
    var current = start
    for (hop in 0..MAX_IMAGE_REDIRECTS) {
        val target = URL(current)
        val (handle, code) = openImageHop(target)
        try {
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = handle.connection.getHeaderField("Location") ?: throw IOException(str(R.string.s_0443))
                val next = try { URL(target, location).toString() } catch (_: Exception) {
                    throw IOException(str(R.string.s_0443))
                }
                if (hop == MAX_IMAGE_REDIRECTS) throw IOException(str(R.string.s_0444))
                current = markdownImageUrl(null, next) ?: throw IOException(str(R.string.s_0441))
                continue
            }
            if (code != 200) throw IOException(str(R.string.s_0445, code))
            val declaredLength = handle.connection.getHeaderField("Content-Length")?.trim()?.toLongOrNull()
            if (declaredLength != null && declaredLength > MAX_IMAGE_BYTES) throw IOException(str(R.string.s_0446))
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            handle.connection.inputStream.use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_IMAGE_BYTES) throw IOException(str(R.string.s_0446))
                    output.write(buffer, 0, count)
                }
            }
            return output.toByteArray()
        } finally {
            handle.close()
        }
    }
    throw IOException(str(R.string.s_0444))
}

private fun openImageHop(target: URL): Pair<RoutedConnection, Int> {
    if (relayHostAllowed(target.host)) {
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
                configureImageConnection(
                    connection,
                    if (route == Route.DIRECT && GitHub.accelerationEnabled) 4000 else 9000
                )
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
        throw failure ?: IOException(str(R.string.s_0447))
    }
    val connection = target.openConnection() as HttpURLConnection
    configureImageConnection(connection, 6000)
    return try {
        RoutedConnection(connection) to connection.responseCode
    } catch (e: IOException) {
        connection.disconnect()
        throw e
    }
}

private fun configureImageConnection(connection: HttpURLConnection, connectTimeout: Int) {
    connection.connectTimeout = connectTimeout
    connection.readTimeout = 12000
    connection.useCaches = false
    connection.instanceFollowRedirects = false
    connection.setRequestProperty("User-Agent", IMAGE_USER_AGENT)
    connection.setRequestProperty("Accept", "image/*,*/*;q=0.8")
}

private fun decodeImage(bytes: ByteArray, maxWidth: Int, maxHeight: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) > maxWidth || bounds.outHeight / (sample * 2) > maxHeight) sample *= 2
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    val scale = minOf(maxWidth.toFloat() / decoded.width, maxHeight.toFloat() / decoded.height, 1f)
    if (scale >= 1f) return decoded
    val scaled = Bitmap.createScaledBitmap(
        decoded,
        (decoded.width * scale).roundToInt().coerceAtLeast(1),
        (decoded.height * scale).roundToInt().coerceAtLeast(1),
        true
    )
    if (scaled != decoded) decoded.recycle()
    return scaled
}
