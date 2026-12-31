package dev.wristgit

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

internal const val CI_LIMIT = 6

/** A separate Keystore alias and preference file; Session holds names only, never credentials here. */
internal object CiWatch {
    private var prefs: SharedPreferences? = null
    private var storage: Session? = null

    fun init(context: Context) {
        prefs = context.getSharedPreferences("ci-watch", Context.MODE_PRIVATE)
    }

    fun clear() {
        storage = null
        prefs?.edit()?.clear()?.apply()
    }

    fun forUser(login: String): Session {
        val current = storage ?: Session(checkNotNull(prefs), "WristGit.ci-watch").also { storage = it }
        if (current.login != login && current.login.isNotEmpty()) current.clear()
        return current
    }

    fun active(list: Session) = storage === list
}

internal fun ciNames(input: String): List<String> = input.lineSequence()
    .map { it.trim() }
    .filter { it.length <= 140 && validRepo(it) }
    .distinctBy { it.lowercase() }
    .take(CI_LIMIT)
    .toList()

internal fun ciLatestPath(repo: String) = "${repositoryPath(repo)}/actions/runs?per_page=1"

internal fun Community.ciDashboard() = browser.open("CI 监控") { page ->
    if (!signedIn || login.isBlank()) {
        page.message("请先登录")
        return@open
    }
    val scope = Offline.current?.takeIf { it.session.login == login && it.session.token == token }
        ?: return@open
    val store = CiWatch.forUser(scope.account)
    val repos = ciNames(store.token).toMutableList()
    var revision = 0
    fun display(manage: Boolean) {
        val request = ++revision
        page.resetBody()
        if (manage || repos.isEmpty()) {
            page.section("关注仓库 · ${repos.size}/$CI_LIMIT")
            val field = page.field("作者/仓库名")
            field.isSaveEnabled = false
            fun save() {
                if (Offline.current !== scope || !CiWatch.active(store)) return
                if (repos.isEmpty()) store.clear() else store.save(scope.account, repos.joinToString("\n"))
                display(false)
            }
            page.button("添加关注", primary = true) {
                val name = field.text.toString().trim()
                when {
                    ciNames(name).singleOrNull() != name -> toast("请输入 作者/仓库名")
                    repos.any { it.equals(name, ignoreCase = true) } -> toast("已关注此仓库")
                    repos.size >= CI_LIMIT -> toast("最多关注 $CI_LIMIT 个仓库")
                    else -> {
                        repos.add(name)
                        save()
                    }
                }
            }
            if (repos.isNotEmpty()) {
                page.button("返回监控") { display(false) }
                repos.forEach { name ->
                    page.setting(name, "移除关注") {
                        repos.remove(name)
                        save()
                    }
                }
            }
            page.message("仅进入或手动刷新时读取最新运行。退出账号时清空关注。", 12)
            return
        }

        // One request at a time. Rebuilding this page or leaving it stops the remaining reads.
        var loading = true
        page.actions("刷新", "管理", false, {
            if (loading) toast("正在刷新") else display(false)
        }) { display(true) }
        page.contextLine("${repos.size} 个仓库 · 手动刷新")
        fun next(index: Int) {
            if (index == repos.size) {
                loading = false
                if (!store.persistent) page.message("仅本次会话保留关注", 12)
                return
            }
            val repo = repos[index]
            val marker = page.loading(repo)
            browser.pool.execute {
                val result = runCatching {
                    GitHub.get(ciLatestPath(repo), token).getJSONArray("workflow_runs").optJSONObject(0)
                }
                browser.activity.runOnUiThread {
                    if (request != revision || Offline.current !== scope || !CiWatch.active(store) ||
                        browser.activity.isFinishing || browser.activity.isDestroyed) return@runOnUiThread
                    page.removeStatus(marker)
                    result.fold({ run ->
                        if (run == null) page.card(repo, "暂无运行") { browser.actions(repo, token, login) }
                        else page.card(repo, "${runState(run)} · #${run.optInt("run_number")}",
                            "${run.text("name")} · ${run.text("head_branch")}") {
                            RunScreen(browser, repo, token, this).detail(run)
                        }
                    }) { error ->
                        val hint = if (error is GitHub.NotFound) "仓库不存在或无 Actions 读取权限"
                            else userMessage(error)
                        page.card(repo, hint) { browser.actions(repo, token, login) }
                    }
                    if (result.exceptionOrNull() is GitHub.Unauthorized || !page.isAttachedToWindow) {
                        loading = false
                    } else next(index + 1)
                }
            }
        }
        next(0)
    }
    display(false)
}
