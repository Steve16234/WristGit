package dev.wristgit

import android.app.Activity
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
    private var updateDialog: WristDialog? = null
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
        Texts.init(applicationContext)
        if (prefs[Options.palette] != Palette.GITHUB_LIGHT) setTheme(R.style.WristDarkTheme)
        super.onCreate(savedInstanceState)
        val firstLaunch = savedInstanceState == null
        downloads = Downloads(this, savedInstanceState)
        pager = SwipePager(this)
        pager.neighbor = ::neighbor
        home = prefs[Options.start]
        applyPreferences()
        setContentView(pager)
        CiWatch.init(this)
        session = Session.primary(this, getSharedPreferences("session", MODE_PRIVATE))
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

    // Deprecated on API 30+/35+, but still required for API 19-29 system bars.
    @Suppress("DEPRECATION")
    private fun applySystemBars(day: Boolean) {
        val status = if (day && android.os.Build.VERSION.SDK_INT >= 23) android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
        val nav = if (day && android.os.Build.VERSION.SDK_INT >= 26) android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        window.decorView.systemUiVisibility = status or nav
        // Window bar colors arrived in API 21; Android 4.4 keeps the system defaults.
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            window.statusBarColor = if (status != 0) 0xfff6f8fa.toInt() else android.graphics.Color.BLACK
            window.navigationBarColor = if (nav != 0) android.graphics.Color.WHITE else android.graphics.Color.BLACK
        }
    }

    private fun applyPreferences() {
        val theme = md3Theme(this)
        val day = theme.day
        setTheme(if (day) R.style.WristTheme else R.style.WristDarkTheme)
        pager.setBackgroundColor(theme.surface)
        applySystemBars(day)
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

    /** Remove the authenticated back stack while retaining this account's locked data. */
    private fun relogin(@Suppress("UNUSED_PARAMETER") page: TerminalPage) {
        session.expire()
        browser = null
        settings = null
        repo = null
        home = 2
        render()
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
            target.tabs(listOf(str(R.string.s_0317), str(R.string.s_0101), str(R.string.s_0318)), index, ::select)
        } else {
            target.header(if (index == 0) name.substringBefore('/') else name, ::onBackPressed)
            target.tabs(listOf(str(R.string.s_0319), str(R.string.tab_issue), str(R.string.tab_pr)), index, ::select)
        }
        val path = when {
            name != null -> repository(target, name, index)
            index == 2 -> {
                account(target)
                null
            }
            index == 1 -> search(target)
            else -> {
                discoveryStatus(target)
                prefs.queries().discover()
            }
        }
        val repositoryList = name == null && index in 0..1
        val status = path?.let { target.loading(str(R.string.s_0108)) }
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
                    relogin = { relogin(target) },
                    openRepo = { upstream -> this@MainActivity.open(upstream) },
                    syncFork = if (session.token.isNotBlank()) { { branch ->
                        community { syncFork(name, branch) }
                    } } else null,
                    openForkPull = if (session.token.isNotBlank()) { { upstream, branch ->
                        community { createPull(upstream, source = name, headBranch = branch) }
                    } } else null)
            } else if (repositoryList && path != null && status != null) {
                val id = version
                DiscoveryFeed(target, path, prefs[Options.limit], session.token, pool,
                    { action -> update(id, action) },
                    showHeader = {
                        if (index == 1) search(target) else discoveryStatus(target)
                    },
                    showRepo = { row -> showRepo(row) },
                    onUnauthorized = { relogin(target) }).start(status)
            } else if (path != null && status != null) fetch(path, status)
        }
    }

    private fun repositoryTools(name: String) = browse {
        val social = communityScreen()
        open(str(R.string.s_0320)) { tools ->
            val quick = mutableListOf(
                Shortcut("actions", str(R.string.nav_actions), R.drawable.ic_run) { actions(name, session.token, session.login) },
                Shortcut("releases", str(R.string.s_0321), R.drawable.ic_download) { releases() },
                Shortcut("activity", str(R.string.s_0141), R.drawable.ic_repo) { social.repository(name) },
                Shortcut("readme", str(R.string.s_0322), R.drawable.ic_file) { readme() }
            )
            if (session.token.isNotBlank()) quick.addAll(listOf(
                Shortcut("workflow", str(R.string.s_0323), R.drawable.ic_edit) { social.workflows(name) },
                Shortcut("code_search", str(R.string.s_0098), R.drawable.ic_code) { social.findCode(name) },
                Shortcut("branches", str(R.string.s_0057), R.drawable.ic_folder) { social.branchAdmin(name) }
            ))
            tools.shortcuts("repository", *quick.toTypedArray())
            fun label() = if (favorites.contains(name)) str(R.string.s_0324) else str(R.string.s_0325)
            lateinit var save: android.widget.TextView
            save = tools.button(label()) {
                val edit = favorites.edit()
                if (favorites.contains(name)) edit.remove(name) else edit.putBoolean(name, true)
                edit.apply()
                save.text = label()
            }
            tools.button(str(R.string.s_0326)) {
                val link = "https://github.com/$name"
                val clipboard = this@MainActivity.getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText(str(R.string.s_0327), link))
                Toast.makeText(this@MainActivity, str(R.string.s_0328), Toast.LENGTH_SHORT).show()
            }
            val token = session.token
            social.read(tools, { GitHub.get(repositoryPath(name), token) }) { info ->
                showRepo(info, tools)
                if (token.isNotBlank() && info.optJSONObject("permissions")?.optBoolean("admin") == true) {
                    tools.button(str(R.string.s_0074)) { social.deleteRepository(name) }
                }
            }
        }
    }

    private fun discoveryStatus(page: TerminalPage) {
        page.contextLine(prefs.label(Options.topic) + " · " + prefs.label(Options.discoverSort))
    }

    private fun repository(page: TerminalPage, name: String, index: Int): String? {
        return if (index == 0) {
            page.repositoryTitle(name.substringAfter('/'))
            page.repositoryActions({ browse { directory() } }) { repositoryTools(name) }
            page.contextLine(str(R.string.section_readme) + " · " + str(R.string.s_0046))
            null
        } else {
            val pull = index == 2
            fun find() = community { findThreads(name, pull) }
            fun needLogin() {
                lateinit var dialog: WristDialog
                dialog = WristDialog(this, str(R.string.s_0298), listOf(
                    WristButton(str(R.string.s_0113)) { dialog.dismiss() },
                    WristButton(str(R.string.s_0332), primary = true) {
                        dialog.dismiss()
                        repo = null
                        home = 2
                        render()
                    }
                ))
                dialog.message(if (pull) str(R.string.s_0330) else str(R.string.s_0331))
                showDialogSecurely(dialog)
            }
            page.actions(if (pull) str(R.string.s_0217) else str(R.string.s_0300), str(R.string.s_0333), primary = {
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
            hint = str(R.string.s_0334)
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
        page.actions(str(R.string.s_0335), str(R.string.s_0336), true, { submit(input.text.toString()) }) {
            val term = input.text.toString().trim().removePrefix("@")
            if (term.isBlank()) input.error = str(R.string.s_0337) else {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(input.windowToken, 0)
                community { searchUsers(term) }
            }
        }
        page.button(str(R.string.s_0338)) {
            val term = input.text.toString().trim()
            if (session.token.isBlank()) toast(str(R.string.s_0339))
            else if (term.isBlank()) input.error = str(R.string.s_0102)
            else {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .hideSoftInputFromWindow(input.windowToken, 0)
                community { searchCode(term) }
            }
        }
        if (query.isNotEmpty()) {
            page.button(str(R.string.s_0340)) { submit("") }
            page.section(str(R.string.s_0341, query))
            return prefs.queries().search(query)
        }
        if (recent.isNotEmpty()) {
            page.section(str(R.string.s_0342))
            recent.forEach { term -> page.card(term) { submit(term) } }
            page.button(str(R.string.s_0343)) {
                recent.clear()
                render()
            }
        }
        page.section(str(R.string.s_0344))
        page.setting(str(R.string.s_0345), str(R.string.topic_wear_os), icon = R.drawable.ic_watch) { submit("topic:wear-os") }
        page.setting(str(R.string.s_0346), str(R.string.s_0347), icon = R.drawable.ic_star) {
            submit("topic:android stars:>=1000")
        }
        page.setting(str(R.string.s_0348), str(R.string.s_0349), icon = R.drawable.ic_issue) {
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
            footer = page.loading(if (number == 1) str(R.string.s_0108) else str(R.string.s_0244))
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
                            pages.hasMore -> page.button(str(R.string.s_0245)) { load() }
                            number == 1 && rows.length() == 0 -> page.message(str(R.string.s_0246))
                            else -> null
                        }
                    }
                } catch (e: Exception) {
                    update(id) {
                        removeFooter()
                        pages.fail()
                        if (e is GitHub.Unauthorized) {
                            relogin(page)
                        } else {
                            footer = page.button(str(R.string.s_0111, (userMessage(e)))) { load() }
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
        val author = row.optJSONObject("user")?.optString("login") ?: str(R.string.s_0181)
        val title = "#" + row.optInt("number") + "  " + row.optString("title")
        val icon = if (tab == 1) R.drawable.ic_issue else R.drawable.ic_pull
        val state = when (row.optString("state")) {
            "closed" -> str(R.string.s_0174)
            "open" -> str(R.string.s_0173)
            else -> str(R.string.s_0350)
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
        val stats = listOf(str(R.string.repo_stats_stars, stars), str(R.string.repo_stats_forks, forks), language)
            .filter { it.isNotBlank() }.joinToString("  ·  ")
        if (detail != null) {
            detail.card(name, description, stats)
        } else {
            val caption = if (prefs[Options.descriptions]) description else ""
            val meta = if (prefs[Options.stats]) stats else ""
            page.card(name.substringAfter('/'), caption, meta,
                owner = name.substringBefore('/'), saved = favorites.contains(name)) { open(name) }
        }
    }

    private fun showDialogSecurely(dialog: WristDialog) = dialog.show()

    private fun logout() {
        session.clear()
        render()
    }

    private fun account(page: TerminalPage) {
        if (session.token.isNotEmpty()) {
            val avatar = page.avatar(session.login)
            Avatars.bind(avatar, avatarForLogin(session.login).orEmpty(), pool)
            page.setting("@" + session.login, icon = R.drawable.ic_user) {
                community { profile(session.login) }
            }
            page.shortcuts("account",
                Shortcut("notifications", str(R.string.s_0351), R.drawable.ic_bell) { community { notifications() } },
                Shortcut("workspace", str(R.string.s_0352), R.drawable.ic_folder) { community { workspace() } },
                Shortcut("inbox", str(R.string.s_0353), R.drawable.ic_issue) { community { inbox() } },
                Shortcut("stars", str(R.string.s_0354), R.drawable.ic_star) { community { stars(session.login) } },
                Shortcut("repos", str(R.string.s_0130), R.drawable.ic_repo) { community { myRepositories() } },
                Shortcut("favorites", str(R.string.s_0355), R.drawable.ic_watch, ::savedRepositories)
            )
            page.message(str(R.string.s_0356), 12)
            when {
                session.compatibilityStorage -> page.message("兼容存储已开启：登录令牌在应用私有目录中未加密。可在账号管理中关闭。", 12)
                !session.persistent -> page.setting("记住登录（兼容模式）", "系统加密存储不可用", icon = R.drawable.ic_key, action = ::enableCompatibilityLogin)
            }
        } else {
            if (session.locked) page.message("登录已失效。验证原账号后可恢复草稿、离线阅读和 CI 关注。", 12)
            page.button(str(R.string.s_0357), primary = true) { loginForm(false) }
            page.button(str(R.string.s_0358)) { loginForm(true, githubApp = appClientId() != null) }
            page.message(str(R.string.s_0359), 12)
        }
        if (session.token.isBlank()) page.setting(str(R.string.s_0355), favorites.all.size.toString(),
            icon = R.drawable.ic_star, action = ::savedRepositories)
        if (!session.locked) page.setting("离线阅读", icon = R.drawable.ic_file) { browse { offlineLibrary() } }
        page.actions(str(R.string.s_0360), str(R.string.s_0361), false, ::openSettings) { browse { tasks() } }
        page.setting(if (session.token.isBlank()) str(R.string.s_0362) else str(R.string.s_0363),
            icon = R.drawable.ic_key, action = ::accountOptions)
    }

    private fun savedRepositories() = browse {
        open(str(R.string.s_0355)) { list ->
            val keys = favorites.all.keys.sortedWith(String.CASE_INSENSITIVE_ORDER)
            if (keys.isEmpty()) list.message(str(R.string.s_0364))
            fun display(number: Int) {
                list.resetBody()
                list.section(str(R.string.s_0365, (keys.size)))
                val start = (number - 1) * PAGE_SIZE
                for (name in keys.drop(start).take(PAGE_SIZE)) {
                    list.card(name.substringAfter('/'), owner = name.substringBefore('/')) {
                        browser = null
                        this@MainActivity.open(name)
                    }
                }
                if (start + PAGE_SIZE < keys.size) list.button(str(R.string.s_0366)) { display(number + 1) }
                if (number > 1) list.button(str(R.string.s_0367)) { display(number - 1) }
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
            if (manual) toast(str(R.string.s_0368))
            return
        }
        if (pool.isShutdown) return
        updateChecking = true
        if (manual) toast(str(R.string.s_0368))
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
                    error != null -> if (manual) toast(str(R.string.s_0369, (userMessage(error))))
                    else -> if (manual) toast(str(R.string.s_0370, (currentVersion())))
                }
            }
        }
    }

    private fun promptUpdate(info: UpdateInfo, manual: Boolean) {
        if (updateVisible || updateDialog?.isShowing == true) return
        if (!manual && prefs.skippedUpdate() == info.version) return
        val message = buildString {
            append(str(R.string.s_0371)).append(currentVersion().ifEmpty { str(R.string.s_0372) })
            append("\n\n")
            append(info.notes.ifBlank { str(R.string.s_0373) })
        }
        lateinit var dialog: WristDialog
        dialog = WristDialog(this, str(R.string.s_0374, (info.version)), listOf(
            WristButton(str(R.string.s_0375), primary = true) { dialog.dismiss(); openUpdatePage(info) },
            WristButton(str(R.string.s_0376)) { dialog.dismiss() },
            WristButton(str(R.string.s_0377)) { dialog.dismiss(); prefs.skipUpdate(info.version) }
        ))
        dialog.message(message)
        updateDialog = dialog
        showDialogSecurely(dialog)
    }

    private fun openUpdatePage(info: UpdateInfo) {
        resetAuth()
        browser = null
        settings = null
        updateVisible = true
        newPage(str(R.string.s_0378), ::closeUpdate)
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
        target.card(str(R.string.update_title, info.version), str(R.string.s_0379, (currentVersion().ifEmpty { str(R.string.s_0372) })),
            str(R.string.s_0380, size), icon = R.drawable.ic_watch)
        target.section(str(R.string.s_0381))
        if (info.notes.isBlank()) target.message(str(R.string.s_0373))
        else target.reader(info.notes, prefs[Options.readerSize])
        val status = target.message(if (ready) str(R.string.s_0382) else str(R.string.s_0383, size), 12) as android.widget.TextView
        var busy = false
        var installing = false
        lateinit var button: android.widget.TextView
        fun install(file: File) {
            installing = true
            button.isEnabled = false
            status.text = str(R.string.s_0384)
            installer.install(file, { message ->
                runOnUiThread { if (updateVisible && page === target) status.text = message }
            }) { started ->
                runOnUiThread {
                    if (!updateVisible || page !== target) return@runOnUiThread
                    if (started) status.text = str(R.string.s_0385)
                    else {
                        installing = false
                        button.isEnabled = true
                    }
                }
            }
        }
        button = target.button(if (ready) str(R.string.s_0386) else str(R.string.s_0387), primary = true) {
            if (busy || installing) return@button
            if (ready) {
                install(cached)
                return@button
            }
            busy = true
            button.isEnabled = false
            button.text = str(R.string.s_0388)
            status.text = str(R.string.s_0389)
            installer.download(info, { done, total ->
                runOnUiThread {
                    if (!updateVisible || page !== target) return@runOnUiThread
                    val percent = if (total > 0) " · ${done * 100 / total}%" else ""
                    val of = if (total > 0) " / ${bytesLabel(total)}" else ""
                    status.text = str(R.string.s_0390, (bytesLabel(done)), of, percent)
                }
            }) { file, error ->
                runOnUiThread {
                    busy = false
                    if (!updateVisible || page !== target) return@runOnUiThread
                    button.isEnabled = true
                    button.text = str(R.string.s_0387)
                    if (file != null) {
                        status.text = str(R.string.s_0391)
                        install(file)
                    } else status.text = str(R.string.s_0393, (error ?: str(R.string.s_0392)))
                }
            }
        }
    }

    private fun appClientId(): String? =
        getString(R.string.github_app_client_id).takeIf(::appClientIdValid)
            ?: config.getString("github_app_client", null)?.takeIf(::appClientIdValid)

    private fun enableCompatibilityLogin() {
        if (session.token.isBlank() || session.locked || session.persistent) return
        val account = session.login
        showDialogSecurely(WristDialog.confirm(this, "开启兼容存储？",
            "系统加密存储不可用。兼容模式会将当前账号 @$account 的 GitHub 令牌保存在应用私有目录中，不加密。Root、设备被入侵或文件泄露时可能被他人使用。仅建议在可信的个人手表使用，退出登录或切换账号会清除。",
            "开启兼容存储", "取消") {
            if (session.login == account && !session.locked && session.enableCompatibilityStorage()) {
                toast(if (session.compatibilityStorage) "已记住登录（兼容存储）" else "已安全加密保存登录")
                render()
            } else toast("未能保存登录状态")
        })
    }

    private fun disableCompatibilityLogin() {
        showDialogSecurely(WristDialog.confirm(this, "关闭兼容存储？",
            "删除未加密的本地登录记录；若系统加密仍不可用，本次登录将只在内存中保留。",
            "关闭", "取消") {
            if (session.disableCompatibilityStorage()) {
                toast("兼容存储已关闭")
                render()
            } else toast("未能关闭兼容存储，请重试")
        })
    }

    private fun accountOptions() {
        val signedIn = session.token.isNotBlank()
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (session.compatibilityStorage) options.add("关闭兼容存储（不加密）" to ::disableCompatibilityLogin)
        else if (signedIn && !session.persistent) options.add("记住登录（兼容模式）" to ::enableCompatibilityLogin)
        if (signedIn) options.add(str(R.string.s_0394) to { loginForm(true) })
        if (appClientId() == null || signedIn) {
            options.add(str(R.string.s_0395) to { loginForm(true, githubApp = true) })
        }
        if (appClientId() != null && !appClientIdValid(getString(R.string.github_app_client_id))) {
            options.add(str(R.string.s_0396) to { loginForm(true, githubApp = true, editApp = true) })
        }
        if (appClientId() != null && !signedIn) {
            options.add(str(R.string.s_0397) to { loginForm(true) })
        }
        options.add(str(R.string.s_0357) to { loginForm(false) })
        if (signedIn || session.locked) options.add(str(R.string.s_0398) to {
            if (prefs[Options.confirmLogout]) {
                showDialogSecurely(WristDialog.confirm(this, str(R.string.s_0399), str(R.string.s_0400),
                    str(R.string.s_0401), str(R.string.s_0113)) { logout() })
            } else logout()
        })
        showDialogSecurely(WristDialog.menu(this,
            if (signedIn) str(R.string.s_0363) else str(R.string.s_0362),
            options.map { it.first }) { index -> options[index].second() })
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
        newPage(if (githubApp) str(R.string.s_0395) else if (device) str(R.string.s_0402) else str(R.string.s_0357), ::render)
        val configured = if (githubApp) appClientId().orEmpty() else getString(R.string.oauth_client_id)
        if (device && !editApp && configured.isNotBlank() && configured != "unset") {
            startLogin(true, configured, githubApp)
            return
        }
        val prompt = if (githubApp) str(R.string.s_0403)
            else if (device) str(R.string.s_0404)
            else str(R.string.s_0405)
        page.message(prompt)
        val input = EditText(this).apply {
            setSingleLine()
            isSaveEnabled = false
            textSize = 13f
            hint = if (device) str(R.string.hint_client_id) else str(R.string.hint_github_token)
            val variation = if (device) {
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            inputType = InputType.TYPE_CLASS_TEXT or variation
            if (githubApp) setText(configured) else if (device) setText(config.getString("client", ""))
        }
        page.input(input)
        page.button(if (device) str(R.string.s_0406) else str(R.string.s_0407), primary = true) {
            val value = input.text.toString().trim()
            val format = if (device) "[A-Za-z0-9]{15,30}" else "(ghp_|github_pat_)[A-Za-z0-9_]{20,255}"
            if (!value.matches(Regex(format)) || (githubApp && !appClientIdValid(value))) {
                input.error = str(R.string.s_0408)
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
        newPage(str(R.string.s_0409), ::render)
        page.loading(str(R.string.s_0410))
        page.button(str(R.string.s_0113), action = ::render)
        auth = pool.submit {
            try {
                val token = if (device) {
                    DeviceLogin(githubApp = githubApp).authorize(value, { id == version }) { code ->
                        update(id) { showCode(code, githubApp) }
                    }
                } else value
                if (id != version) return@submit
                val identity = GitHub.get("/user", token)
                val name = identity.getString("login")
                val userId = identity.getLong("id")
                require(name.isNotBlank() && userId > 0)
                update(id) {
                    if (device) config.edit().putString(if (githubApp) "github_app_client" else "client", value).apply()
                    session.saveVerified(name, userId, token)
                    render()
                }
            } catch (e: Exception) {
                val message = when (e) {
                    is LoginError, is GitHub.Unauthorized -> e.message.orEmpty()
                    is IOException -> errorHint(e)
                    else -> str(R.string.s_0411)
                }
                update(id) {
                    newPage(str(R.string.s_0412), ::render)
                    window.clearFlags(FLAG_KEEP_SCREEN_ON)
                    page.message(message)
                    page.button(str(R.string.s_0121), primary = true) { loginForm(device, githubApp) }
                    page.button(str(R.string.s_0413), action = ::render)
                }
            }
        }
    }

    private fun showCode(code: String, githubApp: Boolean) {
        newPage(if (githubApp) str(R.string.s_0414) else str(R.string.s_0402), ::render)
        if (prefs[Options.keepCode]) window.addFlags(FLAG_KEEP_SCREEN_ON)
        if (!githubApp) page.message(str(R.string.s_0415), 12)
        page.message(str(R.string.s_0416))
        page.message(str(R.string.device_login_url), highlight = true)
        page.code(code)
        page.message(str(R.string.s_0417), 12)
        page.button(str(R.string.s_0113), action = ::render)
    }
}
