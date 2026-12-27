package dev.wristgit

internal enum class Route { DIRECT, RELAY }

/**
 * Remembers, per GitHub host, whether a direct connection recently failed. While acceleration
 * is enabled the app prefers direct connections and only switches to the relay after a
 * transport failure, then retries direct once the cooldown has elapsed. Mutating requests use
 * only the preferred route so a failed write is never replayed on the other route.
 */
internal class RouteHealth(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val cooldown: Long = 60_000L
) {
    private val directFailedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun directUsable(host: String, now: Long = clock()): Boolean {
        val failedAt = directFailedAt[host] ?: return true
        return now - failedAt >= cooldown
    }

    fun plan(host: String, retryable: Boolean, now: Long = clock()): List<Route> {
        val order = if (directUsable(host, now)) listOf(Route.DIRECT, Route.RELAY)
        else listOf(Route.RELAY, Route.DIRECT)
        return if (retryable) order else order.take(1)
    }

    fun record(host: String, route: Route, success: Boolean, now: Long = clock()) {
        if (route != Route.DIRECT) return
        if (success) directFailedAt.remove(host) else directFailedAt[host] = now
    }

    fun reset() = directFailedAt.clear()
}
