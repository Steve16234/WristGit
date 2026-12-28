package dev.wristgit

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class CodeChangesTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun filePathsAllowNestedNamesAndRejectTraversal() {
        assertEquals(".github/workflows/ci.yml", repoFilePath(" .github/workflows/ci.yml "))
        assertEquals("src/main/a b.kt", repoFilePath("src/main/a b.kt"))
        for (bad in listOf("", "/etc/passwd", "dir/", "a//b", "a/../b", "./a", "a/.git/config",
            "a\\b", "a".repeat(256), "a".repeat(200) + "/" + "b".repeat(200))) {
            assertThrows(IllegalArgumentException::class.java) { repoFilePath(bad) }
        }
    }

    @Test fun branchNamesFollowRefFormat() {
        assertEquals("feature/fix-1", validBranchName(" feature/fix-1 "))
        for (bad in listOf("", " ", "a b", "a..b", "/a", "a/", "-a", ".a", "a.lock", "a~b", "a^b",
            "a:b", "a?b", "a*b", "a[b", "@", "a@{b}", "a//b")) {
            assertThrows(IllegalArgumentException::class.java) { validBranchName(bad) }
        }
    }

    @Test fun fileCommitCarriesBase64AndVersion() {
        val sha = "a".repeat(40)
        val payload = fileCommitPayload(" 更新说明 ", "你好\n", sha, "feature/test")
        assertEquals("更新说明", payload.getString("message"))
        assertEquals(sha, payload.getString("sha"))
        assertEquals("feature/test", payload.getString("branch"))
        assertEquals("你好\n", Base64.getDecoder().decode(payload.getString("content")).decodeToString())
        val created = fileCommitPayload("新建", "text", null, null)
        assertFalse(created.has("sha"))
        assertFalse(created.has("branch"))
        for (bad in listOf("x".repeat(101), "a\nb", " ")) {
            assertThrows(IllegalArgumentException::class.java) { fileCommitPayload(bad, "text", null) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            fileCommitPayload("m", "测".repeat(MD_LIMIT), null)
        }
        assertThrows(IllegalArgumentException::class.java) { fileCommitPayload("m", "text", "not-a-sha") }
    }

    @Test fun deleteAndBranchPayloadsValidateInput() {
        val sha = "b".repeat(40)
        val deleted = fileDeletePayload("删除", sha, "main")
        assertEquals(sha, deleted.getString("sha"))
        assertEquals("main", deleted.getString("branch"))
        assertThrows(IllegalArgumentException::class.java) { fileDeletePayload("删除", "") }

        val branch = newBranchPayload("release/1.0", sha)
        assertEquals("refs/heads/release/1.0", branch.getString("ref"))
        assertEquals(sha, branch.getString("sha"))
        assertThrows(IllegalArgumentException::class.java) { newBranchPayload("bad name", sha) }
        assertThrows(IllegalArgumentException::class.java) { newBranchPayload("ok", "zz") }
    }

    @Test fun apiPathsEncodeSegments() {
        assertEquals("/repos/a/b/git/ref/heads/feature/test", branchRefPath("a/b", "feature/test"))
        assertEquals("/repos/a/b/git/refs/heads/release/1.0", branchDeletePath("a/b", "release/1.0"))
        assertEquals("a%20b/%2A", encodePath("a b/*"))
        assertThrows(IllegalArgumentException::class.java) { branchDeletePath("a/b", "bad name") }
    }

    @Test fun issueLabelsAndAssigneesAreListed() {
        val item = JSONObject()
            .put("labels", JSONArray().put(JSONObject().put("name", "bug")).put(JSONObject().put("name", " ")))
            .put("assignees", JSONArray().put(JSONObject().put("login", "alice")))
        assertEquals(listOf("bug"), labelNames(item))
        assertEquals(listOf("alice"), assigneeNames(item))
        assertEquals(emptyList<String>(), labelNames(JSONObject()))
        assertEquals(emptyList<String>(), assigneeNames(JSONObject()))
    }
}
