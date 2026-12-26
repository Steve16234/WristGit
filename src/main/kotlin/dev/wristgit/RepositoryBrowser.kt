package dev.wristgit

import android.app.Activity
import java.io.IOException
import java.util.concurrent.ExecutorService

internal class RepositoryBrowser(
    private val activity: Activity,
    private val pager: SwipePager,
    initial: TerminalPage,
    private val api: RepositoryApi,
    private val pool: ExecutorService,
    private val downloads: Downloads,
    private val close: () -> Unit
) {
    private val history = mutableListOf(initial)
    private val accent = Preferences(activity)[Options.palette].light
    private var generation = 0

    fun previous(): Slide = Slide(history[history.lastIndex - 1]) {
        generation++
        history.removeAt(history.lastIndex)
        if (history.size == 1) close()
    }

    fun back() {
        if (history.size > 1) pager.slideTo(-1, previous())
    }

    private fun open(title: String, render: (TerminalPage) -> Unit) {
        val target = TerminalPage(activity)
        target.header(title, ::back)
        pager.slideTo(1, Slide(target) {
            history.add(target)
        })
        render(target)
    }

    private fun <T> load(page: TerminalPage, request: () -> T, show: (T) -> Unit) {
        val id = ++generation
        val status = page.loading("加载中…")
        pool.execute {
            val result = runCatching(request)
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing || generation != id) return@runOnUiThread
                page.removeStatus(status)
                result.fold(show) { error ->
                    val reason = when (error) {
                        is GitHub.NotFound -> "内容不存在或无权访问"
                        is IOException -> error.message ?: "请检查网络"
                        else -> "无法读取内容"
                    }
                    page.card("加载失败 · 重试", reason) {
                        page.resetBody()
                        load(page, request, show)
                    }
                }
            }
        }
    }

    fun readme() = open("README") { page ->
        load(page, api::readme) { file(page, it) }
    }

    fun directory(path: String = "", ref: String? = null) {
        open(path.substringAfterLast('/').ifEmpty { "浏览代码" }) { page ->
            load(page, { api.directory(path, ref) }) { entries ->
                fun display(start: Int) {
                    page.resetBody()
                    if (path.isEmpty()) {
                        page.setting("切换分支", ref ?: "默认分支", icon = R.drawable.ic_repo) { branches() }
                    } else page.section(path)
                    if (entries.isEmpty()) page.message("空目录")
                    for (entry in entries.drop(start).take(PAGE_SIZE)) {
                        if (entry.type == "dir") {
                            page.setting(entry.name, icon = R.drawable.ic_folder) { directory(entry.path, ref) }
                        } else {
                            page.setting(entry.name, bytesLabel(entry.size), icon = R.drawable.ic_file) {
                                open(entry.name) { target ->
                                    load(target, { api.file(entry, ref) }) { file(target, it) }
                                }
                            }
                        }
                    }
                    if (entries.size >= 1000) page.message("GitHub 目录接口最多返回 1000 项")
                    if (start + PAGE_SIZE < entries.size) page.button("下一页") { display(start + PAGE_SIZE) }
                    if (start > 0) page.button("上一页") { display(start - PAGE_SIZE) }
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

    private fun paging(page: TerminalPage, number: Int, count: Int, display: (Int) -> Unit) {
        if (count == PAGE_SIZE) page.button("下一页") { display(number + 1) }
        if (number > 1) page.button("上一页") { display(number - 1) }
    }

    private fun file(page: TerminalPage, source: SourceFile) {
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
            if (GitHub.accelerationEnabled) page.message("系统下载管理器不使用应用内加速线路；继续将使用系统网络。", 12)
            page.button(if (GitHub.accelerationEnabled) "使用系统网络下载" else "开始下载", primary = true) {
                downloads.start(download)
                back()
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
            }
        }
        refresh()
    }
}
