package dev.wristgit

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ReviewTest {
    private fun pr() = JSONObject().put("number", 17).put("state", "open").put("changed_files", 3001)
        .put("head", JSONObject().put("sha", "a".repeat(40)))
        .put("base", JSONObject().put("sha", "b".repeat(40)))
    private val target = reviewTarget("owner/repo", 17, pr())

    @Test fun exactEndpointAndExplicitEventForAllThreeActions() {
        for (event in ReviewEvent.values()) {
            val text = if (event == ReviewEvent.APPROVE) "" else "意见\n第二行"
            val sent = target.submit(event, text, {
                assertEquals("/repos/owner/repo/pulls/17", it)
                pr()
            }) { path, data ->
                assertEquals("/repos/owner/repo/pulls/17/reviews", path)
                assertEquals("a".repeat(40), data.getString("commit_id"))
                assertEquals(event.name, data.getString("event"))
                assertEquals(text, data.optString("body"))
                "OK"
            }
            assertEquals("OK", sent)
        }
        assertEquals(listOf("COMMENT", "REQUEST_CHANGES", "APPROVE"), ReviewEvent.values().map { it.name })
    }

    @Test fun invalidCommentsOrStaleVersionsCannotWrite() {
        for (event in listOf(ReviewEvent.COMMENT, ReviewEvent.REQUEST_CHANGES)) {
            assertThrows(IllegalArgumentException::class.java) { target.payload(event, " \n") }
        }
        val head = pr().apply { getJSONObject("head").put("sha", "c".repeat(40)) }
        val base = pr().apply { getJSONObject("base").put("sha", "c".repeat(40)) }
        for (changed in listOf(head, base, pr().put("state", "closed"))) {
            assertThrows(ChangeFailure::class.java) {
                target.submit(ReviewEvent.APPROVE, "", { changed }) { _, _ -> error("stale review") }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { reviewTarget("owner/repo", 18, pr()) }
    }

    @Test fun networkFailureNeverRetriesAndDeniedPermissionIsClear() {
        var writes = 0
        assertThrows(IOException::class.java) {
            target.submit(ReviewEvent.COMMENT, "OK", { pr() }) { _, _ ->
                writes++
                throw IOException()
            }
        }
        assertEquals(1, writes)
        val failure = assertThrows(ChangeFailure::class.java) {
            target.submit(ReviewEvent.COMMENT, "OK", { pr() }) { _, _ -> throw ChangeFailure("403", 403) }
        }
        assertTrue(failure.message!!.contains("权限"))
    }

    @Test fun failedPreflightKeepsReviewAndOnlyExplicitRetryPosts() {
        var posts = 0
        val write = { _: String, data: JSONObject -> posts++; data.getString("body") }
        for (failure in listOf(IOException(), java.net.SocketTimeoutException())) {
            val error = assertThrows(ReviewNotSent::class.java) {
                target.submit(ReviewEvent.COMMENT, "意见", { throw failure }, write)
            }
            assertTrue(definiteFailure(error))
            assertTrue(userMessage(error).contains("已保留"))
        }
        assertEquals(0, posts)
        assertEquals("意见", target.submit(ReviewEvent.COMMENT, "意见", { pr() }, write))
        assertEquals(1, posts)
        val error = assertThrows(java.net.SocketTimeoutException::class.java) {
            target.submit(ReviewEvent.APPROVE, "", { pr() }) { _, _ ->
                posts++
                throw java.net.SocketTimeoutException()
            }
        }
        assertFalse(definiteFailure(error))
        assertEquals(2, posts)
    }

    @Test fun filesAreBoundedByGithubLimit() {
        assertEquals("/repos/owner/repo/pulls/17/files?per_page=20&page=150", target.filesPath(150))
        assertThrows(IllegalArgumentException::class.java) { target.filesPath(151) }
        assertThrows(IllegalArgumentException::class.java) { target.filesPath(0) }
    }

    @Test fun wideSquarePairsChangesButPreservesContext() {
        assertFalse(splitReview(true, 400, 1f))
        assertFalse(splitReview(false, 200, 1f))
        assertFalse(splitReview(false, 280, 1.3f))
        assertTrue(splitReview(false, 280, 1f))
        assertEquals(listOf("@@" to "@@", "-one" to "+new", "-two" to "", " line" to " line",
            "" to "+three", "-four" to ""), reviewRows(reviewPages("@@\n-one\n-two\n+new\n line\n+three\n-four\n").single()).map { it.first?.raw.orEmpty() to it.second?.raw.orEmpty() })
    }

    @Test fun continuationsCannotReverseDiffDirection() {
        val header = "@@ -1 +1 @@\n"
        for ((prefix, suffix, expected) in listOf(
            Triple("-", "+tail", PatchKind.REMOVE),
            Triple("+", "-tail", PatchKind.ADD),
            Triple(" ", "@@tail", PatchKind.CONTEXT)
        )) {
            for (length in 5999..6001) {
                val body = prefix + "a".repeat(length - 1) + suffix
                val pages = reviewPages(header + body + "\r\n")
                val pieces = pages.flatten().drop(1)
                assertEquals(body, pieces.joinToString("") { it.raw })
                assertTrue(pieces.all { it.kind == expected })
                assertTrue(pieces.last().continued)
                assertTrue(pieces.last().display.startsWith("↳ 续行"))
                val row = reviewRows(pages.last()).first()
                assertEquals(expected != PatchKind.ADD, row.first != null)
                assertEquals(expected != PatchKind.REMOVE, row.second != null)
            }
        }
        val original = header + "-" + "a".repeat(5987) + "+tail\n+new\n"
        assertEquals(listOf(PatchKind.HEADER, PatchKind.REMOVE, PatchKind.ADD),
            reviewPages(original).flatten().map { it.kind })
    }

    @Test fun pageLimitsAndSurrogates() {
        assertTrue(reviewPages("").isEmpty())
        val long = "+" + "a".repeat(5998) + "🌙" + "x".repeat(12000)
        val lines = reviewPages(long).flatten()
        assertEquals(long, lines.joinToString("") { it.raw })
        assertFalse(lines.any { it.raw.last().isHighSurrogate() })
        assertEquals(listOf(80, 1), reviewPages(" line\n".repeat(81)).map { it.size })
        assertEquals(1, reviewPages("x".repeat(6000) + "\r\n").size)
    }
}
