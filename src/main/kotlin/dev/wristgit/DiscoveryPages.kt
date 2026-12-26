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

    fun begin(refresh: Boolean = false): Int? {
        if (loading) return null
        if (refresh) {
            seen.clear()
            next = 1
            hasMore = true
        }
        if (!hasMore) return null
        loading = true
        failed = false
        return next
    }

    fun accept(names: List<String>, received: Int, total: Int): List<Boolean> {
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
