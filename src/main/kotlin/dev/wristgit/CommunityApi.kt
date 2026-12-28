package dev.wristgit

import java.io.IOException
import org.json.JSONObject

internal class ChangeFailure(message: String, val code: Int? = null) : IOException(message)

internal fun changeFailure(code: Int) = ChangeFailure(when (code) {
    401 -> str(R.string.s_0228)
    403, 404 -> str(R.string.s_0229)
    405 -> str(R.string.s_0230)
    409 -> str(R.string.s_0231)
    422 -> str(R.string.s_0232)
    429 -> str(R.string.s_0009)
    else -> str(R.string.s_0233, code)
}, code)

internal fun publicName(row: JSONObject?): String? {
    if (row == null || row.optBoolean("private", true)) return null
    return row.optString("full_name").takeIf { runCatching { repositoryPath(it) }.isSuccess }
}

internal fun issueTarget(url: String, repo: String): Pair<Int, Boolean>? {
    val prefix = "https://api.github.com${repositoryPath(repo)}/"
    if (!url.startsWith(prefix)) return null
    val parts = url.removePrefix(prefix).split('/')
    if (parts.size != 2 || parts[0] !in setOf("issues", "pulls")) return null
    val number = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    return number to (parts[0] == "pulls")
}

internal fun forkSyncPayload(branch: String): JSONObject =
    JSONObject().put("branch", validBranchName(branch))

internal fun forkHead(source: String, branch: String): String {
    require(validRepo(source)) { str(R.string.s_0287) }
    return source.substringBefore('/') + ":" + validBranchName(branch)
}

internal fun forkSyncFailure(error: ChangeFailure): ChangeFailure = when (error.code) {
    409 -> ChangeFailure(str(R.string.fork_sync_conflict), 409)
    422 -> ChangeFailure(str(R.string.fork_sync_invalid), 422)
    else -> error
}

internal fun pullDraft(title: String, head: String, base: String, body: String): JSONObject {
    require(title.isNotBlank() && head.isNotBlank() && base.isNotBlank()) { str(R.string.s_0234) }
    require(head.trim() != base.trim()) { str(R.string.s_0235) }
    return JSONObject().put("title", title.trim()).put("head", head.trim())
        .put("base", base.trim()).put("body", body)
}

internal fun newRepository(name: String, description: String): JSONObject {
    val clean = name.trim()
    require(clean.matches(Regex("[a-zA-Z0-9_.-]{1,100}")) && clean !in setOf(".", "..")) {
        str(R.string.s_0236)
    }
    return JSONObject().put("name", clean).put("description", description.trim())
        .put("private", false).put("auto_init", true)
}

internal fun mergePayload(sha: String, method: String): JSONObject {
    require(sha.matches(Regex("[a-fA-F0-9]{40}")))
    require(method in setOf("merge", "squash", "rebase"))
    return JSONObject().put("sha", sha).put("merge_method", method)
}
