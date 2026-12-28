package dev.wristgit

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class WorkspaceTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun newGistVisibilityAndEdit() {
        val data = gistPayload("note.md", "你好", "notes", false)
        assertFalse(data.getBoolean("public"))
        assertEquals("你好", data.getJSONObject("files").getJSONObject("note.md").getString("content"))
        assertTrue(gistPayload("a.txt", "text", "", true).getBoolean("public"))
        assertFalse(gistPayload("a.txt", "new", "", null).has("public"))
    }

    @Test fun gistRejectsUnsafeOrEmptyFiles() {
        for (file in listOf("", "../test", "a/b", "..")) {
            assertThrows(IllegalArgumentException::class.java) { gistPayload(file, "text", "", false) }
        }
        assertThrows(IllegalArgumentException::class.java) { gistPayload("x", "", "", false) }
        assertThrows(IllegalArgumentException::class.java) { gistPayload("x", "测".repeat(MD_LIMIT), "", false) }
    }

    @Test fun workflowTargetAndContent() {
        assertEquals(".github/workflows/ci.yml", workflowFile("ci.yml"))
        assertEquals(".github/workflows/build-2.yaml", workflowFile("build-2.yaml"))
        for (bad in listOf("ci.txt", "../ci.yml", "a/b.yaml", "ci.yml?ref=x")) {
            assertThrows(IllegalArgumentException::class.java) { workflowFile(bad) }
        }
        val yaml = "name: 打包\non: workflow_dispatch\n"
        val data = workflowCommit("feature/test", "ci", yaml, null)
        assertEquals("feature/test", data.getString("branch"))
        assertFalse(data.has("sha"))
        assertEquals(yaml, Base64.getDecoder().decode(data.getString("content")).decodeToString())
    }

    @Test fun workflowUpdatePreservesBlobVersion() {
        val sha = "b".repeat(40)
        assertEquals(sha, workflowCommit("main", "update", "name: a", sha).getString("sha"))
        assertThrows(IllegalArgumentException::class.java) { workflowCommit("main", "update", "name: a", "") }
        assertThrows(IllegalArgumentException::class.java) { workflowCommit("main", "", "name: a", sha) }
    }

    @Test fun projectValuesRemainSeparate() {
        val text = "测试 100% \"title\""
        val variables = JSONObject().put("input", JSONObject().put("title", text))
        val data = graphPayload(ProjectQueries.draft, variables)
        assertFalse(data.getString("query").contains(text))
        assertEquals(text, data.getJSONObject("variables").getJSONObject("input").getString("title"))
        assertTrue(data.getString("query").contains("\$input"))
    }

    @Test fun projectErrorsNeverCountAsSuccess() {
        for (value in listOf("""{"errors":[{"type":"FORBIDDEN"}],"data":{"node":null}}""",
            """{"data":{"addProjectV2DraftIssue":null}}""", """{"data":{}}""")) {
            assertThrows(ChangeFailure::class.java) { projectResponse(JSONObject(value)) }
        }
        assertEquals("ok", projectResponse(JSONObject("""{"data":{"node":"ok"}}""")).getString("node"))
    }
}
