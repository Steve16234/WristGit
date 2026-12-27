package dev.wristgit

import org.json.JSONObject

// Replace variable markers only in these constant documents. User data travels in variables.
internal object ProjectQueries {
    const val personal = """query(%after:String){owner:viewer{id projectsV2(first:15,after:%after,orderBy:{field:UPDATED_AT,direction:DESC}){nodes{id title closed} pageInfo{hasNextPage endCursor}}}}"""
    const val organization = """query(%login:String!,%after:String){owner:organization(login:%login){id projectsV2(first:15,after:%after,orderBy:{field:UPDATED_AT,direction:DESC}){nodes{id title closed} pageInfo{hasNextPage endCursor}}}}"""
    const val items = """query(%id:ID!,%after:String){node(id:%id){... on ProjectV2{
        title closed viewerCanUpdate
        fields(first:50){nodes{... on ProjectV2SingleSelectField{id name options{id name}}}}
        items(first:15,after:%after){pageInfo{hasNextPage endCursor} nodes{id isArchived
          fieldValues(first:30){nodes{... on ProjectV2ItemFieldSingleSelectValue{name field{... on ProjectV2SingleSelectField{id}}}}}
          content{... on DraftIssue{title body} ... on Issue{title number repository{nameWithOwner}} ... on PullRequest{title number repository{nameWithOwner}} __typename}
        }}
    }}}"""
    const val create = """mutation(%input:CreateProjectV2Input!){createProjectV2(input:%input){projectV2{id title}}}"""
    const val draft = """mutation(%input:AddProjectV2DraftIssueInput!){addProjectV2DraftIssue(input:%input){projectItem{id}}}"""
    const val field = """mutation(%input:UpdateProjectV2ItemFieldValueInput!){updateProjectV2ItemFieldValue(input:%input){projectV2Item{id}}}"""
    const val update = """mutation(%input:UpdateProjectV2Input!){updateProjectV2(input:%input){projectV2{id closed}}}"""
}

internal fun graphPayload(document: String, variables: JSONObject) =
    JSONObject().put("query", document.replace('%', '$')).put("variables", variables)

internal fun projectResponse(response: JSONObject): JSONObject {
    if ((response.optJSONArray("errors")?.length() ?: 0) > 0) {
        val type = response.getJSONArray("errors").optJSONObject(0)?.text("type")
        when (type) {
            "FORBIDDEN", "INSUFFICIENT_SCOPES" -> throw ChangeFailure("没有项目权限，请检查授权和组织限制", 403)
            "NOT_FOUND" -> throw ChangeFailure("项目不存在或无权访问", 404)
            else -> throw ChangeFailure("项目请求未完成，请刷新核对")
        }
    }
    val data = response.optJSONObject("data") ?: throw ChangeFailure("没有项目数据")
    if (data.length() == 0 || data.keys().asSequence().all { data.isNull(it) }) {
        throw ChangeFailure("项目不可用，请检查权限", 403)
    }
    return data
}

private fun Community.graph(query: String, variables: JSONObject): JSONObject =
    projectResponse(JSONObject(GitHub.change("/graphql", token, "POST", graphPayload(query, variables))))

private fun Community.mutate(query: String, input: JSONObject) =
    graph(query, JSONObject().put("input", input)).toString()

private fun JSONObject.nodes(): List<JSONObject> {
    val rows = optJSONArray("nodes") ?: return emptyList()
    return (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
}

private fun TerminalPage.cursorLinks(connection: JSONObject, cursors: MutableList<String>, display: () -> Unit) {
    val info = connection.optJSONObject("pageInfo")
    val next = info?.text("endCursor").orEmpty()
    if (next.isNotBlank() && info?.optBoolean("hasNextPage") == true) button("下一页") {
        cursors.add(next)
        display()
    }
    if (cursors.isNotEmpty()) button("上一页") {
        cursors.removeAt(cursors.lastIndex)
        display()
    }
    button("刷新", action = display)
}

internal fun Community.projects(org: String? = null) = browser.open("项目看板") { page ->
    val cursors = mutableListOf<String>()
    fun display() {
        val args = JSONObject().put("after", cursors.lastOrNull()).put("login", org)
        read(page, {
            val query = if (org == null) ProjectQueries.personal else ProjectQueries.organization
            graph(query, args).optJSONObject("owner") ?: throw ChangeFailure("无法访问项目所有者", 404)
        }) { owner ->
            page.resetBody()
            val projects = owner.getJSONObject("projectsV2")
            page.section(org ?: "@$login")
            page.button("新建项目", primary = true) {
                browser.open("新建项目") { form ->
                    val title = form.field("项目名称")
                    form.button("创建项目", primary = true) {
                        val name = title.text.toString().trim()
                        if (name.isEmpty()) title.error = "请填写项目名称"
                        else confirm(form, "创建项目", "${org ?: login} · $name", {
                            mutate(ProjectQueries.create, JSONObject().put("ownerId", owner.getString("id")).put("title", name))
                        }) { result ->
                            form.resetBody()
                            form.message("项目已创建")
                            val project = JSONObject(result).optJSONObject("createProjectV2")?.optJSONObject("projectV2")
                            if (project != null) form.button("进入项目") { board(project.text("id")) }
                            cursors.clear()
                            display()
                        }
                    }
                }
            }
            if (projects.nodes().isEmpty()) page.message("暂无项目")
            projects.nodes().forEach { row ->
                page.setting(row.text("title"), if (row.optBoolean("closed")) "已关闭" else "进行中") {
                    board(row.text("id"))
                }
            }
            page.cursorLinks(projects, cursors, ::display)
        }
    }
    display()
}

private fun Community.board(id: String) {
    browser.open("项目任务") { page ->
        val cursors = mutableListOf<String>()
        fun display() {
            read(page, {
                graph(ProjectQueries.items, JSONObject().put("id", id).put("after", cursors.lastOrNull()))
                    .optJSONObject("node") ?: throw ChangeFailure("项目不可用", 404)
            }) { project ->
                page.resetBody()
                val title = project.text("title")
                val canEdit = project.optBoolean("viewerCanUpdate")
                val closed = project.optBoolean("closed")
                page.section(title)
                if (canEdit && !closed) page.button("添加草稿任务", primary = true) {
                    browser.open("新建任务") { form ->
                        val name = form.field("任务标题")
                        val body = form.markdownField(browser, "说明（Markdown）", title = "编辑任务说明")
                        form.button("添加任务", primary = true) {
                            val value = name.text.toString().trim()
                            val data = JSONObject().put("projectId", id).put("title", value).put("body", body.text.toString())
                            if (value.isEmpty()) name.error = "请填写标题"
                            else confirm(form, "添加任务", "$title\n$value", {
                                mutate(ProjectQueries.draft, data)
                            }) {
                                form.resetBody()
                                form.message("任务已添加")
                                display()
                            }
                        }
                    }
                }
                val fields = project.getJSONObject("fields").nodes().filter { it.has("options") }
                val items = project.getJSONObject("items")
                if (items.nodes().isEmpty()) page.message("暂无任务")
                for (item in items.nodes()) {
                    val content = item.optJSONObject("content") ?: continue
                    val labels = item.optJSONObject("fieldValues")?.nodes().orEmpty().mapNotNull { value ->
                        val fieldId = value.optJSONObject("field")?.text("id") ?: return@mapNotNull null
                        fieldId to value.text("name")
                    }.toMap()
                    val name = content.text("title").ifBlank { "受限任务" }
                    page.card(name, labels.values.joinToString(" · "), if (item.optBoolean("isArchived")) "已归档" else "") {
                        browser.open("任务详情") { detail ->
                            detail.section(name)
                            val repo = content.optJSONObject("repository")?.text("nameWithOwner").orEmpty()
                            if (validRepo(repo)) detail.button("查看讨论") {
                                thread(repo, content.optInt("number"), content.text("__typename") == "PullRequest")
                            }
                            if (canEdit && !closed && !item.optBoolean("isArchived")) for (field in fields) {
                                val key = field.text("id")
                                detail.setting(field.text("name"), labels[key] ?: "未设置") {
                                    browser.open(field.text("name")) { picker ->
                                        val options = field.getJSONArray("options")
                                        for (index in 0 until options.length()) {
                                            val option = options.getJSONObject(index)
                                            picker.setting(option.text("name")) {
                                                val data = JSONObject().put("projectId", id).put("itemId", item.text("id"))
                                                    .put("fieldId", key).put("value", JSONObject().put("singleSelectOptionId", option.text("id")))
                                                confirm(picker, "更新任务", "$name\n${field.text("name")} → ${option.text("name")}", {
                                                    mutate(ProjectQueries.field, data)
                                                }) {
                                                    picker.resetBody()
                                                    picker.message("已更新")
                                                    detail.resetBody()
                                                    detail.message("任务已更新，返回看板查看")
                                                    display()
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (content.text("body").isNotBlank()) detail.document(false).text = content.text("body")
                        }
                    }
                }
                page.cursorLinks(items, cursors, ::display)
                if (canEdit) {
                    val action = if (closed) "重新打开项目" else "关闭项目"
                    page.button(action) {
                        confirm(page, action, title, {
                            mutate(ProjectQueries.update, JSONObject().put("projectId", id).put("closed", !closed))
                        }) { display() }
                    }
                }
            }
        }
        display()
    }
}
