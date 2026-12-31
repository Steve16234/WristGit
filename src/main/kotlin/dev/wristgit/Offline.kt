package dev.wristgit

import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun stamp(millis: Long) = SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(Date(millis))

private fun OfflineKey.label() = when (kind) {
    OfflineKind.REPO -> "仓库简介"
    OfflineKind.README -> "README"
    OfflineKind.FILE -> path + if (ref.isEmpty()) "" else " · $ref"
    OfflineKind.ISSUE -> "新建 Issue"
    OfflineKind.COMMENT -> "评论 #$path"
    OfflineKind.EDIT -> "编辑"
}

// Keep reading completely offline: no Markdown image fetch, links, downloads or remote mutations.
private fun RepositoryBrowser.readSnapshot(item: OfflineItem) = open(item.key.label()) { page ->
    val chunks = sourceChunks(item.text)
    val code = item.key.kind == OfflineKind.FILE
    fun show(index: Int) {
        page.resetBody()
        page.section(item.key.repo)
        page.contextLine("离线 · ${stamp(item.time)}")
        if (item.title.isNotEmpty()) page.message(item.title, highlight = true)
        if (chunks.size > 1) page.contextLine("${index + 1} / ${chunks.size}")
        if (chunks.isNotEmpty()) page.document(code).text = chunks[index].value
        if (index < chunks.lastIndex) page.button(str(R.string.s_0366)) { show(index + 1) }
        if (index > 0) page.button(str(R.string.s_0367)) { show(index - 1) }
    }
    show(0)
}

internal fun RepositoryBrowser.offlineLibrary() = open("离线阅读") { page ->
    fun show() {
        page.resetBody()
        val scope = Offline.current ?: return
        if (scope.files.pending()) {
            page.loading("正在读取本机缓存…")
            pool.execute {
                scope.files.list()
                activity.runOnUiThread {
                    if (!activity.isDestroyed && !activity.isFinishing && Offline.current === scope) show()
                }
            }
            return
        }
        val files = scope.files.list()
        val drafts = scope.drafts.list()
        if (scope.memoryOnly) page.message("安全存储不可用，仅本次会话有效", 12)
        page.section("最近浏览 · 7 天")
        if (files.isEmpty()) page.message("浏览仓库后可在这里离线阅读")
        for ((repo, items) in files.groupBy { it.key.repo }) {
            page.setting(repo, "${items.size} 项 · ${stamp(items.first().time)}", icon = R.drawable.ic_repo) {
                open(repo) { list ->
                    for (item in items) list.setting(item.key.label(), stamp(item.time)) { readSnapshot(item) }
                }
            }
        }
        page.section("草稿 · 30 天")
        if (drafts.isEmpty()) page.message("暂无草稿")
        else page.message("回到原编辑入口继续，草稿不会自动发送。", 12)
        for (item in drafts) {
            page.setting(item.key.repo, "${item.key.label()} · ${stamp(item.time)}") { readSnapshot(item) }
        }
        if (files.isNotEmpty() || drafts.isNotEmpty()) page.button("清理离线数据") {
            lateinit var dialog: WristDialog
            dialog = WristDialog(activity, "清理离线数据？", listOf(
                WristButton("取消") { dialog.dismiss() },
                WristButton("清理", danger = true) {
                    dialog.dismiss()
                    if (Offline.current === scope) Offline.erase()
                    show()
                }
            ))
            dialog.message("删除本机的 ${files.size} 项缓存和 ${drafts.size} 份未发送草稿，无法恢复。")
            dialog.show()
        }
    }
    show()
}

internal fun EditText.onDraftChanged(change: () -> Unit) {
    isSaveEnabled = false
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) = change()
    })
}

/** The returned closure is called only on confirmed server success. */
internal fun TerminalPage.autoDraft(key: OfflineKey, body: EditText, title: EditText? = null): () -> Unit {
    val scope = Offline.current?.takeIf { it.account.isNotEmpty() } ?: return {}
    val store = scope.drafts
    val originalTitle = title?.text?.toString().orEmpty()
    val originalBody = body.text.toString()
    val draft = store.list().find { it.key == key }
    val note = if (scope.memoryOnly) "草稿仅本次会话有效" else "自动保存草稿，不会自动发送"
    val status = message(note, 12) as android.widget.TextView
    if (draft != null) {
        title?.setText(draft.title)
        body.setText(draft.text)
        status.text = "已恢复 ${stamp(draft.time)} 草稿，请核对后再提交。"
        lateinit var discard: android.widget.TextView
        discard = button("放弃草稿") {
            title?.setText(originalTitle)
            body.setText(originalBody)
            store.update(key, null)
            status.text = note
            removeStatus(discard)
        }
    }

    fun save() {
        val name = title?.text?.toString().orEmpty()
        val value = body.text.toString()
        if (name.length > 256 || value.length > 65536) {
            status.text = "超过草稿上限，保留上次保存的内容"
            return
        }
        status.text = if (scope.memoryOnly) "草稿仅本次会话有效" else note
        val item = if (name == originalTitle && value == originalBody) null else OfflineItem(key, value, name)
        store.update(key, item, delay = 350)
    }
    title?.onDraftChanged(::save)
    body.onDraftChanged(::save)
    return { store.update(key, null) }
}
