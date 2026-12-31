package dev.wristgit

import android.widget.EditText
import android.widget.Toast
import org.json.JSONObject
import java.io.IOException

internal class Community(
    val browser: RepositoryBrowser,
    val login: String,
    val token: String,
    private val visit: (String) -> Unit,
    private val unauthorized: (TerminalPage) -> Unit = {}
) {
    private val activity = browser.activity
    internal val signedIn = token.isNotBlank()
    private val versions = java.util.WeakHashMap<TerminalPage, Int>()
    private val failures = java.util.WeakHashMap<TerminalPage, android.view.View>()
    private var writing = false
    fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    fun <T> read(page: TerminalPage, fetch: () -> T, show: (T) -> Unit) {
        val id = (versions[page] ?: 0) + 1
        versions[page] = id
        val status = page.loading(str(R.string.s_0108))
        failures.remove(page)?.let { page.removeStatus(it) }
        browser.pool.execute {
            val result = runCatching(fetch)
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing || versions[page] != id) return@runOnUiThread
                page.removeStatus(status)
                result.fold(show) { error ->
                    if (error is GitHub.Unauthorized) {
                        page.card(str(R.string.s_0109), str(R.string.s_0110)) { unauthorized(page) }
                    } else {
                        lateinit var retry: android.view.View
                        retry = page.button(str(R.string.s_0111, (userMessage(error)))) {
                            page.removeStatus(retry)
                            read(page, fetch, show)
                        }
                        failures[page] = retry
                    }
                }
            }
        }
    }

    fun confirm(page: TerminalPage, action: String, target: String,
                        request: () -> String, onUnconfirmed: (() -> Unit)? = null,
                        success: String? = null,
                        done: (String) -> Unit) {
        if (!signedIn) return
        if (writing) {
            toast(str(R.string.s_0112))
            return
        }
        val dialog = WristDialog(activity, str(R.string.confirm_title, action), listOf(
            WristButton(str(R.string.s_0113)),
            WristButton(str(R.string.s_0114), primary = true)
        ))
        dialog.message("@$login\n$target")
        var unconfirmed = false
        dialog.setOnDismissListener { if (unconfirmed) onUnconfirmed?.invoke() }
        dialog.show()
        val confirmButton = dialog.button(1)
        val cancelButton = dialog.button(0)
        cancelButton.setOnClickListener { dialog.dismiss() }
        var busy = false
        confirmButton.setOnClickListener {
            if (busy) return@setOnClickListener
            if (!browser.contains(page)) {
                dialog.dismiss()
                return@setOnClickListener
            }
            busy = true
            writing = true
            dialog.setCancelable(false)
            confirmButton.isEnabled = false
            cancelButton.isEnabled = false
            dialog.message(str(R.string.s_0115, login, target))
            browser.pool.execute {
                val result = runCatching(request)
                activity.runOnUiThread {
                    busy = false
                    writing = false
                    if (activity.isDestroyed || activity.isFinishing) {
                        if (dialog.isShowing) dialog.dismiss()
                        return@runOnUiThread
                    }
                    result.fold({ response ->
                        if (dialog.isShowing) dialog.dismiss()
                        toast(success ?: str(R.string.s_0116, action))
                        if (browser.contains(page)) done(response)
                    }) { error ->
                        dialog.setCancelable(true)
                        if (error is GitHub.Unauthorized || (error is ChangeFailure && error.code == 401)) {
                            dialog.message(str(R.string.s_0117, login, target))
                            confirmButton.text = str(R.string.s_0118)
                            confirmButton.isEnabled = true
                            confirmButton.setOnClickListener {
                                dialog.dismiss()
                                unauthorized(page)
                            }
                            cancelButton.text = str(R.string.s_0119)
                            cancelButton.isEnabled = true
                        } else if (definiteFailure(error)) {
                            dialog.message(str(R.string.s_0120, login, target, (userMessage(error))))
                            confirmButton.text = str(R.string.s_0121)
                            confirmButton.isEnabled = true
                            cancelButton.text = str(R.string.s_0119)
                            cancelButton.isEnabled = true
                        } else {
                            unconfirmed = true
                            dialog.message(str(R.string.s_0122, login, target, (userMessage(error))))
                            confirmButton.text = str(R.string.s_0123)
                            confirmButton.isEnabled = false
                            cancelButton.text = str(R.string.s_0119)
                            cancelButton.isEnabled = true
                        }
                    }
                }
            }
        }
    }

    fun listing(title: String, path: String, key: String? = null, paged: Boolean = true,
                        empty: String = str(R.string.s_0124),
                        render: (TerminalPage, JSONObject) -> Unit) = browser.open(title) { page ->
        fun display(number: Int) {
            val url = path + (if ('?' in path) "&" else "?") + "per_page=$PAGE_SIZE&page=$number"
            read(page, {
                if (key == null) GitHub.list(url, token) else GitHub.get(url, token).getJSONArray(key)
            }) { rows ->
                page.resetBody()
                page.section(if (paged) str(R.string.s_0125, title, number) else title)
                for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { render(page, it) }
                if (rows.length() == 0) page.message(if (number == 1) empty else str(R.string.s_0126))
                if (paged) {
                    val count = if (key == "items" && number * PAGE_SIZE >= 1000) 0 else rows.length()
                    browser.paging(page, number, count, ::display)
                }
                page.button(str(R.string.s_0090)) { display(number) }
            }
        }
        display(1)
    }

    fun repoRow(page: TerminalPage, row: JSONObject) {
        val name = publicName(row) ?: return
        page.card(name, row.text("description"), "★ " + row.optInt("stargazers_count")) { visit(name) }
    }

    fun userRow(page: TerminalPage, row: JSONObject) {
        val user = row.optString("login")
        if (user.isNotBlank()) page.setting("@$user", icon = R.drawable.ic_user) { profile(user) }
    }

    fun searchUsers(term: String) = listing(str(R.string.s_0127, term), "/search/users?q=" + term.formEncoded(),
        "items", empty = str(R.string.s_0128), render = ::userRow)

    fun stars(user: String) = listing(str(R.string.s_0129), "/users/${user.formEncoded()}/starred", render = ::repoRow)

    fun myRepositories() = listing(str(R.string.s_0130), "/user/repos?affiliation=owner&sort=updated", render = ::myRepoRow)

    fun myRepoRow(page: TerminalPage, row: JSONObject) {
        val name = row.text("full_name")
        if (name.isBlank() || runCatching { repositoryPath(name) }.isFailure) return
        val tags = buildList {
            if (row.optBoolean("fork")) add(str(R.string.tag_fork))
            if (row.optBoolean("private")) add(str(R.string.s_0131))
        }
        val meta = (listOf("★ " + row.optInt("stargazers_count")) + tags).joinToString(" · ")
        page.card(name, row.text("description"), meta) {
            if (row.optBoolean("private")) privateRepository(name) else visit(name)
        }
    }

    fun profile(user: String) {
        val path = "/users/${user.formEncoded()}"
        browser.open("@$user") { page ->
            fun display() {
                read(page, { GitHub.get(path, token) }) { row ->
                    page.resetBody()
                    val avatar = page.avatar(row.text("name").ifBlank { user })
                    val avatarUrl = row.text("avatar_url").ifBlank { avatarForLogin(user).orEmpty() }
                    Avatars.bind(avatar, avatarUrl, browser.pool)
                    page.card(row.text("name").ifBlank { "@$user" }, row.text("bio"), row.text("location"))
                    if (signedIn && !user.equals(login, true) && row.optString("type") == "User") {
                        toggle(page, "/user/following/${user.formEncoded()}", "@$user", str(R.string.s_0132), str(R.string.s_0133))
                    }
                    if (signedIn && user.equals(login, true)) {
                        page.button(str(R.string.s_0134)) { editProfile { display() } }
                    }
                    page.setting(str(R.string.s_0135), row.optInt("public_repos").toString()) {
                        listing(str(R.string.s_0135), "$path/repos?sort=updated", render = ::repoRow)
                    }
                    page.setting(str(R.string.s_0136)) { stars(user) }
                    page.setting(str(R.string.s_0137), row.optInt("following").toString()) {
                        listing(str(R.string.s_0137), "$path/following", render = ::userRow)
                    }
                    page.setting(str(R.string.s_0138), row.optInt("followers").toString()) {
                        listing(str(R.string.s_0138), "$path/followers", render = ::userRow)
                    }
                    page.button(str(R.string.s_0090)) { display() }
                }
            }
            display()
        }
    }

    fun toggle(page: TerminalPage, path: String, target: String, add: String, remove: String,
                       payload: JSONObject? = null) {
        lateinit var button: android.widget.TextView
        var current: Boolean? = null
        var expired = false
        fun check() {
            button.isEnabled = false
            browser.pool.execute {
                val result = runCatching {
                    if (payload == null) GitHub.exists(path, token)
                    else try { GitHub.get(path, token).getBoolean("subscribed") } catch (_: GitHub.NotFound) { false }
                }
                activity.runOnUiThread {
                    if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                    expired = result.exceptionOrNull() is GitHub.Unauthorized
                    val state = result.getOrNull()
                    current = state
                    button.text = when {
                        expired -> str(R.string.s_0139)
                        state == true -> remove
                        state == false -> add
                        else -> str(R.string.s_0140, add)
                    }
                    button.isEnabled = true
                }
            }
        }
        button = page.button(str(R.string.more_suffix, add)) {
            if (expired) {
                unauthorized(page)
                return@button
            }
            val active = current
            if (active == null) check() else confirm(page, if (active) remove else add, target, {
                GitHub.change(path, token, if (active) "DELETE" else "PUT", if (active) null else payload)
            }) { check() }
        }
        check()
    }

    fun repository(name: String) {
        val path = repositoryPath(name)
        browser.open(str(R.string.s_0141)) { page ->
            page.section(name)
            if (signedIn) {
                toggle(page, "/user/starred/$name", name, str(R.string.s_0142), str(R.string.s_0143))
                toggle(page, "$path/subscription", name, str(R.string.s_0144), str(R.string.s_0145), JSONObject().put("subscribed", true))
            } else page.message(str(R.string.s_0146))
            page.setting(str(R.string.s_0147), name.substringBefore('/')) { profile(name.substringBefore('/')) }
            page.setting(str(R.string.s_0148), icon = R.drawable.ic_code) {
                listing(str(R.string.s_0148), "$path/commits") { list, item ->
                    val sha = item.optString("sha")
                    val commit = item.optJSONObject("commit") ?: return@listing
                    val author = commit.optJSONObject("author")
                    list.card(commit.optString("message"), author?.optString("name").orEmpty(),
                        sha.take(7) + " · " + beijingStamp(author?.optString("date").orEmpty())) {
                        files("$path/commits/$sha", "files", paged = false, repo = name, ref = sha)
                    }
                }
            }
            page.setting(str(R.string.s_0149)) { listing(str(R.string.s_0149), "$path/contributors", render = ::userRow) }
            page.setting(str(R.string.s_0150)) { listing(str(R.string.s_0150), "$path/stargazers", render = ::userRow) }
            page.setting(str(R.string.s_0151)) { listing(str(R.string.s_0151), "$path/forks", render = ::repoRow) }
            if (signedIn) page.button(str(R.string.s_0152)) {
                confirm(page, str(R.string.s_0153), "$name → @$login", {
                    GitHub.change("$path/forks", token, "POST", JSONObject())
                }) { page.message(str(R.string.s_0154)) }
            }
        }
    }

    private fun files(path: String, key: String? = null, paged: Boolean = true,
                      repo: String = "", ref: String? = null) {
        listing(str(R.string.s_0155), path, key, paged) { page, file ->
            val title = file.optString("filename")
            page.card(title, file.optString("status"), "+${file.optInt("additions")}  −${file.optInt("deletions")}") {
                browser.open(str(R.string.s_0156)) { detail ->
                    detail.section(title)
                    val patch = file.text("patch")
                    if (patch.isBlank()) detail.message(str(R.string.s_0157))
                    else {
                        val removed = file.optString("status") == "removed"
                        val load: (((List<String>?) -> Unit) -> Unit)? =
                            if (repo.isNotBlank() && !ref.isNullOrBlank() && !removed && title.isNotBlank()) {
                                val targetRepo = repo
                                val targetRef = ref
                                { done: (List<String>?) -> Unit ->
                                    browser.pool.execute {
                                        val lines = runCatching {
                                            parseSource(GitHub.get(contentsPath(targetRepo, title, targetRef), token)).text
                                        }.getOrNull()?.let { text ->
                                            val parts = text.split('\n')
                                            if (parts.isNotEmpty() && parts.last().isEmpty()) parts.dropLast(1) else parts
                                        }
                                        activity.runOnUiThread { done(lines) }
                                    }
                                }
                            } else null
                        val truncated = detail.diff(patch, load)
                        if (truncated || patch.length > MD_LIMIT) detail.message(str(R.string.s_0158))
                    }
                }
            }
        }
    }

    fun inbox() = browser.open(str(R.string.s_0159)) { page ->
        for ((label, filter) in listOf(str(R.string.s_0160) to "is:issue author:@me",
            str(R.string.s_0161) to "is:pr author:@me", str(R.string.s_0162) to "assignee:@me",
            str(R.string.s_0163) to "is:pr review-requested:@me", str(R.string.s_0164) to "mentions:@me")) {
            page.setting(label) {
                val query = "$filter is:open is:public".formEncoded()
                listing(label, "/search/issues?q=$query&sort=updated", "items") { list, item ->
                    val name = item.optString("repository_url").removePrefix("https://api.github.com/repos/")
                    if (runCatching { repositoryPath(name) }.isFailure) return@listing
                    val number = item.optInt("number")
                    list.card(item.optString("title"), "$name #$number") {
                        thread(name, number, item.has("pull_request"), item)
                    }
                }
            }
        }
    }

    fun notifications(all: Boolean = false): Unit = browser.open(if (all) str(R.string.s_0165) else str(R.string.s_0166)) { page ->
        fun display(number: Int) {
            read(page, { GitHub.list("/notifications?all=$all&per_page=$PAGE_SIZE&page=$number", token) }) { rows ->
                page.resetBody()
                page.button(str(R.string.s_0090)) { display(1) }
                if (!all) page.button(str(R.string.s_0167)) { notifications(true) }
                var visible = 0
                for (i in 0 until rows.length()) {
                    val item = rows.getJSONObject(i)
                    val repoRow = item.optJSONObject("repository") ?: continue
                    val name = repoRow.text("full_name")
                    if (!validRepo(name)) continue
                    val privateRepo = repoRow.optBoolean("private", true)
                    val subject = item.optJSONObject("subject") ?: continue
                    val target = issueTarget(subject.optString("url"), name)
                    val id = item.optString("id").toLongOrNull() ?: continue
                    visible++
                    page.card(subject.optString("title"), (if (privateRepo) str(R.string.s_0168) else "") + name,
                        (if (item.optBoolean("unread")) str(R.string.s_0169) else "") + beijingDate(item.optString("updated_at"))) {
                        if (target != null) thread(name, target.first, target.second)
                        else if (privateRepo) privateRepository(name) else visit(name)
                    }
                    if (item.optBoolean("unread")) page.button(str(R.string.s_0170)) {
                        confirm(page, str(R.string.s_0170), "$name\n${subject.optString("title")}", {
                            GitHub.change("/notifications/threads/$id", token, "PATCH")
                        }) { display(number) }
                    }
                }
                if (visible == 0) page.message(str(R.string.s_0171))
                browser.paging(page, number, rows.length(), ::display)
            }
        }
        display(1)
    }

    fun thread(name: String, number: Int, pull: Boolean, initial: JSONObject? = null) {
        if (number <= 0) return
        val root = repositoryPath(name)
        val path = "$root/issues/$number"
        val itemPath = if (pull) "$root/pulls/$number" else path
        val target = "$name #$number"
        browser.open("#$number") { page ->
            fun display(cached: JSONObject? = null) {
                fun show(item: JSONObject) {
                    page.resetBody()
                    val author = item.optJSONObject("user")?.optString("login").orEmpty()
                    val open = item.optString("state") == "open"
                    val merged = item.optBoolean("merged") || item.optJSONObject("pull_request")?.text("merged_at").orEmpty().isNotEmpty()
                    val state = when { merged -> str(R.string.s_0172); open -> str(R.string.s_0173); else -> str(R.string.s_0174) }
                    page.card(item.optString("title"), target, state)
                    val labels = labelNames(item)
                    if (labels.isNotEmpty()) page.message(str(R.string.s_0175) + labels.joinToString(str(R.string.list_separator)), 12)
                    val assigned = assigneeNames(item)
                    if (assigned.isNotEmpty()) page.message(str(R.string.s_0176) + assigned.joinToString(" ") { "@$it" }, 12)
                    if (author.isNotEmpty()) page.setting("@$author") { profile(author) }
                    if (item.text("body").isNotBlank()) {
                        page.card(str(R.string.s_0177), item.text("body")) {
                            browser.article(item.text("title"), item.text("body"))
                        }
                    } else page.message(str(R.string.s_0178))
                    page.setting(str(R.string.s_0179), str(R.string.s_0180, (item.optInt("comments")))) {
                        listing(str(R.string.s_0179), "$path/comments") { list, comment ->
                            val who = comment.optJSONObject("user")?.optString("login") ?: str(R.string.s_0181)
                            list.card("@$who", comment.text("body"), beijingDate(comment.optString("created_at"))) {
                                browser.article("@$who", comment.text("body"))
                            }
                        }
                    }
                    if (pull) {
                        page.setting(str(R.string.s_0155)) {
                            files("$itemPath/files", repo = name, ref = item.optJSONObject("head")?.optString("sha"))
                        }
                        page.setting(str(R.string.s_0182)) {
                            listing(str(R.string.s_0182), "$itemPath/reviews") { list, review ->
                                val who = review.optJSONObject("user")?.optString("login").orEmpty()
                                list.card("@$who", review.text("body"), review.optString("state")) {
                                    browser.article("@$who", review.text("body"))
                                }
                            }
                        }
                    }
                    if (signedIn) {
                        page.button(str(R.string.s_0183), primary = true) {
                            browser.open(str(R.string.s_0183)) { editor ->
                                editor.section(target)
                                val body = editor.markdownField(browser, str(R.string.s_0184), title = str(R.string.s_0185))
                                editor.button(str(R.string.s_0186), primary = true) {
                                    val value = body.text.toString()
                                    if (value.isBlank()) {
                                        body.error = str(R.string.s_0187)
                                        toast(str(R.string.s_0187))
                                    } else {
                                        confirm(editor, str(R.string.s_0186), "$target\n$value", {
                                            GitHub.change("$path/comments", token, "POST", JSONObject().put("body", value))
                                        }) {
                                            editor.resetBody()
                                            editor.message(str(R.string.s_0188))
                                            editor.button(str(R.string.s_0189)) { browser.back() }
                                            display()
                                        }
                                    }
                                }
                            }
                        }
                        if (author.equals(login, true)) {
                            page.button(str(R.string.s_0190)) { editItem(itemPath, target) { display() } }
                        }
                        page.button(str(R.string.s_0083)) { manageLabels(name, number) }
                        page.button(str(R.string.s_0091)) { manageAssignees(name, number) }
                        if (pull && open) page.button(str(R.string.s_0191)) { merge(itemPath, target) { display() } }
                        if (!merged) {
                            val action = (if (open) str(R.string.s_0119) else str(R.string.s_0192)) + if (pull) str(R.string.suffix_pr) else str(R.string.suffix_issue)
                            page.button(action) {
                                confirm(page, action, "$target\n${item.optString("title")}", {
                                    GitHub.change(itemPath, token, "PATCH",
                                        JSONObject().put("state", if (open) "closed" else "open"))
                                }) { display() }
                            }
                        }
                    }
                    page.button(str(R.string.s_0090)) { display() }
                }
                if (cached != null) show(cached) else read(page, { GitHub.get(itemPath, token) }, ::show)
            }
            display(initial)
        }
    }

    fun TerminalPage.field(label: String, multiline: Boolean = false): EditText {
        val field = EditText(activity).apply {
            hint = label
            setSingleLine(!multiline)
            if (multiline) { minLines = 3; maxLines = 8 }
        }
        input(field)
        return field
    }

    fun createRepository() = browser.open(str(R.string.s_0193)) { page ->
        page.section("@$login")
        val name = page.field(str(R.string.s_0194))
        val description = page.field(str(R.string.s_0195), true)
        page.message(str(R.string.s_0196))
        page.button(str(R.string.s_0197), primary = true) {
            val data = try {
                newRepository(name.text.toString(), description.text.toString())
            } catch (error: IllegalArgumentException) {
                name.error = error.message
                return@button
            }
            confirm(page, str(R.string.s_0197), str(R.string.s_0198, login, (data.getString("name"))), {
                GitHub.change("/user/repos", token, "POST", data)
            }) { response ->
                page.resetBody()
                page.message(str(R.string.s_0199))
                runCatching { publicName(JSONObject(response)) }.getOrNull()?.let { repo ->
                    page.button(str(R.string.s_0200, repo)) { visit(repo) }
                }
            }
        }
    }

    private fun merge(path: String, target: String, refresh: () -> Unit) {
        browser.open(str(R.string.s_0191)) { page ->
            read(page, { GitHub.get(path, token) }) { pr ->
                val head = pr.optJSONObject("head")
                val base = pr.optJSONObject("base")
                val sha = head?.text("sha").orEmpty()
                if (pr.text("state") != "open" || pr.optBoolean("draft") ||
                    !sha.matches(Regex("[a-fA-F0-9]{40}")) || base == null || head == null) {
                    page.message(str(R.string.s_0201))
                    return@read
                }
                val branches = "${head.text("label")} → ${base.text("label")}"
                page.card(target, branches, sha.take(10))
                page.message(str(R.string.s_0202))
                for ((method, label) in listOf("merge" to str(R.string.s_0203), "squash" to str(R.string.s_0204), "rebase" to str(R.string.s_0205))) {
                    page.button(label) {
                        confirm(page, label, "$target\n$branches\n${sha.take(10)}", {
                            val result = GitHub.change("$path/merge", token, "PUT", mergePayload(sha, method))
                            if (!JSONObject(result).optBoolean("merged")) throw ChangeFailure(str(R.string.s_0206), 422)
                            result
                        }) {
                            page.resetBody()
                            page.message(str(R.string.s_0172))
                            refresh()
                        }
                    }
                }
            }
        }
    }

    private fun editItem(path: String, target: String, refresh: () -> Unit) {
        browser.open(str(R.string.s_0190)) { page ->
            read(page, { GitHub.get(path, token) }) { item ->
                page.section(target)
                val title = page.field(str(R.string.s_0207)).apply { setText(item.text("title")) }
                val body = page.markdownField(browser, str(R.string.s_0208), item.text("body"), str(R.string.s_0209))
                page.button(str(R.string.s_0210), primary = true) {
                    val draft = try {
                        IssueDraft(title.text.toString(), body.text.toString()).payload()
                    } catch (error: IllegalArgumentException) {
                        toast(error.message.orEmpty())
                        return@button
                    }
                    confirm(page, str(R.string.s_0210), "$target\n${draft.getString("title")}", {
                        GitHub.change(path, token, "PATCH", draft)
                    }) {
                        page.resetBody()
                        page.message(str(R.string.s_0211))
                        refresh()
                    }
                }
            }
        }
    }

    fun findThreads(name: String, pull: Boolean) = browser.open(if (pull) str(R.string.s_0212) else str(R.string.s_0213)) { page ->
        val input = page.field(str(R.string.s_0214))
        page.button(str(R.string.s_0215), primary = true) {
            val term = input.text.toString().trim()
            val kind = if (pull) "pr" else "issue"
            val q = "repo:$name is:$kind is:public $term".formEncoded()
            listing(str(R.string.s_0216), "/search/issues?q=$q&sort=updated", "items") { list, row ->
                if (row.optString("repository_url") != "https://api.github.com/repos/$name") return@listing
                val number = row.optInt("number")
                val state = if (row.optString("state") == "open") str(R.string.s_0173) else str(R.string.s_0174)
                list.card(row.optString("title"), "#$number · $state") {
                    thread(name, number, row.has("pull_request"), row)
                }
            }
        }
    }


    fun createPull(name: String, source: String? = null, headBranch: String? = null) = browser.open(
        str(if (source == null) R.string.s_0217 else R.string.fork_open_pr)
    ) { page ->
        val root = repositoryPath(name)
        read(page, {
            val info = GitHub.get(root, token)
            if (publicName(info) != name) throw IOException(str(R.string.s_0218))
            info.getString("default_branch")
        }) { default ->
            page.section(if (source == null) name else "$source → $name")
            val title = page.field(str(R.string.s_0219))
            val head = page.field(str(R.string.s_0220))
            if (source != null) {
                runCatching { forkHead(source, headBranch.orEmpty()) }.getOrNull()?.let { head.setText(it) }
            }
            page.section(str(R.string.s_0221))
            val base = page.field(str(R.string.s_0222)).apply { setText(default) }
            val body = page.markdownField(browser, str(R.string.s_0223), title = str(R.string.s_0224))
            page.button(str(R.string.s_0225), primary = true) {
                val data = try {
                    pullDraft(title.text.toString(), head.text.toString(), base.text.toString(), body.text.toString())
                } catch (e: IllegalArgumentException) {
                    toast(e.message.orEmpty())
                    return@button
                }
                confirm(page, str(R.string.s_0225), "$name\n${data.getString("head")} → ${data.getString("base")}\n${data.getString("title")}", {
                    GitHub.change("$root/pulls", token, "POST", data)
                }) { response ->
                    page.resetBody()
                    val number = runCatching { JSONObject(response).getInt("number") }.getOrNull()
                    page.message(str(R.string.s_0226))
                    if (number != null) page.button(str(R.string.s_0227, number)) { thread(name, number, true) }
                }
            }
        }
    }

    fun syncFork(name: String, branch: String) {
        val payload = try {
            forkSyncPayload(branch)
        } catch (error: IllegalArgumentException) {
            toast(error.message.orEmpty())
            return
        }
        val path = try {
            repositoryPath(name) + "/merge-upstream"
        } catch (error: IllegalArgumentException) {
            toast(error.message.orEmpty())
            return
        }
        browser.open(str(R.string.fork_sync)) { page ->
            page.section(name)
            page.message(str(R.string.fork_sync_desc, branch))
            page.button(str(R.string.fork_sync), primary = true) {
                confirm(page, str(R.string.fork_sync), "$name\n$branch", {
                    try {
                        GitHub.change(path, token, "POST", payload)
                    } catch (error: ChangeFailure) {
                        throw forkSyncFailure(error)
                    }
                }, success = str(R.string.fork_synced)) {
                    page.resetBody()
                    page.section(name)
                    page.message(str(R.string.fork_synced), highlight = true)
                    page.button(str(R.string.action_back)) { browser.back() }
                }
            }
        }
    }
}

internal fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)
