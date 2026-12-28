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
    require(value.isNotEmpty()) { "请输入文件路径" }
    require(value.toByteArray().size <= 400) { "文件路径过长" }
    require(!value.startsWith("/") && !value.endsWith("/")) { "路径不能以 / 开头或结尾" }
    require(value.none { it.isISOControl() || it == '\\' }) { "路径包含无效字符" }
    val segments = value.split('/')
    require(segments.none { it.isEmpty() || it == "." || it == ".." || it == ".git" }) { "路径包含无效目录" }
    require(segments.none { it.toByteArray().size > 255 }) { "文件名过长" }
    return value
}

/** Git branch names cannot contain whitespace, control or the ref-format meta characters. */
internal fun validBranchName(name: String): String {
    val value = name.trim()
    require(value.isNotEmpty() && value.length <= 100) { "请输入 1–100 字符的分支名" }
    require(value.none { it.isWhitespace() || it.isISOControl() || it in "~^:?*[\\" }) { "分支名包含无效字符" }
    require(!value.startsWith("/") && !value.endsWith("/") && !value.startsWith(".") &&
        !value.startsWith("-") && !value.endsWith(".") && !value.endsWith(".lock")) { "分支名格式无效" }
    require(".." !in value && "//" !in value && "@{" !in value && value != "@") { "分支名格式无效" }
    require(value.split('/').none { it.isEmpty() || it.startsWith(".") || it.endsWith(".lock") }) { "分支名格式无效" }
    return value
}

internal fun commitMessage(value: String): String {
    val message = value.trim()
    require(message.isNotEmpty()) { "请填写提交说明" }
    require(message.length <= 100 && message.none { it.isISOControl() }) { "提交说明请控制在 100 字符内且不要换行" }
    return message
}

@OptIn(ExperimentalEncodingApi::class)
internal fun fileCommitPayload(message: String, content: String, sha: String?, branch: String? = null): JSONObject {
    val text = commitMessage(message)
    require(content.toByteArray().size <= MD_LIMIT) { "文件内容不能超过 96 KB" }
    require(sha == null || HASH.matches(sha)) { "无法核对文件版本" }
    return JSONObject().put("message", text)
        .put("content", Base64.Default.encode(content.toByteArray()))
        .apply {
            if (sha != null) put("sha", sha)
            if (branch != null) put("branch", validBranchName(branch))
        }
}

internal fun fileDeletePayload(message: String, sha: String, branch: String? = null): JSONObject {
    val text = commitMessage(message)
    require(HASH.matches(sha)) { "无法核对文件版本" }
    return JSONObject().put("message", text).put("sha", sha)
        .apply { if (branch != null) put("branch", validBranchName(branch)) }
}

internal fun newBranchPayload(name: String, sha: String): JSONObject {
    require(HASH.matches(sha)) { "无法读取基准分支版本，请刷新后重试" }
    return JSONObject().put("ref", "refs/heads/" + validBranchName(name)).put("sha", sha)
}

internal fun branchRefPath(repo: String, branch: String): String =
    repositoryPath(repo) + "/git/ref/heads/" + encodePath(validBranchName(branch))

internal fun branchDeletePath(repo: String, branch: String): String =
    repositoryPath(repo) + "/git/refs/heads/" + encodePath(validBranchName(branch))
