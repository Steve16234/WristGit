package dev.wristgit

import org.json.JSONObject
import java.io.IOException
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

internal fun validRepo(name: String) = runCatching { repositoryPath(name) }.isSuccess

internal fun Community.workspace() = browser.open(str(R.string.s_0352)) { page ->
    page.shortcuts("workspace",
        Shortcut("ci", "CI 监控", R.drawable.ic_run) { ciDashboard() },
        Shortcut("projects", str(R.string.s_0511), R.drawable.ic_issue) { projects() },
        Shortcut("gist", str(R.string.nav_gist), R.drawable.ic_code) { gists() },
        Shortcut("orgs", str(R.string.s_0756), R.drawable.ic_user) { organizations() },
        Shortcut("private", str(R.string.s_0757), R.drawable.ic_lock) { privateRepos() },
        Shortcut("create", str(R.string.s_0758), R.drawable.ic_repo) { createRepository() },
        Shortcut("profile", str(R.string.s_0759), R.drawable.ic_edit) { editProfile {} }
    )
}

private fun Community.organizations() =
        listing(str(R.string.s_0756), "/user/orgs") { list, org ->
            val name = org.text("login")
            val root = "/orgs/${name.formEncoded()}"
            list.card(name, org.text("description")) {
                browser.open(name) { detail ->
                    detail.setting(str(R.string.s_0760)) { listing(str(R.string.s_0761), "$root/members", render = ::userRow) }
                    detail.setting(str(R.string.s_0135)) { listing(str(R.string.s_0762), "$root/repos?type=public", render = ::repoRow) }
                    detail.setting(str(R.string.s_0511)) { projects(name) }
                    detail.setting(str(R.string.s_0763)) {
                        browser.open(str(R.string.s_0764)) { info ->
                            read(info, { GitHub.get("/user/memberships/orgs/${name.formEncoded()}", token) }) {
                                info.card(name, if (it.text("role") == "admin") str(R.string.s_0765) else str(R.string.s_0761), it.text("state"))
                            }
                        }
                    }
                }
            }
        }

private fun Community.privateRepos() =
        listing(str(R.string.s_0757), "/user/repos?visibility=private&sort=updated") { list, row ->
            val name = row.text("full_name")
            if (row.optBoolean("private") && validRepo(name)) {
                list.card(name, row.text("description"), str(R.string.s_0131)) { privateRepository(name) }
            }
        }

internal fun Community.editProfile(refresh: () -> Unit) = browser.open(str(R.string.s_0134)) { page ->
    read(page, { GitHub.get("/user", token) }) { user ->
        val avatar = page.avatar(user.text("name").ifBlank { login })
        Avatars.bind(avatar, user.text("avatar_url").ifBlank { avatarForLogin(login).orEmpty() }, browser.pool)
        val fields = listOf("name" to str(R.string.s_0766), "bio" to str(R.string.s_0767), "company" to str(R.string.s_0768),
            "location" to str(R.string.s_0769), "blog" to str(R.string.s_0770)).associate { (key, label) ->
            page.section(label)
            key to page.field(label, key == "bio").apply { setText(user.text(key)) }
        }
        page.button(str(R.string.s_0771), primary = true) {
            val changes = JSONObject()
            fields.forEach { (key, field) ->
                val value = field.text.toString()
                if (value != user.text(key)) changes.put(key, value)
            }
            if (changes.length() == 0) toast(str(R.string.s_0772))
            else confirm(page, str(R.string.s_0773), str(R.string.s_0774, (changes.length())), {
                GitHub.change("/user", token, "PATCH", changes)
            }) {
                page.resetBody()
                page.message(str(R.string.s_0775))
                refresh()
            }
        }
    }
}

internal fun Community.privateRepository(name: String) {
    val root = repositoryPath(name)
    val api = RepositoryApi(name, token)
    val offline = Offline.current
    fun directory(path: String, ref: String?) {
        browser.open(path.substringAfterLast('/').ifBlank { str(R.string.s_0604) }) { page ->
            read(page, { api.directory(path, ref) }) { entries ->
                fun display(number: Int) {
                    page.resetBody()
                    page.section(ref ?: str(R.string.s_0046))
                    if (signedIn) page.button(str(R.string.s_0032)) {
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
                                    offline?.save(name, source, ref)
                                    if (source.text == null) file.message(str(R.string.s_0776))
                                    else {
                                        file.document(true).text = source.text
                                        if (signedIn && entry.size <= MD_LIMIT) {
                                            file.button(str(R.string.s_0033)) {
                                                fileEditor(name, ref, source.text, source.sha, entry.path, creating = false)
                                            }
                                            file.button(str(R.string.s_0052)) { deleteFile(name, entry.path, ref, source.sha) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    browser.paging(page, number, batch.size, ::display)
                    if (batch.isEmpty()) page.message(str(R.string.s_0124))
                }
                display(1)
            }
        }
    }
    browser.open(str(R.string.s_0757)) { page ->
        page.section(name)
        page.actions(str(R.string.s_0329), str(R.string.s_0320), false, { directory("", null) }) {
            browser.open(str(R.string.s_0320)) { tools ->
                tools.setting(str(R.string.s_0591)) {
                    listing(str(R.string.s_0064), "$root/branches") { list, branch ->
                        val ref = branch.text("name")
                        list.setting(ref) { directory("", ref) }
                    }
                }
                tools.setting(str(R.string.s_0777)) {
                    listing(str(R.string.s_0777), "$root/issues?state=all&sort=updated") { list, item ->
                        val number = item.optInt("number")
                        list.card(item.text("title"), "#$number · ${item.text("state")}") {
                            thread(name, number, item.has("pull_request"), item)
                        }
                    }
                }
            }
        }
        page.section(str(R.string.section_readme))
        page.inlineReadme(browser.activity, api, browser.pool, { true })
    }
}

internal fun gistPayload(file: String, content: String, description: String, public: Boolean?): JSONObject {
    require(file.isNotBlank() && file !in setOf(".", "..") && file.none { it == '/' || it == '\\' || it.isISOControl() }) {
        str(R.string.s_0778)
    }
    require(content.isNotBlank() && content.toByteArray().size <= MD_LIMIT) { str(R.string.s_0779) }
    return JSONObject().put("description", description)
        .put("files", JSONObject().put(file, JSONObject().put("content", content)))
        .apply { if (public != null) put("public", public) }
}

private fun Community.gists() = browser.open(str(R.string.s_0780)) { page ->
    page.button(str(R.string.s_0781), primary = true) { gistEditor() }
    page.setting(str(R.string.s_0782)) {
        listing(str(R.string.s_0780), "/gists") { list, row ->
            val id = row.text("id")
            val first = row.optJSONObject("files")?.keys()?.asSequence()?.firstOrNull().orEmpty()
            list.card(row.text("description").ifBlank { first }, first,
                if (row.optBoolean("public")) str(R.string.s_0783) else str(R.string.s_0784)) { gistDetail(id) }
        }
    }
    page.setting(str(R.string.s_0785)) {
        listing(str(R.string.s_0786), "/gists/starred") { list, row ->
            list.card(row.text("description").ifBlank { row.text("id") }, row.optJSONObject("owner")?.text("login").orEmpty()) {
                gistDetail(row.text("id"))
            }
        }
    }
}

private fun Community.gistDetail(id: String) {
    if (!id.matches(Regex("[a-fA-F0-9]+"))) return
    val path = "/gists/$id"
    browser.open(str(R.string.nav_gist)) { page ->
        fun display() {
            read(page, { GitHub.get(path, token) }) { gist ->
                page.resetBody()
                val owner = gist.optJSONObject("owner")?.text("login").orEmpty()
                val mine = owner.equals(login, true)
                val description = gist.text("description")
                page.card("@$owner", description, if (gist.optBoolean("public")) str(R.string.s_0783) else str(R.string.s_0784))
                page.button(str(R.string.s_0090)) { display() }
                val files = gist.optJSONObject("files") ?: return@read
                for (file in files.keys()) {
                    val data = files.optJSONObject(file) ?: continue
                    page.setting(file, bytesLabel(data.optLong("size"))) {
                        browser.open(file) { detail ->
                            val content = data.text("content")
                            val complete = !data.optBoolean("truncated") && !data.isNull("content") &&
                                data.optLong("size") == content.toByteArray().size.toLong() && data.text("encoding") != "base64"
                            if (mine && complete && content.toByteArray().size <= MD_LIMIT) {
                                detail.button(str(R.string.s_0033)) { gistEditor(path, file, content, description) }
                            }
                            if (!complete || content.length > MD_LIMIT) detail.message(str(R.string.s_0787))
                            detail.document(true).text = content.take(MD_LIMIT)
                        }
                    }
                }
                toggle(page, "$path/star", str(R.string.gist_label_id, id), str(R.string.s_0788), str(R.string.s_0789))
                if (mine) page.button(str(R.string.s_0790)) {
                    confirm(page, str(R.string.s_0791), "$id\n$description", {
                        GitHub.change(path, token, "DELETE")
                    }) { page.resetBody(); page.message(str(R.string.s_0792)) }
                }
            }
        }
        display()
    }
}

private fun Community.gistEditor(path: String? = null, filename: String = "", original: String = "", desc: String = "") {
    browser.open(if (path == null) str(R.string.s_0781) else str(R.string.s_0793)) { page ->
        val name = page.field(str(R.string.s_0794)).apply { setText(filename); isEnabled = path == null }
        val description = page.field(str(R.string.s_0767)).apply { setText(desc) }
        val body = page.markdownField(browser, str(R.string.s_0795), original, str(R.string.s_0796))
        fun save(public: Boolean?) {
            val file = if (path == null) name.text.toString().trim() else filename
            val data = try { gistPayload(file, body.text.toString(), description.text.toString(), public) }
                catch (e: IllegalArgumentException) { toast(e.message.orEmpty()); return }
            val action = when (public) { true -> str(R.string.s_0797); false -> str(R.string.s_0798); null -> str(R.string.s_0210) }
            confirm(page, action, file + if (public == false) str(R.string.s_0799) else "", {
                if (path != null) {
                    val latest = GitHub.get(path, token)
                    if (latest.getJSONObject("files").getJSONObject(file).optBoolean("truncated") ||
                        latest.text("description") != desc || latest.getJSONObject("files").getJSONObject(file).text("content") != original)
                        throw ChangeFailure(str(R.string.s_0800), 409)
                }
                GitHub.change(path ?: "/gists", token, if (path == null) "POST" else "PATCH", data)
            }) { result ->
                page.resetBody()
                page.message(str(R.string.s_0574))
                val id = runCatching { JSONObject(result).getString("id") }.getOrNull()
                if (id != null) page.button(str(R.string.s_0801)) { gistDetail(id) }
            }
        }
        if (path == null) {
            page.button(str(R.string.s_0798), primary = true) { save(false) }
            page.button(str(R.string.s_0797)) { save(true) }
        } else page.button(str(R.string.s_0210), primary = true) { save(null) }
    }
}

internal fun workflowFile(name: String): String {
    require(name.matches(Regex("[A-Za-z0-9_.-]+\\.ya?ml"))) { str(R.string.s_0802) }
    return ".github/workflows/$name"
}

@OptIn(ExperimentalEncodingApi::class)
internal fun workflowCommit(branch: String, message: String, content: String, sha: String?): JSONObject {
    require(branch.isNotBlank() && message.isNotBlank()) { str(R.string.s_0803) }
    require(content.isNotBlank() && content.toByteArray().size <= MD_LIMIT) { str(R.string.s_0804) }
    require(sha == null || sha.matches(Regex("[a-f0-9]{40}"))) { str(R.string.s_0030) }
    return JSONObject().put("branch", branch).put("message", message.trim())
        .put("content", Base64.Default.encode(content.toByteArray())).put("sha", sha)
}

internal fun Community.workflows(repo: String) {
    listing(str(R.string.s_0805), "${repositoryPath(repo)}/branches") { page, branch ->
        val ref = branch.text("name")
        page.setting(ref) {
            browser.open(str(R.string.s_0806)) { files ->
                fun display() {
                    read(files, {
                        try { RepositoryApi(repo, token).directory(".github/workflows", ref) }
                        catch (_: GitHub.NotFound) { emptyList() }
                    }) { entries ->
                        files.resetBody()
                        files.section("$repo · $ref")
                        files.button(str(R.string.s_0807), primary = true) { workflowEditor(repo, ref, null, ::display) }
                        val yaml = entries.filter { it.type == "file" && (it.name.endsWith(".yml") || it.name.endsWith(".yaml")) }
                        if (yaml.isEmpty()) files.message(str(R.string.s_0808))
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
    browser.open(str(R.string.s_0809)) { page ->
        fun editor(original: String, sha: String?) {
            page.section("$repo · $ref")
            val name = page.field(str(R.string.s_0810)).apply { setText(entry?.name.orEmpty()); isEnabled = entry == null }
            val body = page.field(str(R.string.s_0811), true).apply {
                typeface = android.graphics.Typeface.MONOSPACE
                inputType = inputType or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setText(original)
            }
            val message = page.field(str(R.string.s_0036))
            page.message(str(R.string.s_0812))
            page.button(str(R.string.s_0813), primary = true) {
                val file: String
                val payload: JSONObject
                try {
                    file = if (entry == null) workflowFile(name.text.toString().trim()) else ".github/workflows/${entry.name}"
                    val content = body.text.toString()
                    require(content != original) { str(R.string.s_0044) }
                    payload = workflowCommit(ref, message.text.toString(), content, sha)
                } catch (e: IllegalArgumentException) {
                    toast(e.message.orEmpty())
                    return@button
                }
                confirm(page, str(R.string.s_0813), str(R.string.s_0814, repo, ref, file, (payload.text("message"))), {
                    GitHub.change(contentsPath(repo, file, null), token, "PUT", payload)
                }) {
                    page.resetBody()
                    page.message(str(R.string.s_0815))
                    refresh()
                }
            }
        }
        if (entry == null) editor("", null)
        else read(page, {
            if (entry.size > MD_LIMIT) throw IOException(str(R.string.s_0816))
            val data = GitHub.get(contentsPath(repo, ".github/workflows/${entry.name}", ref), token)
            val source = parseSource(data)
            if (source.text == null || source.entry.size > MD_LIMIT || source.entry.size != source.text.toByteArray().size.toLong())
                throw IOException(str(R.string.s_0817))
            source.text to data.getString("sha")
        }) { (text, sha) -> editor(text, sha) }
    }
}
