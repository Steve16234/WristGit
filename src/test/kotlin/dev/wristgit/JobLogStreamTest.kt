package dev.wristgit

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class JobLogStreamTest {
    private val link = "https://productionresultssa3.blob.core.windows.net/job?sig=test-only"

    private class Fake(
        url: URL,
        private val code: Int,
        private val headers: Map<String, String> = emptyMap(),
        private val body: String = ""
    ) : HttpURLConnection(url) {
        var closed = false
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = true
        override fun getResponseCode() = code
        override fun getHeaderField(name: String) = headers[name]
        override fun getInputStream(): InputStream = object : InputStream() {
            private val inner = body.byteInputStream()
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len)
        }
    }

    @Test fun largeLogFetchesOnlyTailWithRange() {
        val calls = mutableListOf<Fake>()
        val log = requestJobLogStream(logPath("a/b", 42, null), "login", { url ->
            val conn = when (calls.size) {
                0 -> Fake(url, 302, mapOf("Location" to link))
                1 -> Fake(url, 200, mapOf("Content-Length" to "9"), "abcdefghi")
                else -> Fake(url, 206, mapOf("Content-Range" to "bytes 5-8/9"), "fghi")
            }
            calls.add(conn)
            RoutedConnection(conn)
        }, capacity = 4)
        assertEquals(JobLog("fghi", true), log)
        assertEquals(3, calls.size)
        assertEquals(listOf("api.github.com", URL(link).host, URL(link).host), calls.map { it.url.host })
        assertNull(calls[1].getRequestProperty("Range"))
        assertEquals("bytes=5-8", calls[2].getRequestProperty("Range"))
        assertNull(calls[1].getRequestProperty("Authorization"))
        assertNull(calls[2].getRequestProperty("Authorization"))
        assertTrue(calls.all { it.closed })
    }

    @Test fun smallLogArrivesInSingleBlobRequest() {
        val calls = mutableListOf<Fake>()
        val log = requestJobLogStream(logPath("a/b", 42, null), "login", { url ->
            val conn = if (calls.size == 0) Fake(url, 302, mapOf("Location" to link))
                else Fake(url, 200, mapOf("Content-Length" to "5"), "hello")
            calls.add(conn)
            RoutedConnection(conn)
        }, capacity = 16)
        assertEquals(JobLog("hello", false), log)
        assertEquals(2, calls.size)
        assertNull(calls[1].getRequestProperty("Range"))
    }

    @Test fun serverIgnoringRangeFallsBackToWholeBody() {
        val calls = mutableListOf<Fake>()
        val log = requestJobLogStream(logPath("a/b", 42, null), "login", { url ->
            val conn = when (calls.size) {
                0 -> Fake(url, 302, mapOf("Location" to link))
                1 -> Fake(url, 200, mapOf("Content-Length" to "9"), "abcdefghi")
                else -> Fake(url, 200, body = "abcdefghi")
            }
            calls.add(conn)
            RoutedConnection(conn)
        }, capacity = 4)
        assertEquals(JobLog("fghi", true), log)
        assertEquals(3, calls.size)
        assertEquals("bytes=5-8", calls[2].getRequestProperty("Range"))
    }

    @Test fun missingLogIsPendingNotRejected() {
        var count = 0
        val error = assertThrows(LogPending::class.java) {
            requestJobLogStream(logPath("a/b", 42, 3), "login", { url ->
                count++
                RoutedConnection(Fake(url, 404))
            })
        }
        assertEquals(1, count)
        assertEquals("日志尚未生成、已过期或无权访问", error.message)
    }

    @Test fun signedBlobMissingIsPending() {
        var count = 0
        assertThrows(LogPending::class.java) {
            requestJobLogStream(logPath("a/b", 42, null), "login", { url ->
                val conn = if (count++ == 0) Fake(url, 302, mapOf("Location" to link))
                    else Fake(url, 404)
                RoutedConnection(conn)
            })
        }
        assertEquals(2, count)
    }

    @Test fun progressShowsGrowingTail() {
        val chunks = List("abcdefghi".length) { "abcdefghi".substring(it, it + 1) }
        val input = object : InputStream() {
            private var index = 0
            override fun read(): Int = if (index < chunks.size) chunks[index++][0].code else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val value = read()
                if (value < 0) return -1
                b[off] = value.toByte()
                return 1
            }
        }
        val seen = mutableListOf<JobLog>()
        val log = readLog(input, capacity = 4, onProgress = { seen.add(it) }, progressInterval = 0)
        assertEquals(JobLog("fghi", true), log)
        assertEquals(listOf("a", "ab", "abc", "abcd", "bcde"), seen.take(5).map { it.text })
        assertEquals(log, seen.last())
        assertEquals(false, seen.first().clipped)
        assertTrue(seen.last().clipped)
    }

    @Test fun cancellationStopsReading() {
        var checks = 0
        assertThrows(LogCancelled::class.java) {
            readLog("abcdefghi".byteInputStream(), capacity = 4, cancelled = { ++checks > 1 })
        }
        assertEquals(2, checks)
    }

    @Test fun transportFailureNeverLeaksSignedLink() {
        var count = 0
        val error = assertThrows(IOException::class.java) {
            requestJobLogStream(logPath("a/b", 42, null), "login", { url ->
                if (++count == 1) RoutedConnection(Fake(url, 302, mapOf("Location" to link)))
                else throw IOException(link)
            })
        }
        assertEquals(2, count)
        assertFalse(error.message.orEmpty().contains("sig="))
    }
}
