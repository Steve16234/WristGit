package dev.wristgit

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class JobLogRouteTest {
    companion object {
        init { TestTexts.install() }
    }

    private val link = "https://productionresultssa3.blob.core.windows.net/job?sig=test-only"
    private class Fake(url: URL, val code: Int, val location: String?) : HttpURLConnection(url) {
        var closed = false
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = true
        override fun getResponseCode() = code
        override fun getHeaderField(name: String) = if (name == "Location") location else null
        override fun getInputStream() = "log output".byteInputStream()
    }

    @Test fun bothHopsUseSameOpenerAndOnlyApiReceivesToken() {
        for (step in listOf(null, 4)) {
            val calls = mutableListOf<Fake>()
            val log = requestJobLog(logPath("a/b", 42, step), "login") { url ->
                val conn = if (calls.isEmpty()) Fake(url, 302, link) else Fake(url, 200, null)
                calls.add(conn)
                RoutedConnection(conn)
            }
            assertEquals("log output", log.text)
            assertEquals(listOf("api.github.com", URL(link).host), calls.map { it.url.host })
            assertEquals("Bearer login", calls[0].getRequestProperty("Authorization"))
            assertNull(calls[1].getRequestProperty("Authorization"))
            assertTrue(calls.all { it.closed && !it.instanceFollowRedirects })
        }
    }

    @Test fun failureNeverFallsBackOrExposesSignedLink() {
        var count = 0
        val err = assertThrows(IOException::class.java) {
            requestJobLog(logPath("a/b", 42, null), "login") { url ->
                if (++count == 2) throw IOException(link)
                RoutedConnection(Fake(url, 302, link))
            }
        }
        assertEquals(2, count)
        assertFalse(err.message.orEmpty().contains("sig="))
        assertThrows(IOException::class.java) { RelayState(true).open(URL(link)) }
    }

    @Test fun disallowOtherStorageTenantsAndHostConfusion() {
        for (host in listOf("example.blob.core.windows.net", "evil.actions.githubusercontent.com",
            "productionresultssa1.blob.core.windows.net.evil.com", "productionresultssa.blob.core.windows.net")) {
            assertFalse(relayHostAllowed(host))
            assertFalse(trustedLogUrl("https://$host/log"))
        }
        assertFalse(trustedLogUrl("https://api.github.com/log"))
        assertFalse(trustedLogUrl(link.replace("https:", "http:")))
    }
}
