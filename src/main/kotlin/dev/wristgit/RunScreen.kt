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
            page.resetBody()
            page.section("分步日志")
            for (i in 0 until steps.length()) {
                val item = steps.optJSONObject(i) ?: continue
                page.setting("${item.optInt("number")} · ${item.text("name")}", runState(item)) {
                    jobLogs(job, item)
                }
            }
            page.button("查看完整日志") { jobLogs(job, null) }
        }
    }

    private fun waitingMessage(step: JSONObject?): String = when {
        step == null -> "任务仍在运行，完成后自动加载完整日志，可先看已完成步骤"
        step.text("status") in setOf("queued", "waiting", "pending") -> "步骤尚未开始，完成后自动加载日志"
        else -> "步骤运行中，完成后自动加载日志"
    }

    private fun jobLogs(job: JSONObject, step: JSONObject?) {
        val title = step?.text("name") ?: job.text("name")
        val steps = job.optJSONArray("steps")
        val target = step ?: job
        val finished = target.text("status") == "completed"
        browser.open(title) { page ->
            var load = 0
            fun alive(id: Int) = id == load && !activity.isFinishing && !activity.isDestroyed && page.parent != null

            fun refresh() {
                val id = ++load
                page.resetBody()
                if (steps != null && steps.length() > 0) {
                    if (step == null) page.actions("分步日志", "刷新", false, { jobSteps(job) }, ::refresh)
                    else page.actions("完整日志", "刷新", false, { jobLogs(job, null) }, ::refresh)
                } else page.button("刷新日志") { refresh() }
                if (target.text("conclusion") == "skipped") {
                    page.message("已跳过，没有日志")
                    return
                }
                if (GitHub.accelerationEnabled) page.message("加速模式已开启，日志优先直连", 12)
                val label = page.message(if (finished) "正在加载日志…" else waitingMessage(step), 12) as android.widget.TextView
                var clipped = false
                var pages: List<SourceChunk> = emptyList()
                var index = 0
                lateinit var output: android.widget.TextView
                lateinit var pagerRow: View
                lateinit var edgeRow: View
                fun display(next: Int) {
                    index = next.coerceIn(0, pages.lastIndex)
                    label.text = "日志 ${index + 1} / ${pages.size}" + if (clipped) " · 仅末尾 128 KB" else ""
                    output.text = pages[index].value
                    page.body.scrollTo(0, 0)
                }
                // Controls sit above the text, so create them hidden and reveal once paginated.
                pagerRow = page.actions("上一页", "下一页", false, { display(index - 1) }, { display(index + 1) })
                pagerRow.visibility = View.GONE
                edgeRow = page.actions("首页", "末页", false, { display(0) }, { display(pages.lastIndex) })
                edgeRow.visibility = View.GONE
                output = page.document(true)

                fun show(log: JobLog) {
                    clipped = log.clipped
                    pages = sourceChunks(log.text)
                    if (pages.isEmpty()) {
                        label.text = "暂无输出，完成后可刷新"
                        output.text = ""
                        return
                    }
                    output.visibility = View.VISIBLE
                    if (pages.size > 1) {
                        pagerRow.visibility = View.VISIBLE
                        edgeRow.visibility = View.VISIBLE
                    }
                    display(pages.lastIndex)
                }

                fun fail(error: Throwable) {
                    label.text = userMessage(error)
                    output.visibility = View.GONE
                    page.button("重试日志") { refresh() }
                }

                fun loadOnce() {
                    val id = load
                    browser.pool.execute {
                        val result = runCatching {
                            GitHub.jobLog(repo, job.getLong("id"), step?.getInt("number"), token,
                                cancelled = { !alive(id) },
                                onProgress = { snapshot ->
                                    activity.runOnUiThread {
                                        if (!alive(id)) return@runOnUiThread
                                        // Follow the live tail while the rest of the log streams in.
                                        label.text = "正在加载日志…"
                                        val text = snapshot.text
                                        output.text = if (text.length > 6000) "…" + text.takeLast(6000) else text
                                    }
                                })
                        }
                        activity.runOnUiThread {
                            if (!alive(id)) return@runOnUiThread
                            result.fold({ show(it) }) { error ->
                                when {
                                    error is LogCancelled -> Unit
                                    error is LogPending && !finished -> {
                                        // Completed steps have logs right away; poll until this one finishes.
                                        label.text = waitingMessage(step)
                                        page.postDelayed({ if (alive(id)) loadOnce() }, 5000)
                                    }
                                    else -> fail(error)
                                }
                            }
                        }
                    }
                }
                loadOnce()
            }
            refresh()
        }
    }
}
