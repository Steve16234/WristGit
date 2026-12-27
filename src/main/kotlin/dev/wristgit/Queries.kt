package dev.wristgit

internal data class Queries(
    val topic: String,
    val discoverSort: String,
    val searchSort: String,
    val limit: Int,
    val issueState: String,
    val issueSort: String
) {
    fun discover() = repositories("topic:$topic", discoverSort)

    fun search(query: String) = repositories(query, searchSort)

    private fun repositories(query: String, sort: String): String {
        val order = if (sort == "best") "" else "&sort=$sort"
        return "/search/repositories?q=" + (query + " is:public").formEncoded() + order + "&per_page=$limit"
    }

    fun issues(name: String, pullRequests: Boolean): String {
        val type = if (pullRequests) "pr" else "issue"
        val state = if (issueState == "all") "" else " is:$issueState"
        val query = "repo:$name is:$type$state".formEncoded()
        return "/search/issues?q=$query&sort=$issueSort&per_page=$limit"
    }
}
