package dev.wristgit

import android.app.AlertDialog
import android.view.WindowManager.LayoutParams.FLAG_SECURE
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
        val status = page.loading("加载中…")
        failures.remove(page)?.let { page.removeStatus(it) }
        browser.pool.execute {
            val result = runCatching(fetch)
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing || versions[page] != id) return@runOnUiThread
                page.removeStatus(status)
                result.fold(show) { error ->
                    if (error is GitHub.Unauthorized) {
                        page.card("登录已失效", "点此重新登录") { unauthorized(page) }
                    } else {
                        lateinit var retry: android.view.View
                        retry = page.button("${userMessage(error)} · 重试") {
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
                        done: (String) -> Unit) {
        if (!signedIn) return
        if (writing) {
            toast("上一项操作正在提交，请稍候")
            return
        }
        val dialog = AlertDialog.Builder(activity).setTitle("$action？")
            .setMessage("@$login\n$target")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认", null).create()
        if (Preferences(activity)[Options.secure]) dialog.window?.addFlags(FLAG_SECURE)
        var unconfirmed = false
        dialog.setOnDismissListener { if (unconfirmed) onUnconfirmed?.invoke() }
        dialog.show()
        val confirmButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val cancelButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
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
            dialog.setMessage("@$login\n$target\n\n正在提交…")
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
                        toast("已提交 · $action")
                        if (browser.contains(page)) done(response)
                    }) { error ->
                        dialog.setCancelable(true)
                        if (error is GitHub.Unauthorized || (error is ChangeFailure && error.code == 401)) {
                            dialog.setMessage("@$login\n$target\n\n登录已失效，请重新登录")
                            confirmButton.text = "重新登录"
                            confirmButton.isEnabled = true
                            confirmButton.setOnClickListener {
                                dialog.dismiss()
                                unauthorized(page)
                            }
                            cancelButton.text = "关闭"
                            cancelButton.isEnabled = true
                        } else if (definiteFailure(error)) {
                            dialog.setMessage("@$login\n$target\n\n未提交：${userMessage(error)}")
                            confirmButton.text = "重试"
                            confirmButton.isEnabled = true
                            cancelButton.text = "关闭"
                            cancelButton.isEnabled = true
                        } else {
                            unconfirmed = true
                            dialog.setMessage("@$login\n$target\n\n未确认结果：${userMessage(error)}\n请先刷新核对，避免重复操作")
                            confirmButton.text = "请先核对"
                            confirmButton.isEnabled = false
                            cancelButton.text = "关闭"
                            cancelButton.isEnabled = true
                        }
                    }
                }
            }
        }
    }

    fun listing(title: String, path: String, key: String? = null, paged: Boolean = true,
                        empty: String = "暂无内容",
                        render: (TerminalPage, JSONObject) -> Unit) = browser.open(title) { page ->
        fun display(number: Int) {
            val url = path + (if ('?' in path) "&" else "?") + "per_page=$PAGE_SIZE&page=$number"
            read(page, {
                if (key == null) GitHub.list(url, token) else GitHub.get(url, token).getJSONArray(key)
            }) { rows ->
                page.resetBody()
                page.section(if (paged) "$title · 第 $number 页" else title)
                for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { render(page, it) }
                if (rows.length() == 0) page.message(if (number == 1) empty else "没有更多内容")
                if (paged) {
                    val count = if (key == "items" && number * PAGE_SIZE >= 1000) 0 else rows.length()
                    browser.paging(page, number, count, ::display)
                }
                page.button("刷新") { display(number) }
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

    fun searchUsers(term: String) = listing("用户搜索 $term", "/search/users?q=" + term.formEncoded(),
        "items", empty = "未找到匹配用户", render = ::userRow)

    fun stars(user: String) = listing("GitHub 星标", "/users/${user.formEncoded()}/starred", render = ::repoRow)

    fun myRepositories() = listing("我的仓库", "/user/repos?affiliation=owner&sort=updated", render = ::myRepoRow)

    fun myRepoRow(page: TerminalPage, row: JSONObject) {
        val name = row.text("full_name")
        if (name.isBlank() || runCatching { repositoryPath(name) }.isFailure) return
        val tags = buildList {
            if (row.optBoolean("fork")) add("Fork")
            if (row.optBoolean("private")) add("私有")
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
                    Avatars.load(avatarUrl, browser.pool) { bitmap ->
                        activity.runOnUiThread { if (avatar.isAttachedToWindow) avatar.setImageBitmap(bitmap) }
                    }
                    page.card(row.text("name").ifBlank { "@$user" }, row.text("bio"), row.text("location"))
                    if (signedIn && !user.equals(login, true) && row.optString("type") == "User") {
                        toggle(page, "/user/following/${user.formEncoded()}", "@$user", "关注", "取消关注")
                    }
                    if (signedIn && user.equals(login, true)) {
                        page.button("编辑个人资料") { editProfile { display() } }
                    }
                    page.setting("公开仓库", row.optInt("public_repos").toString()) {
                        listing("公开仓库", "$path/repos?sort=updated", render = ::repoRow)
                    }
                    page.setting("星标仓库") { stars(user) }
                    page.setting("关注中", row.optInt("following").toString()) {
                        listing("关注中", "$path/following", render = ::userRow)
                    }
                    page.setting("粉丝", row.optInt("followers").toString()) {
                        listing("粉丝", "$path/followers", render = ::userRow)
                    }
                    page.button("刷新") { display() }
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
                        expired -> "登录已失效 · 重新登录"
                        state == true -> remove
                        state == false -> add
                        else -> "$add · 重试查询"
                    }
                    button.isEnabled = true
                }
            }
        }
        button = page.button("$add …") {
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
        browser.open("仓库动态") { page ->
            page.section(name)
            if (signedIn) {
                toggle(page, "/user/starred/$name", name, "★ GitHub 星标", "取消 GitHub 星标")
                toggle(page, "$path/subscription", name, "订阅仓库", "取消订阅", JSONObject().put("subscribed", true))
            } else page.message("登录后可星标、订阅和 Fork")
            page.setting("作者主页", name.substringBefore('/')) { profile(name.substringBefore('/')) }
            page.setting("提交历史", icon = R.drawable.ic_code) {
                listing("提交历史", "$path/commits") { list, item ->
                    val sha = item.optString("sha")
                    val commit = item.optJSONObject("commit") ?: return@listing
                    val author = commit.optJSONObject("author")
                    list.card(commit.optString("message"), author?.optString("name").orEmpty(),
                        sha.take(7) + " · " + beijingDate(author?.optString("date").orEmpty())) {
                        files("$path/commits/$sha", "files", paged = false)
                    }
                }
            }
            page.setting("贡献者") { listing("贡献者", "$path/contributors", render = ::userRow) }
            page.setting("星标用户") { listing("星标用户", "$path/stargazers", render = ::userRow) }
            page.setting("Fork 列表") { listing("Fork 列表", "$path/forks", render = ::repoRow) }
            if (signedIn) page.button("Fork 到我的账号") {
                confirm(page, "创建 Fork", "$name → @$login", {
                    GitHub.change("$path/forks", token, "POST", JSONObject())
                }) { page.message("GitHub 正在处理，请稍后查看个人主页") }
            }
        }
    }

    private fun files(path: String, key: String? = null, paged: Boolean = true) {
        listing("文件改动", path, key, paged) { page, file ->
            val title = file.optString("filename")
            page.card(title, file.optString("status"), "+${file.optInt("additions")}  −${file.optInt("deletions")}") {
                browser.open("文件差异") { detail ->
                    detail.section(title)
                    val patch = file.text("patch")
                    if (patch.isBlank()) detail.message("GitHub 未提供文本差异")
                    else {
                        detail.document(true).text = patch.take(MD_LIMIT)
                        if (patch.length > MD_LIMIT) detail.message("仅显示部分差异")
                    }
                }
            }
        }
    }

    fun inbox() = browser.open("我的 Issue 和 PR") { page ->
        for ((label, filter) in listOf("我创建的 Issue" to "is:issue author:@me",
            "我提交的 PR" to "is:pr author:@me", "分配给我" to "assignee:@me",
            "等待我审核" to "is:pr review-requested:@me", "提到我" to "mentions:@me")) {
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

    fun notifications(all: Boolean = false): Unit = browser.open(if (all) "全部通知" else "未读通知") { page ->
        fun display(number: Int) {
            read(page, { GitHub.list("/notifications?all=$all&per_page=$PAGE_SIZE&page=$number", token) }) { rows ->
                page.resetBody()
                page.button("刷新") { display(1) }
                if (!all) page.button("查看全部通知") { notifications(true) }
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
                    page.card(subject.optString("title"), (if (privateRepo) "私有 · " else "") + name,
                        (if (item.optBoolean("unread")) "未读 · " else "") + beijingDate(item.optString("updated_at"))) {
                        if (target != null) thread(name, target.first, target.second)
                        else if (privateRepo) privateRepository(name) else visit(name)
                    }
                    if (item.optBoolean("unread")) page.button("标为已读") {
                        confirm(page, "标为已读", "$name\n${subject.optString("title")}", {
                            GitHub.change("/notifications/threads/$id", token, "PATCH")
                        }) { display(number) }
                    }
                }
                if (visible == 0) page.message("本页没有通知")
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
                    val state = when { merged -> "已合并"; open -> "开放中"; else -> "已关闭" }
                    page.card(item.optString("title"), target, state)
                    val labels = labelNames(item)
                    if (labels.isNotEmpty()) page.message("标签：" + labels.joinToString("、"), 12)
                    val assigned = assigneeNames(item)
                    if (assigned.isNotEmpty()) page.message("受派：" + assigned.joinToString(" ") { "@$it" }, 12)
                    if (author.isNotEmpty()) page.setting("@$author") { profile(author) }
                    if (item.text("body").isNotBlank()) {
                        page.card("阅读全文", item.text("body")) {
                            browser.article(item.text("title"), item.text("body"))
                        }
                    } else page.message("暂无正文")
                    page.setting("讨论", "${item.optInt("comments")} 条评论") {
                        listing("讨论", "$path/comments") { list, comment ->
                            val who = comment.optJSONObject("user")?.optString("login") ?: "已注销用户"
                            list.card("@$who", comment.text("body"), beijingDate(comment.optString("created_at"))) {
                                browser.article("@$who", comment.text("body"))
                            }
                        }
                    }
                    if (pull) {
                        page.setting("文件改动") { files("$itemPath/files") }
                        page.setting("代码审查") {
                            listing("代码审查", "$itemPath/reviews") { list, review ->
                                val who = review.optJSONObject("user")?.optString("login").orEmpty()
                                list.card("@$who", review.text("body"), review.optString("state")) {
                                    browser.article("@$who", review.text("body"))
                                }
                            }
                        }
                    }
                    if (signedIn) {
                        page.button("发表评论", primary = true) {
                            browser.open("发表评论") { editor ->
                                editor.section(target)
                                val body = editor.markdownField(browser, "支持 Markdown", title = "编辑评论")
                                editor.button("发送评论", primary = true) {
                                    val value = body.text.toString()
                                    if (value.isBlank()) {
                                        body.error = "请输入评论"
                                        toast("请输入评论")
                                    } else {
                                        confirm(editor, "发送评论", "$target\n$value", {
                                            GitHub.change("$path/comments", token, "POST", JSONObject().put("body", value))
                                        }) {
                                            editor.resetBody()
                                            editor.message("评论已发送")
                                            editor.button("返回讨论页") { browser.back() }
                                            display()
                                        }
                                    }
                                }
                            }
                        }
                        if (author.equals(login, true)) {
                            page.button("编辑标题和正文") { editItem(itemPath, target) { display() } }
                        }
                        page.button("管理标签") { manageLabels(name, number) }
                        page.button("管理受派人") { manageAssignees(name, number) }
                        if (pull && open) page.button("合并 PR") { merge(itemPath, target) { display() } }
                        if (!merged) {
                            val action = (if (open) "关闭" else "重新打开") + if (pull) " PR" else " Issue"
                            page.button(action) {
                                confirm(page, action, "$target\n${item.optString("title")}", {
                                    GitHub.change(itemPath, token, "PATCH",
                                        JSONObject().put("state", if (open) "closed" else "open"))
                                }) { display() }
                            }
                        }
                    }
                    page.button("刷新") { display() }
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

    fun createRepository() = browser.open("新建公开仓库") { page ->
        page.section("@$login")
        val name = page.field("仓库名称")
        val description = page.field("简介（可选）", true)
        page.message("新仓库对所有人可见，并自动创建 README。")
        page.button("创建公开仓库", primary = true) {
            val data = try {
                newRepository(name.text.toString(), description.text.toString())
            } catch (error: IllegalArgumentException) {
                name.error = error.message
                return@button
            }
            confirm(page, "创建公开仓库", "$login/${data.getString("name")}\n所有人均可查看", {
                GitHub.change("/user/repos", token, "POST", data)
            }) { response ->
                page.resetBody()
                page.message("公开仓库已创建")
                runCatching { publicName(JSONObject(response)) }.getOrNull()?.let { repo ->
                    page.button("打开 $repo") { visit(repo) }
                }
            }
        }
    }

    private fun merge(path: String, target: String, refresh: () -> Unit) {
        browser.open("合并 PR") { page ->
            read(page, { GitHub.get(path, token) }) { pr ->
                val head = pr.optJSONObject("head")
                val base = pr.optJSONObject("base")
                val sha = head?.text("sha").orEmpty()
                if (pr.text("state") != "open" || pr.optBoolean("draft") ||
                    !sha.matches(Regex("[a-fA-F0-9]{40}")) || base == null || head == null) {
                    page.message("当前 PR 无法合并，请刷新状态")
                    return@read
                }
                val branches = "${head.text("label")} → ${base.text("label")}"
                page.card(target, branches, sha.take(10))
                page.message("请先检查文件改动。合并可能触发构建或发布。")
                for ((method, label) in listOf("merge" to "创建合并提交", "squash" to "压缩合并", "rebase" to "变基合并")) {
                    page.button(label) {
                        confirm(page, label, "$target\n$branches\n${sha.take(10)}", {
                            val result = GitHub.change("$path/merge", token, "PUT", mergePayload(sha, method))
                            if (!JSONObject(result).optBoolean("merged")) throw ChangeFailure("未合并，请检查分支规则", 422)
                            result
                        }) {
                            page.resetBody()
                            page.message("已合并")
                            refresh()
                        }
                    }
                }
            }
        }
    }

    private fun editItem(path: String, target: String, refresh: () -> Unit) {
        browser.open("编辑标题和正文") { page ->
            read(page, { GitHub.get(path, token) }) { item ->
                page.section(target)
                val title = page.field("标题").apply { setText(item.text("title")) }
                val body = page.markdownField(browser, "正文（Markdown）", item.text("body"), "编辑正文")
                page.button("保存修改", primary = true) {
                    val draft = try {
                        IssueDraft(title.text.toString(), body.text.toString()).payload()
                    } catch (error: IllegalArgumentException) {
                        toast(error.message.orEmpty())
                        return@button
                    }
                    confirm(page, "保存修改", "$target\n${draft.getString("title")}", {
                        GitHub.change(path, token, "PATCH", draft)
                    }) {
                        page.resetBody()
                        page.message("修改已保存")
                        refresh()
                    }
                }
            }
        }
    }

    fun findThreads(name: String, pull: Boolean) = browser.open(if (pull) "查找 PR" else "查找 Issue") { page ->
        val input = page.field("标题或正文关键词")
        page.button("搜索全部状态", primary = true) {
            val term = input.text.toString().trim()
            val kind = if (pull) "pr" else "issue"
            val q = "repo:$name is:$kind is:public $term".formEncoded()
            listing("搜索结果", "/search/issues?q=$q&sort=updated", "items") { list, row ->
                if (row.optString("repository_url") != "https://api.github.com/repos/$name") return@listing
                val number = row.optInt("number")
                val state = if (row.optString("state") == "open") "开放中" else "已关闭"
                list.card(row.optString("title"), "#$number · $state") {
                    thread(name, number, row.has("pull_request"), row)
                }
            }
        }
    }


    fun createPull(name: String) = browser.open("新建 PR") { page ->
        val root = repositoryPath(name)
        read(page, {
            val info = GitHub.get(root, token)
            if (publicName(info) != name) throw IOException("仅支持公开仓库")
            info.getString("default_branch")
        }) { default ->
            page.section(name)
            val title = page.field("PR 标题")
            val head = page.field("来源分支或 用户:分支")
            page.section("合并到")
            val base = page.field("目标分支").apply { setText(default) }
            val body = page.markdownField(browser, "说明（Markdown，可选）", title = "编辑 PR 说明")
            page.button("创建 PR", primary = true) {
                val data = try {
                    pullDraft(title.text.toString(), head.text.toString(), base.text.toString(), body.text.toString())
                } catch (e: IllegalArgumentException) {
                    toast(e.message.orEmpty())
                    return@button
                }
                confirm(page, "创建 PR", "$name\n${data.getString("head")} → ${data.getString("base")}\n${data.getString("title")}", {
                    GitHub.change("$root/pulls", token, "POST", data)
                }) { response ->
                    page.resetBody()
                    val number = runCatching { JSONObject(response).getInt("number") }.getOrNull()
                    page.message("PR 已创建")
                    if (number != null) page.button("查看 PR #$number") { thread(name, number, true) }
                }
            }
        }
    }
}

internal fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)
