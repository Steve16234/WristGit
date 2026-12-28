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

    fun open() = push(str(R.string.s_0360)) {
        darkModeSwitch {
            applyChanges()
            refresh()
        }
        setting(str(R.string.s_0668), icon = R.drawable.ic_palette) { appearance() }
        setting(str(R.string.s_0669), icon = R.drawable.ic_gesture) { interaction() }
        val source = prefs.relaySource()
        val builtInMissing = source == RelaySource.BUILT_IN && prefs.builtInRelayConfig() == null
        setting(str(R.string.s_0670),
            (if (builtInMissing) str(R.string.s_0671) else source.label) + " · " + if (prefs[Options.acceleration]) str(R.string.s_0672) else str(R.string.s_0174),
            icon = R.drawable.ic_repo) { network() }
        setting(str(R.string.s_0673), icon = R.drawable.ic_repo) { browsing() }
        setting(str(R.string.s_0674), icon = R.drawable.ic_issue) { issues() }
        setting(str(R.string.s_0675), icon = R.drawable.ic_lock) { privacy() }
        setting(str(R.string.s_0676), icon = R.drawable.ic_info) { about() }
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

    private fun appearance() = push(str(R.string.s_0668)) {
        choice(Options.palette)
        choice(Options.font)
        choice(Options.clock)
        toggle(Options.compact)
        if (round) toggle(Options.curve)
    }

    private fun interaction() = push(str(R.string.s_0669)) {
        choice(Options.start)
        choice(Options.animation)
        toggle(Options.swipe)
        toggle(Options.haptics)
        if (Build.VERSION.SDK_INT >= 26) choice(Options.rotary)
        message(str(R.string.s_0677), 12)
    }

    private fun network() = push(str(R.string.s_0670)) {
        val enabled = prefs[Options.acceleration]
        val source = prefs.relaySource()
        val config = prefs.relayConfig()
        val customAddress = prefs.relayAddress().takeIf { it.isNotBlank() }
        setting(str(R.string.s_0678), checked = enabled) {
            if (enabled) {
                prefs[Options.acceleration] = false
                applyChanges()
                refresh()
            } else if (config == null) {
                if (source == RelaySource.CUSTOM) editRelay()
                else {
                    Toast.makeText(context, str(R.string.s_0679), Toast.LENGTH_LONG).show()
                    refresh()
                }
            } else {
                prefs[Options.acceleration] = true
                applyChanges()
                refresh()
            }
        }
        setting(str(R.string.s_0680), source.label, icon = R.drawable.ic_repo) {
            push(str(R.string.s_0681)) {
                val selected = prefs.relaySource()
                val builtIn = prefs.builtInRelayConfig()
                setting(str(R.string.s_0546), if (builtIn != null) str(R.string.s_0682, (BuiltInRelay.ADDRESS)) else str(R.string.s_0683), selected = selected == RelaySource.BUILT_IN) {
                    prefs.setRelaySource(RelaySource.BUILT_IN)
                    if (prefs.relayConfig() == null) prefs[Options.acceleration] = false
                    applyChanges()
                    back()
                }
                setting(str(R.string.s_0547), customAddress ?: str(R.string.s_0684), selected = selected == RelaySource.CUSTOM) {
                    prefs.setRelaySource(RelaySource.CUSTOM)
                    if (prefs.relayConfig() == null) prefs[Options.acceleration] = false
                    applyChanges()
                    back()
                }
                message(str(R.string.s_0685), 12)
            }
        }
        setting(str(R.string.s_0686), customAddress ?: str(R.string.s_0687), icon = R.drawable.ic_key) {
            editRelay()
        }
        if (config == null) message(
            if (source == RelaySource.BUILT_IN) str(R.string.s_0688)
            else str(R.string.s_0689), 12)
        if (config != null) {
            val label = if (source == RelaySource.BUILT_IN) str(R.string.s_0546) else str(R.string.s_0547)
            val status = message(str(R.string.s_0690), 12) as android.widget.TextView
            lateinit var test: android.widget.TextView
            test = button(str(R.string.s_0691, label)) {
                test.isEnabled = false
                test.text = str(R.string.s_0692, label)
                status.text = str(R.string.s_0410)
                executor.execute {
                    val result = runCatching { GitHub.testRelay(config) }
                    val activity = context as Activity
                    activity.runOnUiThread {
                        if (!test.isAttachedToWindow || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        test.isEnabled = true
                        test.text = str(R.string.s_0691, label)
                        status.text = result.fold(
                            { str(R.string.s_0693, (it)) },
                            { userMessage(it) }
                        )
                    }
                }
            }
        }
        message(if (source == RelaySource.BUILT_IN && config == null)
            str(R.string.s_0694)
            else str(R.string.s_0695), 12)
        if (source == RelaySource.CUSTOM && config != null && !prefs.relayPersistent()) message(str(R.string.s_0696), 12)
    }

    private fun editRelay() = push(str(R.string.s_0686)) {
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
        section(str(R.string.s_0697))
        val address = field(str(R.string.s_0698), prefs.relayAddress())
        section(str(R.string.s_0699))
        val pin = field(str(R.string.s_0700), prefs.relayFingerprint())
        section(str(R.string.s_0701))
        val old = prefs.customRelayConfig()
        val token = field(if (old != null) str(R.string.s_0702) else str(R.string.s_0703), "", secret = true)
        message(str(R.string.s_0704), 12)
        button(str(R.string.s_0705), primary = true) {
            try {
                prefs.saveRelay(address.text.toString(), pin.text.toString(), token.text.toString())
                token.setText("")
                prefs[Options.acceleration] = true
                applyChanges()
                (context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as
                    android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(token.windowToken, 0)
                back()
            } catch (e: IllegalArgumentException) {
                Toast.makeText(context, e.message ?: str(R.string.s_0706), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun browsing() = push(str(R.string.s_0673)) {
        choice(Options.topic)
        choice(Options.discoverSort)
        choice(Options.searchSort)
        choice(Options.limit)
        toggle(Options.descriptions)
        toggle(Options.stats)
        message(str(R.string.s_0707), 12)
    }

    private fun issues() = push(str(R.string.s_0674)) {
        choice(Options.issueState)
        choice(Options.issueSort)
        choice(Options.readerSize)
        section(str(R.string.s_0708))
        reader(str(R.string.s_0709), prefs[Options.readerSize])
    }

    private fun privacy() = push(str(R.string.s_0675)) {
        toggle(Options.secure)
        toggle(Options.keepCode)
        toggle(Options.confirmLogout)
        message(str(R.string.s_0710), 12)
        section(str(R.string.s_0711))
        val count = favorites.all.size
        if (count > 0) {
            setting(str(R.string.s_0712), str(R.string.s_0365, count)) {
                confirm(str(R.string.s_0712), str(R.string.s_0713, count)) {
                    favorites.edit().clear().apply()
                }
            }
        } else {
            card(str(R.string.s_0355), str(R.string.s_0714))
        }
        setting(str(R.string.s_0715)) {
            confirm(str(R.string.s_0715), str(R.string.s_0716)) {
                prefs.reset()
                applyChanges()
            }
        }
    }

    private fun confirm(title: String, prompt: String, action: () -> Unit) = push(title) {
        message(prompt)
        button(str(R.string.s_0113), primary = true, action = ::back)
        button(str(R.string.s_0717, title)) {
            action()
            Toast.makeText(context, str(R.string.s_0718), Toast.LENGTH_SHORT).show()
            back()
        }
    }

    private fun about() = push(str(R.string.s_0676)) {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        card(context.getString(R.string.app_name), str(R.string.s_0719, version), icon = R.drawable.ic_watch)
        button(str(R.string.s_0720), primary = true) { checkUpdates() }
        message(str(R.string.s_0721))
        message(str(R.string.s_0722))
        message(str(R.string.s_0723), 12)
    }
}
