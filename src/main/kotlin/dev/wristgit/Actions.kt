package dev.wristgit

import org.json.JSONObject
import java.io.IOException

internal fun workflowPath(repo: String, id: Long): String {
    require(id > 0)
    return repositoryPath(repo) + "/actions/workflows/$id"
}

internal fun dispatchPayload(ref: String, parameters: String): JSONObject {
    require(ref.isNotBlank()) { str(R.string.s_0001) }
    val payload = JSONObject().put("ref", ref.trim())
    val inputs = JSONObject()
    for (line in parameters.lines().filter { it.isNotBlank() }) {
        val key = line.substringBefore('=').trim()
        require('=' in line && key.isNotEmpty()) { str(R.string.s_0002) }
        require(!inputs.has(key)) { str(R.string.s_0003, key) }
        inputs.put(key, line.substringAfter('='))
    }
    if (inputs.length() > 0) payload.put("inputs", inputs)
    return payload
}

internal class DispatchRejected(message: String) : IOException(message)

internal fun dispatchFailure(code: Int, remaining: String?): IOException = when (code) {
    401 -> DispatchRejected(str(R.string.s_0004))
    403 -> DispatchRejected(if (remaining == "0") str(R.string.s_0005) else
        str(R.string.s_0006))
    404 -> DispatchRejected(str(R.string.s_0007))
    400, 422 -> DispatchRejected(str(R.string.s_0008))
    429 -> DispatchRejected(str(R.string.s_0009))
    else -> IOException("HTTP $code")
}

internal fun runState(run: JSONObject): String =
    when (val state = if (run.isNull("conclusion")) run.optString("status") else run.getString("conclusion")) {
        "success" -> str(R.string.s_0010)
        "failure" -> str(R.string.s_0011)
        "in_progress" -> str(R.string.s_0012)
        "queued", "pending" -> str(R.string.s_0013)
        "waiting" -> str(R.string.s_0014)
        "cancelled" -> str(R.string.s_0015)
        "skipped" -> str(R.string.s_0016)
        "timed_out" -> str(R.string.s_0017)
        else -> state
    }
