package dev.wristgit

import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

internal data class JobNode(val job: JSONObject, val parents: List<Int>)
internal data class RunGraph(val nodes: List<JobNode>, val resolved: Boolean)

/** The state GitHub draws as an icon on a job card. */
internal enum class JobOutcome { SUCCESS, FAILURE, CANCELLED, SKIPPED, RUNNING, QUEUED, WAITING, NEUTRAL }

internal fun jobOutcome(job: JSONObject): JobOutcome {
    val conclusion = job.text("conclusion")
    return when (conclusion) {
        "success" -> JobOutcome.SUCCESS
        "failure", "timed_out", "startup_failure" -> JobOutcome.FAILURE
        "cancelled" -> JobOutcome.CANCELLED
        "skipped" -> JobOutcome.SKIPPED
        "action_required" -> JobOutcome.WAITING
        "neutral", "stale" -> JobOutcome.NEUTRAL
        else -> when (job.text("status")) {
            "in_progress" -> JobOutcome.RUNNING
            "waiting", "pending" -> JobOutcome.WAITING
            else -> if (conclusion.isBlank()) JobOutcome.QUEUED else JobOutcome.NEUTRAL
        }
    }
}

/** Jobs with steps open on the step list; skipped or stepless jobs go straight to the job log. */
internal fun jobHasSteps(job: JSONObject): Boolean {
    val steps = job.optJSONArray("steps")
    return steps != null && steps.length() > 0 && job.text("conclusion") != "skipped"
}

/** Jobs sharing the same upstream set are stacked in one card, like GitHub's run graph. */
internal data class JobGroup(val jobs: List<Int>, val parents: List<Int>)

internal fun jobGroups(graph: RunGraph): List<JobGroup> {
    val keys = mutableListOf<List<Int>>()
    val members = mutableListOf<MutableList<Int>>()
    val byKey = mutableMapOf<List<Int>, Int>()
    val groupOf = IntArray(graph.nodes.size)
    for ((index, node) in graph.nodes.withIndex()) {
        val key = node.parents.distinct().sorted()
        val group = byKey.getOrPut(key) {
            keys.add(key)
            members.add(mutableListOf())
            keys.lastIndex
        }
        groupOf[index] = group
        members[group].add(index)
    }
    return keys.indices.map { group ->
        JobGroup(members[group].toList(), keys[group].map { groupOf[it] }.distinct().sorted())
    }
}

private val isoUtc = Regex("""(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,3}))?Z""")

/** Parses GitHub's UTC timestamps without java.time, which needs API 26 on Android. */
internal fun utcMillis(value: String): Long? {
    val parts = isoUtc.matchEntire(value.trim())?.groupValues ?: return null
    val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US).apply { clear() }
    calendar.set(
        parts[1].toInt(), parts[2].toInt() - 1, parts[3].toInt(),
        parts[4].toInt(), parts[5].toInt(), parts[6].toInt()
    )
    if (parts[7].isNotEmpty()) calendar.set(Calendar.MILLISECOND, parts[7].padEnd(3, '0').toInt())
    return calendar.timeInMillis
}

internal fun durationLabel(millis: Long): String {
    val total = (millis / 1000).coerceAtLeast(0)
    val hours = total / 3600
    val minutes = total / 60 % 60
    val seconds = total % 60
    return when {
        hours > 0 -> str(R.string.duration_hm, hours, minutes)
        minutes > 0 -> str(R.string.duration_ms, minutes, seconds)
        else -> str(R.string.duration_s, seconds)
    }
}

/** Elapsed time GitHub shows at the right of a job card; queued jobs show none. */
internal fun jobDuration(job: JSONObject, now: Long): String {
    val start = utcMillis(job.text("started_at")) ?: return ""
    val end = utcMillis(job.text("completed_at")) ?: when (job.text("status")) {
        "in_progress" -> now
        else -> return ""
    }
    if (end < start) return ""
    return durationLabel(end - start)
}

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
