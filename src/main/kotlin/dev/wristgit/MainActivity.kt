package dev.wristgit

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : Activity() {
    private val pool = Executors.newFixedThreadPool(2)
    private val prefs by lazy { Preferences(this) }
    private var browser: RepositoryBrowser? = null
    private lateinit var downloads: Downloads
    private var settings: SettingsScreen? = null
    private lateinit var session: Session
    private lateinit var page: TerminalPage
    private var loginVisible = false
    private var auth: Future<*>? = null
    @Volatile private var version = 0
    private var home = 0
    private var tab = 0
    private var repo: String? = null
    private var query = ""
    private lateinit var pager: SwipePager
    private val selected get() = if (repo == null) home else tab
    private val favorites by lazy { getPreferences(MODE_PRIVATE) }
    private val config by lazy { getSharedPreferences("config", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloads = Downloads(this, savedInstanceState)
        pager = SwipePager(this)
        pager.neighbor = ::neighbor
        home = prefs[Options.start]
        applyPreferences()
        setContentView(pager)
        session = Session(getSharedPreferences("session", MODE_PRIVATE))
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        downloads.save(outState)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == STORAGE_REQUEST) downloads.permissionResult(
            results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED
        )
    }

    private fun browse(action: RepositoryBrowser.() -> Unit) {
        val screen = RepositoryBrowser(this, pager, page, RepositoryApi(repo.orEmpty(), session.token),
            pool, downloads) { browser = null }
        browser = screen
        screen.action()
    }

    private fun applyPreferences() {
        GitHub.configureRelay(prefs[Options.acceleration], prefs.relayConfig())
        pager.swipeEnabled = prefs[Options.swipe]
        pager.animationScale = prefs[Options.animation] / 100f
        if (loginVisible || prefs[Options.secure]) window.addFlags(FLAG_SECURE)
        else window.clearFlags(FLAG_SECURE)
    }

    private fun openSettings() {
        val screen = SettingsScreen(pager, prefs, favorites, ::applyPreferences, pool) {
            destination(null, 2)
        }
        settings = screen
        screen.open()
    }

    override fun onDestroy() {
        version++
        pool.shutdownNow()
        super.onDestroy()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        browser?.let {
            it.back()
            return
        }
        settings?.let {
            it.back()
            return
        }
        when {
            loginVisible -> render()
            repo != null -> {
                repo = null
                render()
            }
            home != 0 -> select(0)
            else -> super.onBackPressed()
        }
    }

    private fun neighbor(step: Int): Slide? {
        browser?.let { return if (step < 0) it.previous() else null }
        settings?.let { return if (step < 0) it.previous() else null }
        val next = selected + step
        return when {
            next in 0..2 -> destination(repo, next)
            next < 0 && repo != null -> destination(null, home)
            else -> null
        }
    }

    private fun select(index: Int) {
        val step = index.compareTo(selected)
        if (step != 0) pager.slideTo(step, destination(repo, index))
    }

    private fun open(name: String) {
        repo = name
        tab = 0
        render()
    }

    private fun newPage(title: String, back: (() -> Unit)? = null) {
        page = TerminalPage(this)
        page.header(title, back)
        pager.show(page)
    }

    private fun render() {
        val current = destination(repo, selected)
        pager.show(current.view)
        current.activate()
    }

    private fun destination(name: String?, index: Int): Slide {
        val target = TerminalPage(this)
        if (name == null) {
            target.header(getString(R.string.app_name))
            target.tabs(listOf("发现", "搜索", "我的"), index, ::select)
        } else {
            target.header(name, ::onBackPressed)
            target.tabs(listOf("概览", "Issue", "PR"), index, ::select)
        }
        val path = when {
            name != null -> repository(target, name, index)
            index == 2 -> {
                account(target)
                null
            }
            index == 1 -> search(target)
            else -> {
                if (!target.round) {
                    target.section(prefs.label(Options.topic) + " · " + prefs.label(Options.discoverSort))
                }
                prefs.queries().discover()
            }
        }
        val discovery = name == null && index == 0 && path != null
        val status = path?.let { target.loading("加载中…") }
        return Slide(target) {
            settings = null
            resetAuth()
            repo = name
            if (name == null) home = index else tab = index
            page = target
            if (discovery && path != null && status != null) {
                val id = version
                DiscoveryFeed(target, path, prefs[Options.limit], session.token, pool,
                    { action -> update(id, action) },
                    showHeader = {
                        if (!target.round) {
                            target.section(prefs.label(Options.topic) + " · " + prefs.label(Options.discoverSort))
                        }
                    },
                    showRepo = { row -> showRepo(row, false) },
                    onUnauthorized = {
                        session.clear()
                        target.card("登录已失效", "点此重新登录") {
                            repo = null
                            home = 2
                            render()
                        }
                    }).start(status)
            } else if (path != null && status != null) fetch(path, status)
        }
    }

    private fun repository(page: TerminalPage, name: String, index: Int): String {
        return if (index == 0) {
            page.setting("README", icon = R.drawable.ic_file) { browse { readme() } }
            page.setting("浏览代码", icon = R.drawable.ic_code) { browse { directory() } }
            page.setting("Releases", icon = R.drawable.ic_download) { browse { releases() } }
            val saved = favorites.contains(name)
            page.button(if (saved) "★  取消收藏" else "☆  收藏到手表", primary = !saved) {
                val edit = favorites.edit()
                if (saved) edit.remove(name) else edit.putBoolean(name, true)
                edit.apply()
                render()
            }
            "/repos/$name"
        } else {
            if (index == 1) {
                page.button("＋ 新建 Issue", primary = true) {
                    if (session.token.isBlank()) {
                        showDialogSecurely(AlertDialog.Builder(this)
                            .setTitle("请先登录")
                            .setMessage("发布 Issue 需要 GitHub 登录和写入权限。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("前往登录") { _, _ ->
                                repo = null
                                home = 2
                                render()
                            }.create())
                    } else {
                        IssueComposer(this, pool, name, session.login, session.token,
                            prefs[Options.secure]) {
                            if (repo == name && tab == 1) render()
                        }.open()
                    }
                }
            }
            prefs.queries().issues(name, pullRequests = index == 2)
        }
    }

    private fun search(page: TerminalPage): String? {
        val input = EditText(this).apply {
            setSingleLine()
            hint = "仓库名或关键词"
            setText(query)
            textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        page.input(input)
        fun submit() {
            query = input.text.toString().trim()
            render()
        }
        input.setOnEditorActionListener { _, _, _ -> submit(); true }
        page.button("搜索仓库", primary = true, action = ::submit)
        return if (query.isEmpty()) null else prefs.queries().search(query)
    }

    // Ignore callbacks from a page the user has already left.
    private fun update(id: Int, action: () -> Unit) {
        runOnUiThread { if (version == id) action() }
    }

    private fun fetch(path: String, status: android.view.View) {
        val id = version
        val token = session.token
        pool.execute {
            try {
                val result = GitHub.get(path, token)
                update(id) {
                    page.removeStatus(status)
                    val rows = result.optJSONArray("items")
                    if (rows == null) {
                        showRepo(result, true)
                        return@update
                    }
                    if (rows.length() == 0) page.message("暂无结果")
                    for (i in 0 until rows.length()) {
                        val row = rows.optJSONObject(i) ?: continue
                        if (repo == null) showRepo(row, false) else showIssue(row)
                    }
                }
            } catch (e: Exception) {
                update(id) {
                    page.removeStatus(status)
                    if (e is GitHub.Unauthorized) {
                        session.clear()
                        page.card("登录已失效", "点此重新登录") {
                            repo = null
                            home = 2
                            render()
                        }
                    } else {
                        val reason = if (e is IOException) e.message ?: "请检查网络" else "响应异常"
                        page.card("加载失败 · 点击重试", reason, action = ::render)
                    }
                }
            }
        }
    }

    private fun showIssue(row: JSONObject) {
        val body = if (row.isNull("body")) "暂无正文" else row.optString("body")
        val author = row.optJSONObject("user")?.optString("login") ?: "已注销用户"
        val title = "#" + row.optInt("number") + "  " + row.optString("title")
        val icon = if (tab == 1) R.drawable.ic_issue else R.drawable.ic_pull
        val state = when (row.optString("state")) {
            "closed" -> "已关闭"
            "open" -> "开放中"
            else -> "点击阅读"
        }
        page.card(title, meta = "$author · $state", icon = icon) {
            browse { article(title, body) }
        }
    }

    private fun showRepo(row: JSONObject, detail: Boolean) {
        val name = row.optString("full_name")
        val description = if (row.isNull("description")) "" else row.optString("description")
        val language = if (row.isNull("language")) "" else row.optString("language")
        val stars = row.optInt("stargazers_count")
        val forks = row.optInt("forks_count")
        val stats = listOf("★ $stars", "Fork $forks", language)
            .filter { it.isNotBlank() }.joinToString("   ·   ")
        if (detail) {
            page.card(name, description, stats)
        } else {
            val caption = if (prefs[Options.descriptions]) description else ""
            val meta = if (prefs[Options.stats]) stats else ""
            page.card(name, caption, meta) { open(name) }
        }
    }

    private fun showDialogSecurely(dialog: AlertDialog) {
        if (prefs[Options.secure]) dialog.window?.addFlags(FLAG_SECURE)
        dialog.show()
    }

    private fun logout() {
        session.clear()
        render()
    }

    private fun account(page: TerminalPage) {
        if (session.token.isNotEmpty()) {
            val caption = if (session.persistent) "已登录 · 点击查看公开仓库" else "临时登录 · 查看公开仓库"
            page.card("@" + session.login, caption, icon = R.drawable.ic_user) {
                query = "user:" + session.login + " is:public"
                select(1)
            }
            page.card("退出登录", "清除此设备的登录凭据", icon = R.drawable.ic_exit) {
                if (prefs[Options.confirmLogout]) {
                    showDialogSecurely(AlertDialog.Builder(this)
                        .setTitle("退出登录？")
                        .setMessage("仅清除本机登录凭据，保留收藏和设置。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("退出") { _, _ -> logout() }.create())
                } else logout()
            }
        } else {
            page.card("设备码登录", "使用手机授权", icon = R.drawable.ic_device) { loginForm(true) }
            page.card("令牌登录", "使用个人访问令牌", icon = R.drawable.ic_key) { loginForm(false) }
        }
        page.card("设备码授权 · 发布 Issue", "可选：申请公开仓库写权限", icon = R.drawable.ic_device) {
            showDialogSecurely(AlertDialog.Builder(this)
                .setTitle("升级 GitHub 授权？")
                .setMessage("OAuth public_repo 包含公开仓库的代码和 Issue 等广泛读写权限，并非仅 Issue。不会申请私有仓库权限。若希望最小权限，请使用仅选定仓库 Issues:write 的细粒度令牌。")
                .setNegativeButton("取消", null)
                .setPositiveButton("继续授权") { _, _ -> loginForm(true, issueWrite = true) }.create())
        }
        page.setting("设置", icon = R.drawable.ic_settings, action = ::openSettings)
        page.setting("下载管理", icon = R.drawable.ic_download) { browse { tasks() } }
        val keys = favorites.all.keys
        page.section("本地收藏 · ${keys.size}")
        for (name in keys) page.card(name, icon = R.drawable.ic_star) { open(name) }
        if (keys.isEmpty()) page.message("在仓库概览页添加收藏")
    }

    private fun resetAuth() {
        version++
        auth?.cancel(true)
        auth = null
        window.clearFlags(FLAG_KEEP_SCREEN_ON)
        loginVisible = false
        applyPreferences()
    }

    private fun loginForm(device: Boolean, issueWrite: Boolean = false) {
        resetAuth()
        window.addFlags(FLAG_SECURE)
        loginVisible = true
        newPage(if (device) "设备码登录" else "令牌登录", ::render)
        val configured = getString(R.string.oauth_client_id)
        if (device && configured != "unset") {
            startLogin(true, configured, issueWrite)
            return
        }
        val prompt = if (device) "输入已开启设备流的 OAuth App Client ID" else "使用细粒度令牌：仅指定公开仓库，读取或 Issues:write（发布 Issue），请勿输入密码"
        page.message(prompt)
        val input = EditText(this).apply {
            setSingleLine()
            isSaveEnabled = false
            textSize = 13f
            hint = if (device) "Client ID" else "GitHub Token"
            val variation = if (device) {
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            inputType = InputType.TYPE_CLASS_TEXT or variation
            if (device) setText(config.getString("client", ""))
        }
        page.input(input)
        page.button(if (device) "获取设备码" else "验证并登录", primary = true) {
            val value = input.text.toString().trim()
            val format = if (device) "[A-Za-z0-9]{15,30}" else "(ghp_|github_pat_)[A-Za-z0-9_]{20,255}"
            if (!value.matches(Regex(format))) {
                input.error = "请检查输入格式"
                return@button
            }
            input.setText("")
            val keyboard = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            keyboard.hideSoftInputFromWindow(input.windowToken, 0)
            startLogin(device, value, issueWrite)
        }
    }

    private fun startLogin(device: Boolean, value: String, issueWrite: Boolean = false) {
        val id = version
        newPage("登录", ::render)
        page.loading("正在连接 GitHub…")
        page.button("取消", action = ::render)
        auth = pool.submit {
            try {
                val token = if (device) {
                    DeviceLogin(issueWrite = issueWrite).authorize(value, { id == version }) { code ->
                        update(id) { showCode(code) }
                    }
                } else value
                if (id != version) return@submit
                val name = GitHub.get("/user", token).getString("login")
                update(id) {
                    if (device) config.edit().putString("client", value).apply()
                    session.save(name, token)
                    render()
                }
            } catch (e: Exception) {
                val message = when (e) {
                    is LoginError, is GitHub.Unauthorized -> e.message.orEmpty()
                    else -> "连接失败，请检查网络及授权设置"
                }
                update(id) {
                    newPage("登录失败", ::render)
                    window.clearFlags(FLAG_KEEP_SCREEN_ON)
                    page.message(message)
                    page.button("重试", primary = true) { loginForm(device, issueWrite) }
                    page.button("返回我的", action = ::render)
                }
            }
        }
    }

    private fun showCode(code: String) {
        newPage("设备码登录", ::render)
        if (prefs[Options.keepCode]) window.addFlags(FLAG_KEEP_SCREEN_ON)
        page.message("手机访问")
        page.message("github.com/login/device", highlight = true)
        page.code(code)
        page.message("核对应用名称并授权\n等待中，请保留此页", 12)
        page.button("取消", action = ::render)
    }
}
