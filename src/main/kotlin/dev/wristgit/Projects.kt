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
            "FORBIDDEN", "INSUFFICIENT_SCOPES" -> throw ChangeFailure(str(R.string.s_0506), 403)
            "NOT_FOUND" -> throw ChangeFailure(str(R.string.s_0507), 404)
            else -> throw ChangeFailure(str(R.string.s_0508))
        }
    }
    val data = response.optJSONObject("data") ?: throw ChangeFailure(str(R.string.s_0509))
    if (data.length() == 0 || data.keys().asSequence().all { data.isNull(it) }) {
        throw ChangeFailure(str(R.string.s_0510), 403)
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
    if (next.isNotBlank() && info?.optBoolean("hasNextPage") == true) button(str(R.string.s_0366)) {
        cursors.add(next)
        display()
    }
    if (cursors.isNotEmpty()) button(str(R.string.s_0367)) {
        cursors.removeAt(cursors.lastIndex)
        display()
    }
    button(str(R.string.s_0090), action = display)
}

internal fun Community.projects(org: String? = null) = browser.open(str(R.string.s_0511)) { page ->
    val cursors = mutableListOf<String>()
    fun display() {
        val args = JSONObject().put("after", cursors.lastOrNull()).put("login", org)
        read(page, {
            val query = if (org == null) ProjectQueries.personal else ProjectQueries.organization
            graph(query, args).optJSONObject("owner") ?: throw ChangeFailure(str(R.string.s_0512), 404)
        }) { owner ->
            page.resetBody()
            val projects = owner.getJSONObject("projectsV2")
            page.section(org ?: "@$login")
            page.button(str(R.string.s_0513), primary = true) {
                browser.open(str(R.string.s_0513)) { form ->
                    val title = form.field(str(R.string.s_0514))
                    form.button(str(R.string.s_0515), primary = true) {
                        val name = title.text.toString().trim()
                        if (name.isEmpty()) title.error = str(R.string.s_0516)
                        else confirm(form, str(R.string.s_0515), "${org ?: login} · $name", {
                            mutate(ProjectQueries.create, JSONObject().put("ownerId", owner.getString("id")).put("title", name))
                        }) { result ->
                            form.resetBody()
                            form.message(str(R.string.s_0517))
                            val project = JSONObject(result).optJSONObject("createProjectV2")?.optJSONObject("projectV2")
                            if (project != null) form.button(str(R.string.s_0518)) { board(project.text("id")) }
                            cursors.clear()
                            display()
                        }
                    }
                }
            }
            if (projects.nodes().isEmpty()) page.message(str(R.string.s_0519))
            projects.nodes().forEach { row ->
                page.setting(row.text("title"), if (row.optBoolean("closed")) str(R.string.s_0174) else str(R.string.s_0520)) {
                    board(row.text("id"))
                }
            }
            page.cursorLinks(projects, cursors, ::display)
        }
    }
    display()
}

private fun Community.board(id: String) {
    browser.open(str(R.string.s_0521)) { page ->
        val cursors = mutableListOf<String>()
        fun display() {
            read(page, {
                graph(ProjectQueries.items, JSONObject().put("id", id).put("after", cursors.lastOrNull()))
                    .optJSONObject("node") ?: throw ChangeFailure(str(R.string.s_0522), 404)
            }) { project ->
                page.resetBody()
                val title = project.text("title")
                val canEdit = project.optBoolean("viewerCanUpdate")
                val closed = project.optBoolean("closed")
                page.section(title)
                if (canEdit && !closed) page.button(str(R.string.s_0523), primary = true) {
                    browser.open(str(R.string.s_0524)) { form ->
                        val name = form.field(str(R.string.s_0525))
                        val body = form.markdownField(browser, str(R.string.s_0526), title = str(R.string.s_0527))
                        form.button(str(R.string.s_0528), primary = true) {
                            val value = name.text.toString().trim()
                            val data = JSONObject().put("projectId", id).put("title", value).put("body", body.text.toString())
                            if (value.isEmpty()) name.error = str(R.string.s_0529)
                            else confirm(form, str(R.string.s_0528), "$title\n$value", {
                                mutate(ProjectQueries.draft, data)
                            }) {
                                form.resetBody()
                                form.message(str(R.string.s_0530))
                                display()
                            }
                        }
                    }
                }
                val fields = project.getJSONObject("fields").nodes().filter { it.has("options") }
                val items = project.getJSONObject("items")
                if (items.nodes().isEmpty()) page.message(str(R.string.s_0531))
                for (item in items.nodes()) {
                    val content = item.optJSONObject("content") ?: continue
                    val labels = item.optJSONObject("fieldValues")?.nodes().orEmpty().mapNotNull { value ->
                        val fieldId = value.optJSONObject("field")?.text("id") ?: return@mapNotNull null
                        fieldId to value.text("name")
                    }.toMap()
                    val name = content.text("title").ifBlank { str(R.string.s_0532) }
                    page.card(name, labels.values.joinToString(" · "), if (item.optBoolean("isArchived")) str(R.string.s_0533) else "") {
                        browser.open(str(R.string.s_0534)) { detail ->
                            detail.section(name)
                            val repo = content.optJSONObject("repository")?.text("nameWithOwner").orEmpty()
                            if (validRepo(repo)) detail.button(str(R.string.s_0535)) {
                                thread(repo, content.optInt("number"), content.text("__typename") == "PullRequest")
                            }
                            if (canEdit && !closed && !item.optBoolean("isArchived")) for (field in fields) {
                                val key = field.text("id")
                                detail.setting(field.text("name"), labels[key] ?: str(R.string.s_0536)) {
                                    browser.open(field.text("name")) { picker ->
                                        val options = field.getJSONArray("options")
                                        for (index in 0 until options.length()) {
                                            val option = options.getJSONObject(index)
                                            picker.setting(option.text("name")) {
                                                val data = JSONObject().put("projectId", id).put("itemId", item.text("id"))
                                                    .put("fieldId", key).put("value", JSONObject().put("singleSelectOptionId", option.text("id")))
                                                confirm(picker, str(R.string.s_0537), "$name\n${field.text("name")} → ${option.text("name")}", {
                                                    mutate(ProjectQueries.field, data)
                                                }) {
                                                    picker.resetBody()
                                                    picker.message(str(R.string.s_0538))
                                                    detail.resetBody()
                                                    detail.message(str(R.string.s_0539))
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
                    val action = if (closed) str(R.string.s_0540) else str(R.string.s_0541)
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
