package dev.wristgit

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.MotionEvent
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private val pool = Executors.newFixedThreadPool(2)
    private lateinit var session: Session
    private lateinit var page: TerminalPage
    private var loginVisible = false
    private var auth: Future<*>? = null
    @Volatile private var version = 0
    private var home = 0
    private var tab = 0
    private var repo: String? = null
    private var query = ""
    private var startX = 0f
    private var startY = 0f
    private val selected get() = if (repo == null) home else tab
    private val favorites by lazy { getPreferences(MODE_PRIVATE) }
    private val config by lazy { getSharedPreferences("config", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = Session(getSharedPreferences("session", MODE_PRIVATE))
        render()
    }

    override fun onDestroy() {
        version++
        pool.shutdownNow()
        super.onDestroy()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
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

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            startX = event.x
            startY = event.y
        }
        val dx = event.x - startX
        if (event.actionMasked == MotionEvent.ACTION_UP &&
            abs(dx) > dp(42) && abs(dx) > 2 * abs(event.y - startY)
        ) {
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            val next = selected + if (dx < 0) 1 else -1
            if (next in 0..2) select(next)
            else if (next < 0 && repo != null) onBackPressed()
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    private fun select(index: Int) {
        if (repo == null) home = index else tab = index
        render()
    }

    private fun open(name: String) {
        repo = name
        tab = 0
        render()
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()

    private fun newPage(title: String, back: (() -> Unit)? = null) {
        page = TerminalPage(this)
        page.header(title, back)
        setContentView(page)
    }

    private fun render() {
        resetAuth()
        loginVisible = false
        val name = repo
        if (name == null) {
            newPage(getString(R.string.app_name))
            page.tabs(listOf("发现", "搜索", "我的"), selected, ::select)
        } else {
            newPage(name, ::onBackPressed)
            page.tabs(listOf("概览", "Issue", "PR"), selected, ::select)
        }
        when {
            name != null -> repository(name)
            home == 2 -> account()
            home == 1 -> search()
            else -> {
                if (!page.round) page.section("Android 热门仓库")
                fetch("/search/repositories?q=topic:android&sort=stars&per_page=10")
            }
        }
    }

    private fun repository(name: String) {
        if (tab == 0) {
            val saved = favorites.contains(name)
            page.button(if (saved) "★  取消收藏" else "☆  收藏到手表", primary = !saved) {
                val edit = favorites.edit()
                if (saved) edit.remove(name) else edit.putBoolean(name, true)
                edit.apply()
                render()
            }
            fetch("/repos/$name")
        } else {
            val type = if (tab == 1) "issue" else "pr"
            fetch("/search/issues?q=repo:$name+is:open+is:$type&sort=updated&per_page=10")
        }
    }

    private fun search() {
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
        if (query.isNotEmpty()) fetch("/search/repositories?per_page=10&q=" + query.formEncoded())
    }

    // Ignore callbacks from a page the user has already left.
    private fun update(id: Int, action: () -> Unit) {
        runOnUiThread { if (version == id) action() }
    }

    private fun fetch(path: String) {
        val id = version
        val token = session.token
        val status = page.loading("加载中…")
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
                            select(2)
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
        page.card(title, meta = "$author · 点击阅读", icon = icon) {
            AlertDialog.Builder(this).setTitle(title).setMessage(body).setPositiveButton("关闭", null).show()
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
            page.card(name, description, stats) { open(name) }
        }
    }

    private fun account() {
        if (session.token.isNotEmpty()) {
            val caption = if (session.persistent) "已登录 · 点击查看公开仓库" else "临时登录 · 查看公开仓库"
            page.card("@" + session.login, caption, icon = R.drawable.ic_user) {
                query = "user:" + session.login + " is:public"
                select(1)
            }
            page.card("退出登录", "清除此设备的登录凭据", icon = R.drawable.ic_exit) {
                session.clear()
                render()
            }
        } else {
            page.card("设备码登录", "使用手机授权", icon = R.drawable.ic_device) { loginForm(true) }
            page.card("令牌登录", "使用个人访问令牌", icon = R.drawable.ic_key) { loginForm(false) }
        }
        val keys = favorites.all.keys
        page.section("本地收藏 · ${keys.size}")
        for (name in keys) page.card(name, icon = R.drawable.ic_star) { open(name) }
        if (keys.isEmpty()) page.message("在仓库概览页添加收藏")
    }

    private fun resetAuth() {
        version++
        auth?.cancel(true)
        auth = null
        window.clearFlags(FLAG_SECURE or FLAG_KEEP_SCREEN_ON)
    }

    private fun loginForm(device: Boolean) {
        resetAuth()
        window.addFlags(FLAG_SECURE)
        loginVisible = true
        newPage(if (device) "设备码登录" else "令牌登录", ::render)
        val configured = getString(R.string.oauth_client_id)
        if (device && configured != "unset") {
            startLogin(true, configured)
            return
        }
        val prompt = if (device) "输入已开启设备流的 OAuth App Client ID" else "仅使用限公开读取的令牌，请勿输入密码"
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
            startLogin(device, value)
        }
    }

    private fun startLogin(device: Boolean, value: String) {
        val id = version
        newPage("登录", ::render)
        page.loading("正在连接 GitHub…")
        page.button("取消", action = ::render)
        auth = pool.submit {
            try {
                val token = if (device) {
                    DeviceLogin().authorize(value, { id == version }) { code ->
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
                    page.button("重试", primary = true) { loginForm(device) }
                    page.button("返回我的", action = ::render)
                }
            }
        }
    }

    private fun showCode(code: String) {
        newPage("设备码登录", ::render)
        window.addFlags(FLAG_KEEP_SCREEN_ON)
        page.message("手机访问")
        page.message("github.com/login/device", highlight = true)
        page.code(code)
        page.message("核对应用名称并授权\n等待中，请保留此页", 12)
        page.button("取消", action = ::render)
    }
}
