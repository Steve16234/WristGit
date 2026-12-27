package dev.wristgit

import android.view.View
import org.json.JSONObject
import java.util.concurrent.Executor

/** Owns progress/footer and pagination for discovery and repository search. */
internal class DiscoveryFeed(
    private val page: TerminalPage,
    private val path: String,
    limit: Int,
    private val token: String,
    private val pool: Executor,
    private val update: (() -> Unit) -> Unit,
    private val showHeader: () -> Unit,
    private val showRepo: (JSONObject) -> Unit,
    private val onUnauthorized: () -> Unit,
) {
    private val pages = DiscoveryPages(limit)
    private var footer: View? = null
    private var banner: View? = null

    fun start(initialStatus: View) {
        footer = initialStatus
        page.onRefresh = { load(refresh = true) }
        page.onNearEnd = { if (!pages.failed) load() }
        load()
    }

    private fun removeFooter() {
        footer?.let { page.removeStatus(it) }
        footer = null
    }

    private fun removeBanner() {
        banner?.let { page.removeStatus(it) }
        banner = null
    }

    private fun load(refresh: Boolean = false) {
        val number = pages.begin(refresh) ?: return
        removeBanner()
        if (!refresh) removeFooter()
        footer = page.loading(if (refresh || number == 1) "加载中…" else "加载更多…")
        pool.execute {
            try {
                val result = GitHub.get("$path&page=$number", token)
                val items = result.getJSONArray("items")
                val rows = (0 until items.length()).map { items.getJSONObject(it) }
                val total = result.getInt("total_count")
                update {
                    removeFooter()
                    val unique = pages.accept(rows.map { it.optString("full_name") }, items.length(), total, refresh)
                    // Replace the visible list only once the refresh has succeeded.
                    if (refresh) {
                        page.resetBody()
                        showHeader()
                    }
                    rows.forEachIndexed { i, row -> if (unique[i]) showRepo(row) }
                    if (pages.hasMore) {
                        footer = page.button("加载更多") { load() }
                    } else {
                        footer = page.message(if (number == 1 && rows.isEmpty()) "暂无结果" else "已加载全部可用结果 · 下拉刷新")
                    }
                }
            } catch (e: Exception) {
                update {
                    removeFooter()
                    pages.fail()
                    if (e is GitHub.Unauthorized) {
                        page.onNearEnd = null
                        page.onRefresh = null
                        onUnauthorized()
                    } else {
                        val reason = if (e.message == "GitHub HTTP 422" && path.startsWith("/search/"))
                            "搜索语法无效，请修改关键词" else userMessage(e)
                        if (refresh) banner = page.banner("刷新失败：$reason") { load(refresh = true) }
                        else footer = page.button("$reason · 重试") { load() }
                    }
                }
            }
        }
    }
}
