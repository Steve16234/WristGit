package dev.wristgit

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal const val PREVIEW_LIMIT = 256 * 1024
internal const val MD_LIMIT = 96 * 1024
internal const val PAGE_SIZE = 20

internal data class Download(val name: String, val url: String, val size: Long = -1) {
    // DownloadManager follows redirects. Only accept public GitHub endpoints and never set Authorization.
    fun valid(): Boolean = try {
        val uri = URI(url)
        uri.scheme == "https" && uri.userInfo == null && uri.port == -1 &&
            uri.host in setOf("github.com", "raw.githubusercontent.com", "api.github.com", "codeload.github.com") &&
            uri.rawPath.isNotEmpty() && uri.rawQuery == null && uri.rawFragment == null
    } catch (_: Exception) {
        false
    }

    fun filename(): String {
        val safe = name.map {
            if (it in "/\\:*?\"<>|" || it.isISOControl() || it.category == CharCategory.FORMAT) '_' else it
        }.joinToString("").trim(' ', '.').ifEmpty { "download" }
        if (safe.toByteArray().size <= 220) return safe
        return safe.take(44) + "_" + safe.takeLast(20)
    }
}

internal fun bytesLabel(size: Long): String = when {
    size < 0 -> ""
    size < 1024 -> str(R.string.size_bytes, size)
    size < 1024 * 1024 -> String.format(Locale.ROOT, str(R.string.size_kb), size / 1024.0)
    size < 1024L * 1024 * 1024 -> String.format(Locale.ROOT, str(R.string.size_mb), size / 1048576.0)
    else -> String.format(Locale.ROOT, str(R.string.size_gb), size / 1073741824.0)
}

internal data class Entry(val name: String, val path: String, val type: String, val size: Long, val url: String)
internal data class SourceFile(val entry: Entry, val text: String?, val warning: String? = null,
    val sha: String? = null) {
    val markdown get() = entry.name.substringAfterLast('.', "").lowercase() in
        setOf("md", "markdown", "mdown", "mkd", "mdx", "mkdn")
}

internal data class Release(
    val name: String, val tag: String, val date: String, val prerelease: Boolean,
    val notes: String, val assets: List<Download>, val archives: List<Download>
)

private fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key)
private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

private fun JSONObject.entry() = Entry(
    getString("name"), getString("path"), getString("type"), optLong("size", -1), string("download_url")
)

internal fun parseDirectory(json: JSONArray): List<Entry> =
    json.objects().map { it.entry() }.sortedWith(compareBy<Entry> { it.type != "dir" }.thenBy { it.name.lowercase() })

@OptIn(ExperimentalEncodingApi::class)
internal fun parseSource(json: JSONObject): SourceFile {
    val entry = json.entry()
    if (entry.size > PREVIEW_LIMIT) return SourceFile(entry, null, str(R.string.s_0581))
    if (entry.type != "file" || json.string("encoding") != "base64") {
        return SourceFile(entry, null, str(R.string.s_0582))
    }
    val bytes = Base64.Default.decode(json.getString("content").replace("\n", "").replace("\r", ""))
    val text = try {
        bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
    if (text == null || '\u0000' in text) return SourceFile(entry, null, str(R.string.s_0583))
    val sha = json.optString("sha").takeIf { it.isNotEmpty() }
    return SourceFile(entry, text.replace("\r\n", "\n").replace('\r', '\n'), sha = sha)
}

internal fun parseRelease(repo: String, json: JSONObject): Release {
    val tag = json.getString("tag_name")
    val base = repo.substringAfter('/') + "-" + tag
    val assets = json.optJSONArray("assets")?.objects().orEmpty().map {
        Download(it.getString("name"), it.getString("browser_download_url"), it.optLong("size", -1))
    }
    val archives = listOf("zipball_url" to ".zip", "tarball_url" to ".tar.gz").mapNotNull { (key, suffix) ->
        json.string(key).takeIf { it.isNotBlank() }?.let { Download(base + suffix, it) }
    }
    return Release(json.string("name").ifBlank { tag }, tag, beijingDate(json.string("published_at")),
        json.optBoolean("prerelease"), json.string("body"), assets, archives)
}

internal fun contentsPath(repo: String, path: String, ref: String?): String {
    val suffix = if (path.isEmpty()) "" else "/" + path.split('/').joinToString("/") {
        require(it != "." && it != ".." && it.isNotEmpty())
        it.formEncoded().replace("+", "%20").replace("*", "%2A")
    }
    return "/repos/$repo/contents$suffix" + (ref?.let { "?ref=" + it.formEncoded() } ?: "")
}

private val repoNamePart = Regex("^[A-Za-z0-9_.-]+$")

/** Upstream repository of a fork: GitHub's parent, falling back to source when parent is absent. */
internal fun parseUpstream(json: JSONObject): String? {
    if (!json.optBoolean("fork")) return null
    val upstream = json.optJSONObject("parent")?.optString("full_name").orEmpty().ifBlank {
        json.optJSONObject("source")?.optString("full_name").orEmpty()
    }.trim()
    val parts = upstream.split('/')
    if (parts.size != 2 || parts.any { it == "." || it == ".." || !repoNamePart.matches(it) }) return null
    return upstream
}

internal data class ForkInfo(val upstream: String, val branch: String, val canPush: Boolean)

/** Fork metadata for overview actions: validated upstream, default branch and push permission. */
internal fun parseFork(json: JSONObject, repo: String): ForkInfo? {
    val upstream = parseUpstream(json)?.takeIf { it != repo } ?: return null
    val branch = runCatching { validBranchName(json.string("default_branch")) }.getOrNull().orEmpty()
    val permissions = json.optJSONObject("permissions")
    val canPush = permissions != null &&
        (permissions.optBoolean("push") || permissions.optBoolean("maintain") || permissions.optBoolean("admin"))
    return ForkInfo(upstream, branch, canPush)
}

internal class RepositoryApi(val repo: String, val token: String) {
    fun readme() = parseSource(GitHub.get("/repos/$repo/readme", token))

    fun info() = GitHub.get("/repos/$repo", token)

    fun languages() = GitHub.get("/repos/$repo/languages", token)

    fun directory(path: String, ref: String?) = parseDirectory(GitHub.list(contentsPath(repo, path, ref), token))

    fun file(entry: Entry, ref: String?): SourceFile {
        if (entry.size > PREVIEW_LIMIT && entry.url.isNotEmpty()) {
            return SourceFile(entry, null, str(R.string.s_0581))
        }
        return parseSource(GitHub.get(contentsPath(repo, entry.path, ref), token))
    }

    fun branches(page: Int) = GitHub.list("/repos/$repo/branches?per_page=$PAGE_SIZE&page=$page", token)
        .objects().map { it.getString("name") }

    fun releases(page: Int) = GitHub.list("/repos/$repo/releases?per_page=$PAGE_SIZE&page=$page", token)
        .objects().map { parseRelease(repo, it) }
}
