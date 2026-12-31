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
        Option(key, title, default, true to str(R.string.s_0448), false to str(R.string.s_0119))

    val palette = Option("palette", str(R.string.s_0449), Palette.MINT,
        Palette.GITHUB_LIGHT to str(R.string.s_0450),
        Palette.GITHUB to str(R.string.s_0451),
        Palette.PINK to str(R.string.s_0452), Palette.MINT to str(R.string.s_0453), Palette.BLUE to str(R.string.s_0454),
        Palette.LILAC to str(R.string.s_0455), Palette.AMBER to str(R.string.s_0456))
    val font = Option("font", str(R.string.s_0457), 100, 90 to str(R.string.s_0458), 100 to str(R.string.s_0459), 115 to str(R.string.s_0460), 130 to str(R.string.s_0461))
    val compact = flag("compact", str(R.string.s_0462), false)
    val clock = Option("clock", str(R.string.s_0463), "system",
        "system" to str(R.string.s_0464), "12" to str(R.string.s_0465), "24" to str(R.string.s_0466), "off" to str(R.string.s_0467))
    val curve = flag("curve", str(R.string.s_0468))
    val start = Option("start", str(R.string.s_0469), 0, 0 to str(R.string.s_0317), 1 to str(R.string.s_0101), 2 to str(R.string.s_0318))
    val swipe = flag("swipe", str(R.string.s_0470))
    val animation = Option("animation", str(R.string.s_0471), 100,
        0 to str(R.string.s_0119), 60 to str(R.string.s_0472), 100 to str(R.string.s_0459), 150 to str(R.string.s_0473))
    val haptics = flag("haptics", str(R.string.s_0474), false)
    val rotary = Option("rotary", str(R.string.s_0475), 42, 24 to str(R.string.s_0476), 42 to str(R.string.s_0459), 72 to str(R.string.s_0472))
    val topic = Option("topic", str(R.string.s_0477), "android",
        "android" to str(R.string.topic_android), "wear-os" to str(R.string.topic_wear_os),
        "kotlin" to str(R.string.topic_kotlin), "rust" to str(R.string.topic_rust),
        "linux" to str(R.string.topic_linux), "flutter" to str(R.string.topic_flutter),
        "machine-learning" to str(R.string.s_0478), "open-source" to str(R.string.s_0479))
    val discoverSort = Option("discoverSort", str(R.string.s_0480), "stars",
        "stars" to str(R.string.s_0481), "updated" to str(R.string.s_0482), "forks" to str(R.string.s_0483))
    val searchSort = Option("searchSort", str(R.string.s_0484), "best",
        "best" to str(R.string.s_0485), "stars" to str(R.string.s_0481), "updated" to str(R.string.s_0482), "forks" to str(R.string.s_0483))
    val limit = Option("limit", str(R.string.s_0486), 10, 5 to str(R.string.s_0487), 10 to str(R.string.s_0488), 20 to str(R.string.s_0489), 30 to str(R.string.s_0490))
    val descriptions = flag("descriptions", str(R.string.s_0491))
    val stats = flag("stats", str(R.string.s_0492))
    val issueState = Option("issueState", str(R.string.s_0493), "open",
        "open" to str(R.string.s_0494), "closed" to str(R.string.s_0495), "all" to str(R.string.s_0496))
    val issueSort = Option("issueSort", str(R.string.s_0497), "updated",
        "updated" to str(R.string.s_0482), "created" to str(R.string.s_0498), "comments" to str(R.string.s_0499))
    val readerSize = Option("readerSize", str(R.string.s_0500), 16,
        13 to str(R.string.s_0458), 16 to str(R.string.s_0459), 19 to str(R.string.s_0460), 22 to str(R.string.s_0461))
    val acceleration = flag("acceleration", str(R.string.s_0501), false)
    val secure = flag("secure", str(R.string.s_0502), false)
    val keepCode = flag("keepCode", str(R.string.s_0503))
    val confirmLogout = flag("confirmLogout", str(R.string.s_0504), true)
}

internal fun switchedPalette(current: Palette, previousDark: String?): Palette {
    if (current != Palette.GITHUB_LIGHT) return Palette.GITHUB_LIGHT
    return Options.palette.resolve(previousDark).takeUnless { it == Palette.GITHUB_LIGHT } ?: Options.palette.default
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
            str(R.string.s_0505)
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
