package dev.wristgit

/** 页面类别：决定横滑行为与登录态安全标记。 */
internal enum class NavKind { HOME, REPO, BROWSER, SETTINGS, LOGIN, UPDATE }

/** 纯栈逻辑，与 Android View 解耦，便于单测。 */
internal class PageStack<T> {
    private val entries = mutableListOf<T>()
    val size get() = entries.size
    val current get() = entries.lastOrNull()
    val previous get() = entries.getOrNull(entries.lastIndex - 1)

    fun reset(entry: T) {
        entries.clear()
        entries.add(entry)
    }

    fun push(entry: T) {
        entries.add(entry)
    }

    /** 弹出栈顶；栈仅剩根页时返回 null，不销毁根页。 */
    fun pop(): T? = if (entries.size > 1) entries.removeAt(entries.lastIndex) else null

    fun replaceCurrent(entry: T) {
        if (entries.isEmpty()) entries.add(entry) else entries[entries.lastIndex] = entry
    }

    fun contains(predicate: (T) -> Boolean) = entries.any(predicate)
}

/**
 * 页面条目。activate 在每次成为当前页时调用（含从更深页返回），用于同步轻量状态；
 * firstShow 只在首次进入时执行一次，用于加载数据；onLeave 在出栈时清理未完成任务。
 */
internal class NavPage<V : Any>(
    val view: V,
    val activate: () -> Unit,
    val kind: NavKind,
    val firstShow: () -> Unit = {},
    val onLeave: () -> Unit = {}
) {
    private var shown = false

    fun show() {
        activate()
        if (!shown) {
            shown = true
            firstShow()
        }
    }
}

/**
 * 唯一页面历史：所有页面切换与返回都经过这里，保证物理返回键、标题箭头、
 * 页面内返回按钮、右滑返回都回到进入当前页之前的那一页。
 */
internal class Navigation(private val pager: SwipePager) {
    private val stack = PageStack<NavPage<TerminalPage>>()
    val current: NavPage<TerminalPage>? get() = stack.current
    val previous: NavPage<TerminalPage>? get() = stack.previous
    val currentKind: NavKind? get() = current?.kind
    var onChanged: () -> Unit = {}

    fun contains(page: TerminalPage) = stack.contains { it.view === page }

    /** 清空历史并直接显示根页（启动、登录成功、重新登录）。 */
    fun reset(page: NavPage<TerminalPage>) {
        stack.reset(page)
        pager.show(page.view)
        page.show()
        onChanged()
    }

    /** 进入下一级页面。 */
    fun push(page: NavPage<TerminalPage>) = animate(1, page) { stack.push(page) }

    /** 同组标签切换，左右滑动但不改变栈深度。 */
    fun switch(page: NavPage<TerminalPage>, step: Int) = pager.slideTo(step, switchSlide(page, step))

    /** 标签切换的 Slide，供拖动预览与点击提交共用。 */
    fun switchSlide(page: NavPage<TerminalPage>, step: Int): Slide = Slide(page.view) {
        stack.replaceCurrent(page)
        page.show()
        onChanged()
    }

    /** 原地重建当前页（切换主题、设置即时生效）。 */
    fun replace(page: NavPage<TerminalPage>) {
        stack.replaceCurrent(page)
        pager.show(page.view)
        page.show()
        onChanged()
    }

    /** 返回目标页的 Slide；用于拖动预览与点击返回，状态在动画完成时提交。 */
    fun backSlide(): Slide? {
        val target = stack.previous ?: return null
        return Slide(target.view) {
            stack.pop()?.onLeave?.invoke()
            target.show()
            onChanged()
        }
    }

    fun back(): Boolean {
        val target = backSlide() ?: return false
        pager.slideTo(-1, target)
        return true
    }

    private fun animate(step: Int, page: NavPage<TerminalPage>, commit: () -> Unit) {
        pager.slideTo(step, Slide(page.view) {
            commit()
            page.show()
            onChanged()
        })
    }
}
