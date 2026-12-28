package dev.wristgit

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CommunityTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun onlyPublicRepositories() {
        val row = JSONObject().put("full_name", "owner/repo")
        assertNull(publicName(row))
        assertNull(publicName(row.put("private", true)))
        assertEquals("owner/repo", publicName(row.put("private", false)))
        assertNull(publicName(row.put("full_name", "owner/..")))
    }

    @Test fun notificationTargetsStayInRepository() {
        val base = "https://api.github.com/repos/a/b/"
        assertEquals(7 to true, issueTarget(base + "pulls/7", "a/b"))
        assertEquals(2 to false, issueTarget(base + "issues/2", "a/b"))
        for (suffix in listOf("issues/0", "issues/-1", "pulls/1/files", "issues/1?x", "commits/2")) {
            assertNull(issueTarget(base + suffix, "a/b"))
        }
        assertNull(issueTarget(base + "issues/7", "a/c"))
        assertNull(issueTarget("https://example.com/repos/a/b/issues/7", "a/b"))
    }

    @Test fun publicRepositoryDefaults() {
        val payload = newRepository(" demo ", "example")
        assertEquals("demo", payload.getString("name"))
        assertFalse(payload.getBoolean("private"))
        assertTrue(payload.getBoolean("auto_init"))
        for (name in listOf("", "a/b", "..", "a".repeat(101))) {
            assertThrows(IllegalArgumentException::class.java) { newRepository(name, "") }
        }
    }

    @Test fun pullDirectionAndValidation() {
        val payload = pullDraft(" Test ", "dev:fix", "main", "body")
        assertEquals("dev:fix", payload.getString("head"))
        assertEquals("main", payload.getString("base"))
        assertThrows(IllegalArgumentException::class.java) { pullDraft("Test", "main ", "main", "") }
        assertThrows(IllegalArgumentException::class.java) { pullDraft("", "dev", "main", "") }
    }

    @Test fun mergeRequiresReviewedCommit() {
        val sha = "a".repeat(40)
        assertEquals(sha, mergePayload(sha, "squash").getString("sha"))
        assertThrows(IllegalArgumentException::class.java) { mergePayload("", "merge") }
        assertThrows(IllegalArgumentException::class.java) { mergePayload(sha, "force") }
    }
}
