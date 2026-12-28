package dev.wristgit

import android.view.View
import org.json.JSONObject

internal class RunScreen(
    private val browser: RepositoryBrowser,
    private val repo: String,
    private val token: String
) {
    private val activity = browser.activity

    // Removing the loading row on refresh invalidates that request, including stale failures.
    private fun <T> read(page: TerminalPage, work: () -> T, show: (T) -> Unit) {
        val marker = page.loading("正在加载…")
        browser.pool.execute {
            val result = runCatching(work)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed || marker.parent == null) return@runOnUiThread
                page.removeStatus(marker)
                result.fold(show) { error ->
                    lateinit var retry: View
                    retry = page.button("${userMessage(error)} · 重试") {
                        page.removeStatus(retry)
                        read(page, work, show)
                    }
                }
            }
        }
    }

    /** One run in the all-runs list; tapping opens its diagram and artifacts. */
    fun entry(page: TerminalPage, run: JSONObject, meta: String) {
        val name = run.text("name").ifBlank { run.text("path").substringAfterLast('/') }
        page.card(
            "#${run.optInt("run_number")} · ${runState(run)}",
            "$name · ${run.text("head_branch")} · ${run.text("event")}",
            meta
        ) { detail(run) }
    }

    /** Run detail with its own refresh; a run opened from any list lands here. */
    fun detail(run: JSONObject, title: String = "运行 #${run.optInt("run_number")}") {
        browser.open(title) { page ->
            fun refresh() {
                page.resetBody()
                page.button("刷新流程图") { refresh() }
                diagram(page, run, 1) { artifacts(page, run) }
            }
            refresh()
        }
    }

    private fun diagram(page: TerminalPage, run: JSONObject, number: Int, after: (() -> Unit)? = null) {
        val attempt = run.optInt("run_attempt", 1).coerceAtLeast(1)
        page.section("流程图 · 第 $attempt 次尝试")
        read(page, {
            val result = GitHub.get(runJobsPath(repo, run.getLong("id"), attempt, number), token)
            val jobs = result.getJSONArray("jobs")
            val rows = List(jobs.length()) { jobs.getJSONObject(it) }
            val more = number * 50 < result.optInt("total_count")
            val source = if (rows.size > 1 && number == 1 && !more) workflowSource(repo, run, token) else null
            jobGraph(rows, source) to more
        }) { (graph, more) ->
            if (graph.nodes.isEmpty()) page.message("尚无任务，请稍后刷新")
            else {
                page.message(if (!graph.resolved && graph.nodes.size > 1) "依赖未确认 · 点任务看分步日志" else "点任务查看分步日志", 12)
                page.jobDiagram(
                    graph,
                    run.text("path").substringAfterLast('/'),
                    run.text("event")
                ) { job -> jobSteps(job) }
            }
            if (more) page.button("下一页任务") {
                browser.open("任务 · 第 ${number + 1} 页") { next -> diagram(next, run, number + 1) }
            }
            after?.invoke()
        }
    }

    /** Actions artifacts of one run; downloads use the relay when it is enabled. */
    private fun artifacts(page: TerminalPage, run: JSONObject) {
        if (token.isBlank()) return
        val runId = run.optLong("id")
        if (runId <= 0) return
        read(page, {
            GitHub.get("${repositoryPath(repo)}/actions/runs/$runId/artifacts?per_page=100", token)
                .optJSONArray("artifacts")
        }) { items ->
            page.section("产物")
            if (items == null || items.length() == 0) {
                page.message("暂无产物")
                return@read
            }
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val request = artifactDownload(item, token) ?: continue
                val expired = item.optBoolean("expired")
                val meta = bytesLabel(item.optLong("size_in_bytes", -1)) + if (expired) " · 已过期" else ""
                page.setting(request.name, meta, icon = R.drawable.ic_download) {
                    confirmArtifact(request, expired)
                }
            }
        }
    }

    private fun confirmArtifact(request: RelayDownload, expired: Boolean) = browser.open("确认下载") { page ->
        page.card(request.name, bytesLabel(request.size), "保存到系统下载目录")
        if (expired) page.message("产物已过期，可能无法下载。", 12)
        if (GitHub.accelerationEnabled) page.message("经加速线路下载。", 12)
        page.button(if (GitHub.accelerationEnabled) "经加速线路下载" else "下载产物", primary = true) {
            browser.downloads.startRelay(request)
            browser.back()
        }
        page.button("取消", action = browser::back)
    }

    /** A job opens on its step list by default; the whole job log stays one tap away. */
    private fun jobSteps(job: JSONObject) {
        val steps = job.optJSONArray("steps")
        if (steps == null || !jobHasSteps(job)) {
            jobLogs(job, null)
            return
        }
        browser.open(job.text("name")) { page ->
            lateinit var refresh: () -> Unit
            fun display(current: JSONObject) {
                page.resetBody()
                page.actions("完整日志", "刷新", false, { jobLogs(current, null) }) { refresh() }
                page.section("分步日志")
                val list = current.optJSONArray("steps")
                if (list == null || !jobHasSteps(current)) {
                    page.message("暂无步骤，请刷新")
                    return
                }
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    page.setting("${item.optInt("number")} · ${item.text("name")}", runState(item)) {
                        jobLogs(current, item)
                    }
                }
            }
            refresh = {
                page.resetBody()
                read(page, {
                    GitHub.get("${repositoryPath(repo)}/actions/jobs/${job.getLong("id")}", token)
                }, ::display)
            }
            display(job)
        }
    }

    private fun jobLogs(job: JSONObject, step: JSONObject?) {
        val title = step?.text("name") ?: job.text("name")
        val steps = job.optJSONArray("steps")
        browser.open(title) { page ->
            fun refresh() {
                page.resetBody()
                if (steps != null && steps.length() > 0) {
                    if (step == null) page.actions("分步日志", "刷新", false, { jobSteps(job) }, ::refresh)
                    else page.actions("完整日志", "刷新", false, { jobLogs(job, null) }, ::refresh)
                } else page.button("刷新日志") { refresh() }
                if ((step ?: job).text("conclusion") == "skipped") {
                    page.message("已跳过，没有日志")
                    return
                }
                if (GitHub.accelerationEnabled) page.message("日志已启用加速线路", 12)
                read(page, {
                    GitHub.jobLog(repo, job.getLong("id"), step?.getInt("number"), token)
                }) { log ->
                    val pages = sourceChunks(log.text)
                    if (pages.isEmpty()) page.message("暂无输出，完成后可刷新")
                    else {
                        val label = page.message("", 12) as android.widget.TextView
                        lateinit var output: android.widget.TextView
                        var index = pages.lastIndex
                        fun display(next: Int) {
                            index = next.coerceIn(0, pages.lastIndex)
                            label.text = "日志 ${index + 1} / ${pages.size}" + if (log.clipped) " · 仅末尾 128 KB" else ""
                            output.text = pages[index].value
                            page.body.scrollTo(0, 0)
                        }
                        if (pages.size > 1) {
                            page.actions("上一页", "下一页", false, { display(index - 1) }, { display(index + 1) })
                            page.actions("首页", "末页", false, { display(0) }, { display(pages.lastIndex) })
                        }
                        output = page.document(true)
                        display(index)
                    }
                }
            }
            refresh()
        }
    }
}
