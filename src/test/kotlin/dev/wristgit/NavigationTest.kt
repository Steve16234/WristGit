package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 回放统一页面栈的入栈、返回、替换与重置语义。 */
class NavigationTest {
    private class Recorder {
        val stack = PageStack<NavPage<String>>()
        val events = mutableListOf<String>()

        fun page(name: String, kind: NavKind, onLeave: () -> Unit = {}): NavPage<String> =
            NavPage(name, { events.add("show:$name") }, kind,
                firstShow = { events.add("first:$name") },
                onLeave = onLeave)

        fun reset(page: NavPage<String>) {
            stack.reset(page)
            page.show()
        }

        fun push(page: NavPage<String>) {
            stack.push(page)
            page.show()
        }

        fun replace(page: NavPage<String>) {
            stack.replaceCurrent(page)
            page.show()
        }

        /** 对应 Navigation.backSlide 的 activate 提交顺序。 */
        fun back(): String? {
            val leaving = stack.current ?: return null
            val target = stack.pop() ?: return null
            leaving.onLeave()
            target.show()
            return stack.current?.view
        }
    }

    @Test fun backReturnsToPreviousPageStepByStep() {
        val r = Recorder()
        val home = r.page("discover", NavKind.HOME)
        val repoA = r.page("owner/A", NavKind.REPO)
        val repoB = r.page("owner/B", NavKind.REPO)
        r.reset(home)
        r.push(repoA)
        r.push(repoB)
        assertEquals("owner/B", r.stack.current?.view)
        assertEquals("owner/A", r.back())
        assertEquals("discover", r.back())
        assertNull(r.back())
        assertEquals("discover", r.stack.current?.view)
        assertEquals(1, r.stack.size)
    }

    @Test fun deepSettingsAndUpdateChainReturnsToOrigin() {
        val r = Recorder()
        val account = r.page("account", NavKind.HOME)
        val settings = r.page("settings", NavKind.SETTINGS)
        val about = r.page("about", NavKind.SETTINGS)
        val update = r.page("update", NavKind.UPDATE)
        r.reset(account)
        r.push(settings)
        r.push(about)
        r.push(update)
        assertEquals("about", r.back())
        assertEquals("settings", r.back())
        assertEquals("account", r.back())
        assertNull(r.back())
    }

    @Test fun loginChainReturnsToPreviousStepAndResetClearsIt() {
        val r = Recorder()
        var cancelled = 0
        val account = r.page("account", NavKind.HOME)
        val form = r.page("loginForm", NavKind.LOGIN, onLeave = { cancelled++ })
        val waiting = r.page("waiting", NavKind.LOGIN, onLeave = { cancelled++ })
        val code = r.page("code", NavKind.LOGIN, onLeave = { cancelled++ })
        r.reset(account)
        r.push(form)
        r.push(waiting)
        r.push(code)
        assertEquals("waiting", r.back())
        assertEquals(1, cancelled)
        assertEquals("loginForm", r.back())
        assertEquals(2, cancelled)
        assertEquals("account", r.back())
        assertEquals(3, cancelled)
        assertNull(r.back())

        r.push(form)
        r.push(waiting)
        r.reset(account)
        assertEquals(1, r.stack.size)
        assertEquals("account", r.stack.current?.view)
    }

    @Test fun tabSwitchAndRefreshKeepStackDepth() {
        val r = Recorder()
        val home = r.page("discover", NavKind.HOME)
        val search = r.page("search", NavKind.HOME)
        val repo = r.page("owner/A", NavKind.REPO)
        r.reset(home)
        r.replace(search)
        assertEquals(1, r.stack.size)
        assertEquals("search", r.stack.current?.view)
        r.push(repo)
        val refreshed = r.page("owner/A", NavKind.REPO)
        r.replace(refreshed)
        assertEquals(2, r.stack.size)
        assertEquals("search", r.back())
        assertNull(r.back())
    }

    @Test fun firstShowRunsOnceAndContainsTracksActiveStack() {
        val r = Recorder()
        val home = r.page("home", NavKind.HOME)
        val browser = r.page("readme", NavKind.BROWSER)
        val old = r.page("old", NavKind.BROWSER)
        r.reset(home)
        r.push(old)
        r.back()
        r.push(browser)
        assertFalse(r.stack.contains { it.view === old.view })
        assertTrue(r.stack.contains { it.view === browser.view })
        assertEquals(listOf("show:home", "first:home", "show:old", "first:old", "show:old",
            "show:readme", "first:readme"), r.events)
        r.replace(browser)
        assertEquals("show:readme", r.events.last())
    }
}
