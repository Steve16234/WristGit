package dev.wristgit

/**
 * Relay shipped with WristGit. The address and certificate pin are public.
 * The access token is injected at build time from WRISTGIT_BUILTIN_RELAY_TOKEN
 * and is never committed. A token in an APK can still be extracted; the relay
 * applies per-IP limits to reduce abuse of the shared token.
 */
internal object BuiltInRelay {
    const val ADDRESS = "154.222.27.191:14312"
    private const val FINGERPRINT = "1a84d774f76ba1ce728c60314eb8dea6008a1a7cb15cff7d939b515418165b20"
    private val tokenPattern = Regex("[0-9a-f]{64}")

    /** Returns null when this build did not inject a token. Never logs the token. */
    fun config(token: String): RelayConfig? {
        val value = token.trim().lowercase()
        if (!tokenPattern.matches(value)) return null
        return runCatching { RelayConfig.parse(ADDRESS, FINGERPRINT, value) }.getOrNull()
    }
}
