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
        footer = page.loading(if (refresh || number == 1) str(R.string.s_0108) else str(R.string.s_0244))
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
                        footer = page.button(str(R.string.s_0245)) { load() }
                    } else {
                        footer = page.message(if (number == 1 && rows.isEmpty()) str(R.string.s_0246) else str(R.string.s_0247))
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
                            str(R.string.s_0248) else userMessage(e)
                        if (refresh) banner = page.banner(str(R.string.s_0249, reason)) { load(refresh = true) }
                        else footer = page.button(str(R.string.s_0111, reason)) { load() }
                    }
                }
            }
        }
    }
}
