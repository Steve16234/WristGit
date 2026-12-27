package dev.wristgit

import android.content.SharedPreferences
import android.os.Build
import android.app.Activity
import android.text.InputType
import android.widget.EditText
import java.util.concurrent.Executor
import android.widget.Toast

/** Each screen is rebuilt on return so a new palette or text size applies to its parent too. */
internal class SettingsScreen(
    private val pager: SwipePager,
    private val prefs: Preferences,
    private val favorites: SharedPreferences,
    private val applyChanges: () -> Unit,
    private val executor: Executor,
    private val account: () -> Slide,
    private val checkUpdates: () -> Unit = {}
) {
    private class Screen(val title: String, val content: TerminalPage.() -> Unit) {
        var scroll = 0
    }

    private val context = pager.context
    private val stack = mutableListOf<Screen>()
    private lateinit var visible: TerminalPage

    fun open() = push("设置") {
        darkModeSwitch {
            applyChanges()
            refresh()
        }
        setting("外观与显示", icon = R.drawable.ic_palette) { appearance() }
        setting("操作与启动", icon = R.drawable.ic_gesture) { interaction() }
        val source = prefs.relaySource()
        val builtInMissing = source == RelaySource.BUILT_IN && prefs.builtInRelayConfig() == null
        setting("GitHub 加速线路",
            (if (builtInMissing) "内置线路未配置" else source.label) + " · " + if (prefs[Options.acceleration]) "已开启" else "已关闭",
            icon = R.drawable.ic_repo) { network() }
        setting("仓库与搜索", icon = R.drawable.ic_repo) { browsing() }
        setting("Issue 与 PR", icon = R.drawable.ic_issue) { issues() }
        setting("隐私与数据", icon = R.drawable.ic_lock) { privacy() }
        setting("关于", icon = R.drawable.ic_info) { about() }
    }

    private fun push(title: String, content: TerminalPage.() -> Unit) {
        stack.lastOrNull()?.scroll = visible.body.scrollY
        val screen = Screen(title, content)
        pager.slideTo(1, build(screen) { stack.add(screen) })
    }

    private fun build(screen: Screen, activate: () -> Unit): Slide {
        val target = TerminalPage(context)
        target.header(screen.title, ::back)
        screen.content(target)
        if (screen.scroll > 0) target.post { target.body.scrollTo(0, screen.scroll) }
        return Slide(target) {
            activate()
            visible = target
        }
    }

    fun previous(): Slide {
        if (stack.size <= 1) return account()
        return build(stack[stack.lastIndex - 1]) { stack.removeAt(stack.lastIndex) }
    }

    fun back() = pager.slideTo(-1, previous())

    private fun refresh() {
        val screen = stack.last()
        screen.scroll = visible.body.scrollY
        val replacement = build(screen) {}
        pager.show(replacement.view)
        replacement.activate()
    }

    private fun TerminalPage.toggle(option: Option<Boolean>) {
        val enabled = prefs[option]
        setting(option.title, checked = enabled) {
            prefs[option] = !enabled
            applyChanges()
            refresh()
        }
    }

    private fun <T : Any> TerminalPage.choice(option: Option<T>) {
        val current = prefs[option]
        setting(option.title, option.label(current), swatch = (current as? Palette)?.accent) {
            push(option.title) {
                for ((value, label) in option.items) {
                    setting(label, selected = value == current, swatch = (value as? Palette)?.accent) {
                        prefs[option] = value
                        applyChanges()
                        back()
                    }
                }
            }
        }
    }

    private fun appearance() = push("外观与显示") {
        choice(Options.palette)
        choice(Options.font)
        choice(Options.clock)
        toggle(Options.compact)
        if (round) toggle(Options.curve)
    }

    private fun interaction() = push("操作与启动") {
        choice(Options.start)
        choice(Options.animation)
        toggle(Options.swipe)
        toggle(Options.haptics)
        if (Build.VERSION.SDK_INT >= 26) choice(Options.rotary)
        message("关闭滑动后仍可点标签切页，点标题返回。启动页面在下次打开时生效。", 12)
    }

    private fun network() = push("GitHub 加速线路") {
        val enabled = prefs[Options.acceleration]
        val source = prefs.relaySource()
        val config = prefs.relayConfig()
        val customAddress = prefs.relayAddress().takeIf { it.isNotBlank() }
        setting("使用加速线路", checked = enabled) {
            if (enabled) {
                prefs[Options.acceleration] = false
                applyChanges()
                refresh()
            } else if (config == null) {
                if (source == RelaySource.CUSTOM) editRelay()
                else {
                    Toast.makeText(context, "此构建未配置内置线路，请选择自定义线路", Toast.LENGTH_LONG).show()
                    refresh()
                }
            } else {
                prefs[Options.acceleration] = true
                applyChanges()
                refresh()
            }
        }
        setting("当前线路", source.label, icon = R.drawable.ic_repo) {
            push("选择加速线路") {
                val selected = prefs.relaySource()
                val builtIn = prefs.builtInRelayConfig()
                setting("内置线路", if (builtIn != null) "无需配置 · ${BuiltInRelay.ADDRESS}" else "此构建未配置访问令牌", selected = selected == RelaySource.BUILT_IN) {
                    prefs.setRelaySource(RelaySource.BUILT_IN)
                    if (prefs.relayConfig() == null) prefs[Options.acceleration] = false
                    applyChanges()
                    back()
                }
                setting("自定义线路", customAddress ?: "使用自己的服务器", selected = selected == RelaySource.CUSTOM) {
                    prefs.setRelaySource(RelaySource.CUSTOM)
                    if (prefs.relayConfig() == null) prefs[Options.acceleration] = false
                    applyChanges()
                    back()
                }
                message("切换线路不会删除已保存的自定义配置。", 12)
            }
        }
        setting("配置自定义线路", customAddress ?: "未配置", icon = R.drawable.ic_key) {
            editRelay()
        }
        if (config == null) message(
            if (source == RelaySource.BUILT_IN) "此构建未配置内置线路；请选择自定义线路。"
            else "自定义线路配置不完整；请重新配置或切换内置线路。", 12)
        if (config != null) {
            val label = if (source == RelaySource.BUILT_IN) "内置线路" else "自定义线路"
            val status = message("尚未测试", 12) as android.widget.TextView
            lateinit var test: android.widget.TextView
            test = button("测试$label（不传登录凭据）") {
                test.isEnabled = false
                test.text = "正在测试$label…"
                status.text = "正在连接 GitHub…"
                executor.execute {
                    val result = runCatching { GitHub.testRelay(config) }
                    val activity = context as Activity
                    activity.runOnUiThread {
                        if (!test.isAttachedToWindow || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        test.isEnabled = true
                        test.text = "测试$label（不传登录凭据）"
                        status.text = result.fold(
                            { "已连接 GitHub · ${it}ms" },
                            { userMessage(it) }
                        )
                    }
                }
            }
        }
        message(if (source == RelaySource.BUILT_IN && config == null)
            "此构建未配置内置线路，自定义线路仍可使用。线路失败不会自动切回直连。"
            else "内置线路无需填写参数，开启即可使用；也可以切换到自己的服务器。线路失败不会自动切回直连。", 12)
        if (source == RelaySource.CUSTOM && config != null && !prefs.relayPersistent()) message("设备不支持加密保存访问令牌，重启应用后需重新输入。", 12)
    }

    private fun editRelay() = push("配置自定义线路") {
        fun field(label: String, initial: String, secret: Boolean = false): EditText {
            val editor = EditText(context).apply {
                hint = label
                textSize = 12f
                setSingleLine()
                isSaveEnabled = !secret
                inputType = InputType.TYPE_CLASS_TEXT or
                    if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI
                setText(initial)
            }
            input(editor)
            return editor
        }
        section("TLS 线路地址")
        val address = field("服务器:端口", prefs.relayAddress())
        section("证书 SHA-256 指纹")
        val pin = field("64 位十六进制指纹", prefs.relayFingerprint())
        section("访问令牌")
        val old = prefs.customRelayConfig()
        val token = field(if (old != null) "留空保留原令牌" else "64 位访问令牌", "", secret = true)
        message("仅填写自己信任的服务端配置。更换地址或指纹需要重新输入令牌。保存后会切换到自定义线路并开启。", 12)
        button("保存并开启", primary = true) {
            try {
                prefs.saveRelay(address.text.toString(), pin.text.toString(), token.text.toString())
                token.setText("")
                prefs[Options.acceleration] = true
                applyChanges()
                (context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as
                    android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(token.windowToken, 0)
                back()
            } catch (e: IllegalArgumentException) {
                Toast.makeText(context, e.message ?: "线路配置无效", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun browsing() = push("仓库与搜索") {
        choice(Options.topic)
        choice(Options.discoverSort)
        choice(Options.searchSort)
        choice(Options.limit)
        toggle(Options.descriptions)
        toggle(Options.stats)
        message("加载条数也适用于 Issue 和 PR。仓库概览始终显示完整信息。", 12)
    }

    private fun issues() = push("Issue 与 PR") {
        choice(Options.issueState)
        choice(Options.issueSort)
        choice(Options.readerSize)
        section("正文预览")
        reader("这是一段示例文字。\nFix #42 · Android", prefs[Options.readerSize])
    }

    private fun privacy() = push("隐私与数据") {
        toggle(Options.secure)
        toggle(Options.keepCode)
        toggle(Options.confirmLogout)
        message("登录页始终禁止截屏。设备码常亮仅在等待授权时生效。", 12)
        section("本机数据")
        val count = favorites.all.size
        if (count > 0) {
            setting("清空收藏", "共 $count 个仓库") {
                confirm("清空收藏", "将移除本机所有账号共用的 $count 个收藏，无法撤销。") {
                    favorites.edit().clear().apply()
                }
            }
        } else {
            card("本地收藏", "暂无收藏")
        }
        setting("恢复默认设置") {
            confirm("恢复默认设置", "偏好将恢复默认值，并清除自定义加速线路配置与访问令牌。保留登录状态和本地收藏。") {
                prefs.reset()
                applyChanges()
            }
        }
    }

    private fun confirm(title: String, prompt: String, action: () -> Unit) = push(title) {
        message(prompt)
        button("取消", primary = true, action = ::back)
        button("确认$title") {
            action()
            Toast.makeText(context, "操作完成", Toast.LENGTH_SHORT).show()
            back()
        }
    }

    private fun about() = push("关于") {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        card(context.getString(R.string.app_name), "版本 $version", icon = R.drawable.ic_watch)
        button("检查更新", primary = true) { checkUpdates() }
        message("启动时会自动检查 GitHub 最新发行版；有新版本可在此下载并安装。")
        message("独立第三方 GitHub 客户端。收藏和偏好仅保存在本机。")
        message("Android 6.0 及以上尝试使用系统密钥库加密登录凭据，不支持时仅在内存中保留。", 12)
    }
}
