package dev.wristgit

import android.graphics.Typeface
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

private data class ReviewFile(val path: String, val status: String, val stats: String, val patch: String)

private fun reviewFile(row: JSONObject): ReviewFile {
    val status = when (val key = row.text("status")) {
        "modified" -> "修改"
        "added" -> "新增"
        "removed" -> "删除"
        "renamed" -> "重命名 · 原 ${row.text("previous_filename")}"
        else -> key
    }
    return ReviewFile(row.getString("filename"), status,
        "+${row.optInt("additions")}  −${row.optInt("deletions")}", row.text("patch"))
}

internal fun Community.quickReview(repo: String, number: Int) {
    browser.open("快捷审查") { list ->
        read(list, {
            reviewTarget(repo, number, GitHub.get("${repositoryPath(repo)}/pulls/$number", token))
        }) { target ->
            val review = ReviewSession(this, target)
            review.files(list, 1)
        }
    }
}

/** Scope the file list, diff navigation and submission to one PR snapshot. */
private class ReviewSession(val community: Community, val target: ReviewTarget) {
    private val browser = community.browser
    private val token = community.token
    private var submitted = false

    private fun load(page: TerminalPage, number: Int, show: (List<ReviewFile>) -> Unit) {
        community.read(page, {
            val data = GitHub.list(target.filesPath(number), token)
            target.verify(GitHub.get(target.path, token))
            List(data.length()) { reviewFile(data.getJSONObject(it)) }
        }, show)
    }

    fun files(page: TerminalPage, number: Int) {
        load(page, number) { items ->
            page.resetBody()
            page.contextLine(target.label)
            page.section("${target.total} 个文件 · ${target.sha.take(8)}")
            if (target.total > target.limit) page.message("GitHub 最多提供前 3000 个文件")
            if (items.isEmpty()) page.message("没有可显示的改动")
            items.forEachIndexed { i, file ->
                val folder = file.path.substringBeforeLast('/', "")
                page.card(file.path.substringAfterLast('/'), if (folder.isBlank()) file.status
                    else "$folder · ${file.status}", file.stats) {
                    browser.open("文件差异") { detail -> diff(detail, number, items, i) }
                }
            }
            reviewButton(page)
            if (number * PAGE_SIZE < target.limit) page.button("下一页") { files(page, number + 1) }
            if (number > 1) page.button("上一页") { files(page, number - 1) }
            page.button("刷新") { files(page, number) }
        }
    }

    private fun diff(page: TerminalPage, number: Int, items: List<ReviewFile>, index: Int) {
        val file = items[index]
        val position = (number - 1) * PAGE_SIZE + index + 1
        val config = page.resources.configuration
        val wide = splitReview(page.round, config.screenWidthDp, config.fontScale * md3Theme(page.context).font)
        val chunks = reviewPages(file.patch)
        var split = wide
        fun move(step: Int) {
            if (index + step in items.indices) diff(page, number, items, index + step)
            else load(page, number + step) { next ->
                if (next.isEmpty()) community.toast("文件列表有变化，请重新打开")
                else diff(page, number + step, next, if (step == 1) 0 else next.lastIndex)
            }
        }
        fun display(part: Int) {
            page.resetBody()
            page.contextLine("$position / ${target.total} · ${file.stats}")
            page.section(file.path)
            if (chunks.isEmpty()) page.message(str(R.string.s_0157))
            else {
                if (wide) page.append(page.chip(if (split) "切换统一视图" else "切换分栏视图", "切换差异布局") {
                    split = !split
                    display(part)
                })
                if (chunks.size > 1) page.contextLine("差异 ${part + 1} / ${chunks.size}")
                page.showPatch(chunks[part], split)
                if (part < chunks.lastIndex) page.button("下一段") { display(part + 1) }
                if (part > 0) page.button("上一段") { display(part - 1) }
            }
            if (position > 1 && position < target.limit) {
                page.actions("上一文件", "下一文件", false, { move(-1) }, { move(1) })
            } else if (position < target.limit) page.button("下一文件") { move(1) }
            else if (position > 1) page.button("上一文件") { move(-1) }
            reviewButton(page)
        }
        display(0)
    }

    private fun reviewButton(page: TerminalPage) {
        when {
            !target.open -> page.message("PR 已关闭")
            !community.signedIn -> page.message("登录后可提交审查")
            submitted -> page.message("此次审查已提交或待核实")
            else -> page.button("选择审查结果") {
                if (submitted) community.toast("请先返回 PR 查看代码审查记录") else compose()
            }
        }
    }

    private fun compose() = browser.open("提交审查") { page ->
        page.contextLine(target.label)
        page.section("提交 ${target.sha.take(8)}")
        val field = page.markdownField(browser, "审查意见（批准时可留空）", title = "审查意见")
        for (event in ReviewEvent.values()) page.button(event.label) {
            val body = field.text.toString()
            try {
                target.payload(event, body)
            } catch (e: IllegalArgumentException) {
                community.toast(e.message.orEmpty())
                return@button
            }
            val summary = "${target.label}\n${target.sha.take(12)} · ${event.label}\n$body"
            community.confirm(page, event.label, summary, request = {
                target.submit(event, body, { GitHub.get(it, token) }) { path, data ->
                    GitHub.change(path, token, "POST", data)
                }
            }, onUnconfirmed = {
                submitted = true
                page.resetBody()
                page.message("结果未知，请先返回 PR 查看代码审查记录，避免重复提交。")
            }) {
                submitted = true
                page.resetBody()
                page.message("${target.label} · 已提交${event.label}")
                page.button("返回") { browser.back() }
            }
        }
    }
}

private fun TerminalPage.showPatch(lines: List<PatchLine>, split: Boolean) {
    val theme = md3Theme(context)
    fun color(kind: PatchKind?) = when (kind) {
        PatchKind.ADD -> theme.primary
        PatchKind.REMOVE -> theme.error
        PatchKind.HEADER -> theme.tertiary
        else -> theme.onSurface
    }
    if (!split) {
        val styled = SpannableString(lines.joinToString("\n") { it.display })
        var start = 0
        for (line in lines) {
            val end = start + line.display.length
            if (end > start) styled.setSpan(ForegroundColorSpan(color(line.kind)), start, end, 0)
            start = end + 1
        }
        document(true).text = styled
        return
    }
    // Each pair shares a row height even if only one side wraps.
    val grid = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = theme.shape(context, theme.surfaceContainerLowest, theme.radiusSmall, theme.outlineVariant)
    }
    val gap = (resources.displayMetrics.density * 4).toInt()
    grid.setPadding(gap, gap, gap, gap)
    for ((left, right) in reviewRows(lines)) {
        val row = LinearLayout(context)
        for (line in listOf(left, right)) row.addView(TextView(context).apply {
            text = line?.display.orEmpty()
            typeface = Typeface.MONOSPACE
            textSize = 12f * theme.font
            includeFontPadding = false
            setPadding(gap, 0, gap, 0)
            setTextColor(color(line?.kind))
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        grid.addView(row)
    }
    append(grid)
}
