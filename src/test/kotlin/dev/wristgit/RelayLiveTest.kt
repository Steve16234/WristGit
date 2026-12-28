package dev.wristgit

import org.junit.Assert.*
import org.junit.Test
import java.net.URL

/**
 * Opt-in live check through the deployed relay. Runs only when
 * WRISTGIT_RELAY_TOKEN holds the relay access token; it is never printed or stored.
 */
class RelayLiveTest {
    companion object {
        init { TestTexts.install() }
    }

    private fun route(): RelayState? {
        val config = BuiltInRelay.config(System.getenv("WRISTGIT_RELAY_TOKEN").orEmpty()) ?: return null
        return RelayState(true, config)
    }

    private fun open(route: RelayState, url: String): Int {
        val handle = route.open(URL(url))
        try {
            val connection = handle.connection
            connection.connectTimeout = 9000
            connection.readTimeout = 15000
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "WristGit/0.6.4")
            return connection.responseCode
        } finally {
            handle.close()
        }
    }

    private fun follow(route: RelayState, url: String): Int {
        var current = url
        repeat(5) {
            val handle = route.open(URL(current))
            try {
                val connection = handle.connection
                connection.connectTimeout = 9000
                connection.readTimeout = 15000
                connection.useCaches = false
                connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "WristGit/0.6.4")
                val code = connection.responseCode
                if (code !in setOf(301, 302, 303, 307, 308)) return code
                current = URL(URL(current), connection.getHeaderField("Location")).toString()
                assertTrue("redirect host not allowed: $current", downloadUrlAllowed(current))
            } finally {
                handle.close()
            }
        }
        return -1
    }

    @Test fun relayReachesGithubContentHosts() {
        val route = route() ?: return
        assertEquals(200, open(route, "https://avatars.githubusercontent.com/u/9919?s=128"))
        assertEquals(200, open(route, "https://raw.githubusercontent.com/Steve16234/WristGit/main/README.md"))
        assertEquals(200, follow(route, "https://github.com/Steve16234/WristGit/releases/download/v0.4.0/WristGit-0.4.0.apk"))
        assertEquals(200, open(route, "https://codeload.github.com/Steve16234/WristGit/legacy.zip/refs/tags/v0.4.0"))
        assertThrows(IllegalArgumentException::class.java) { route.open(URL("https://example.com/")) }
    }
}
