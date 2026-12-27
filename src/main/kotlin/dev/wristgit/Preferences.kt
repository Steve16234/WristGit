package dev.wristgit

import android.content.Context

/** Store stable values, so changing a label or reordering the choices preserves the selection. */
internal class Option<T : Any>(
    val key: String,
    val title: String,
    val default: T,
    vararg choices: Pair<T, String>
) {
    val items = choices.toList()
    fun resolve(stored: String?) = items.firstOrNull { it.first.toString() == stored }?.first ?: default
    fun label(value: T) = items.first { it.first == value }.second
}

internal enum class Palette(val accent: Int, val light: Int) {
    GITHUB_LIGHT(0xff1f883d.toInt(), 0xff0969da.toInt()),
    GITHUB(0xff3fb950.toInt(), 0xff7ee787.toInt()),
    PINK(0xffff6699.toInt(), 0xffffb3ca.toInt()),
    MINT(0xff71e5ae.toInt(), 0xffb3f5d6.toInt()),
    BLUE(0xff77baff.toInt(), 0xffb7dcff.toInt()),
    LILAC(0xffbc9bff.toInt(), 0xffe0caff.toInt()),
    AMBER(0xffffb95c.toInt(), 0xffffdc9d.toInt())
}

internal object Options {
    private fun flag(key: String, title: String, default: Boolean = true) =
        Option(key, title, default, true to "开启", false to "关闭")

    val palette = Option("palette", "主题色", Palette.GITHUB_LIGHT,
        Palette.GITHUB_LIGHT to "GitHub 浅色",
        Palette.GITHUB to "GitHub 黑绿",
        Palette.PINK to "终端粉", Palette.MINT to "薄荷绿", Palette.BLUE to "晴空蓝",
        Palette.LILAC to "丁香紫", Palette.AMBER to "琥珀橙")
    val font = Option("font", "界面字号", 100, 90 to "小", 100 to "标准", 115 to "大", 130 to "特大")
    val compact = flag("compact", "紧凑卡片", false)
    val clock = Option("clock", "标题栏时钟", "system",
        "system" to "跟随系统", "12" to "12 小时", "24" to "24 小时", "off" to "隐藏")
    val curve = flag("curve", "圆屏边缘缩放")
    val start = Option("start", "启动页面", 0, 0 to "发现", 1 to "搜索", 2 to "我的")
    val swipe = flag("swipe", "左右滑动翻页")
    val animation = Option("animation", "翻页动画", 100,
        0 to "关闭", 60 to "快速", 100 to "标准", 150 to "舒缓")
    val haptics = flag("haptics", "点击振动", false)
    val rotary = Option("rotary", "表冠滚动", 42, 24 to "精细", 42 to "标准", 72 to "快速")
    val topic = Option("topic", "发现主题", "android",
        "android" to "Android", "wear-os" to "Wear OS", "kotlin" to "Kotlin",
        "rust" to "Rust", "linux" to "Linux", "flutter" to "Flutter",
        "machine-learning" to "机器学习", "open-source" to "开源项目")
    val discoverSort = Option("discoverSort", "发现排序", "stars",
        "stars" to "星标最多", "updated" to "最近更新", "forks" to "Fork 最多")
    val searchSort = Option("searchSort", "搜索排序", "best",
        "best" to "最佳匹配", "stars" to "星标最多", "updated" to "最近更新", "forks" to "Fork 最多")
    val limit = Option("limit", "每次加载", 10, 5 to "5 条", 10 to "10 条", 20 to "20 条", 30 to "30 条")
    val descriptions = flag("descriptions", "列表显示简介")
    val stats = flag("stats", "列表显示统计")
    val issueState = Option("issueState", "条目状态", "open",
        "open" to "仅开放", "closed" to "仅关闭", "all" to "全部")
    val issueSort = Option("issueSort", "条目排序", "updated",
        "updated" to "最近更新", "created" to "最新创建", "comments" to "评论最多")
    val readerSize = Option("readerSize", "正文字号", 16,
        13 to "小", 16 to "标准", 19 to "大", 22 to "特大")
    val acceleration = flag("acceleration", "使用 GitHub 加速线路", false)
    val secure = flag("secure", "全局禁止截屏", false)
    val keepCode = flag("keepCode", "设备码页面常亮")
    val confirmLogout = flag("confirmLogout", "退出登录前确认", true)
}

internal fun switchedPalette(current: Palette, previousDark: String?): Palette {
    if (current != Palette.GITHUB_LIGHT) return Palette.GITHUB_LIGHT
    return Options.palette.resolve(previousDark).takeUnless { it == Palette.GITHUB_LIGHT } ?: Palette.GITHUB
}

internal class Preferences(private val context: Context) {
    private val store = context.getSharedPreferences("preferences", Context.MODE_PRIVATE)
    private val relaySecret by lazy {
        Session(context.getSharedPreferences("relay-secret", Context.MODE_PRIVATE), "WristGit.relay")
    }

    /** Stored destination for the user's own relay. The built-in line does not use these keys. */
    fun relayAddress() = store.getString("relay.address", "").orEmpty()
    fun relayFingerprint() = store.getString("relay.fingerprint", "").orEmpty()
    private fun relayIdentity(config: RelayConfig) = config.address + "|" + config.fingerprint
    fun customRelayConfig(): RelayConfig? = runCatching {
        val config = RelayConfig.parse(relayAddress(), relayFingerprint(), relaySecret.token)
        // A crash between credential storage and preferences must never send a
        // newly entered token to the old, separately stored relay destination.
        require(relaySecret.login == relayIdentity(config))
        config
    }.getOrNull()

    fun relaySource(): RelaySource =
        RelaySource.fromStored(store.getString("relay.source", null), customRelayConfig() != null)

    fun setRelaySource(source: RelaySource) {
        store.edit().putString("relay.source", source.key).apply()
    }

    fun builtInRelayConfig(): RelayConfig? =
        BuiltInRelay.config(context.getString(R.string.builtin_relay_token))

    fun relayConfig(): RelayConfig? = when (relaySource()) {
        RelaySource.BUILT_IN -> builtInRelayConfig()
        RelaySource.CUSTOM -> customRelayConfig()
    }

    fun saveRelay(address: String, fingerprint: String, token: String): RelayConfig {
        val old = customRelayConfig()
        val config = RelayConfig.parse(address, fingerprint, token.ifBlank { old?.token.orEmpty() })
        require(token.isNotBlank() || (old != null && config.sameDestination(old))) {
            "更换线路地址或证书时必须重新输入访问令牌"
        }
        relaySecret.save(relayIdentity(config), config.token)
        store.edit().putString("relay.address", config.address)
            .putString("relay.fingerprint", config.fingerprint)
            .putString("relay.source", RelaySource.CUSTOM.key).apply()
        return config
    }

    fun relayPersistent() = relaySource() == RelaySource.BUILT_IN || relaySecret.persistent

    operator fun <T : Any> get(option: Option<T>): T =
        option.resolve(store.getString(option.key, null))

    operator fun <T : Any> set(option: Option<T>, value: T) {
        require(option.items.any { it.first == value })
        val edit = store.edit()
        if (option == Options.palette && value is Palette) {
            val dark: Palette = if (value == Palette.GITHUB_LIGHT) get(Options.palette) else value
            if (dark != Palette.GITHUB_LIGHT) edit.putString("lastDarkPalette", dark.name)
        }
        edit.putString(option.key, value.toString()).apply()
    }

    fun toggleDarkMode() {
        val current = get(Options.palette)
        this[Options.palette] = switchedPalette(current, store.getString("lastDarkPalette", null))
    }

    fun <T : Any> label(option: Option<T>) = option.label(get(option))

    fun reset() {
        store.edit().clear().apply()
        relaySecret.clear()
    }

    /** Release version the user asked not to be reminded about on startup. */
    fun skippedUpdate(): String = store.getString("update.skip", "").orEmpty()

    fun skipUpdate(version: String) {
        store.edit().putString("update.skip", version).apply()
    }

    fun queries() = Queries(
        get(Options.topic), get(Options.discoverSort), get(Options.searchSort),
        get(Options.limit), get(Options.issueState), get(Options.issueSort)
    )
}
