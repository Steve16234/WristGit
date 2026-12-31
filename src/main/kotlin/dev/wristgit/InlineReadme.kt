package dev.wristgit

import android.app.Activity
import android.view.View
import java.util.Locale
import java.util.concurrent.Executor

internal fun SourceFile.readmePreview(): String? {
    val content = text?.takeIf { it.isNotBlank() } ?: return null
    val bytes = content.toByteArray()
    if (bytes.size <= MD_LIMIT) return content
    var end = MD_LIMIT
    while ((bytes[end].toInt() and 0xc0) == 0x80) end--
    return bytes.decodeToString(0, end)
}

/** Load only after navigation commits, so swiping past a repository does not consume API requests. */
internal fun TerminalPage.inlineReadme(
    activity: Activity,
    api: RepositoryApi,
    pool: Executor,
    active: () -> Boolean,
    openFile: ((SourceFile) -> Unit)? = null,
    relogin: (() -> Unit)? = null,
    openRepo: ((String) -> Unit)? = null,
    syncFork: ((String) -> Unit)? = null,
    openForkPull: ((String, String) -> Unit)? = null
) {
    val accent = Preferences(activity)[Options.palette].light
    val offline = Offline.current
    var forkShown = false
    fun load() {
        val status = loading(str(R.string.s_0281))
        pool.execute {
            val result = runCatching { api.readme() }
            // Only the repository overview passes openRepo, so only it checks for an upstream.
            val info = openRepo?.let { runCatching { api.info() }.getOrNull() }
            val fork = info?.let { parseFork(it, api.repo) }
            val languages = if (result.isSuccess) {
                runCatching { languageShares(api.languages()) }.getOrNull().orEmpty()
            } else emptyList()
            val file = result.getOrNull()
            val preview = file?.readmePreview()
            val base = file?.entry?.url?.takeIf { Download("README", it).valid() }
            val rendered = if (preview != null && file?.markdown == true) runCatching {
                val renderer = markdownRenderer(activity, base, accent)
                renderer to renderer.toMarkdown(markdownHtmlImages(preview))
            }.getOrNull() else null
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed || !active()) return@runOnUiThread
                removeStatus(status)
                if (info != null) {
                    val key = OfflineKey(OfflineKind.REPO, api.repo)
                    val description = if (info.isNull("description")) "" else info.optString("description")
                    val branch = info.optString("default_branch")
                    offline?.files?.update(key, OfflineItem(key, description, "默认分支 · $branch"))
                }
                if (file != null) offline?.save(api.repo, file, readme = true)
                if (fork != null && !forkShown) {
                    forkShown = true
                    val sync = syncFork
                    val pull = openForkPull
                    if (fork.canPush && fork.branch.isNotEmpty() && sync != null && pull != null) {
                        topActions(str(R.string.fork_sync), str(R.string.fork_open_pr),
                            primary = { sync(fork.branch) },
                            secondary = { pull(fork.upstream, fork.branch) })
                    }
                    banner(str(R.string.repo_fork_from, fork.upstream), str(R.string.repo_upstream)) {
                        openRepo(fork.upstream)
                    }
                }
                when {
                    result.exceptionOrNull() is GitHub.NotFound -> message(str(R.string.s_0282))
                    file == null -> {
                        val error = result.exceptionOrNull()
                        if (error is GitHub.Unauthorized && relogin != null) {
                            card(str(R.string.s_0109), str(R.string.s_0110)) { relogin() }
                        } else {
                            lateinit var retry: View
                            retry = button(str(R.string.s_0111, (userMessage(error ?: IllegalStateException())))) {
                                removeStatus(retry)
                                load()
                            }
                        }
                    }
                    else -> {
                        if (preview == null) message(if (file.text == null) str(R.string.s_0283) else str(R.string.s_0284))
                        else {
                            val view = document(false)
                            if (rendered == null) view.text = preview
                            else rendered.first.setParsedMarkdown(view, rendered.second)
                            if (file.text.orEmpty().length > preview.length) message(str(R.string.s_0285))
                        }
                        if (openFile != null) button(str(R.string.s_0286)) { openFile(file) }
                        if (languages.isNotEmpty()) {
                            section(str(R.string.repo_languages))
                            append(LanguageBar(context, languages.map { it.color }, languages.map { it.percent }), 4)
                            for (share in languages) {
                                legend(
                                    share.color,
                                    share.name.ifEmpty { str(R.string.repo_languages_other) },
                                    String.format(Locale.ROOT, "%.1f%%", share.percent)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    load()
}
