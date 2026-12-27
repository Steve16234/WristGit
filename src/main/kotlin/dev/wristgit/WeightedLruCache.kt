package dev.wristgit

/**
 * Bounded least-recently-used cache weighted by value size. Accessing an entry marks it as
 * recently used; least-recently-used entries are removed while the total weight exceeds
 * [maxBytes]. Values larger than [maxBytes] are never stored.
 */
internal class WeightedLruCache<K, V>(private val maxBytes: Int, private val weigh: (V) -> Int) {
    private val entries = LinkedHashMap<K, V>(0, 0.75f, true)
    private var total = 0

    init {
        require(maxBytes > 0)
    }

    @Synchronized
    fun get(key: K): V? = entries[key]

    @Synchronized
    fun put(key: K, value: V) {
        val weight = weigh(value).coerceAtLeast(0)
        entries.remove(key)?.let { total -= weigh(it) }
        if (weight > maxBytes) return
        entries[key] = value
        total += weight
        val iterator = entries.entries.iterator()
        while (total > maxBytes && iterator.hasNext()) {
            val oldest = iterator.next()
            total -= weigh(oldest.value)
            iterator.remove()
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        total = 0
    }
}
