package dev.wristgit

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RunGraphTest {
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
