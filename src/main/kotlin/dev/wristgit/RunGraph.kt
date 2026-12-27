package dev.wristgit

import org.json.JSONObject

internal data class JobNode(val job: JSONObject, val parents: List<Int>)
internal data class RunGraph(val nodes: List<JobNode>, val resolved: Boolean)

private data class Definition(val label: String, val needs: List<String>)

// Only match simple block mappings with literal job names. Never infer dependencies from timestamps.
private fun definitions(source: String): Map<String, Definition>? {
    val lines = source.lineSequence().map { it.substringBefore(" #").trimEnd() }
        .filter { it.isNotBlank() && !it.trimStart().startsWith('#') }.toList()
    val start = lines.indexOf("jobs:")
    if (start < 0) return null
    val body = lines.drop(start + 1).takeWhile { it.startsWith(' ') }
    val indent = body.minOfOrNull { it.length - it.trimStart().length } ?: return null
    val ids = Regex("[a-zA-Z_][a-zA-Z0-9_-]*")
    val out = linkedMapOf<String, Definition>()
    var i = 0
    while (i < body.size) {
        val header = body[i++].trim()
        if (!header.endsWith(':')) return null
        val key = header.dropLast(1).trim('"', '\'')
        if (!ids.matches(key) || key in out) return null
        val begin = i
        while (i < body.size && body[i].getOrNull(indent) == ' ') i++
        val block = body.subList(begin, i)
        val level = block.minOfOrNull { it.length - it.trimStart().length } ?: return null
        var name = key
        var needs = emptyList<String>()
        for ((index, raw) in block.withIndex()) {
            if (raw.getOrNull(level) == ' ') continue
            val line = raw.trim()
            val field = line.substringBefore(':').trim().trim('"', '\'')
            val value = line.substringAfter(':', "").trim()
            when (field) {
                "<<", "strategy", "uses" -> return null
                "name" -> name = value.trim('"', '\'')
                "needs" -> {
                    val values = when {
                        value.isEmpty() -> block.drop(index + 1).takeWhile { it.trimStart().startsWith("- ") }
                            .map { it.trim().removePrefix("- ") }
                        value.startsWith('[') && value.endsWith(']') -> value.drop(1).dropLast(1).split(',')
                        else -> listOf(value)
                    }
                    needs = values.map { it.trim().trim('"', '\'') }
                    if (needs.isEmpty() || needs.any { !ids.matches(it) }) return null
                }
            }
        }
        out[key] = Definition(name, needs)
    }
    return out
}

internal fun jobGraph(jobs: List<JSONObject>, yaml: String?): RunGraph {
    fun flat() = RunGraph(jobs.map { JobNode(it, emptyList()) }, false)
    val defs = definitions(yaml ?: return flat()) ?: return flat()
    val byName = jobs.associateBy { it.text("name") }
    if (byName.size != jobs.size || defs.size != jobs.size ||
        defs.values.map { it.label }.toSet() != byName.keys) return flat()
    val positions = mutableMapOf<String, Int>()
    val nodes = mutableListOf<JobNode>()
    while (nodes.size < jobs.size) {
        val ready = defs.filter { (id, def) -> id !in positions && def.needs.all { it in positions } }
        if (ready.isEmpty()) return flat()
        ready.forEach { (id, def) ->
            positions[id] = nodes.size
            nodes.add(JobNode(byName.getValue(def.label), def.needs.map { positions.getValue(it) }))
        }
    }
    return RunGraph(nodes, true)
}

internal fun runJobsPath(repo: String, id: Long, attempt: Int, page: Int): String {
    require(id > 0 && attempt > 0 && page > 0)
    return "${repositoryPath(repo)}/actions/runs/$id/attempts/$attempt/jobs?per_page=50&page=$page"
}

internal fun workflowSource(repo: String, run: JSONObject, token: String): String? {
    val file = run.text("path")
    val sha = run.text("head_sha")
    if (!file.matches(Regex("\\.github/workflows/[^/]+\\.ya?ml")) || !sha.matches(Regex("[0-9a-f]{40}"))) return null
    if (run.text("event") in setOf("pull_request_target", "workflow_run")) return null
    return runCatching { parseSource(GitHub.get(contentsPath(repo, file, sha), token)).text }.getOrNull()
}
