package dev.wristgit

import org.json.JSONObject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

private val HASH = Regex("[a-f0-9]{40}|[a-f0-9]{64}")

/** Encode each path segment, keeping slashes readable for the Contents and Refs APIs. */
internal fun encodePath(path: String): String = path.split('/').joinToString("/") {
    it.formEncoded().replace("+", "%20").replace("*", "%2A")
}

/** Reject absolute, empty, traversal and `.git` segments before touching the Contents API. */
internal fun repoFilePath(path: String): String {
    val value = path.trim()
    require(value.isNotEmpty()) { str(R.string.s_0018) }
    require(value.toByteArray().size <= 400) { str(R.string.s_0019) }
    require(!value.startsWith("/") && !value.endsWith("/")) { str(R.string.s_0020) }
    require(value.none { it.isISOControl() || it == '\\' }) { str(R.string.s_0021) }
    val segments = value.split('/')
    require(segments.none { it.isEmpty() || it == "." || it == ".." || it == ".git" }) { str(R.string.s_0022) }
    require(segments.none { it.toByteArray().size > 255 }) { str(R.string.s_0023) }
    return value
}

/** Git branch names cannot contain whitespace, control or the ref-format meta characters. */
internal fun validBranchName(name: String): String {
    val value = name.trim()
    require(value.isNotEmpty() && value.length <= 100) { str(R.string.s_0024) }
    require(value.none { it.isWhitespace() || it.isISOControl() || it in "~^:?*[\\" }) { str(R.string.s_0025) }
    require(!value.startsWith("/") && !value.endsWith("/") && !value.startsWith(".") &&
        !value.startsWith("-") && !value.endsWith(".") && !value.endsWith(".lock")) { str(R.string.s_0026) }
    require(".." !in value && "//" !in value && "@{" !in value && value != "@") { str(R.string.s_0026) }
    require(value.split('/').none { it.isEmpty() || it.startsWith(".") || it.endsWith(".lock") }) { str(R.string.s_0026) }
    return value
}

internal fun commitMessage(value: String): String {
    val message = value.trim()
    require(message.isNotEmpty()) { str(R.string.s_0027) }
    require(message.length <= 100 && message.none { it.isISOControl() }) { str(R.string.s_0028) }
    return message
}

@OptIn(ExperimentalEncodingApi::class)
internal fun fileCommitPayload(message: String, content: String, sha: String?, branch: String? = null): JSONObject {
    val text = commitMessage(message)
    require(content.toByteArray().size <= MD_LIMIT) { str(R.string.s_0029) }
    require(sha == null || HASH.matches(sha)) { str(R.string.s_0030) }
    return JSONObject().put("message", text)
        .put("content", Base64.Default.encode(content.toByteArray()))
        .apply {
            if (sha != null) put("sha", sha)
            if (branch != null) put("branch", validBranchName(branch))
        }
}

internal fun fileDeletePayload(message: String, sha: String, branch: String? = null): JSONObject {
    val text = commitMessage(message)
    require(HASH.matches(sha)) { str(R.string.s_0030) }
    return JSONObject().put("message", text).put("sha", sha)
        .apply { if (branch != null) put("branch", validBranchName(branch)) }
}

internal fun newBranchPayload(name: String, sha: String): JSONObject {
    require(HASH.matches(sha)) { str(R.string.s_0031) }
    return JSONObject().put("ref", "refs/heads/" + validBranchName(name)).put("sha", sha)
}

internal fun branchRefPath(repo: String, branch: String): String =
    repositoryPath(repo) + "/git/ref/heads/" + encodePath(validBranchName(branch))

internal fun branchDeletePath(repo: String, branch: String): String =
    repositoryPath(repo) + "/git/refs/heads/" + encodePath(validBranchName(branch))
