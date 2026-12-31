package dev.wristgit

import org.junit.Assert.*
import org.junit.Test

class OfflineTest {
    private val day = 86_400_000L
    private val now = System.currentTimeMillis()
    private val key = OfflineKey(OfflineKind.FILE, "a/b", "file.kt", "stable")
    private val draft = OfflineKey(OfflineKind.ISSUE, "a/b")

    @Test fun duplicatesReplaceOnlyMatchingBranchAndExpire() {
        val shelf = OfflineShelf(false)
        val other = key.copy(ref = "next")
        shelf.update(key, OfflineItem(key, "v1", time = now), now)
        shelf.update(other, OfflineItem(other, "branch", time = now), now)
        shelf.update(key, OfflineItem(key, "v2", time = now), now)
        assertEquals(listOf("v2", "branch"), shelf.list(now + day).map { it.text })
        assertTrue(shelf.list(now + 7 * day).isEmpty())
    }

    @Test fun bytesCountAndItemLimitsEvictOldest() {
        val shelf = OfflineShelf(false)
        repeat(60) { index ->
            val k = key.copy(path = index.toString())
            shelf.update(k, OfflineItem(k, "abc"))
        }
        assertEquals(40, shelf.list().size)
        assertEquals("59", shelf.list().first().key.path)
        repeat(6) { index ->
            val k = key.copy(path = "$index.txt")
            shelf.update(k, OfflineItem(k, "中".repeat(80000)))
        }
        assertEquals(4, shelf.list().size)
        assertTrue(shelf.list().sumOf { it.bytes } <= 1024 * 1024)
    }

    @Test fun draftRoundTripAccountIsolationAndExplicitRemoval() {
        val shelf = OfflineShelf(true)
        val comment = OfflineKey(OfflineKind.COMMENT, "a/b", "25")
        shelf.update(draft, OfflineItem(draft, "body", "title"))
        shelf.update(comment, OfflineItem(comment, "reply"))
        val data = shelf.encode("alice")
        val restored = OfflineShelf(true)
        restored.restore("bob", data)
        assertTrue(restored.list().isEmpty())
        val docs = OfflineShelf(false)
        docs.restore("alice", data)
        assertTrue(docs.list().isEmpty())
        restored.restore("alice", data)
        assertEquals(shelf.list(), restored.list())
        restored.update(comment, null)
        assertEquals("title", restored.list().single().title)
        assertTrue(restored.list(now + 31 * day).isEmpty())
    }

    @Test fun oversizedDraftDoesNotEraseSavedWork() {
        val shelf = OfflineShelf(true)
        shelf.update(draft, OfflineItem(draft, "old"))
        shelf.update(draft, OfflineItem(draft, "中".repeat(200000)))
        assertEquals("old", shelf.list().single().text)
    }
}
