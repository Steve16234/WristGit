package dev.wristgit

import android.app.Activity
import java.io.IOException
import java.util.concurrent.ExecutorService

internal class RepositoryBrowser(
    val activity: Activity,
    private val pager: SwipePager,
    initial: TerminalPage,
    private val api: RepositoryApi,
    val pool: ExecutorService,
    val downloads: Downloads,
    private val close: () -> Unit,
    private val unauthorized: (TerminalPage) -> Unit = {},
    private val login: String = ""
) {
    private val history = mutableListOf(initial)
    private val social get() = Community(this, login, api.token, {}, unauthorized)
    private val accent = Preferences(activity)[Options.palette].light
    private var generation = 0

    fun contains(page: TerminalPage) = page in history

    fun previous(): Slide = Slide(history[history.lastIndex - 1]) {
        generation++
        history.removeAt(history.lastIndex)
        if (history.size == 1) close()
    }

    fun back() {
        if (history.size > 1) pager.slideTo(-1, previous())
    }

    fun open(title: String, render: (TerminalPage) -> Unit) {
        val target = TerminalPage(activity)
        target.header(title, ::back)
        pager.slideTo(1, Slide(target) {
            history.add(target)
        })
        render(target)
    }

    private fun <T> load(page: TerminalPage, request: () -> T,
                         onNotFound: (() -> Unit)? = null, show: (T) -> Unit) {
        val id = ++generation
        val status = page.loading("加载中…")
        pool.execute {
            val result = runCatching(request)
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing || generation != id) return@runOnUiThread
                page.removeStatus(status)
                result.fold(show) { error ->
                    when {
                        error is GitHub.Unauthorized -> page.card("登录已失效", "点此重新登录") {
                            unauthorized(page)
                        }
                        error is GitHub.NotFound && onNotFound != null -> onNotFound()
                        else -> page.card("加载失败 · 重试", errorHint(error)) {
                            page.resetBody()
                            load(page, request, onNotFound, show)
                        }
                    }
                }
            }
        }
    }

    fun actions(repo: String, token: String, login: String) = open("Actions") { page ->
        val root = repositoryPath(repo)
        fun display(number: Int, notice: String = "") {
            page.resetBody()
            if (notice.isNotEmpty()) page.message(notice, highlight = true)
            if (token.isNotBlank()) page.actions("运行工作流", "刷新", primary = {
                workflows(repo, token, login) { last -> display(1, last) }
            }, secondary = { display(number) })
            load(page, {
                GitHub.get("$root/actions/runs?per_page=$PAGE_SIZE&page=$number", token)
                    .getJSONArray("workflow_runs")
            }) { rows ->
                page.section("全部运行 · $repo")
                if (rows.length() == 0) page.message("暂无运行记录")
                val screen = RunScreen(this, repo, token)
                for (i in 0 until rows.length()) {
                    val run = rows.getJSONObject(i)
                    val time = beijingStamp(run.text("created_at"))
                    screen.entry(page, run, if (time.isEmpty()) "" else "$time UTC+8")
                }
                paging(page, number, rows.length()) { display(it) }
                if (token.isBlank()) page.button("刷新") { display(number) }
            }
        }
        display(1)
    }

    /** Manual dispatch: pick an active workflow, then the form replaces this page. */
    private fun workflows(repo: String, token: String, login: String, done: (String) -> Unit) {
        open("运行工作流") { page ->
            load(page, {
                GitHub.get("${repositoryPath(repo)}/actions/workflows?per_page=$PAGE_SIZE", token)
                    .getJSONArray("workflows")
            }) { items ->
                page.section("支持手动运行 · $repo")
                val active = (0 until items.length()).map { items.getJSONObject(it) }
                    .filter { it.optString("state") == "active" }
                if (active.isEmpty()) page.message("没有已启用的工作流")
                for (item in active) {
                    val name = item.getString("name")
                    val file = item.getString("path").substringAfterLast('/')
                    val path = workflowPath(repo, item.getLong("id"))
                    page.setting(name, file) {
                        dispatchForm(page, repo, name, file, path, token, login) { notice ->
                            back()
                            done(notice)
                        }
                    }
                }
            }
        }
    }

    private fun dispatchForm(page: TerminalPage, repo: String, name: String, file: String, path: String,
                             token: String, login: String, runs: (String) -> Unit) {
        page.resetBody()
        load(page, {
            val info = GitHub.get("/repos/$repo", token)
            if (info.optBoolean("private", true)) throw IOException("仅支持公开仓库")
            info.getString("default_branch")
        }) { default ->
            page.section(file)
            val ref = android.widget.EditText(activity).apply {
                setSingleLine()
                setText(default)
                hint = "分支或标签"
            }
            page.input(ref)
            page.button("选择分支") {
                open("选择分支") { picker ->
                    fun display(number: Int) {
                        picker.resetBody()
                        load(picker, { api.branches(number) }) { names ->
                            names.forEach { branch -> picker.setting(branch) {
                                ref.setText(branch)
                                back()
                            } }
                            paging(picker, number, names.size, ::display)
                        }
                    }
                    display(1)
                }
            }
            page.section("输入参数 · 可选")
            val params = android.widget.EditText(activity).apply {
                hint = "每行一个，例如 mode=debug"
                minLines = 2
                maxLines = 6
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            }
            page.input(params)
            page.message("仅支持 workflow_dispatch。留空使用默认参数，请勿输入密钥。")
            var sent = false
            page.button("确认运行", primary = true) {
                if (ref.text.isBlank()) {
                    ref.error = "请输入分支或标签"
                    return@button
                }
                val payload = try {
                    dispatchPayload(ref.text.toString(), params.text.toString())
                } catch (error: IllegalArgumentException) {
                    params.error = error.message
                    return@button
                }
                val dialog = android.app.AlertDialog.Builder(activity)
                    .setTitle("运行工作流？")
                    .setMessage("$repo\n$name · $file\n分支或标签：${payload.getString("ref")}\n账号：$login\n可能触发发布或部署。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("运行") { _, _ ->
                        if (sent) return@setPositiveButton
                        sent = true
                        val id = ++generation
                        page.resetBody()
                        page.loading("正在提交…")
                        pool.execute {
                            val result = runCatching { GitHub.dispatch("$path/dispatches", token, payload) }
                            activity.runOnUiThread {
                                if (activity.isDestroyed || activity.isFinishing || generation != id) return@runOnUiThread
                                val error = result.exceptionOrNull()
                                runs(when (error) {
                                    null -> "已提交，记录可能稍后出现"
                                    is DispatchRejected -> error.message.orEmpty()
                                    else -> "结果未知，请先刷新记录，避免重复运行"
                                })
                            }
                        }
                    }.create()
                if (Preferences(activity)[Options.secure]) {
                    dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                }
                dialog.show()
            }
            page.button("返回运行列表") { runs("") }
        }
    }


    fun readme(source: SourceFile? = null) = open("README") { page ->
        if (source != null) file(page, source) else load(page, api::readme, onNotFound = {
            page.message("此仓库暂无可访问的 README")
        }) { file(page, it) }
    }

    fun directory(path: String = "", ref: String? = null) {
        open(path.substringAfterLast('/').ifEmpty { "浏览代码" }) { page ->
            load(page, { api.directory(path, ref) }) { entries ->
                fun display(start: Int, query: String = "", editing: Boolean = false) {
                    page.resetBody()
                    if (editing) {
                        page.section("筛选当前目录")
                        val field = android.widget.EditText(activity).apply {
                            setSingleLine()
                            hint = "文件或文件夹名称"
                            setText(query)
                            setSelection(length())
                        }
                        page.input(field)
                        page.actions("筛选", "取消", primary = {
                            display(0, field.text.toString().trim())
                        }, secondary = { display(start, query) })
                        return
                    }
                    if (path.isEmpty()) {
                        page.setting("切换分支", ref ?: "默认分支", icon = R.drawable.ic_repo) { branches() }
                    } else page.section(path)
                    if (api.token.isNotBlank()) {
                        page.button("新建文件") {
                            val dir = path.trimEnd('/')
                            social.fileEditor(api.repo, ref, "", null,
                                if (dir.isEmpty()) "" else "$dir/", creating = true)
                        }
                    }
                    val matches = if (query.isEmpty()) entries else entries.filter {
                        it.name.contains(query, ignoreCase = true)
                    }
                    if (entries.isEmpty()) page.message("空目录")
                    else if (query.isEmpty()) {
                        page.setting("筛选名称", "共 ${entries.size} 项") { display(start, query, true) }
                    } else {
                        page.setting("匹配 ${matches.size} 项 · 修改", query) { display(start, query, true) }
                        page.button("清除筛选") { display(0) }
                    }
                    if (matches.size > PAGE_SIZE) {
                        page.section("${start + 1}–${minOf(start + PAGE_SIZE, matches.size)} / ${matches.size}")
                    }
                    for (entry in matches.drop(start).take(PAGE_SIZE)) {
                        if (entry.type == "dir") {
                            page.setting(entry.name, icon = R.drawable.ic_folder) { directory(entry.path, ref) }
                        } else {
                            page.setting(entry.name, bytesLabel(entry.size), icon = R.drawable.ic_file) {
                                open(entry.name) { target ->
                                    load(target, { api.file(entry, ref) }) { file(target, it, ref) }
                                }
                            }
                        }
                    }
                    if (entries.size >= 1000) page.message("GitHub 目录接口最多返回 1000 项")
                    if (start + PAGE_SIZE < matches.size) page.button("下一页") { display(start + PAGE_SIZE, query) }
                    if (start > 0) page.button("上一页") { display(start - PAGE_SIZE, query) }
                }
                display(0)
            }
        }
    }

    private fun branches() {
        open("选择分支") { page ->
            fun display(number: Int) {
                page.resetBody()
                load(page, { api.branches(number) }) { names ->
                    if (names.isEmpty()) page.message("没有更多分支")
                    for (name in names) page.setting(name) { directory(ref = name) }
                    paging(page, number, names.size, ::display)
                }
            }
            display(1)
        }
    }

    fun paging(page: TerminalPage, number: Int, count: Int, display: (Int) -> Unit) {
        if (count == PAGE_SIZE) page.button("下一页") { display(number + 1) }
        if (number > 1) page.button("上一页") { display(number - 1) }
    }

    private fun file(page: TerminalPage, source: SourceFile, ref: String? = null) {
        val entry = source.entry
        val download = Download(entry.name, entry.url, entry.size)
        val content = source.text
        val canRender = source.markdown && entry.size <= MD_LIMIT
        val chunks = content?.let(::sourceChunks).orEmpty()
        fun display(preview: Boolean, index: Int = 0, numbers: Boolean = true) {
            generation++
            page.resetBody()
            page.section(entry.name + " · " + bytesLabel(entry.size))
            if (download.valid()) page.button("下载文件") { confirm(download) }
            else page.message("此文件没有公开下载链接")
            if (api.token.isNotBlank() && content != null && entry.size <= MD_LIMIT) {
                page.button("编辑文件") {
                    social.fileEditor(api.repo, ref, content, source.sha, entry.path, creating = false)
                }
                page.button("删除文件") { social.deleteFile(api.repo, entry.path, ref, source.sha) }
            }
            if (content.isNullOrEmpty()) {
                page.message(source.warning ?: "空文件")
                return
            }
            if (canRender) {
                page.button(if (preview) "查看源码" else "Markdown 预览") { display(!preview) }
            } else if (source.markdown) page.message("超过 96 KB，仅显示源码")
            if (preview) {
                markdown(page, content, entry.url.takeIf { download.valid() })
                return
            }
            val chunk = chunks[index]
            page.button(if (numbers) "隐藏行号" else "显示行号") { display(false, index, !numbers) }
            page.section("第 ${index + 1} / ${chunks.size} 页")
            page.document(true).text = sourceText(chunk, numbers, accent)
            if (index < chunks.lastIndex) page.button("下一页") { display(false, index + 1, numbers) }
            if (index > 0) page.button("上一页") { display(false, index - 1, numbers) }
        }
        display(canRender)
    }

    private fun markdown(page: TerminalPage, text: String, base: String? = null) {
        if (text.isBlank()) {
            page.message("暂无正文")
            return
        }
        val renderer = markdownRenderer(activity, base, accent)
        load(page, {
            try {
                renderer.toMarkdown(text.take(MD_LIMIT))
            } catch (_: Exception) {
                null
            } catch (_: StackOverflowError) {
                null
            }
        }) { parsed ->
            val view = page.document(false)
            if (parsed == null) view.text = text else renderer.setParsedMarkdown(view, parsed)
        }
    }

    fun article(title: String, body: String) = open(title) { page ->
        page.section(title)
        markdown(page, body)
    }

    fun releases() {
        open("Releases") { page ->
            fun display(number: Int) {
                page.resetBody()
                load(page, { api.releases(number) }) { releases ->
                    if (releases.isEmpty()) page.message(if (number == 1) "暂无发布版本" else "没有更多版本")
                    for (item in releases) {
                        val type = if (item.prerelease) "预发布" else "正式版"
                        page.card(item.name, item.tag + " · " + item.date, "$type · ${item.assets.size} 个附件") {
                            release(item)
                        }
                    }
                    paging(page, number, releases.size, ::display)
                }
            }
            display(1)
        }
    }

    private fun release(item: Release) = open(item.tag) { page ->
        page.card(item.name, item.date)
        page.section("发布附件")
        if (item.assets.isEmpty()) page.message("此版本未上传附件")
        for (asset in item.assets) {
            page.setting(asset.name, bytesLabel(asset.size), icon = R.drawable.ic_download) { confirm(asset) }
        }
        if (item.archives.isNotEmpty()) page.section("源码压缩包")
        for (archive in item.archives) {
            page.setting(archive.name, icon = R.drawable.ic_download) { confirm(archive) }
        }
        page.section("版本说明")
        markdown(page, item.notes)
    }

    private fun confirm(download: Download) = open("确认下载") { page ->
        page.card(download.filename(), bytesLabel(download.size), "保存到系统下载目录")
        if (download.valid()) {
            if (GitHub.accelerationEnabled) {
                page.message("经加速线路下载，保存到系统下载目录；也可改用系统网络。", 12)
                page.button("经加速线路下载", primary = true) {
                    downloads.startRelay(RelayDownload(download.name, download.url, api.token, download.size))
                    back()
                }
                page.button("使用系统网络下载") {
                    downloads.start(download)
                    back()
                }
            } else {
                page.button("开始下载", primary = true) {
                    downloads.start(download)
                    back()
                }
            }
        } else page.message("仅支持公开 GitHub 下载链接")
        page.button("取消", action = ::back)
    }

    fun tasks() = open("下载管理") { page ->
        fun refresh() {
            page.resetBody()
            load(page, downloads::recent) { items ->
                page.button("刷新进度", action = ::refresh)
                if (items.isEmpty()) page.message("暂无下载任务")
                for ((title, state) in items) page.card(title, state)
                if (downloads.active()) page.postDelayed({ if (page.isAttachedToWindow) refresh() }, 1500)
            }
        }
        refresh()
    }
}
