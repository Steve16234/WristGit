package dev.wristgit

import org.json.JSONObject

internal enum class CiAction(val label: String, val endpoint: String) {
    RERUN("重跑失败任务", "rerun-failed-jobs"),
    CANCEL("取消运行", "cancel")
}

internal fun ciAction(run: JSONObject): CiAction? {
    if (run.optLong("id") <= 0 || run.optInt("run_attempt") <= 0) return null
    return when (run.text("status")) {
        "completed" -> if (jobOutcome(run) == JobOutcome.FAILURE) CiAction.RERUN else null
        "queued", "pending", "in_progress", "waiting", "requested" ->
            if (run.text("conclusion").isBlank()) CiAction.CANCEL else null
        else -> null
    }
}

internal fun ciRunPath(repo: String, id: Long): String {
    require(id > 0)
    return "${repositoryPath(repo)}/actions/runs/$id"
}

/** The same run ID can acquire a new attempt while the confirmation is on screen. */
internal fun submitCiAction(repo: String, selected: JSONObject, action: CiAction,
                            get: (String) -> JSONObject, post: (String) -> String): String {
    require(ciAction(selected) == action)
    val path = ciRunPath(repo, selected.getLong("id"))
    val current = get(path)
    if (current.optLong("id") != selected.getLong("id") ||
        current.optInt("run_attempt") != selected.getInt("run_attempt") || ciAction(current) != action) {
        throw ChangeFailure("运行状态已变化，请先刷新", 409)
    }
    return try {
        // Never replay a POST on a transport failure.
        post("$path/${action.endpoint}")
    } catch (error: ChangeFailure) {
        throw when (error.code) {
            403, 404 -> ChangeFailure("请检查仓库访问权限和 Actions 写权限", error.code)
            409, 422 -> ChangeFailure("当前运行不支持此操作，请刷新状态", error.code)
            else -> error
        }
    }
}

internal fun failedStep(job: JSONObject): JSONObject? {
    val steps = job.optJSONArray("steps") ?: return null
    for (i in 0 until steps.length()) {
        val step = steps.optJSONObject(i) ?: continue
        if (jobOutcome(step) == JobOutcome.FAILURE && step.optInt("number") > 0) return step
    }
    return null
}
