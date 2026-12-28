package dev.wristgit

import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject

/** Shared editor for creating a new text file or updating an existing one on a branch. */
internal fun Community.fileEditor(
    repo: String, ref: String?, original: String, sha: String?,
    path: String = "", creating: Boolean
) = browser.open(if (creating) "新建文件" else "编辑文件") { page ->
    page.section(repo + (ref?.let { " · $it" } ?: ""))
    val field = page.field("例如 docs/note.md").apply {
        setText(path)
        isEnabled = creating
        inputType = inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    val body = page.field("文件内容 · UTF-8，最多 96 KB", true).apply {
        typeface = Typeface.MONOSPACE
        inputType = inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setText(original)
    }
    val message = page.field("提交说明").apply {
        if (!creating) setText("更新 ${path.substringAfterLast('/')}")
    }
    page.message(
        if (creating) "新文件直接提交到所选分支" + (ref?.let { " $it" } ?: "（默认分支）") + "，无法在手表上编辑二进制文件。"
        else "直接提交到当前分支，可能触发自动构建。"
    )
    page.button(if (creating) "创建并提交" else "提交修改", primary = true) {
        val target: String
        val payload: JSONObject
        try {
            target = if (creating) repoFilePath(field.text.toString()) else path
            val text = body.text.toString()
            if (!creating && text == original) throw IllegalArgumentException("文件没有变化")
            payload = fileCommitPayload(message.text.toString(), text, if (creating) null else sha, ref)
        } catch (e: IllegalArgumentException) {
            toast(e.message.orEmpty())
            return@button
        }
        confirm(page, if (creating) "创建文件" else "提交修改",
            "$repo\n${ref ?: "默认分支"}\n$target\n${payload.getString("message")}",
            { GitHub.change(contentsPath(repo, target, null), token, "PUT", payload) }) {
            page.resetBody()
            page.message(if (creating) "文件已创建" else "修改已提交")
            page.message("返回并刷新后可见最新内容", 12)
            page.button("返回") { browser.back() }
        }
    }
}

internal fun Community.deleteFile(repo: String, path: String, ref: String?, sha: String?) {
    if (sha == null) {
        toast("无法核对文件版本，请刷新后重试")
        return
    }
    browser.open("删除文件") { page ->
        page.card(path, "$repo · ${ref ?: "默认分支"}")
        page.message("删除会直接提交到该分支，可通过提交历史恢复。")
        val message = page.field("提交说明").apply { setText("删除 ${path.substringAfterLast('/')}") }
        page.button("确认删除", primary = true) {
            val payload = try {
                fileDeletePayload(message.text.toString(), sha, ref)
            } catch (e: IllegalArgumentException) {
                toast(e.message.orEmpty())
                return@button
            }
            confirm(page, "删除文件", "$repo\n${ref ?: "默认分支"}\n$path\n${payload.getString("message")}", {
                GitHub.change(contentsPath(repo, path, null), token, "DELETE", payload)
            }) {
                page.resetBody()
                page.message("文件已删除")
                page.button("返回") { browser.back() }
            }
        }
    }
}

/** Branch list with create and delete; the default branch is protected. */
internal fun Community.branchAdmin(repo: String) = browser.open("分支管理") { page ->
    fun display(number: Int) {
        read(page, {
            val info = GitHub.get(repositoryPath(repo), token)
            info.text("default_branch") to
                GitHub.list("${repositoryPath(repo)}/branches?per_page=$PAGE_SIZE&page=$number", token)
        }) { (default, rows) ->
            page.resetBody()
            page.section("$repo · 默认 ${default.ifBlank { "未读取" }}")
            page.button("新建分支", primary = true) { createBranch(repo, default) { display(1) } }
            if (rows.length() == 0) page.message(if (number == 1) "暂无分支" else "没有更多分支")
            for (i in 0 until rows.length()) {
                val name = rows.optJSONObject(i)?.text("name").orEmpty()
                if (name.isBlank()) continue
                page.setting(name, if (name == default) "默认分支" else "点击管理") {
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
        page.card(branch, repo, if (branch == default) "默认分支" else "分支")
        if (branch == default) {
            page.message("默认分支不能删除。")
            page.button("从此分支新建分支") { createBranch(repo, branch, refresh) }
        } else {
            page.button("从此分支新建分支") { createBranch(repo, branch, refresh) }
            page.button("删除分支") {
                confirm(page, "删除分支", "$repo\n$branch", {
                    GitHub.change(branchDeletePath(repo, branch), token, "DELETE")
                }) {
                    page.resetBody()
                    page.message("分支已删除")
                    page.button("返回") { browser.back() }
                    refresh()
                }
            }
        }
    }

private fun Community.createBranch(repo: String, base: String, refresh: () -> Unit) =
    browser.open("新建分支") { page ->
        page.section(repo)
        val name = page.field("新分支名，例如 feature/fix")
        val source = page.field("基于分支").apply { setText(base) }
        page.message("从所选分支的最新提交创建，不会修改现有文件。")
        page.button("创建分支", primary = true) {
            val target: String
            val from: String
            try {
                target = validBranchName(name.text.toString())
                from = validBranchName(source.text.toString())
            } catch (e: IllegalArgumentException) {
                toast(e.message.orEmpty())
                return@button
            }
            confirm(page, "创建分支", "$repo\n$target ← $from", {
                val ref = GitHub.get(branchRefPath(repo, from), token)
                val sha = ref.getJSONObject("object").getString("sha")
                GitHub.change("${repositoryPath(repo)}/git/refs", token, "POST", newBranchPayload(target, sha))
            }) {
                page.resetBody()
                page.message("分支已创建：$target")
                page.button("返回") { browser.back() }
                refresh()
            }
        }
    }

/** Deleting a repository requires typing its full name before the confirmation dialog. */
internal fun Community.deleteRepository(repo: String) = browser.open("删除仓库") { page ->
    page.card(repo, "永久删除仓库及全部内容")
    page.message("将删除代码、分支、Issue、PR、Actions 与发行版，无法撤销。")
    val typed = page.field("输入仓库全名确认")
    page.button("永久删除", primary = true) {
        if (typed.text.toString().trim() != repo) {
            typed.error = "请输入 $repo"
            return@button
        }
        confirm(page, "永久删除仓库", "$repo\n不可恢复", {
            GitHub.change(repositoryPath(repo), token, "DELETE")
        }) {
            page.resetBody()
            page.message("仓库已删除")
        }
    }
}

internal fun Community.manageLabels(repo: String, number: Int) = browser.open("管理标签") { page ->
    fun display() {
        read(page, {
            val available = GitHub.list("${repositoryPath(repo)}/labels?per_page=100", token)
            val issue = GitHub.get("${repositoryPath(repo)}/issues/$number", token)
            available to (issue.optJSONArray("labels") ?: JSONArray())
        }) { (available, applied) ->
            page.resetBody()
            val selected = (0 until applied.length()).mapNotNull { applied.optJSONObject(it)?.text("name") }.toSet()
            page.section("$repo #$number · 已选 ${selected.size}")
            if (available.length() == 0) page.message("仓库暂无标签，请先在 GitHub 网页创建")
            for (i in 0 until available.length()) {
                val label = available.optJSONObject(i) ?: continue
                val labelName = label.text("name")
                if (labelName.isBlank()) continue
                val on = labelName in selected
                page.setting(labelName, if (on) "已添加 · 点击移除" else "点击添加", selected = on) {
                    confirm(page, if (on) "移除标签" else "添加标签", "$repo #$number\n$labelName", {
                        if (on) GitHub.change("${repositoryPath(repo)}/issues/$number/labels/${encodePath(labelName)}", token, "DELETE")
                        else GitHub.change("${repositoryPath(repo)}/issues/$number/labels", token, "POST",
                            JSONObject().put("labels", JSONArray().put(labelName)))
                    }) { display() }
                }
            }
            page.button("刷新") { display() }
            page.button("返回") { browser.back() }
        }
    }
    display()
}

internal fun Community.manageAssignees(repo: String, number: Int) = browser.open("管理受派人") { page ->
    fun display() {
        read(page, {
            val available = GitHub.list("${repositoryPath(repo)}/assignees?per_page=100", token)
            val issue = GitHub.get("${repositoryPath(repo)}/issues/$number", token)
            available to (issue.optJSONArray("assignees") ?: JSONArray())
        }) { (available, applied) ->
            page.resetBody()
            val selected = (0 until applied.length()).mapNotNull { applied.optJSONObject(it)?.text("login") }.toSet()
            page.section("$repo #$number · 已指派 ${selected.size}")
            if (available.length() == 0) page.message("仓库暂无可指派成员")
            for (i in 0 until available.length()) {
                val user = available.optJSONObject(i)?.text("login").orEmpty()
                if (user.isBlank()) continue
                val on = user in selected
                page.setting("@$user", if (on) "已指派 · 点击取消" else "点击指派", selected = on) {
                    val payload = JSONObject().put("assignees", JSONArray().put(user))
                    confirm(page, if (on) "取消指派" else "指派", "$repo #$number\n@$user", {
                        GitHub.change("${repositoryPath(repo)}/issues/$number/assignees", token,
                            if (on) "DELETE" else "POST", payload)
                    }) { display() }
                }
            }
            page.button("刷新") { display() }
            page.button("返回") { browser.back() }
        }
    }
    display()
}

/** Search code inside one repository; GitHub only indexes each repository's default branch. */
internal fun Community.findCode(repo: String) = browser.open("搜索代码") { page ->
    page.section(repo)
    val input = page.field("代码关键词或搜索语法")
    page.message("GitHub 代码搜索仅收录默认分支，需要登录。", 12)
    page.button("搜索", primary = true) {
        val term = input.text.toString().trim()
        if (term.isEmpty()) input.error = "请输入关键词" else searchCode(term, repo)
    }
}

internal fun Community.searchCode(term: String, repo: String? = null) {
    val value = term.trim()
    if (value.isEmpty()) {
        toast("请输入关键词")
        return
    }
    val query = (if (repo != null) "repo:$repo " else "") + value
    listing("代码搜索", "/search/code?q=${query.formEncoded()}", "items",
        empty = if (repo != null) "本仓库默认分支中未找到匹配代码" else "未找到匹配代码") { list, item ->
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
                source.text == null -> page.message(source.warning ?: "无法显示此文件")
                else -> {
                    page.document(true).text = source.text.take(MD_LIMIT)
                    if (source.text.length > MD_LIMIT) page.message("仅显示前 96 KB")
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
