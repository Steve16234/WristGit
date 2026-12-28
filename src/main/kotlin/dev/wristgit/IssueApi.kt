package dev.wristgit

import org.json.JSONObject
import java.io.IOException

internal class IssueRejected(message: String) : IOException(message)

internal fun issuePath(repo: String) = repositoryPath(repo) + "/issues"

internal fun repositoryPath(repo: String): String {
    require(repo.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")) &&
        repo.substringAfter('/') !in setOf(".", "..")) { str(R.string.s_0287) }
    return "/repos/$repo"
}

internal data class IssueDraft(val title: String, val body: String) {
    fun payload(): JSONObject {
        require(title.trim().isNotEmpty() && title.trim().length <= 256) { str(R.string.s_0288) }
        require(body.length <= 65536) { str(R.string.s_0289) }
        return JSONObject().put("title", title.trim()).put("body", body)
    }
}

internal fun issueFailure(status: Int, remaining: String?): IOException = when (status) {
    401 -> IssueRejected(str(R.string.s_0290))
    403 -> IssueRejected(if (remaining == "0") str(R.string.s_0291) else
        str(R.string.s_0292))
    404 -> IssueRejected(str(R.string.s_0293))
    410 -> IssueRejected(str(R.string.s_0294))
    422 -> IssueRejected(str(R.string.s_0295))
    429 -> IssueRejected(str(R.string.s_0009))
    400, 451 -> IssueRejected(str(R.string.s_0296, status))
    else -> IOException(str(R.string.s_0297, status))
}

/** Validate the target before the only write request. */
internal fun publishIssue(
    repo: String, token: String, draft: IssueDraft,
    get: (String, String) -> JSONObject,
    post: (String, String, JSONObject) -> JSONObject
): Int {
    require(token.isNotBlank()) { str(R.string.s_0298) }
    val payload = draft.payload()
    val path = issuePath(repo)
    val details = try {
        get(path.removeSuffix("/issues"), token)
    } catch (_: Exception) {
        throw IssueRejected(str(R.string.s_0299))
    }
    if (details.optBoolean("private", true)) throw IssueRejected(str(R.string.s_0218))
    if (!details.optBoolean("has_issues", false)) throw IssueRejected(str(R.string.s_0294))
    return post(path, token, payload).getInt("number").also { require(it > 0) }
}
