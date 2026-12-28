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
        val status = page.loading(str(R.string.s_0108))
        pool.execute {
            val result = runCatching(request)
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing || generation != id) return@runOnUiThread
                page.removeStatus(status)
                result.fold(show) { error ->
                    when {
                        error is GitHub.Unauthorized -> page.card(str(R.string.s_0109), str(R.string.s_0110)) {
                            unauthorized(page)
                        }
                        error is GitHub.NotFound && onNotFound != null -> onNotFound()
                        else -> page.card(str(R.string.s_0584), errorHint(error)) {
                            page.resetBody()
                            load(page, request, onNotFound, show)
                        }
                    }
                }
            }
        }
    }

    fun actions(repo: String, token: String, login: String) = open(str(R.string.nav_actions)) { page ->
        val root = repositoryPath(repo)
        fun display(number: Int, notice: String = "") {
            page.resetBody()
            if (notice.isNotEmpty()) page.message(notice, highlight = true)
            if (token.isNotBlank()) page.actions(str(R.string.s_0585), str(R.string.s_0090), primary = {
                workflows(repo, token, login) { last -> display(1, last) }
            }, secondary = { display(number) })
            load(page, {
                GitHub.get("$root/actions/runs?per_page=$PAGE_SIZE&page=$number", token)
                    .getJSONArray("workflow_runs")
            }) { rows ->
                page.section(str(R.string.s_0586, repo))
                if (rows.length() == 0) page.message(str(R.string.s_0587))
                val screen = RunScreen(this, repo, token)
                for (i in 0 until rows.length()) {
                    val run = rows.getJSONObject(i)
                    val time = beijingStamp(run.text("created_at"))
                    screen.entry(page, run, if (time.isEmpty()) "" else str(R.string.time_utc8, time))
                }
                paging(page, number, rows.length()) { display(it) }
                if (token.isBlank()) page.button(str(R.string.s_0090)) { display(number) }
            }
        }
        display(1)
    }

    /** Manual dispatch: pick an active workflow, then the form replaces this page. */
    private fun workflows(repo: String, token: String, login: String, done: (String) -> Unit) {
        open(str(R.string.s_0585)) { page ->
            load(page, {
                GitHub.get("${repositoryPath(repo)}/actions/workflows?per_page=$PAGE_SIZE", token)
                    .getJSONArray("workflows")
            }) { items ->
                page.section(str(R.string.s_0588, repo))
                val active = (0 until items.length()).map { items.getJSONObject(it) }
                    .filter { it.optString("state") == "active" }
                if (active.isEmpty()) page.message(str(R.string.s_0589))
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
            if (info.optBoolean("private", true)) throw IOException(str(R.string.s_0218))
            info.getString("default_branch")
        }) { default ->
            page.section(file)
            val ref = android.widget.EditText(activity).apply {
                setSingleLine()
                setText(default)
                hint = str(R.string.s_0590)
            }
            page.input(ref)
            page.button(str(R.string.s_0591)) {
                open(str(R.string.s_0591)) { picker ->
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
            page.section(str(R.string.s_0592))
            val params = android.widget.EditText(activity).apply {
                hint = str(R.string.s_0593)
                minLines = 2
                maxLines = 6
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            }
            page.input(params)
            page.message(str(R.string.s_0594))
            var sent = false
            page.button(str(R.string.s_0595), primary = true) {
                if (ref.text.isBlank()) {
                    ref.error = str(R.string.s_0596)
                    return@button
                }
                val payload = try {
                    dispatchPayload(ref.text.toString(), params.text.toString())
                } catch (error: IllegalArgumentException) {
                    params.error = error.message
                    return@button
                }
                val dialog = android.app.AlertDialog.Builder(activity)
                    .setTitle(str(R.string.s_0597))
                    .setMessage(str(R.string.s_0598, repo, name, file, (payload.getString("ref")), login))
                    .setNegativeButton(str(R.string.s_0113), null)
                    .setPositiveButton(str(R.string.s_0599)) { _, _ ->
                        if (sent) return@setPositiveButton
                        sent = true
                        val id = ++generation
                        page.resetBody()
                        page.loading(str(R.string.s_0600))
                        pool.execute {
                            val result = runCatching { GitHub.dispatch("$path/dispatches", token, payload) }
                            activity.runOnUiThread {
                                if (activity.isDestroyed || activity.isFinishing || generation != id) return@runOnUiThread
                                val error = result.exceptionOrNull()
                                runs(when (error) {
                                    null -> str(R.string.s_0601)
                                    is DispatchRejected -> error.message.orEmpty()
                                    else -> str(R.string.s_0602)
                                })
                            }
                        }
                    }.create()
                if (Preferences(activity)[Options.secure]) {
                    dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                }
                dialog.show()
            }
            page.button(str(R.string.s_0603)) { runs("") }
        }
    }


    fun readme(source: SourceFile? = null) = open(str(R.string.section_readme)) { page ->
        if (source != null) file(page, source) else load(page, api::readme, onNotFound = {
            page.message(str(R.string.s_0282))
        }) { file(page, it) }
    }

    fun directory(path: String = "", ref: String? = null) {
        open(path.substringAfterLast('/').ifEmpty { str(R.string.s_0604) }) { page ->
            load(page, { api.directory(path, ref) }) { entries ->
                fun display(start: Int, query: String = "", editing: Boolean = false) {
                    page.resetBody()
                    if (editing) {
                        page.section(str(R.string.s_0605))
                        val field = android.widget.EditText(activity).apply {
                            setSingleLine()
                            hint = str(R.string.s_0606)
                            setText(query)
                            setSelection(length())
                        }
                        page.input(field)
                        page.actions(str(R.string.s_0607), str(R.string.s_0113), primary = {
                            display(0, field.text.toString().trim())
                        }, secondary = { display(start, query) })
                        return
                    }
                    if (path.isEmpty()) {
                        page.setting(str(R.string.s_0608), ref ?: str(R.string.s_0046), icon = R.drawable.ic_repo) { branches() }
                    } else page.section(path)
                    if (api.token.isNotBlank()) {
                        page.button(str(R.string.s_0032)) {
                            val dir = path.trimEnd('/')
                            social.fileEditor(api.repo, ref, "", null,
                                if (dir.isEmpty()) "" else "$dir/", creating = true)
                        }
                    }
                    val matches = if (query.isEmpty()) entries else entries.filter {
                        it.name.contains(query, ignoreCase = true)
                    }
                    if (entries.isEmpty()) page.message(str(R.string.s_0609))
                    else if (query.isEmpty()) {
                        page.setting(str(R.string.s_0610), str(R.string.s_0611, (entries.size))) { display(start, query, true) }
                    } else {
                        page.setting(str(R.string.s_0612, (matches.size)), query) { display(start, query, true) }
                        page.button(str(R.string.s_0613)) { display(0) }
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
                    if (entries.size >= 1000) page.message(str(R.string.s_0614))
                    if (start + PAGE_SIZE < matches.size) page.button(str(R.string.s_0366)) { display(start + PAGE_SIZE, query) }
                    if (start > 0) page.button(str(R.string.s_0367)) { display(start - PAGE_SIZE, query) }
                }
                display(0)
            }
        }
    }

    private fun branches() {
        open(str(R.string.s_0591)) { page ->
            fun display(number: Int) {
                page.resetBody()
                load(page, { api.branches(number) }) { names ->
                    if (names.isEmpty()) page.message(str(R.string.s_0062))
                    for (name in names) page.setting(name) { directory(ref = name) }
                    paging(page, number, names.size, ::display)
                }
            }
            display(1)
        }
    }

    fun paging(page: TerminalPage, number: Int, count: Int, display: (Int) -> Unit) {
        if (count == PAGE_SIZE) page.button(str(R.string.s_0366)) { display(number + 1) }
        if (number > 1) page.button(str(R.string.s_0367)) { display(number - 1) }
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
            if (download.valid()) page.button(str(R.string.s_0615)) { confirm(download) }
            else page.message(str(R.string.s_0616))
            if (api.token.isNotBlank() && content != null && entry.size <= MD_LIMIT) {
                page.button(str(R.string.s_0033)) {
                    social.fileEditor(api.repo, ref, content, source.sha, entry.path, creating = false)
                }
                page.button(str(R.string.s_0052)) { social.deleteFile(api.repo, entry.path, ref, source.sha) }
            }
            if (content.isNullOrEmpty()) {
                page.message(source.warning ?: str(R.string.s_0617))
                return
            }
            if (canRender) {
                page.button(if (preview) str(R.string.s_0618) else str(R.string.s_0619)) { display(!preview) }
            } else if (source.markdown) page.message(str(R.string.s_0620))
            if (preview) {
                markdown(page, content, entry.url.takeIf { download.valid() })
                return
            }
            val chunk = chunks[index]
            page.button(if (numbers) str(R.string.s_0621) else str(R.string.s_0622)) { display(false, index, !numbers) }
            page.section(str(R.string.s_0623, (index + 1), (chunks.size)))
            page.document(true).text = sourceText(chunk, numbers, accent)
            if (index < chunks.lastIndex) page.button(str(R.string.s_0366)) { display(false, index + 1, numbers) }
            if (index > 0) page.button(str(R.string.s_0367)) { display(false, index - 1, numbers) }
        }
        display(canRender)
    }

    private fun markdown(page: TerminalPage, text: String, base: String? = null) {
        if (text.isBlank()) {
            page.message(str(R.string.s_0178))
            return
        }
        val renderer = markdownRenderer(activity, base, accent)
        load(page, {
            try {
                renderer.toMarkdown(markdownHtmlImages(text.take(MD_LIMIT)))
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
        open(str(R.string.nav_releases)) { page ->
            fun display(number: Int) {
                page.resetBody()
                load(page, { api.releases(number) }) { releases ->
                    if (releases.isEmpty()) page.message(if (number == 1) str(R.string.s_0624) else str(R.string.s_0625))
                    for (item in releases) {
                        val type = if (item.prerelease) str(R.string.s_0626) else str(R.string.s_0627)
                        page.card(item.name, item.tag + " · " + item.date, str(R.string.s_0628, type, (item.assets.size))) {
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
        page.section(str(R.string.s_0629))
        if (item.assets.isEmpty()) page.message(str(R.string.s_0630))
        for (asset in item.assets) {
            page.setting(asset.name, bytesLabel(asset.size), icon = R.drawable.ic_download) { confirm(asset) }
        }
        if (item.archives.isNotEmpty()) page.section(str(R.string.s_0631))
        for (archive in item.archives) {
            page.setting(archive.name, icon = R.drawable.ic_download) { confirm(archive) }
        }
        page.section(str(R.string.s_0632))
        markdown(page, item.notes)
    }

    private fun confirm(download: Download) = open(str(R.string.s_0633)) { page ->
        page.card(download.filename(), bytesLabel(download.size), str(R.string.s_0634))
        if (download.valid()) {
            if (GitHub.accelerationEnabled) {
                page.message(str(R.string.s_0635), 12)
                page.button(str(R.string.s_0636), primary = true) {
                    downloads.startRelay(RelayDownload(download.name, download.url, api.token, download.size))
                    back()
                }
                page.button(str(R.string.s_0637)) {
                    downloads.start(download)
                    back()
                }
            } else {
                page.button(str(R.string.s_0638), primary = true) {
                    downloads.start(download)
                    back()
                }
            }
        } else page.message(str(R.string.s_0639))
        page.button(str(R.string.s_0113), action = ::back)
    }

    fun tasks() = open(str(R.string.s_0361)) { page ->
        fun refresh() {
            page.resetBody()
            load(page, downloads::recent) { items ->
                page.button(str(R.string.s_0640), action = ::refresh)
                if (items.isEmpty()) page.message(str(R.string.s_0641))
                for ((title, state) in items) page.card(title, state)
                if (downloads.active()) page.postDelayed({ if (page.isAttachedToWindow) refresh() }, 1500)
            }
        }
        refresh()
    }
}
