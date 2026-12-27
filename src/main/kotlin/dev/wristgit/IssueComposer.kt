package dev.wristgit

/**
 * A separate, explicitly confirmed new-issue page.
 * A POST is never retried automatically; an unconfirmed result refreshes the list on close.
 */
internal fun Community.composeIssue(repo: String, onCreated: () -> Unit) = browser.open("新建 Issue") { page ->
    page.section(repo)
    val title = page.field("标题（必填）")
    val body = page.markdownField(browser, "正文（Markdown，可选）")
    page.button("检查并发布", primary = true) {
        val titleText = title.text.toString()
        val bodyText = body.text.toString()
        val draft = IssueDraft(titleText, bodyText)
        val invalid = runCatching { draft.payload() }.exceptionOrNull()
        if (invalid != null) {
            val message = invalid.message ?: "请检查输入"
            if (titleText.trim().isEmpty() || titleText.trim().length > 256) title.error = message
            else body.error = message
            toast(message)
            return@button
        }
        confirm(page, "发布 Issue", "@$login → $repo\n\n${titleText.trim()}", {
            GitHub.createIssue(repo, token, draft).toString()
        }, onUnconfirmed = onCreated) { response ->
            val number = response.toIntOrNull()
            toast(if (number != null) "已发布 Issue #$number" else "Issue 已发布")
            onCreated()
        }
    }
}
