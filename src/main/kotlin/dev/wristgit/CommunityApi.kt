package dev.wristgit

import java.io.IOException
import org.json.JSONObject

internal class ChangeFailure(message: String, val code: Int? = null) : IOException(message)

internal fun changeFailure(code: Int) = ChangeFailure(when (code) {
    401 -> "登录已失效，请重新登录"
    403, 404 -> "权限不足、访问受限或目标不存在，请检查令牌权限"
    405 -> "当前无法合并，请检查分支保护、审核和检查状态"
    409 -> "内容已变更，请刷新后再试"
    422 -> "请求未通过校验，请检查内容、分支或重复操作"
    429 -> "请求过多，请稍后再试"
    else -> "未确认结果（HTTP $code），请先刷新核对"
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

internal fun pullDraft(title: String, head: String, base: String, body: String): JSONObject {
    require(title.isNotBlank() && head.isNotBlank() && base.isNotBlank()) { "请填写标题和两个分支" }
    require(head.trim() != base.trim()) { "来源和目标分支不能相同" }
    return JSONObject().put("title", title.trim()).put("head", head.trim())
        .put("base", base.trim()).put("body", body)
}

internal fun newRepository(name: String, description: String): JSONObject {
    val clean = name.trim()
    require(clean.matches(Regex("[a-zA-Z0-9_.-]{1,100}")) && clean !in setOf(".", "..")) {
        "仓库名请用 1–100 个英文字母、数字、点、横线或下划线"
    }
    return JSONObject().put("name", clean).put("description", description.trim())
        .put("private", false).put("auto_init", true)
}

internal fun mergePayload(sha: String, method: String): JSONObject {
    require(sha.matches(Regex("[a-fA-F0-9]{40}")))
    require(method in setOf("merge", "squash", "rebase"))
    return JSONObject().put("sha", sha).put("merge_method", method)
}
