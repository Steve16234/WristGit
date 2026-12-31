package dev.wristgit

/**
 * A separate, explicitly confirmed new-issue page.
 * A POST is never retried automatically; an unconfirmed result refreshes the list on close.
 */
internal fun Community.composeIssue(repo: String, onCreated: () -> Unit) = browser.open(str(R.string.s_0300)) { page ->
    page.section(repo)
    val title = page.field(str(R.string.s_0301))
    val body = page.markdownField(browser, str(R.string.s_0302), autoSave = true)
    val submitted = page.autoDraft(OfflineKey(OfflineKind.ISSUE, repo), body, title)
    page.button(str(R.string.s_0303), primary = true) {
        val titleText = title.text.toString()
        val bodyText = body.text.toString()
        val draft = IssueDraft(titleText, bodyText)
        val invalid = runCatching { draft.payload() }.exceptionOrNull()
        if (invalid != null) {
            val message = invalid.message ?: str(R.string.s_0304)
            if (titleText.trim().isEmpty() || titleText.trim().length > 256) title.error = message
            else body.error = message
            toast(message)
            return@button
        }
        confirm(page, str(R.string.s_0305), "@$login → $repo\n\n${titleText.trim()}", {
            GitHub.createIssue(repo, token, draft).toString()
        }, onUnconfirmed = onCreated) { response ->
            submitted()
            val number = response.toIntOrNull()
            toast(if (number != null) str(R.string.s_0306, number) else str(R.string.s_0307))
            onCreated()
        }
    }
}
