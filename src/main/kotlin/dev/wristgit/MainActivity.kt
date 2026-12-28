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
import android.widget.Toast
import org.json.JSONObject
import java.io.File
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
    private var updateVisible = false
    private var updateChecking = false
    private var updateDialog: AlertDialog? = null
    @Volatile private var version = 0
    private var home = 0
    private var tab = 0
    private var repo: String? = null
    private var query = ""
    private val recent = mutableListOf<String>()
    private lateinit var pager: SwipePager
    private val selected get() = if (repo == null) home else tab
    private val favorites by lazy { getPreferences(MODE_PRIVATE) }
    private val config by lazy { getSharedPreferences("config", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (prefs[Options.palette] != Palette.GITHUB_LIGHT) setTheme(R.style.WristDarkTheme)
        super.onCreate(savedInstanceState)
        val firstLaunch = savedInstanceState == null
        downloads = Downloads(this, savedInstanceState)
        pager = SwipePager(this)
        pager.neighbor = ::neighbor
        home = prefs[Options.start]
        applyPreferences()
        setContentView(pager)
        session = Session(getSharedPreferences("session", MODE_PRIVATE))
        render()
        if (firstLaunch) checkForUpdate(manual = false)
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
            pool, downloads, { browser = null }, ::relogin, session.login)
        browser = screen
        screen.action()
    }

    private fun applyPreferences() {
        val day = prefs[Options.palette] == Palette.GITHUB_LIGHT
        setTheme(if (day) R.style.WristTheme else R.style.WristDarkTheme)
        pager.setBackgroundColor(if (day) android.graphics.Color.WHITE else android.graphics.Color.BLACK)
        val status = if (day && android.os.Build.VERSION.SDK_INT >= 23) android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
        val nav = if (day && android.os.Build.VERSION.SDK_INT >= 26) android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        window.decorView.systemUiVisibility = status or nav
        window.statusBarColor = if (status != 0) 0xfff6f8fa.toInt() else android.graphics.Color.BLACK
        window.navigationBarColor = if (nav != 0) android.graphics.Color.WHITE else android.graphics.Color.BLACK
        GitHub.configureRelay(prefs[Options.acceleration], prefs.relayConfig())
        pager.swipeEnabled = prefs[Options.swipe]
        pager.animationScale = prefs[Options.animation] / 100f
        if (loginVisible || prefs[Options.secure]) window.addFlags(FLAG_SECURE)
        else window.clearFlags(FLAG_SECURE)
    }

    private fun openSettings() {
        val screen = SettingsScreen(pager, prefs, favorites, ::applyPreferences, pool,
            account = { destination(null, 2) }, checkUpdates = { checkForUpdate(manual = true) })
        settings = screen
        screen.open()
    }

    override fun onDestroy() {
        version++
        pool.shutdownNow()
        downloads.shutdown()
        super.onDestroy()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (updateVisible) {
            closeUpdate()
            return
        }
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
        if (updateVisible) return null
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

    private fun community(action: Community.() -> Unit) = browse { communityScreen().action() }

    private fun RepositoryBrowser.communityScreen() =
        Community(this, session.login, session.token, { name ->
            browser = null
            this@MainActivity.open(name)
        }, ::relogin)

    /** Clear an expired session and offer one tap back to the account page. */
    private fun relogin(page: TerminalPage) {
        session.clear()
        page.resetBody()
        page.card("登录已失效", "点此重新登录") {
            browser = null
            settings = null
            repo = null
            home = 2
            render()
        }
    }

    private fun newPage(title: String, back: (() -> Unit)? = null) {
        page = TerminalPage(this)
        page.header(title, back)
        pager.show(page)
    }

    private fun render() {
        updateVisible = false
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
        val repositoryList = name == null && index in 0..1
        val status = path?.let { target.loading("加载中…") }
        return Slide(target) {
            settings = null
            resetAuth()
            repo = name
            if (name == null) home = index else tab = index
            page = target
            if (name != null && index == 0) {
                val id = version
                target.inlineReadme(this, RepositoryApi(name, session.token), pool, { version == id },
                    openFile = { source -> browse { readme(source) } },
                    relogin = { relogin(target) })
            } else if (repositoryList && path != null && status != null) {
                val id = version
                DiscoveryFeed(target, path, prefs[Options.limit], session.token, pool,
                    { action -> update(id, action) },
                    showHeader = {
                        if (index == 1) search(target) else if (!target.round) {
                            target.section(prefs.label(Options.topic) + " · " + prefs.label(Options.discoverSort))
                        }
                    },
                    showRepo = { row -> showRepo(row) },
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

    private fun repositoryTools(name: String) = browse {
        val social = communityScreen()
        open("仓库工具") { tools ->
            val quick = mutableListOf(
                Shortcut("actions", "Actions", R.drawable.ic_run) { actions(name, session.token, session.login) },
                Shortcut("releases", "发行版", R.drawable.ic_download) { releases() },
                Shortcut("activity", "仓库动态", R.drawable.ic_repo) { social.repository(name) },
                Shortcut("readme", "原始文件", R.drawable.ic_file) { readme() }
            )
            if (session.token.isNotBlank()) quick.addAll(listOf(
                Shortcut("workflow", "工作流编辑", R.drawable.ic_edit) { social.workflows(name) },
                Shortcut("code_search", "搜索代码", R.drawable.ic_code) { social.findCode(name) },
                Shortcut("branches", "分支管理", R.drawable.ic_folder) { social.branchAdmin(name) }
            ))
            tools.shortcuts("repository", *quick.toTypedArray())
            fun label() = if (favorites.contains(name)) "★  取消本地收藏" else "☆  加入本地收藏"
            lateinit var save: android.widget.TextView
            save = tools.button(label()) {
                val edit = favorites.edit()
                if (favorites.contains(name)) edit.remove(name) else edit.putBoolean(name, true)
                edit.apply()
                save.text = label()
            }
            val token = session.token
            social.read(tools, { GitHub.get(repositoryPath(name), token) }) { info ->
                showRepo(info, tools)
                if (token.isNotBlank() && info.optJSONObject("permissions")?.optBoolean("admin") == true) {
                    tools.button("删除仓库") { social.deleteRepository(name) }
                }
            }
        }
    }

    private fun repository(page: TerminalPage, name: String, index: Int): String? {
        return if (index == 0) {
            page.actions("代码", "仓库工具", false, { browse { directory() } }) { repositoryTools(name) }
            page.section("README")
            null
        } else {
            val pull = index == 2
            fun find() = community { findThreads(name, pull) }
            fun needLogin() = showDialogSecurely(AlertDialog.Builder(this)
                .setTitle("请先登录")
                .setMessage(if (pull) "创建 PR 需要 GitHub 登录和写入权限。" else "发布 Issue 需要 GitHub 登录和写入权限。")
                .setNegativeButton("取消", null)
                .setPositiveButton("前往登录") { _, _ ->
                    repo = null
                    home = 2
                    render()
                }.create())
            page.actions(if (pull) "新建 PR" else "新建 Issue", "查找", primary = {
                if (session.token.isBlank()) needLogin()
                else if (pull) community { createPull(name) }
                else community {
                    composeIssue(name) {
                        if (repo == name && tab == 1) {
                            this@MainActivity.browser = null
                            render()
                        }
                    }
                }
            }, secondary = ::find)
            page.section(prefs.label(Options.issueState) + " · " + prefs.label(Options.issueSort))
            prefs.queries().issues(name, pullRequests = index == 2)
        }
    }

    private fun search(page: TerminalPage): String? {
        val input = EditText(this).apply {
            setSingleLine()
            hint = "仓库关键词或搜索语法"
            setText(query)
            setSelection(query.length)
            textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        page.input(input)
        fun submit(value: String) {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(input.windowToken, 0)
            query = value.trim()
            if (query.isNotEmpty()) {
                recent.removeAll { it.equals(query, ignoreCase = true) }
                recent.add(0, query)
                if (recent.size > 5) recent.removeAt(5)
            }
            render()
        }
        input.setOnEditorActionListener { _, _, _ -> submit(input.text.toString()); true }
        page.actions("搜仓库", "搜用户", true, { submit(input.text.toString()) }) {
            val term = input.text.toString().trim().removePrefix("@")
            if (term.isBlank()) input.error = "请输入用户名" else {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(input.windowToken, 0)
                community { searchUsers(term) }
            }
        }
        page.button("搜代码") {
            val term = input.text.toString().trim()
            if (session.token.isBlank()) toast("登录后可搜索代码")
            else if (term.isBlank()) input.error = "请输入关键词"
            else {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(input.windowToken, 0)
                community { searchCode(term) }
            }
        }
        if (query.isNotEmpty()) {
            page.button("清空搜索") { submit("") }
            page.section("搜索：$query")
            return prefs.queries().search(query)
        }
        if (recent.isNotEmpty()) {
            page.section("最近搜索 · 本次使用")
            recent.forEach { term -> page.card(term) { submit(term) } }
            page.button("清除搜索记录") {
                recent.clear()
                render()
            }
        }
        page.section("快捷搜索")
        page.setting("手表应用", "Wear OS", icon = R.drawable.ic_watch) { submit("topic:wear-os") }
        page.setting("热门安卓项目", "至少 1,000 星", icon = R.drawable.ic_star) {
            submit("topic:android stars:>=1000")
        }
        page.setting("适合新手", "有入门任务的项目", icon = R.drawable.ic_issue) {
            submit("good-first-issues:>0")
        }
        return null
    }

    // Ignore callbacks from a page the user has already left.
    private fun update(id: Int, action: () -> Unit) {
        runOnUiThread { if (version == id) action() }
    }

    private fun fetch(path: String, status: android.view.View) {
        val id = version
        val token = session.token
        val pages = DiscoveryPages(prefs[Options.limit])
        var footer: android.view.View? = status
        fun removeFooter() {
            footer?.let { page.removeStatus(it) }
            footer = null
        }
        fun load() {
            val number = pages.begin() ?: return
            removeFooter()
            footer = page.loading(if (number == 1) "加载中…" else "加载更多…")
            pool.execute {
                try {
                    val result = GitHub.get("$path&page=$number", token)
                    update(id) {
                        removeFooter()
                        val rows = result.optJSONArray("items") ?: return@update
                        val total = result.optInt("total_count")
                        val keys = List(rows.length()) { index ->
                            rows.optJSONObject(index)?.optInt("number")?.toString().orEmpty()
                        }
                        val unique = pages.accept(keys, rows.length(), total)
                        for (i in 0 until rows.length()) {
                            if (!unique[i]) continue
                            val row = rows.optJSONObject(i) ?: continue
                            if (repo == null) showRepo(row) else showIssue(row)
                        }
                        footer = when {
                            pages.hasMore -> page.button("加载更多") { load() }
                            number == 1 && rows.length() == 0 -> page.message("暂无结果")
                            else -> null
                        }
                    }
                } catch (e: Exception) {
                    update(id) {
                        removeFooter()
                        pages.fail()
                        if (e is GitHub.Unauthorized) {
                            session.clear()
                            page.card("登录已失效", "点此重新登录") {
                                repo = null
                                home = 2
                                render()
                            }
                        } else {
                            footer = page.button("${userMessage(e)} · 重试") { load() }
                        }
                    }
                }
            }
        }
        load()
    }

    private fun showIssue(row: JSONObject) {
        val name = repo ?: return
        val pull = tab == 2
        val author = row.optJSONObject("user")?.optString("login") ?: "已注销用户"
        val title = "#" + row.optInt("number") + "  " + row.optString("title")
        val icon = if (tab == 1) R.drawable.ic_issue else R.drawable.ic_pull
        val state = when (row.optString("state")) {
            "closed" -> "已关闭"
            "open" -> "开放中"
            else -> "点击阅读"
        }
        page.card(title, meta = "$author · $state", icon = icon) {
            community { thread(name, row.optInt("number"), pull, row) }
        }
    }

    private fun showRepo(row: JSONObject, detail: TerminalPage? = null) {
        val name = publicName(row) ?: return
        val description = if (row.isNull("description")) "" else row.optString("description")
        val language = if (row.isNull("language")) "" else row.optString("language")
        val stars = row.optInt("stargazers_count")
        val forks = row.optInt("forks_count")
        val stats = listOf("★ $stars", "Fork $forks", language)
            .filter { it.isNotBlank() }.joinToString("   ·   ")
        if (detail != null) {
            detail.card(name, description, stats)
        } else {
            val caption = if (prefs[Options.descriptions]) description else ""
            val meta = if (prefs[Options.stats]) stats else ""
            page.card(name.substringAfter('/'), caption, meta,
                owner = name.substringBefore('/'), saved = favorites.contains(name)) { open(name) }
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
            val avatar = page.avatar(session.login)
            avatarForLogin(session.login)?.let { url ->
                Avatars.load(url, pool) { bitmap ->
                    runOnUiThread { if (avatar.isAttachedToWindow) avatar.setImageBitmap(bitmap) }
                }
            }
            page.setting("@" + session.login, icon = R.drawable.ic_user) {
                community { profile(session.login) }
            }
            page.shortcuts("account",
                Shortcut("notifications", "通知", R.drawable.ic_bell) { community { notifications() } },
                Shortcut("workspace", "工作台", R.drawable.ic_folder) { community { workspace() } },
                Shortcut("inbox", "工单与 PR", R.drawable.ic_issue) { community { inbox() } },
                Shortcut("stars", "星标", R.drawable.ic_star) { community { stars(session.login) } },
                Shortcut("repos", "我的仓库", R.drawable.ic_repo) { community { myRepositories() } },
                Shortcut("favorites", "本地收藏", R.drawable.ic_watch, ::savedRepositories)
            )
            page.message("长按快捷入口置顶，最多两个", 12)
        } else {
            page.button("令牌登录", primary = true) { loginForm(false) }
            page.button("账号授权登录") { loginForm(true, githubApp = appClientId() != null) }
            page.message("没有手机也能用：令牌登录粘贴 GitHub Token 即可；账号授权需要在网页上确认权限", 12)
        }
        if (session.token.isBlank()) page.setting("本地收藏", favorites.all.size.toString(),
            icon = R.drawable.ic_star, action = ::savedRepositories)
        page.actions("设置", "下载管理", false, ::openSettings) { browse { tasks() } }
        page.setting(if (session.token.isBlank()) "其他登录方式" else "账号管理",
            icon = R.drawable.ic_key, action = ::accountOptions)
    }

    private fun savedRepositories() = browse {
        open("本地收藏") { list ->
            val keys = favorites.all.keys.sortedWith(String.CASE_INSENSITIVE_ORDER)
            if (keys.isEmpty()) list.message("在仓库概览中点「加入本地收藏」")
            fun display(number: Int) {
                list.resetBody()
                list.section("共 ${keys.size} 个仓库")
                val start = (number - 1) * PAGE_SIZE
                for (name in keys.drop(start).take(PAGE_SIZE)) {
                    list.card(name.substringAfter('/'), owner = name.substringBefore('/')) {
                        browser = null
                        this@MainActivity.open(name)
                    }
                }
                if (start + PAGE_SIZE < keys.size) list.button("下一页") { display(number + 1) }
                if (number > 1) list.button("上一页") { display(number - 1) }
            }
            if (keys.isNotEmpty()) display(1)
        }
    }

    private fun currentVersion(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    /** Ask GitHub for the latest release. Automatic checks stay silent when anything fails. */
    private fun checkForUpdate(manual: Boolean) {
        if (updateChecking) {
            if (manual) toast("正在检查更新…")
            return
        }
        if (pool.isShutdown) return
        updateChecking = true
        if (manual) toast("正在检查更新…")
        pool.execute {
            val result = runCatching {
                val release = GitHub.get("/repos/Steve16234/WristGit/releases/latest", "")
                latestReleaseUpdate(release, currentVersion())
            }
            runOnUiThread {
                updateChecking = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                val update = result.getOrNull()
                val error = result.exceptionOrNull()
                when {
                    update != null -> promptUpdate(update, manual)
                    error != null -> if (manual) toast("检查更新失败：${userMessage(error)}")
                    else -> if (manual) toast("已是最新版本 ${currentVersion()}")
                }
            }
        }
    }

    private fun promptUpdate(info: UpdateInfo, manual: Boolean) {
        if (updateVisible || updateDialog?.isShowing == true) return
        if (!manual && prefs.skippedUpdate() == info.version) return
        val message = buildString {
            append("当前版本 ").append(currentVersion().ifEmpty { "未知" })
            append("\n\n")
            append(info.notes.ifBlank { "暂无更新说明" })
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("发现新版本 v${info.version}")
            .setMessage(message)
            .setPositiveButton("立即更新") { _, _ -> openUpdatePage(info) }
            .setNegativeButton("稍后", null)
            .setNeutralButton("忽略此版本") { _, _ -> prefs.skipUpdate(info.version) }
            .create()
        updateDialog = dialog
        showDialogSecurely(dialog)
    }

    private fun openUpdatePage(info: UpdateInfo) {
        resetAuth()
        browser = null
        settings = null
        updateVisible = true
        newPage("软件更新", ::closeUpdate)
        showUpdatePage(info)
    }

    private fun closeUpdate() {
        updateVisible = false
        render()
    }

    private fun showUpdatePage(info: UpdateInfo) {
        val target = page
        val installer = UpdateInstaller(this, pool)
        val cached = installer.fileFor(info)
        val size = bytesLabel(info.assetSize)
        val ready = cached.exists() && cached.length() > 0 && (info.assetSize <= 0 || cached.length() == info.assetSize)
        target.card("WristGit ${info.version}", "当前版本 ${currentVersion().ifEmpty { "未知" }}",
            "安装包 $size", icon = R.drawable.ic_watch)
        target.section("更新说明")
        if (info.notes.isBlank()) target.message("暂无更新说明")
        else target.reader(info.notes, prefs[Options.readerSize])
        val status = target.message(if (ready) "安装包已下载" else "将从更新服务器下载 $size，失败时回退 GitHub", 12) as android.widget.TextView
        var busy = false
        var installing = false
        lateinit var button: android.widget.TextView
        fun install(file: File) {
            installing = true
            button.isEnabled = false
            status.text = "正在准备安装…"
            installer.install(file, { message ->
                runOnUiThread { if (updateVisible && page === target) status.text = message }
            }) { started ->
                runOnUiThread {
                    if (!updateVisible || page !== target) return@runOnUiThread
                    if (started) status.text = "已提交系统安装，请在弹窗中确认"
                    else {
                        installing = false
                        button.isEnabled = true
                    }
                }
            }
        }
        button = target.button(if (ready) "安装更新" else "下载并安装", primary = true) {
            if (busy || installing) return@button
            if (ready) {
                install(cached)
                return@button
            }
            busy = true
            button.isEnabled = false
            button.text = "正在下载…"
            status.text = "开始下载…"
            installer.download(info, { done, total ->
                runOnUiThread {
                    if (!updateVisible || page !== target) return@runOnUiThread
                    val percent = if (total > 0) " · ${done * 100 / total}%" else ""
                    val of = if (total > 0) " / ${bytesLabel(total)}" else ""
                    status.text = "已下载 ${bytesLabel(done)}$of$percent"
                }
            }) { file, error ->
                runOnUiThread {
                    busy = false
                    if (!updateVisible || page !== target) return@runOnUiThread
                    button.isEnabled = true
                    button.text = "下载并安装"
                    if (file != null) {
                        status.text = "下载完成，正在准备安装…"
                        install(file)
                    } else status.text = "下载失败：${error ?: "请重试"}"
                }
            }
        }
    }

    private fun appClientId(): String? =
        getString(R.string.github_app_client_id).takeIf(::appClientIdValid)
            ?: config.getString("github_app_client", null)?.takeIf(::appClientIdValid)

    private fun accountOptions() {
        val signedIn = session.token.isNotBlank()
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (signedIn) options.add("重新授权常用功能" to { loginForm(true) })
        if (appClientId() == null || signedIn) {
            options.add("GitHub App 登录" to { loginForm(true, githubApp = true) })
        }
        if (appClientId() != null && !appClientIdValid(getString(R.string.github_app_client_id))) {
            options.add("更换 GitHub App" to { loginForm(true, githubApp = true, editApp = true) })
        }
        if (appClientId() != null && !signedIn) {
            options.add("OAuth 设备码登录" to { loginForm(true) })
        }
        options.add("令牌登录" to { loginForm(false) })
        if (signedIn) options.add("退出登录" to {
            if (prefs[Options.confirmLogout]) {
                showDialogSecurely(AlertDialog.Builder(this)
                    .setTitle("退出登录？")
                    .setMessage("保留本地收藏和设置。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("退出") { _, _ -> logout() }.create())
            } else logout()
        })
        showDialogSecurely(AlertDialog.Builder(this)
            .setTitle(if (signedIn) "账号管理" else "其他登录方式")
            .setItems(options.map { it.first }.toTypedArray()) { _, index -> options[index].second() }
            .setNegativeButton("取消", null).create())
    }

    private fun resetAuth() {
        version++
        auth?.cancel(true)
        auth = null
        window.clearFlags(FLAG_KEEP_SCREEN_ON)
        loginVisible = false
        applyPreferences()
    }

    private fun loginForm(device: Boolean, githubApp: Boolean = false, editApp: Boolean = false) {
        resetAuth()
        window.addFlags(FLAG_SECURE)
        loginVisible = true
        newPage(if (githubApp) "GitHub App 登录" else if (device) "设备码登录" else "令牌登录", ::render)
        val configured = if (githubApp) appClientId().orEmpty() else getString(R.string.oauth_client_id)
        if (device && !editApp && configured.isNotBlank() && configured != "unset") {
            startLogin(true, configured, githubApp)
            return
        }
        val prompt = if (githubApp) "输入已启用 Device Flow 的 GitHub App Client ID（Iv 开头）。请勿填写 App ID、密钥或令牌。"
            else if (device) "输入已开启设备流的 OAuth App Client ID"
            else "在 GitHub 网页 Settings → Developer settings → Personal access tokens 生成令牌后粘贴到这里。按需开启仓库、Issues、Pull requests、Actions 权限；请勿输入密码"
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
            if (githubApp) setText(configured) else if (device) setText(config.getString("client", ""))
        }
        page.input(input)
        page.button(if (device) "获取设备码" else "验证并登录", primary = true) {
            val value = input.text.toString().trim()
            val format = if (device) "[A-Za-z0-9]{15,30}" else "(ghp_|github_pat_)[A-Za-z0-9_]{20,255}"
            if (!value.matches(Regex(format)) || (githubApp && !appClientIdValid(value))) {
                input.error = "请检查输入格式"
                return@button
            }
            input.setText("")
            val keyboard = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            keyboard.hideSoftInputFromWindow(input.windowToken, 0)
            startLogin(device, value, githubApp)
        }
    }

    private fun startLogin(device: Boolean, value: String, githubApp: Boolean) {
        val id = version
        newPage("登录", ::render)
        page.loading("正在连接 GitHub…")
        page.button("取消", action = ::render)
        auth = pool.submit {
            try {
                val token = if (device) {
                    DeviceLogin(githubApp = githubApp).authorize(value, { id == version }) { code ->
                        update(id) { showCode(code, githubApp) }
                    }
                } else value
                if (id != version) return@submit
                val name = GitHub.get("/user", token).getString("login")
                update(id) {
                    if (device) config.edit().putString(if (githubApp) "github_app_client" else "client", value).apply()
                    session.save(name, token)
                    render()
                }
            } catch (e: Exception) {
                val message = when (e) {
                    is LoginError, is GitHub.Unauthorized -> e.message.orEmpty()
                    is IOException -> errorHint(e)
                    else -> "连接失败，请检查网络及授权设置"
                }
                update(id) {
                    newPage("登录失败", ::render)
                    window.clearFlags(FLAG_KEEP_SCREEN_ON)
                    page.message(message)
                    page.button("重试", primary = true) { loginForm(device, githubApp) }
                    page.button("返回我的", action = ::render)
                }
            }
        }
    }

    private fun showCode(code: String, githubApp: Boolean) {
        newPage(if (githubApp) "GitHub App 授权" else "设备码登录", ::render)
        if (prefs[Options.keepCode]) window.addFlags(FLAG_KEEP_SCREEN_ON)
        if (!githubApp) page.message("可读写公开和私有仓库、修改个人资料和工作流、管理关注、通知、Gist 和项目，并读取组织信息。", 12)
        page.message("手机访问")
        page.message("github.com/login/device", highlight = true)
        page.code(code)
        page.message("核对应用名称并授权\n等待中，请保留此页", 12)
        page.button("取消", action = ::render)
    }
}
