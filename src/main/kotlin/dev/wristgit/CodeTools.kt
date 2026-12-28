package dev.wristgit

import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject

/** Shared editor for creating a new text file or updating an existing one on a branch. */
internal fun Community.fileEditor(
    repo: String, ref: String?, original: String, sha: String?,
    path: String = "", creating: Boolean
) = browser.open(if (creating) str(R.string.s_0032) else str(R.string.s_0033)) { page ->
    page.section(repo + (ref?.let { " · $it" } ?: ""))
    val field = page.field(str(R.string.s_0034)).apply {
        setText(path)
        isEnabled = creating
        inputType = inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    val body = page.field(str(R.string.s_0035), true).apply {
        typeface = Typeface.MONOSPACE
        inputType = inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setText(original)
    }
    val message = page.field(str(R.string.s_0036)).apply {
        if (!creating) setText(str(R.string.s_0037, (path.substringAfterLast('/'))))
    }
    page.message(
        if (creating) str(R.string.s_0038) + (ref?.let { " $it" } ?: str(R.string.s_0039)) + str(R.string.s_0040)
        else str(R.string.s_0041)
    )
    page.button(if (creating) str(R.string.s_0042) else str(R.string.s_0043), primary = true) {
        val target: String
        val payload: JSONObject
        try {
            target = if (creating) repoFilePath(field.text.toString()) else path
            val text = body.text.toString()
            if (!creating && text == original) throw IllegalArgumentException(str(R.string.s_0044))
            payload = fileCommitPayload(message.text.toString(), text, if (creating) null else sha, ref)
        } catch (e: IllegalArgumentException) {
            toast(e.message.orEmpty())
            return@button
        }
        confirm(page, if (creating) str(R.string.s_0045) else str(R.string.s_0043),
            "$repo\n${ref ?: str(R.string.s_0046)}\n$target\n${payload.getString("message")}",
            { GitHub.change(contentsPath(repo, target, null), token, "PUT", payload) }) {
            page.resetBody()
            page.message(if (creating) str(R.string.s_0047) else str(R.string.s_0048))
            page.message(str(R.string.s_0049), 12)
            page.button(str(R.string.s_0050)) { browser.back() }
        }
    }
}

internal fun Community.deleteFile(repo: String, path: String, ref: String?, sha: String?) {
    if (sha == null) {
        toast(str(R.string.s_0051))
        return
    }
    browser.open(str(R.string.s_0052)) { page ->
        page.card(path, "$repo · ${ref ?: str(R.string.s_0046)}")
        page.message(str(R.string.s_0053))
        val message = page.field(str(R.string.s_0036)).apply { setText(str(R.string.s_0054, (path.substringAfterLast('/')))) }
        page.button(str(R.string.s_0055), primary = true) {
            val payload = try {
                fileDeletePayload(message.text.toString(), sha, ref)
            } catch (e: IllegalArgumentException) {
                toast(e.message.orEmpty())
                return@button
            }
            confirm(page, str(R.string.s_0052), "$repo\n${ref ?: str(R.string.s_0046)}\n$path\n${payload.getString("message")}", {
                GitHub.change(contentsPath(repo, path, null), token, "DELETE", payload)
            }) {
                page.resetBody()
                page.message(str(R.string.s_0056))
                page.button(str(R.string.s_0050)) { browser.back() }
            }
        }
    }
}

/** Branch list with create and delete; the default branch is protected. */
internal fun Community.branchAdmin(repo: String) = browser.open(str(R.string.s_0057)) { page ->
    fun display(number: Int) {
        read(page, {
            val info = GitHub.get(repositoryPath(repo), token)
            info.text("default_branch") to
                GitHub.list("${repositoryPath(repo)}/branches?per_page=$PAGE_SIZE&page=$number", token)
        }) { (default, rows) ->
            page.resetBody()
            page.section(str(R.string.s_0059, repo, (default.ifBlank { str(R.string.s_0058) })))
            page.button(str(R.string.s_0060), primary = true) { createBranch(repo, default) { display(1) } }
            if (rows.length() == 0) page.message(if (number == 1) str(R.string.s_0061) else str(R.string.s_0062))
            for (i in 0 until rows.length()) {
                val name = rows.optJSONObject(i)?.text("name").orEmpty()
                if (name.isBlank()) continue
                page.setting(name, if (name == default) str(R.string.s_0046) else str(R.string.s_0063)) {
                    branchDetail(repo, name, default) { display(number) }
                }
            }
            browser.paging(page, number, rows.length(), ::display)
        }
    }
    display(1)
}

private fun Community.branchDetail(repo: String, branch: String, default: String, refresh: () -> Unit) =
    browser.open(branch) { page ->
        page.card(branch, repo, if (branch == default) str(R.string.s_0046) else str(R.string.s_0064))
        if (branch == default) {
            page.message(str(R.string.s_0065))
            page.button(str(R.string.s_0066)) { createBranch(repo, branch, refresh) }
        } else {
            page.button(str(R.string.s_0066)) { createBranch(repo, branch, refresh) }
            page.button(str(R.string.s_0067)) {
                confirm(page, str(R.string.s_0067), "$repo\n$branch", {
                    GitHub.change(branchDeletePath(repo, branch), token, "DELETE")
                }) {
                    page.resetBody()
                    page.message(str(R.string.s_0068))
                    page.button(str(R.string.s_0050)) { browser.back() }
                    refresh()
                }
            }
        }
    }

private fun Community.createBranch(repo: String, base: String, refresh: () -> Unit) =
    browser.open(str(R.string.s_0060)) { page ->
        page.section(repo)
        val name = page.field(str(R.string.s_0069))
        val source = page.field(str(R.string.s_0070)).apply { setText(base) }
        page.message(str(R.string.s_0071))
        page.button(str(R.string.s_0072), primary = true) {
            val target: String
            val from: String
            try {
                target = validBranchName(name.text.toString())
                from = validBranchName(source.text.toString())
            } catch (e: IllegalArgumentException) {
                toast(e.message.orEmpty())
                return@button
            }
            confirm(page, str(R.string.s_0072), "$repo\n$target ← $from", {
                val ref = GitHub.get(branchRefPath(repo, from), token)
                val sha = ref.getJSONObject("object").getString("sha")
                GitHub.change("${repositoryPath(repo)}/git/refs", token, "POST", newBranchPayload(target, sha))
            }) {
                page.resetBody()
                page.message(str(R.string.s_0073, target))
                page.button(str(R.string.s_0050)) { browser.back() }
                refresh()
            }
        }
    }

/** Deleting a repository requires typing its full name before the confirmation dialog. */
internal fun Community.deleteRepository(repo: String) = browser.open(str(R.string.s_0074)) { page ->
    page.card(repo, str(R.string.s_0075))
    page.message(str(R.string.s_0076))
    val typed = page.field(str(R.string.s_0077))
    page.button(str(R.string.s_0078), primary = true) {
        if (typed.text.toString().trim() != repo) {
            typed.error = str(R.string.s_0079, repo)
            return@button
        }
        confirm(page, str(R.string.s_0080), str(R.string.s_0081, repo), {
            GitHub.change(repositoryPath(repo), token, "DELETE")
        }) {
            page.resetBody()
            page.message(str(R.string.s_0082))
        }
    }
}

internal fun Community.manageLabels(repo: String, number: Int) = browser.open(str(R.string.s_0083)) { page ->
    fun display() {
        read(page, {
            val available = GitHub.list("${repositoryPath(repo)}/labels?per_page=100", token)
            val issue = GitHub.get("${repositoryPath(repo)}/issues/$number", token)
            available to (issue.optJSONArray("labels") ?: JSONArray())
        }) { (available, applied) ->
            page.resetBody()
            val selected = (0 until applied.length()).mapNotNull { applied.optJSONObject(it)?.text("name") }.toSet()
            page.section(str(R.string.s_0084, repo, number, (selected.size)))
            if (available.length() == 0) page.message(str(R.string.s_0085))
            for (i in 0 until available.length()) {
                val label = available.optJSONObject(i) ?: continue
                val labelName = label.text("name")
                if (labelName.isBlank()) continue
                val on = labelName in selected
                page.setting(labelName, if (on) str(R.string.s_0086) else str(R.string.s_0087), selected = on) {
                    confirm(page, if (on) str(R.string.s_0088) else str(R.string.s_0089), "$repo #$number\n$labelName", {
                        if (on) GitHub.change("${repositoryPath(repo)}/issues/$number/labels/${encodePath(labelName)}", token, "DELETE")
                        else GitHub.change("${repositoryPath(repo)}/issues/$number/labels", token, "POST",
                            JSONObject().put("labels", JSONArray().put(labelName)))
                    }) { display() }
                }
            }
            page.button(str(R.string.s_0090)) { display() }
            page.button(str(R.string.s_0050)) { browser.back() }
        }
    }
    display()
}

internal fun Community.manageAssignees(repo: String, number: Int) = browser.open(str(R.string.s_0091)) { page ->
    fun display() {
        read(page, {
            val available = GitHub.list("${repositoryPath(repo)}/assignees?per_page=100", token)
            val issue = GitHub.get("${repositoryPath(repo)}/issues/$number", token)
            available to (issue.optJSONArray("assignees") ?: JSONArray())
        }) { (available, applied) ->
            page.resetBody()
            val selected = (0 until applied.length()).mapNotNull { applied.optJSONObject(it)?.text("login") }.toSet()
            page.section(str(R.string.s_0092, repo, number, (selected.size)))
            if (available.length() == 0) page.message(str(R.string.s_0093))
            for (i in 0 until available.length()) {
                val user = available.optJSONObject(i)?.text("login").orEmpty()
                if (user.isBlank()) continue
                val on = user in selected
                page.setting("@$user", if (on) str(R.string.s_0094) else str(R.string.s_0095), selected = on) {
                    val payload = JSONObject().put("assignees", JSONArray().put(user))
                    confirm(page, if (on) str(R.string.s_0096) else str(R.string.s_0097), "$repo #$number\n@$user", {
                        GitHub.change("${repositoryPath(repo)}/issues/$number/assignees", token,
                            if (on) "DELETE" else "POST", payload)
                    }) { display() }
                }
            }
            page.button(str(R.string.s_0090)) { display() }
            page.button(str(R.string.s_0050)) { browser.back() }
        }
    }
    display()
}

/** Search code inside one repository; GitHub only indexes each repository's default branch. */
internal fun Community.findCode(repo: String) = browser.open(str(R.string.s_0098)) { page ->
    page.section(repo)
    val input = page.field(str(R.string.s_0099))
    page.message(str(R.string.s_0100), 12)
    page.button(str(R.string.s_0101), primary = true) {
        val term = input.text.toString().trim()
        if (term.isEmpty()) input.error = str(R.string.s_0102) else searchCode(term, repo)
    }
}

internal fun Community.searchCode(term: String, repo: String? = null) {
    val value = term.trim()
    if (value.isEmpty()) {
        toast(str(R.string.s_0102))
        return
    }
    val query = (if (repo != null) "repo:$repo " else "") + value
    listing(str(R.string.s_0103), "/search/code?q=${query.formEncoded()}", "items",
        empty = if (repo != null) str(R.string.s_0104) else str(R.string.s_0105)) { list, item ->
        val full = item.optJSONObject("repository")?.text("full_name").orEmpty()
        val path = item.text("path")
        if (!validRepo(full) || path.isBlank()) return@listing
        list.card(path, full) { codeResult(full, path) }
    }
}

private fun Community.codeResult(repo: String, path: String) =
    browser.open(path.substringAfterLast('/')) { page ->
        page.section("$repo/$path")
        read(page, { parseSource(GitHub.get(contentsPath(repo, path, null), token)) }) { source ->
            when {
                source.text == null -> page.message(source.warning ?: str(R.string.s_0106))
                else -> {
                    page.document(true).text = source.text.take(MD_LIMIT)
                    if (source.text.length > MD_LIMIT) page.message(str(R.string.s_0107))
                }
            }
        }
    }

internal fun labelNames(item: JSONObject): List<String> {
    val labels = item.optJSONArray("labels") ?: return emptyList()
    return (0 until labels.length()).mapNotNull { labels.optJSONObject(it)?.text("name")?.takeIf(String::isNotBlank) }
}

internal fun assigneeNames(item: JSONObject): List<String> {
    val assignees = item.optJSONArray("assignees") ?: return emptyList()
    return (0 until assignees.length()).mapNotNull { assignees.optJSONObject(it)?.text("login")?.takeIf(String::isNotBlank) }
}
