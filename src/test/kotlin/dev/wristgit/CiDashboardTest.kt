package dev.wristgit

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CiDashboardTest {
    companion object { init { TestTexts.install() } }

    private fun run(status: String, conclusion: String? = null) = JSONObject()
        .put("id", 8000000000L).put("run_attempt", 2)
        .put("status", status).put("conclusion", conclusion ?: JSONObject.NULL)

    @Test fun watchListIsBoundedAndCaseInsensitive() {
        assertEquals(listOf("x/Y", "y/b"), ciNames(" x/Y \nX/y\nx/..\na/b/c\ny/b\nhttps://github.com/x/y"))
        assertEquals(CI_LIMIT, ciNames((1..20).joinToString("\n") { "a/b$it" }).size)
        assertEquals("/repos/a/b/actions/runs?per_page=1", ciLatestPath("a/b"))
        assertThrows(IllegalArgumentException::class.java) { ciLatestPath("a/b?private") }
    }

    @Test fun onlyEligibleRunsHaveControls() {
        for (status in listOf("queued", "in_progress", "waiting", "pending", "requested"))
            assertEquals(CiAction.CANCEL, ciAction(run(status)))
        assertEquals(CiAction.RERUN, ciAction(run("completed", "failure")))
        assertEquals(CiAction.RERUN, ciAction(run("completed", "timed_out")))
        for (outcome in listOf("success", "cancelled", "neutral", "skipped", null))
            assertNull(ciAction(run("completed", outcome)))
        assertNull(ciAction(run("queued").put("id", -1)))
        assertNull(ciAction(run("queued").put("run_attempt", 0)))
        assertNull(ciAction(run("unknown")))
    }

    @Test fun postHasExactTargetAndNoNetworkRetries() {
        for ((selected, endpoint) in listOf(
            run("completed", "failure") to "rerun-failed-jobs", run("queued") to "cancel"
        )) {
            val calls = mutableListOf<String>()
            assertThrows(IOException::class.java) {
                submitCiAction("org/repo", selected, ciAction(selected)!!,
                    { calls.add(it); selected }, { calls.add(it); throw IOException("timeout") })
            }
            val path = "/repos/org/repo/actions/runs/8000000000"
            assertEquals(listOf(path, "$path/$endpoint"), calls)
        }
    }

    @Test fun changedAttemptOrStateNeverPosted() {
        for (latest in listOf(run("queued").put("run_attempt", 3), run("completed", "success"),
                run("queued").put("id", 5))) {
            assertThrows(ChangeFailure::class.java) {
                submitCiAction("x/y", run("queued"), CiAction.CANCEL, { latest }) { error("unexpected POST") }
            }
        }
    }

    @Test fun permissionDeniedIsActionable() {
        val selected = run("in_progress")
        val error = assertThrows(ChangeFailure::class.java) {
            submitCiAction("x/y", selected, CiAction.CANCEL, { selected }) { throw changeFailure(403) }
        }
        assertTrue(definiteFailure(error))
        assertTrue(userMessage(error).contains("Actions 写权限"))
    }

    @Test fun firstFailedStepHasLogAndMissingStepFallsBackToJob() {
        val job = run("completed", "failure")
        assertNull(failedStep(job))
        val steps = JSONArray().put(run("completed", "success").put("number", 1))
            .put(run("completed", "failure").put("number", 2))
            .put(run("completed", "failure").put("number", 3))
        assertEquals(2, failedStep(job.put("steps", steps))!!.getInt("number"))
    }
}
