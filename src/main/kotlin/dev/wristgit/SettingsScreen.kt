package dev.wristgit

import android.content.SharedPreferences
import android.os.Build
import android.widget.Toast

/** Each screen is rebuilt on return so a new palette or text size applies to its parent too. */
internal class SettingsScreen(
    private val pager: SwipePager,
    private val prefs: Preferences,
    private val favorites: SharedPreferences,
    private val applyChanges: () -> Unit,
    private val account: () -> Slide
) {
    private class Screen(val title: String, val content: TerminalPage.() -> Unit) {
        var scroll = 0
    }

    private val context = pager.context
    private val stack = mutableListOf<Screen>()
    private lateinit var visible: TerminalPage

    fun open() = push("设置") {
        setting("外观与显示", icon = R.drawable.ic_palette) { appearance() }
        setting("操作与启动", icon = R.drawable.ic_gesture) { interaction() }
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
            confirm("恢复默认设置", "所有偏好将恢复默认值。保留登录状态和本地收藏。") {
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
        message("独立第三方 GitHub 客户端。收藏和偏好仅保存在本机。")
        message("Android 6.0 及以上尝试使用系统密钥库加密登录凭据，不支持时仅在内存中保留。", 12)
    }
}
