package dev.wristgit

import org.json.JSONObject
import java.io.IOException

internal fun workflowPath(repo: String, id: Long): String {
    require(id > 0)
    return repositoryPath(repo) + "/actions/workflows/$id"
}

internal fun dispatchPayload(ref: String, parameters: String): JSONObject {
    require(ref.isNotBlank()) { "请选择分支或输入标签" }
    val payload = JSONObject().put("ref", ref.trim())
    val inputs = JSONObject()
    for (line in parameters.lines().filter { it.isNotBlank() }) {
        val key = line.substringBefore('=').trim()
        require('=' in line && key.isNotEmpty()) { "每行填写 参数名=值" }
        require(!inputs.has(key)) { "参数名重复：$key" }
        inputs.put(key, line.substringAfter('='))
    }
    if (inputs.length() > 0) payload.put("inputs", inputs)
    return payload
}

internal class DispatchRejected(message: String) : IOException(message)

internal fun dispatchFailure(code: Int, remaining: String?): IOException = when (code) {
    401 -> DispatchRejected("登录已过期，请重新登录")
    403 -> DispatchRejected(if (remaining == "0") "请求额度不足，请稍后再试" else
        "请检查仓库写入权限和令牌的 Actions 写权限")
    404 -> DispatchRejected("工作流不存在或没有访问权限")
    400, 422 -> DispatchRejected("请检查分支、标签、输入参数，以及工作流是否支持 workflow_dispatch")
    429 -> DispatchRejected("请求过多，请稍后再试")
    else -> IOException("HTTP $code")
}

internal fun runState(run: JSONObject): String =
    when (val state = if (run.isNull("conclusion")) run.optString("status") else run.getString("conclusion")) {
        "success" -> "✓ 成功"
        "failure" -> "失败"
        "in_progress" -> "运行中"
        "queued", "pending" -> "排队中"
        "waiting" -> "等待中"
        "cancelled" -> "已取消"
        "skipped" -> "已跳过"
        "timed_out" -> "已超时"
        else -> state
    }
