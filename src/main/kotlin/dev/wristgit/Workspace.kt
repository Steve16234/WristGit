package dev.wristgit

import org.json.JSONObject
import java.io.IOException
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal fun validRepo(name: String) = runCatching { repositoryPath(name) }.isSuccess

internal fun Community.workspace() = browser.open("工作台") { page ->
    page.shortcuts("workspace",
        Shortcut("projects", "项目看板", R.drawable.ic_issue) { projects() },
        Shortcut("gist", "Gist", R.drawable.ic_code) { gists() },
        Shortcut("orgs", "我的组织", R.drawable.ic_user) { organizations() },
        Shortcut("private", "私有仓库", R.drawable.ic_lock) { privateRepos() },
        Shortcut("create", "新建仓库", R.drawable.ic_repo) { createRepository() },
        Shortcut("profile", "编辑资料", R.drawable.ic_edit) { editProfile {} }
    )
}

private fun Community.organizations() =
        listing("我的组织", "/user/orgs") { list, org ->
            val name = org.text("login")
            val root = "/orgs/${name.formEncoded()}"
            list.card(name, org.text("description")) {
                browser.open(name) { detail ->
                    detail.setting("组织成员") { listing("成员", "$root/members", render = ::userRow) }
                    detail.setting("公开仓库") { listing("组织仓库", "$root/repos?type=public", render = ::repoRow) }
                    detail.setting("项目看板") { projects(name) }
                    detail.setting("我的成员身份") {
                        browser.open("成员身份") { info ->
                            read(info, { GitHub.get("/user/memberships/orgs/${name.formEncoded()}", token) }) {
                                info.card(name, if (it.text("role") == "admin") "管理员" else "成员", it.text("state"))
                            }
                        }
                    }
                }
            }
        }

private fun Community.privateRepos() =
        listing("私有仓库", "/user/repos?visibility=private&sort=updated") { list, row ->
            val name = row.text("full_name")
            if (row.optBoolean("private") && validRepo(name)) {
                list.card(name, row.text("description"), "私有") { privateRepository(name) }
            }
        }

internal fun Community.editProfile(refresh: () -> Unit) = browser.open("编辑个人资料") { page ->
    read(page, { GitHub.get("/user", token) }) { user ->
        val avatar = page.avatar(user.text("name").ifBlank { login })
        Avatars.load(user.text("avatar_url").ifBlank { avatarForLogin(login).orEmpty() }, browser.pool) { bitmap ->
            browser.activity.runOnUiThread { if (avatar.isAttachedToWindow) avatar.setImageBitmap(bitmap) }
        }
        val fields = listOf("name" to "昵称", "bio" to "简介", "company" to "公司",
            "location" to "所在地", "blog" to "个人网站").associate { (key, label) ->
            page.section(label)
            key to page.field(label, key == "bio").apply { setText(user.text(key)) }
        }
        page.button("保存资料", primary = true) {
            val changes = JSONObject()
            fields.forEach { (key, field) ->
                val value = field.text.toString()
                if (value != user.text(key)) changes.put(key, value)
            }
            if (changes.length() == 0) toast("资料没有变化")
            else confirm(page, "更新公开资料", "将修改 ${changes.length()} 项公开信息", {
                GitHub.change("/user", token, "PATCH", changes)
            }) {
                page.resetBody()
                page.message("个人资料已更新")
                refresh()
            }
        }
    }
}

internal fun Community.privateRepository(name: String) {
    val root = repositoryPath(name)
    val api = RepositoryApi(name, token)
    fun directory(path: String, ref: String?) {
        browser.open(path.substringAfterLast('/').ifBlank { "浏览代码" }) { page ->
            read(page, { api.directory(path, ref) }) { entries ->
                fun display(number: Int) {
                    page.resetBody()
                    page.section(ref ?: "默认分支")
                    if (signedIn) page.button("新建文件") {
                        val dir = path.trimEnd('/')
                        fileEditor(name, ref, "", null,
                            if (dir.isEmpty()) "" else "$dir/", creating = true)
                    }
                    val batch = entries.drop((number - 1) * PAGE_SIZE).take(PAGE_SIZE)
                    for (entry in batch) {
                        if (entry.type == "dir") page.setting(entry.name, icon = R.drawable.ic_folder) {
                            directory(entry.path, ref)
                        } else page.setting(entry.name, bytesLabel(entry.size)) {
                            browser.open(entry.name) { file ->
                                read(file, { api.file(entry, ref) }) { source ->
                                    if (source.text == null) file.message("仅支持 256 KB 以内的 UTF-8 文本")
                                    else {
                                        file.document(true).text = source.text
                                        if (signedIn && entry.size <= MD_LIMIT) {
                                            file.button("编辑文件") {
                                                fileEditor(name, ref, source.text, source.sha, entry.path, creating = false)
                                            }
                                            file.button("删除文件") { deleteFile(name, entry.path, ref, source.sha) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    browser.paging(page, number, batch.size, ::display)
                    if (batch.isEmpty()) page.message("暂无内容")
                }
                display(1)
            }
        }
    }
    browser.open("私有仓库") { page ->
        page.section(name)
        page.actions("代码", "仓库工具", false, { directory("", null) }) {
            browser.open("仓库工具") { tools ->
                tools.setting("选择分支") {
                    listing("分支", "$root/branches") { list, branch ->
                        val ref = branch.text("name")
                        list.setting(ref) { directory("", ref) }
                    }
                }
                tools.setting("Issue 和 PR") {
                    listing("Issue 和 PR", "$root/issues?state=all&sort=updated") { list, item ->
                        val number = item.optInt("number")
                        list.card(item.text("title"), "#$number · ${item.text("state")}") {
                            thread(name, number, item.has("pull_request"), item)
                        }
                    }
                }
            }
        }
        page.section("README")
        page.inlineReadme(browser.activity, api, browser.pool, { true })
    }
}

internal fun gistPayload(file: String, content: String, description: String, public: Boolean?): JSONObject {
    require(file.isNotBlank() && file !in setOf(".", "..") && file.none { it == '/' || it == '\\' || it.isISOControl() }) {
        "请输入单个文件名"
    }
    require(content.isNotBlank() && content.toByteArray().size <= MD_LIMIT) { "请输入 96 KB 以内的内容" }
    return JSONObject().put("description", description)
        .put("files", JSONObject().put(file, JSONObject().put("content", content)))
        .apply { if (public != null) put("public", public) }
}

private fun Community.gists() = browser.open("我的 Gist") { page ->
    page.button("新建 Gist", primary = true) { gistEditor() }
    page.setting("我的代码片段") {
        listing("我的 Gist", "/gists") { list, row ->
            val id = row.text("id")
            val first = row.optJSONObject("files")?.keys()?.asSequence()?.firstOrNull().orEmpty()
            list.card(row.text("description").ifBlank { first }, first,
                if (row.optBoolean("public")) "公开" else "未公开") { gistDetail(id) }
        }
    }
    page.setting("已星标的 Gist") {
        listing("已星标", "/gists/starred") { list, row ->
            list.card(row.text("description").ifBlank { row.text("id") }, row.optJSONObject("owner")?.text("login").orEmpty()) {
                gistDetail(row.text("id"))
            }
        }
    }
}

private fun Community.gistDetail(id: String) {
    if (!id.matches(Regex("[a-fA-F0-9]+"))) return
    val path = "/gists/$id"
    browser.open("Gist") { page ->
        fun display() {
            read(page, { GitHub.get(path, token) }) { gist ->
                page.resetBody()
                val owner = gist.optJSONObject("owner")?.text("login").orEmpty()
                val mine = owner.equals(login, true)
                val description = gist.text("description")
                page.card("@$owner", description, if (gist.optBoolean("public")) "公开" else "未公开")
                page.button("刷新") { display() }
                val files = gist.optJSONObject("files") ?: return@read
                for (file in files.keys()) {
                    val data = files.optJSONObject(file) ?: continue
                    page.setting(file, bytesLabel(data.optLong("size"))) {
                        browser.open(file) { detail ->
                            val content = data.text("content")
                            val complete = !data.optBoolean("truncated") && !data.isNull("content") &&
                                data.optLong("size") == content.toByteArray().size.toLong() && data.text("encoding") != "base64"
                            if (mine && complete && content.toByteArray().size <= MD_LIMIT) {
                                detail.button("编辑文件") { gistEditor(path, file, content, description) }
                            }
                            if (!complete || content.length > MD_LIMIT) detail.message("仅显示部分内容，已禁用编辑")
                            detail.document(true).text = content.take(MD_LIMIT)
                        }
                    }
                }
                toggle(page, "$path/star", "Gist · $id", "星标 Gist", "取消 Gist 星标")
                if (mine) page.button("删除整个 Gist") {
                    confirm(page, "永久删除全部文件", "$id\n$description", {
                        GitHub.change(path, token, "DELETE")
                    }) { page.resetBody(); page.message("已删除") }
                }
            }
        }
        display()
    }
}

private fun Community.gistEditor(path: String? = null, filename: String = "", original: String = "", desc: String = "") {
    browser.open(if (path == null) "新建 Gist" else "编辑 Gist") { page ->
        val name = page.field("文件名，例如 note.md").apply { setText(filename); isEnabled = path == null }
        val description = page.field("简介").apply { setText(desc) }
        val body = page.markdownField(browser, "文件内容", original, "编辑 Gist 内容")
        fun save(public: Boolean?) {
            val file = if (path == null) name.text.toString().trim() else filename
            val data = try { gistPayload(file, body.text.toString(), description.text.toString(), public) }
                catch (e: IllegalArgumentException) { toast(e.message.orEmpty()); return }
            val action = when (public) { true -> "公开发布"; false -> "创建未公开 Gist"; null -> "保存修改" }
            confirm(page, action, file + if (public == false) "\n任何获得链接的人都能查看" else "", {
                if (path != null) {
                    val latest = GitHub.get(path, token)
                    if (latest.getJSONObject("files").getJSONObject(file).optBoolean("truncated") ||
                        latest.text("description") != desc || latest.getJSONObject("files").getJSONObject(file).text("content") != original)
                        throw ChangeFailure("文件已变化，请刷新后编辑", 409)
                }
                GitHub.change(path ?: "/gists", token, if (path == null) "POST" else "PATCH", data)
            }) { result ->
                page.resetBody()
                page.message("已保存")
                val id = runCatching { JSONObject(result).getString("id") }.getOrNull()
                if (id != null) page.button("查看 Gist") { gistDetail(id) }
            }
        }
        if (path == null) {
            page.button("创建未公开 Gist", primary = true) { save(false) }
            page.button("公开发布") { save(true) }
        } else page.button("保存修改", primary = true) { save(null) }
    }
}

internal fun workflowFile(name: String): String {
    require(name.matches(Regex("[A-Za-z0-9_.-]+\\.ya?ml"))) { "请使用英文、数字、点、横线或下划线，扩展名为 .yml 或 .yaml" }
    return ".github/workflows/$name"
}

@OptIn(ExperimentalEncodingApi::class)
internal fun workflowCommit(branch: String, message: String, content: String, sha: String?): JSONObject {
    require(branch.isNotBlank() && message.isNotBlank()) { "请填写分支和提交说明" }
    require(content.isNotBlank() && content.toByteArray().size <= MD_LIMIT) { "请输入 96 KB 以内的 YAML" }
    require(sha == null || sha.matches(Regex("[a-f0-9]{40}"))) { "无法核对文件版本" }
    return JSONObject().put("branch", branch).put("message", message.trim())
        .put("content", Base64.Default.encode(content.toByteArray())).put("sha", sha)
}

internal fun Community.workflows(repo: String) {
    listing("选择工作流分支", "${repositoryPath(repo)}/branches") { page, branch ->
        val ref = branch.text("name")
        page.setting(ref) {
            browser.open("工作流文件") { files ->
                fun display() {
                    read(files, {
                        try { RepositoryApi(repo, token).directory(".github/workflows", ref) }
                        catch (_: GitHub.NotFound) { emptyList() }
                    }) { entries ->
                        files.resetBody()
                        files.section("$repo · $ref")
                        files.button("新建工作流", primary = true) { workflowEditor(repo, ref, null, ::display) }
                        val yaml = entries.filter { it.type == "file" && (it.name.endsWith(".yml") || it.name.endsWith(".yaml")) }
                        if (yaml.isEmpty()) files.message("没有可见的工作流")
                        yaml.forEach { entry ->
                            files.setting(entry.name, bytesLabel(entry.size)) { workflowEditor(repo, ref, entry, ::display) }
                        }
                    }
                }
                display()
            }
        }
    }
}

private fun Community.workflowEditor(repo: String, ref: String, entry: Entry?, refresh: () -> Unit) {
    browser.open("编辑 YAML") { page ->
        fun editor(original: String, sha: String?) {
            page.section("$repo · $ref")
            val name = page.field("例如 build.yml").apply { setText(entry?.name.orEmpty()); isEnabled = entry == null }
            val body = page.field("YAML 内容", true).apply {
                typeface = android.graphics.Typeface.MONOSPACE
                inputType = inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setText(original)
            }
            val message = page.field("提交说明")
            page.message("直接提交到所选分支，可能触发构建或部署。勿写入密钥。")
            page.button("提交工作流", primary = true) {
                val file: String
                val payload: JSONObject
                try {
                    file = if (entry == null) workflowFile(name.text.toString().trim()) else ".github/workflows/${entry.name}"
                    val content = body.text.toString()
                    require(content != original) { "文件没有变化" }
                    payload = workflowCommit(ref, message.text.toString(), content, sha)
                } catch (e: IllegalArgumentException) {
                    toast(e.message.orEmpty())
                    return@button
                }
                confirm(page, "提交工作流", "$repo\n$ref\n$file\n${payload.text("message")}\n可能触发自动部署", {
                    GitHub.change(contentsPath(repo, file, null), token, "PUT", payload)
                }) {
                    page.resetBody()
                    page.message("工作流已提交")
                    refresh()
                }
            }
        }
        if (entry == null) editor("", null)
        else read(page, {
            if (entry.size > MD_LIMIT) throw IOException("超过 96 KB，无法安全编辑")
            val data = GitHub.get(contentsPath(repo, ".github/workflows/${entry.name}", ref), token)
            val source = parseSource(data)
            if (source.text == null || source.entry.size > MD_LIMIT || source.entry.size != source.text.toByteArray().size.toLong())
                throw IOException("仅支持完整的 UTF-8、LF 换行工作流")
            source.text to data.getString("sha")
        }) { (text, sha) -> editor(text, sha) }
    }
}
