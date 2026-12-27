package dev.wristgit

import android.app.Activity
import android.view.View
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
    relogin: (() -> Unit)? = null
) {
    val status = loading("正在读取 README…")
    val accent = Preferences(activity)[Options.palette].light
    pool.execute {
        val result = runCatching { api.readme() }
        val file = result.getOrNull()
        val preview = file?.readmePreview()
        val base = file?.entry?.url?.takeIf { Download("README", it).valid() }
        val rendered = if (preview != null && file?.markdown == true) runCatching {
            val renderer = markdownRenderer(activity, base, accent)
            renderer to renderer.toMarkdown(preview)
        }.getOrNull() else null
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed || !active()) return@runOnUiThread
            removeStatus(status)
            when {
                result.exceptionOrNull() is GitHub.NotFound -> message("此仓库暂无可访问的 README")
                file == null -> {
                    val error = result.exceptionOrNull()
                    if (error is GitHub.Unauthorized && relogin != null) {
                        card("登录已失效", "点此重新登录") { relogin() }
                    } else {
                        lateinit var retry: View
                        retry = button("${userMessage(error ?: IllegalStateException())} · 重试") {
                            removeStatus(retry)
                            inlineReadme(activity, api, pool, active, openFile, relogin)
                        }
                    }
                }
                else -> {
                    if (preview == null) message(if (file.text == null) "此 README 无法直接预览" else "README 内容为空")
                    else {
                        val view = document(false)
                        if (rendered == null) view.text = preview
                        else rendered.first.setParsedMarkdown(view, rendered.second)
                        if (file.text.orEmpty().length > preview.length) message("仅显示部分内容")
                    }
                    if (openFile != null) button("查看原文件与下载") { openFile(file) }
                }
            }
        }
    }
}
