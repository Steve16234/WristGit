package dev.wristgit

import org.json.JSONObject
import java.io.IOException

internal class IssueRejected(message: String) : IOException(message)

internal fun issuePath(repo: String) = repositoryPath(repo) + "/issues"

internal fun repositoryPath(repo: String): String {
    require(repo.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")) &&
        repo.substringAfter('/') !in setOf(".", "..")) { "仓库名称无效" }
    return "/repos/$repo"
}

internal data class IssueDraft(val title: String, val body: String) {
    fun payload(): JSONObject {
        require(title.trim().isNotEmpty() && title.trim().length <= 256) { "请输入 1–256 字符的标题" }
        require(body.length <= 65536) { "正文不能超过 65536 字符" }
        return JSONObject().put("title", title.trim()).put("body", body)
    }
}

internal fun issueFailure(status: Int, remaining: String?): IOException = when (status) {
    401 -> IssueRejected("凭据已失效，请重新登录")
    403 -> IssueRejected(if (remaining == "0") "API 请求额度不足，请稍后再试" else
        "权限不足或访问受限。请在“我的 → 账号管理”重新授权常用功能，或使用 Issues:write 细粒度令牌。")
    404 -> IssueRejected("仓库不存在或无发布权限")
    410 -> IssueRejected("此仓库未开启 Issue")
    422 -> IssueRejected("标题或正文不符合要求，或触发 GitHub 限流")
    429 -> IssueRejected("请求过多，请稍后再试")
    400, 451 -> IssueRejected("GitHub 拒绝请求（HTTP $status）")
    else -> IOException("未确认发布结果（HTTP $status）")
}

/** Validate the target before the only write request. */
internal fun publishIssue(
    repo: String, token: String, draft: IssueDraft,
    get: (String, String) -> JSONObject,
    post: (String, String, JSONObject) -> JSONObject
): Int {
    require(token.isNotBlank()) { "请先登录" }
    val payload = draft.payload()
    val path = issuePath(repo)
    val details = try {
        get(path.removeSuffix("/issues"), token)
    } catch (_: Exception) {
        throw IssueRejected("未能读取仓库，请检查网络和登录权限（未发布）")
    }
    if (details.optBoolean("private", true)) throw IssueRejected("仅支持公开仓库")
    if (!details.optBoolean("has_issues", false)) throw IssueRejected("此仓库未开启 Issue")
    return post(path, token, payload).getInt("number").also { require(it > 0) }
}
