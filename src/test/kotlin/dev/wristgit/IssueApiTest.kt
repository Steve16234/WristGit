package dev.wristgit

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IssueApiTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun authenticatedPublicRepoCreatesExactlyOneIssueWithJson() {
        var calls = 0
        val number = publishIssue("owner/project", "token", IssueDraft("  Bug  ", "Hello\n**Markdown**"),
            { path, auth ->
                assertEquals("/repos/owner/project", path)
                assertEquals("token", auth)
                JSONObject().put("private", false).put("has_issues", true)
            },
            { path, auth, json ->
                calls++
                assertEquals("/repos/owner/project/issues", path)
                assertEquals("token", auth)
                assertEquals("Bug", json.getString("title"))
                assertEquals("Hello\n**Markdown**", json.getString("body"))
                JSONObject().put("number", 123)
            })
        assertEquals(123, number)
        assertEquals(1, calls)
    }

    @Test fun invalidDraftAndAnonymousCannotPublish() {
        val read = { _: String, _: String -> error("unexpected request") }
        val write = { _: String, _: String, _: JSONObject -> error("unexpected write") }
        assertThrows(IllegalArgumentException::class.java) {
            publishIssue("owner/project", "", IssueDraft("Bug", ""), read, write)
        }
        assertThrows(IllegalArgumentException::class.java) {
            publishIssue("owner/project", "token", IssueDraft(" ", ""), read, write)
        }
        assertThrows(IllegalArgumentException::class.java) { issuePath("owner/../other") }
        assertThrows(IllegalArgumentException::class.java) { IssueDraft("x".repeat(257), "").payload() }
    }

    @Test fun privateOrDisabledIssueRepoCannotPublish() {
        for (details in listOf(
            JSONObject().put("private", true),
            JSONObject().put("private", false).put("has_issues", false)
        )) {
            assertThrows(IssueRejected::class.java) {
                publishIssue("owner/project", "token", IssueDraft("Bug", ""),
                    { _, _ -> details }, { _, _, _ -> error("unexpected write") })
            }
        }
    }

    @Test fun distinguishesRejectedAndUnconfirmedPost() {
        assertTrue(issueFailure(403, null) is IssueRejected)
        assertTrue(issueFailure(410, null) is IssueRejected)
        assertTrue(issueFailure(422, null) is IssueRejected)
        assertFalse(issueFailure(503, null) is IssueRejected)
        var calls = 0
        assertThrows(java.io.IOException::class.java) {
            publishIssue("owner/project", "token", IssueDraft("Bug", ""),
                { _, _ -> JSONObject().put("private", false).put("has_issues", true) },
                { _, _, _ -> calls++; throw issueFailure(503, null) })
        }
        assertEquals(1, calls)
    }
}
