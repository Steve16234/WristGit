package dev.wristgit

import android.view.View
import org.json.JSONObject

internal class RunScreen(
    private val browser: RepositoryBrowser,
    private val repo: String,
    private val token: String,
    private val community: Community? = null
) {
    private val activity = browser.activity

    // Removing the loading row on refresh invalidates that request, including stale failures.
    /**
     * Runs [work] off the main thread and renders it with [show]. When [retryButton] is false the
     * failure is shown as plain text, for pages whose top bar already offers a refresh action.
     */
    private fun <T> read(page: TerminalPage, work: () -> T, retryButton: Boolean = true, show: (T) -> Unit) {
        val marker = page.loading(str(R.string.s_0642))
        browser.pool.execute {
            val result = runCatching(work)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed || marker.parent == null) return@runOnUiThread
                page.removeStatus(marker)
                result.fold(show) { error ->
                    if (!retryButton) {
                        page.message(userMessage(error), 12)
                        return@fold
                    }
                    lateinit var retry: View
                    retry = page.button(str(R.string.s_0111, (userMessage(error)))) {
                        page.removeStatus(retry)
                        read(page, work, retryButton, show)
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
    fun detail(run: JSONObject, title: String = str(R.string.s_0643, (run.optInt("run_number")))) {
        browser.open(title) { page ->
            fun display(current: JSONObject?) {
                page.resetBody()
                if (current == null) {
                    read(page, { GitHub.get(ciRunPath(repo, run.getLong("id")), token) }) { display(it) }
                    return
                }
                page.contextLine("$repo · ${runState(current)}")
                val action = ciAction(current)
                val account = community
                if (action != null && account != null && account.signedIn) {
                    page.actions(str(R.string.s_0090), action.label, false, { display(null) }) {
                        val target = "$repo\n#${current.optInt("run_number")} · ID ${current.getLong("id")}" +
                            "\n第 ${current.getInt("run_attempt")} 次 · ${current.text("name")}" +
                            "\n${current.text("head_branch")}"
                        account.confirm(page, action.label, target, {
                            submitCiAction(repo, current, action,
                                { GitHub.get(it, token) }, { GitHub.change(it, token, "POST") })
                        }, onUnconfirmed = { display(null) }, success = "请求已受理，请刷新查看进度") {
                            display(null)
                        }
                    }
                } else page.button(str(R.string.s_0644)) { display(null) }
                diagram(page, current, 1) { artifacts(page, current) }
            }
            display(run)
        }
    }

    private fun diagram(page: TerminalPage, run: JSONObject, number: Int, after: (() -> Unit)? = null) {
        val attempt = run.optInt("run_attempt", 1).coerceAtLeast(1)
        page.section(str(R.string.s_0645, attempt))
        read(page, {
            val result = GitHub.get(runJobsPath(repo, run.getLong("id"), attempt, number), token)
            val jobs = result.getJSONArray("jobs")
            val rows = List(jobs.length()) { jobs.getJSONObject(it) }
            val more = number * 50 < result.optInt("total_count")
            val source = if (rows.size > 1 && number == 1 && !more) workflowSource(repo, run, token) else null
            jobGraph(rows, source) to more
        }) { (graph, more) ->
            if (graph.nodes.isEmpty()) page.message(str(R.string.s_0646))
            else {
                graph.nodes.map { it.job }.filter { jobOutcome(it) == JobOutcome.FAILURE }.forEach { job ->
                    val step = failedStep(job)
                    val label = if (step == null) "查看任务日志"
                        else "步骤 ${step.optInt("number")} · ${step.text("name")} · 查看日志"
                    page.setting("失败 · ${job.text("name")}", label) { jobLogs(job, step) }
                }
                page.message(if (!graph.resolved && graph.nodes.size > 1) str(R.string.s_0647) else str(R.string.s_0648), 12)
                page.jobDiagram(
                    graph,
                    run.text("path").substringAfterLast('/'),
                    run.text("event")
                ) { job -> jobSteps(job) }
            }
            if (more) page.button(str(R.string.s_0649)) {
                browser.open(str(R.string.s_0650, (number + 1))) { next -> diagram(next, run, number + 1) }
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
            page.section(str(R.string.s_0651))
            if (items == null || items.length() == 0) {
                page.message(str(R.string.s_0652))
                return@read
            }
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val request = artifactDownload(item, token) ?: continue
                val expired = item.optBoolean("expired")
                val meta = bytesLabel(item.optLong("size_in_bytes", -1)) + if (expired) str(R.string.s_0653) else ""
                page.setting(request.name, meta, icon = R.drawable.ic_download) {
                    confirmArtifact(request, expired)
                }
            }
        }
    }

    private fun confirmArtifact(request: RelayDownload, expired: Boolean) = browser.open(str(R.string.s_0633)) { page ->
        page.card(request.name, bytesLabel(request.size), str(R.string.s_0634))
        if (expired) page.message(str(R.string.s_0654), 12)
        if (GitHub.accelerationEnabled) page.message(str(R.string.s_0655), 12)
        page.button(if (GitHub.accelerationEnabled) str(R.string.s_0636) else str(R.string.s_0656), primary = true) {
            browser.downloads.startRelay(request)
            browser.back()
        }
        page.button(str(R.string.s_0113), action = browser::back)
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
                page.actions(str(R.string.s_0657), str(R.string.s_0090), false, { jobLogs(current, null) }) { refresh() }
                page.section(str(R.string.s_0658))
                val list = current.optJSONArray("steps")
                if (list == null || !jobHasSteps(current)) {
                    page.message(str(R.string.s_0659))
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
                }, show = ::display)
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
                    if (step == null) page.actions(str(R.string.s_0658), str(R.string.s_0090), false, { jobSteps(job) }, ::refresh)
                    else page.actions(str(R.string.s_0657), str(R.string.s_0090), false, { jobLogs(job, null) }, ::refresh)
                } else page.button(str(R.string.s_0660)) { refresh() }
                if ((step ?: job).text("conclusion") == "skipped") {
                    page.message(str(R.string.s_0661))
                    return
                }
                if (GitHub.accelerationEnabled) page.message(str(R.string.s_0662), 12)
                read(page, {
                    GitHub.jobLog(repo, job.getLong("id"), step?.getInt("number"), token)
                }, retryButton = false) { log ->
                    val pages = sourceChunks(log.text)
                    if (pages.isEmpty()) page.message(str(R.string.s_0663))
                    else {
                        val label = page.message("", 12) as android.widget.TextView
                        lateinit var output: android.widget.TextView
                        var index = pages.lastIndex
                        fun display(next: Int) {
                            index = next.coerceIn(0, pages.lastIndex)
                            label.text = str(R.string.log_page_note, (index + 1), (pages.size), if (log.clipped) str(R.string.s_0665) else "")
                            output.text = pages[index].value
                            page.body.scrollTo(0, 0)
                        }
                        if (pages.size > 1) {
                            page.actions(str(R.string.s_0367), str(R.string.s_0366), false, { display(index - 1) }, { display(index + 1) })
                            page.actions(str(R.string.s_0666), str(R.string.s_0667), false, { display(0) }, { display(pages.lastIndex) })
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
