package dev.wristgit

import org.junit.Assert.*
import org.junit.Test

class DiscoveryPagesTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun pagesAdvanceAndIgnoreConcurrentLoads() {
        val pages = DiscoveryPages(5)
        assertEquals(1, pages.begin())
        assertNull(pages.begin())
        assertNull(pages.begin(refresh = true))
        assertEquals(listOf(true, true, true, true, true),
            pages.accept(listOf("a", "b", "c", "d", "e"), 5, 20))
        assertTrue(pages.hasMore)
        assertEquals(2, pages.begin())
        assertEquals(listOf(false, true), pages.accept(listOf("e", "f"), 2, 20))
        assertFalse(pages.hasMore)
        assertNull(pages.begin())
    }

    @Test fun refreshResetsPaginationAndDeduplication() {
        val pages = DiscoveryPages(2)
        pages.begin()
        pages.accept(listOf("a", "b"), 2, 4)
        assertEquals(1, pages.begin(refresh = true))
        assertEquals(listOf(true, true), pages.accept(listOf("a", "b"), 2, 4, refresh = true))
        assertEquals(2, pages.begin())
    }

    @Test fun failedRefreshKeepsLoadedState() {
        val pages = DiscoveryPages(2)
        pages.begin()
        pages.accept(listOf("a", "b"), 2, 4)
        assertEquals(1, pages.begin(refresh = true))
        pages.fail()
        assertTrue(pages.failed)
        assertTrue(pages.hasMore)
        assertEquals(1, pages.begin(refresh = true))
        assertEquals(listOf(true, true), pages.accept(listOf("a", "c"), 2, 4, refresh = true))
        assertEquals(2, pages.begin())
    }

    @Test fun failureRetriesSamePageAndEmptyResultsStopLoading() {
        val pages = DiscoveryPages(5)
        pages.begin()
        pages.accept(listOf("a", "b", "c", "d", "e"), 5, 12)
        assertEquals(2, pages.begin())
        pages.fail()
        assertTrue(pages.failed)
        assertEquals(2, pages.begin())
        assertFalse(pages.failed)
        pages.accept(emptyList(), 0, 12)
        assertFalse(pages.hasMore)
    }

    @Test fun capsGitHubSearchAtOneThousandResults() {
        val pages = DiscoveryPages(30)
        repeat(33) { index ->
            assertEquals(index + 1, pages.begin())
            pages.accept(emptyList(), 30, 50_000)
        }
        assertEquals(34, pages.begin())
        pages.accept(emptyList(), 10, 50_000)
        assertFalse(pages.hasMore)
        assertNull(pages.begin())
    }
}
