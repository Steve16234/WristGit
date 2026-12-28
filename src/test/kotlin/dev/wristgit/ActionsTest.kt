package dev.wristgit

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ActionsTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun defaultsAndInputs() {
        assertFalse(dispatchPayload("main", "").has("inputs"))
        val data = dispatchPayload(" feature/a ", "mode=test=a\nflag=false\nempty=")
        assertEquals("feature/a", data.getString("ref"))
        assertEquals("test=a", data.getJSONObject("inputs").getString("mode"))
        assertEquals("false", data.getJSONObject("inputs").get("flag"))
        assertEquals("", data.getJSONObject("inputs").getString("empty"))
    }

    @Test fun invalidTargetsAndInputs() {
        assertEquals("/repos/a/b/actions/workflows/42", workflowPath("a/b", 42))
        assertThrows(IllegalArgumentException::class.java) { workflowPath("a/..", 2) }
        assertThrows(IllegalArgumentException::class.java) { workflowPath("a/b", 0) }
        assertThrows(IllegalArgumentException::class.java) { dispatchPayload(" ", "") }
        for (bad in listOf("oops", "=no", "k=1\nk=2")) {
            assertThrows(IllegalArgumentException::class.java) { dispatchPayload("main", bad) }
        }
    }

    @Test fun statusAndErrors() {
        assertEquals("运行中", runState(JSONObject("""{"status":"in_progress","conclusion":null}""")))
        assertEquals("✓ 成功", runState(JSONObject("""{"status":"completed","conclusion":"success"}""")))
        assertTrue(dispatchFailure(422, null) is DispatchRejected)
        assertFalse(dispatchFailure(502, null) is DispatchRejected)
    }
}
