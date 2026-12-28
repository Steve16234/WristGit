package dev.wristgit

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RunGraphTest {
    companion object {
        init { TestTexts.install() }
    }

    private fun job(name: String) = JSONObject().put("name", name)
    private val jobs = listOf(job("release"), job("Build APK"), job("relay"))

    @Test fun parallelAndJoin() {
        val yaml = """
            jobs:
              apk:
                name: Build APK
                runs-on: ubuntu-latest
              relay:
                runs-on: ubuntu-latest
              release:
                needs: [apk, relay]
                runs-on: ubuntu-latest
        """.trimIndent()
        for (source in listOf(yaml, yaml.replace("[apk, relay]", "\n      - apk\n      - relay"))) {
            val graph = jobGraph(jobs, source)
            assertTrue(graph.resolved)
            assertEquals(listOf("Build APK", "relay", "release"), graph.nodes.map { it.job.text("name") })
            assertEquals(listOf(0, 1), graph.nodes.last().parents)
        }
    }

    @Test fun unresolvedNeverInventsEdges() {
        for (source in listOf(null, "jobs:\n  a:\n    needs: b\n  b:\n    needs: a",
            "jobs:\n  a:\n    strategy:\n      matrix: {}\n  b:\n    needs: a",
            "jobs:\n  a:\n    needs: unknown\n  b:\n    runs-on: ubuntu-latest")) {
            val graph = jobGraph(listOf(job("a"), job("b")), source)
            assertFalse(graph.resolved)
            assertTrue(graph.nodes.all { it.parents.isEmpty() })
        }
    }


    @Test fun groupsStackJobsWithSameNeeds() {
        val yaml = """
            jobs:
              apk:
                name: Build APK
                runs-on: ubuntu-latest
              relay:
                runs-on: ubuntu-latest
              release:
                needs: [apk, relay]
                runs-on: ubuntu-latest
        """.trimIndent()
        val groups = jobGroups(jobGraph(jobs, yaml))
        assertEquals(listOf(listOf(0, 1), listOf(2)), groups.map { it.jobs })
        assertEquals(listOf(emptyList(), listOf(0)), groups.map { it.parents })
    }

    @Test fun groupsKeepNonAdjacentDependencies() {
        val names = listOf("a", "b", "c", "f", "g")
        val yaml = """
            jobs:
              a:
                runs-on: ubuntu-latest
              b:
                needs: a
                runs-on: ubuntu-latest
              c:
                needs: a
                runs-on: ubuntu-latest
              f:
                needs: [b, c]
                runs-on: ubuntu-latest
              g:
                needs: [a, f]
                runs-on: ubuntu-latest
        """.trimIndent()
        val graph = jobGraph(names.map { job(it) }, yaml)
        assertTrue(graph.resolved)
        val groups = jobGroups(graph)
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3), listOf(4)), groups.map { it.jobs })
        assertEquals(listOf(emptyList(), listOf(0), listOf(1), listOf(0, 2)), groups.map { it.parents })
    }

    @Test fun unresolvedGraphIsOneGroup() {
        val groups = jobGroups(jobGraph(listOf(job("a"), job("b")), null))
        assertEquals(listOf(listOf(0, 1)), groups.map { it.jobs })
        assertTrue(groups.single().parents.isEmpty())
    }

    @Test fun outcomesMatchGitHubIcons() {
        fun state(status: String, conclusion: String?) = JSONObject().apply {
            put("status", status)
            put("conclusion", conclusion ?: JSONObject.NULL)
        }
        assertEquals(JobOutcome.SUCCESS, jobOutcome(state("completed", "success")))
        assertEquals(JobOutcome.FAILURE, jobOutcome(state("completed", "failure")))
        assertEquals(JobOutcome.FAILURE, jobOutcome(state("completed", "timed_out")))
        assertEquals(JobOutcome.CANCELLED, jobOutcome(state("completed", "cancelled")))
        assertEquals(JobOutcome.SKIPPED, jobOutcome(state("completed", "skipped")))
        assertEquals(JobOutcome.WAITING, jobOutcome(state("waiting", null)))
        assertEquals(JobOutcome.RUNNING, jobOutcome(state("in_progress", null)))
        assertEquals(JobOutcome.QUEUED, jobOutcome(state("queued", null)))
    }

    @Test fun durationsUseGitHubShortForm() {
        assertEquals("31s", durationLabel(31_000))
        assertEquals("1m 5s", durationLabel(65_000))
        assertEquals("1h 2m", durationLabel(3_720_000))
        assertEquals("0s", durationLabel(-5))
        val now = utcMillis("2026-12-27T10:01:05Z")!!
        fun run(status: String, end: String?) = JSONObject().apply {
            put("status", status)
            put("started_at", "2026-12-27T10:00:00Z")
            put("completed_at", end ?: JSONObject.NULL)
        }
        assertEquals("1m 5s", jobDuration(run("completed", "2026-12-27T10:01:05Z"), now))
        assertEquals("45s", jobDuration(run("in_progress", null), utcMillis("2026-12-27T10:00:45Z")!!))
        assertEquals("", jobDuration(run("queued", null), now))
        assertEquals("", jobDuration(JSONObject().put("status", "queued"), now))
        assertEquals("", jobDuration(run("completed", "2026-12-27T09:59:00Z"), now))
    }

    @Test fun stepsDecideDefaultLogView() {
        val step = JSONObject().put("name", "build").put("number", 1)
        assertTrue(jobHasSteps(JSONObject().put("steps", JSONArray().put(step))))
        assertFalse(jobHasSteps(JSONObject()))
        assertFalse(jobHasSteps(JSONObject().put("steps", JSONArray()).put("conclusion", "success")))
        assertFalse(jobHasSteps(JSONObject().put("steps", JSONArray().put(step)).put("conclusion", "skipped")))
    }

    @Test fun scopedPaths() {
        assertEquals("/repos/a/b/actions/runs/17/attempts/2/jobs?per_page=50&page=1", runJobsPath("a/b",17,2,1))
        assertEquals("/repos/a/b/actions/jobs/33/logs", logPath("a/b",33,null))
        assertEquals("/repos/a/b/actions/jobs/33/steps/4/logs", logPath("a/b",33,4))
        assertThrows(IllegalArgumentException::class.java) { logPath("a/b",33,0) }
    }

    @Test fun logDestinations() {
        assertTrue(trustedLogUrl("https://productionresultssa12.blob.core.windows.net/logs?sig=abc"))
        assertTrue(trustedLogUrl("https://pipelines.actions.githubusercontent.com/log"))
        for (url in listOf("https://example.org", "http://example.blob.core.windows.net/a",
            "https://example.blob.core.windows.net.bad.org/a", "https://a@x.blob.core.windows.net/a",
            "https://x.blob.core.windows.net:8080/a")) assertFalse(trustedLogUrl(url))
    }

    @Test fun logLimitsAndFormatting() {
        val line = "2026-12-27T10:20:30.555Z \u001b[31m失败\u001b[0m\r\n"
        assertEquals("10:20:30 失败\n", readLog(line.byteInputStream()).text)
        assertEquals(JobLog("defg", true), readLog("abcdefg".byteInputStream(), 4))
        assertEquals(JobLog("abcd", false), readLog("abcd".byteInputStream(), 4))
    }
}
