package dev.wristgit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class WeightedLruCacheTest {
    companion object {
        init { TestTexts.install() }
    }

    private fun cache(max: Int) = WeightedLruCache<String, String>(max) { it.length }

    @Test
    fun evictsLeastRecentlyUsedEntries() {
        val cache = cache(10)
        cache.put("a", "1234")
        cache.put("b", "5678")
        assertSame("1234", cache.get("a"))
        cache.put("c", "90")
        cache.put("d", "xyz")
        // b was the least recently used, while a was touched by get().
        assertNull(cache.get("b"))
        assertEquals("1234", cache.get("a"))
        assertEquals("90", cache.get("c"))
        assertEquals("xyz", cache.get("d"))
    }

    @Test
    fun replacingKeyUpdatesWeightAndRecency() {
        val cache = cache(10)
        cache.put("a", "1234")
        cache.put("b", "5678")
        cache.put("a", "123456")
        // b is still the oldest entry and now the only eviction candidate.
        cache.put("c", "90")
        assertNull(cache.get("b"))
        assertEquals("123456", cache.get("a"))
        assertEquals("90", cache.get("c"))
    }

    @Test
    fun oversizedValuesAreNotCached() {
        val cache = cache(10)
        cache.put("a", "1234")
        cache.put("big", "12345678901")
        assertNull(cache.get("big"))
        assertEquals("1234", cache.get("a"))
    }

    @Test
    fun clearRemovesEverything() {
        val cache = cache(10)
        cache.put("a", "1234")
        cache.clear()
        assertNull(cache.get("a"))
        cache.put("b", "567890")
        assertEquals("567890", cache.get("b"))
    }
}
