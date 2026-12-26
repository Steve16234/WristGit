package dev.wristgit

import android.view.View
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executor

/** Owns progress/footer and pagination for the home discovery list only. */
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

    private fun load(refresh: Boolean = false) {
        val number = pages.begin(refresh) ?: return
        if (refresh) {
            page.resetBody()
            footer = null
            showHeader()
        }
        removeFooter()
        footer = page.loading(if (number == 1) "加载中…" else "加载更多…")
        pool.execute {
            try {
                val result = GitHub.get("$path&page=$number", token)
                val items = result.getJSONArray("items")
                val rows = (0 until items.length()).map { items.getJSONObject(it) }
                val total = result.getInt("total_count")
                update {
                    removeFooter()
                    val unique = pages.accept(rows.map { it.optString("full_name") }, items.length(), total)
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
                        val reason = if (e is IOException) e.message ?: "请检查网络" else "响应异常"
                        footer = page.button("$reason · 重试") { load() }
                    }
                }
            }
        }
    }
}
