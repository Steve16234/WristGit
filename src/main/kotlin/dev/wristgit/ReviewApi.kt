package dev.wristgit

import org.json.JSONObject

internal class ReviewNotSent(cause: Throwable) :
    java.io.IOException("未能核对 PR 版本，审查意见已保留，请重试", cause)

internal enum class ReviewEvent(val label: String) {
    COMMENT("仅评论"), REQUEST_CHANGES("请求修改"), APPROVE("批准")
}

internal data class ReviewTarget(val repo: String, val number: Int, val sha: String, val base: String,
                                 val total: Int, val open: Boolean) {
    init {
        require(number > 0 && total >= 0)
        require(listOf(sha, base).all { it.matches(Regex("[0-9a-f]{40}|[0-9a-f]{64}")) }) { "无法确认 PR 版本" }
    }
    val path = "${repositoryPath(repo)}/pulls/$number"
    val label = "$repo #$number"
    val limit = minOf(total, 3000)

    fun filesPath(page: Int): String {
        require(page in 1..maxOf(1, (limit + PAGE_SIZE - 1) / PAGE_SIZE))
        return "$path/files?per_page=$PAGE_SIZE&page=$page"
    }

    fun verify(current: JSONObject) {
        if (this != reviewTarget(repo, number, current))
            throw ChangeFailure("PR 已更新，请重新打开快捷审查", 409)
    }

    fun payload(event: ReviewEvent, body: String): JSONObject {
        require(open) { "PR 已关闭" }
        require(event == ReviewEvent.APPROVE || body.isNotBlank()) { "请填写审查意见" }
        require(body.length <= 65536) { "审查意见过长" }
        return JSONObject().put("event", event.name).put("commit_id", sha).apply {
            if (body.isNotBlank()) put("body", body)
        }
    }

    // Recheck both sides, then pin the single write to the exact commit viewed.
    fun submit(event: ReviewEvent, body: String, read: (String) -> JSONObject,
               post: (String, JSONObject) -> String): String {
        val data = payload(event, body)
        try {
            verify(read(path))
        } catch (error: Exception) {
            // Preserve the existing sign-in, missing PR and stale-version paths.
            if (error is GitHub.Unauthorized || error is GitHub.NotFound || error is ChangeFailure) throw error
            throw ReviewNotSent(error)
        }
        return try {
            post("$path/reviews", data)
        } catch (e: ChangeFailure) {
            throw when (e.code) {
                403, 404 -> ChangeFailure("无法提交，请检查仓库访问和拉取请求写入权限", e.code)
                422 -> ChangeFailure("GitHub 拒绝审查，请检查是否审查自己的 PR、已有待提交审查或意见无效", 422)
                else -> e
            }
        }
    }
}

internal fun reviewTarget(repo: String, number: Int, pr: JSONObject): ReviewTarget {
    require(pr.getInt("number") == number) { "PR 编号不匹配" }
    return ReviewTarget(repo, number, pr.getJSONObject("head").getString("sha"),
        pr.getJSONObject("base").getString("sha"), pr.getInt("changed_files"), pr.text("state") == "open")
}

internal fun splitReview(round: Boolean, widthDp: Int, fontScale: Float) =
    !round && widthDp >= 240 * maxOf(1f, fontScale)

internal enum class PatchKind { ADD, REMOVE, HEADER, CONTEXT }

internal data class PatchLine(val kind: PatchKind, val raw: String, val continued: Boolean) {
    val display get() = if (continued) "↳ 续行 · $raw" else raw
}

/** Classify each physical line once. Only oversized lines may cross a page boundary. */
internal fun reviewPages(patch: String): List<List<PatchLine>> {
    val pages = mutableListOf<List<PatchLine>>()
    var page = mutableListOf<PatchLine>()
    var used = 0
    var start = 0
    while (start < patch.length) {
        val kind = when {
            patch.startsWith("+", start) -> PatchKind.ADD
            patch.startsWith("-", start) -> PatchKind.REMOVE
            patch.startsWith("@@", start) -> PatchKind.HEADER
            else -> PatchKind.CONTEXT
        }
        val newline = patch.indexOf('\n', start).let { if (it < 0) patch.length else it }
        val end = if (newline > start && patch[newline - 1] == '\r') newline - 1 else newline
        var from = start
        do {
            var to = minOf(from + 6000, end)
            if (to < end && patch[to - 1].isHighSurrogate() && patch[to].isLowSurrogate()) to--
            val length = to - from
            if (page.isNotEmpty() && (page.size == 80 || used + 1 + length > 6000)) {
                pages.add(page)
                page = mutableListOf()
                used = 0
            }
            if (page.isNotEmpty()) used++
            page.add(PatchLine(kind, patch.substring(from, to), from != start))
            used += length
            from = to
        } while (from < end)
        start = newline + 1
    }
    if (page.isNotEmpty()) pages.add(page)
    return pages
}

/** Keep each side aligned without inferring a change from continuation text. */
internal fun reviewRows(lines: List<PatchLine>): List<Pair<PatchLine?, PatchLine?>> {
    val rows = mutableListOf<Pair<PatchLine?, PatchLine?>>()
    var i = 0
    while (i < lines.size) {
        if (lines[i].kind != PatchKind.REMOVE && lines[i].kind != PatchKind.ADD) {
            rows.add(lines[i] to lines[i])
            i++
            continue
        }
        val start = i
        while (i < lines.size && lines[i].kind == PatchKind.REMOVE) i++
        val added = i
        while (i < lines.size && lines[i].kind == PatchKind.ADD) i++
        repeat(maxOf(added - start, i - added)) { offset ->
            val left = if (start + offset < added) lines[start + offset] else null
            val right = if (added + offset < i) lines[added + offset] else null
            rows.add(left to right)
        }
    }
    return rows
}
