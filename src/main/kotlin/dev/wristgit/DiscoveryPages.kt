package dev.wristgit

/** State belongs to one active discovery page. GitHub search exposes at most 1000 results. */
internal class DiscoveryPages(private val limit: Int) {
    private val seen = mutableSetOf<String>()
    var next = 1
        private set
    var loading = false
        private set
    var hasMore = true
        private set
    var failed = false
        private set

    /**
     * Start a page load. A refresh starts again at page 1 but keeps the current
     * results and deduplication state until [accept] succeeds, so a failed
     * refresh can keep showing what was already loaded.
     */
    fun begin(refresh: Boolean = false): Int? {
        if (loading) return null
        if (!refresh && !hasMore) return null
        loading = true
        failed = false
        return if (refresh) 1 else next
    }

    fun accept(names: List<String>, received: Int, total: Int, refresh: Boolean = false): List<Boolean> {
        if (refresh) {
            seen.clear()
            next = 1
        }
        val unique = names.map { it.isNotBlank() && seen.add(it) }
        hasMore = received == limit && next * limit < minOf(total.coerceAtLeast(0), 1000)
        next++
        loading = false
        return unique
    }

    fun fail() {
        loading = false
        failed = true
    }
}
