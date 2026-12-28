package dev.wristgit

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.nio.file.Files
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket

class RelayTest {
    companion object {
        init { TestTexts.install() }
    }

    private val pin = "ab".repeat(32)
    private val token = "cd".repeat(32)

    @Test fun configNormalizesAddressAndCredentialsAndRedactsToken() {
        val cfg = RelayConfig.parse(" HTTPS://[2001:DB8::1]:8443/ ", "AB:".repeat(31) + "AB", token.uppercase())
        assertEquals("2001:db8::1", cfg.host)
        assertEquals("[2001:db8::1]:8443", cfg.address)
        assertEquals(8443, cfg.port)
        assertEquals(pin, cfg.fingerprint)
        assertEquals(token, cfg.token)
        assertFalse(cfg.toString().contains(token))
        assertTrue(cfg.sameDestination(RelayConfig.parse(cfg.address, pin, "ef".repeat(32))))
        assertFalse(cfg.sameDestination(RelayConfig.parse(cfg.address, "ef".repeat(32), token)))
        assertEquals("relay.example:443", RelayConfig.parse("Relay.Example:443", pin, token).address)
    }

    @Test fun configRejectsUnsafeOrMalformedInput() {
        for (address in listOf("http://relay.example:443", "relay.example", "relay.example:0",
            "relay.example:65536", "https://user:pass@relay.example:443",
            "https://relay.example:443/path", "relay.example:443?x=1", "relay.example:443#x",
            "2001:db8::1:443", "relay.example:-1", "https://")) {
            assertThrows(address, IllegalArgumentException::class.java) {
                RelayConfig.parse(address, pin, token)
            }
        }
        for (invalid in listOf("", "a".repeat(63), "z".repeat(64), "a".repeat(65))) {
            assertThrows(IllegalArgumentException::class.java) { RelayConfig.parse("host:443", invalid, token) }
            assertThrows(IllegalArgumentException::class.java) { RelayConfig.parse("host:443", pin, invalid) }
        }
    }

    @Test fun connectRequestAllowsOnlyExactGithubDestination() {
        for (host in listOf("github.com", "api.github.com", "productionresultssa12.blob.core.windows.net",
            "pipelines.actions.githubusercontent.com", "results-receiver.actions.githubusercontent.com",
            "objects.githubusercontent.com", "avatars.githubusercontent.com",
            "release-assets.githubusercontent.com", "raw.githubusercontent.com", "codeload.github.com")) {
            for (version in listOf("1.0", "1.1")) {
                assertTrue(validConnect("CONNECT $host:443 HTTP/$version\r\n\r\n", host))
            }
        }
        for (invalid in listOf("CONNECT github.com.evil:443 HTTP/1.1",
            "CONNECT github.com:80 HTTP/1.1", "CONNECT api.github.com:443 HTTP/1.1",
            "CONNECT github.com:443 HTTP/1.2", "GET github.com:443 HTTP/1.1",
            "CONNECT github.com:443 HTTP/1.1 x", "CONNECT https://github.com:443 HTTP/1.1",
            "CONNECT githubXcom:443 HTTP/1.1")) {
            assertFalse(invalid, validConnect("$invalid\r\n\r\n", "github.com"))
        }
        assertFalse(validConnect("CONNECT example.org:443 HTTP/1.1\r\n\r\n", "example.org"))
        assertEquals(200, relayResponseCode("HTTP/1.1 200 Connection Established\r\n\r\n"))
        assertEquals(407, relayResponseCode("HTTP/1.0 407\r\n\r\n"))
        assertNull(relayResponseCode("HTTP/2 200\r\n\r\n"))
    }

    @Test fun headerLimitAndOpaqueBytes() {
        val header = "HTTP/1.1 200 OK\r\n\r\n"
        val tail = byteArrayOf(0x16, 0x03, 0x01, 0xff.toByte())
        val input = ByteArrayInputStream(header.toByteArray() + tail)
        assertEquals(header, readTunnelHeader(input, header.length))
        assertArrayEquals(tail, input.readBytes())
        assertThrows(IOException::class.java) {
            readTunnelHeader(ByteArrayInputStream(header.toByteArray()), header.length - 1)
        }
        assertThrows(IOException::class.java) {
            readTunnelHeader(ByteArrayInputStream("HTTP/1.1 200 OK\r\n".toByteArray()))
        }
        assertThrows(IOException::class.java) {
            readTunnelHeader(ByteArrayInputStream(ByteArray(8193) { 'x'.code.toByte() }))
        }
    }

    @Test fun pinnedTlsSendsOnlyRelayCredentialsAndCarriesOpaqueBytes() = withServer { server, fingerprint ->
        val bytes = byteArrayOf(0x16, 0x03, 0x03, 0, 0xff.toByte(), 0x1)
        val result = CompletableFuture.supplyAsync {
            server.accept().use { peer ->
                peer.soTimeout = 5000
                val request = readTunnelHeader(peer.getInputStream())
                peer.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                peer.getOutputStream().flush()
                val actual = ByteArray(bytes.size)
                java.io.DataInputStream(peer.getInputStream()).readFully(actual)
                peer.getOutputStream().write(actual)
                peer.getOutputStream().flush()
                request to actual
            }
        }
        val cfg = RelayConfig.parse("127.0.0.1:${server.localPort}", fingerprint, token)
        RelayBridge(cfg, "api.github.com").use { bridge ->
            localSocket(bridge).use { local ->
                local.getOutputStream().write(
                    ("CONNECT api.github.com:443 HTTP/1.1\r\nHost: api.github.com:443\r\n" +
                    "Proxy-Authorization: Basic should-not-forward\r\n\r\n").toByteArray())
                assertEquals(200, relayResponseCode(readTunnelHeader(local.getInputStream())))
                local.getOutputStream().write(bytes)
                val echoed = ByteArray(bytes.size)
                java.io.DataInputStream(local.getInputStream()).readFully(echoed)
                assertArrayEquals(bytes, echoed)
                val (request, tunneled) = result.get(5, TimeUnit.SECONDS)
                assertEquals("CONNECT api.github.com:443 HTTP/1.1\r\nHost: api.github.com:443\r\n" +
                    "Proxy-Authorization: Bearer $token\r\n\r\n", request)
                assertArrayEquals(bytes, tunneled)
                assertNull(bridge.failure)
            }
        }
    }

    @Test fun wrongPinFailsBeforeCredentialsReachServer() = withServer { server, fingerprint ->
        val failed = CompletableFuture.supplyAsync {
            server.accept().use { peer ->
                peer.soTimeout = 5000
                runCatching { readTunnelHeader(peer.getInputStream()) }.isFailure
            }
        }
        val wrong = (if (fingerprint.startsWith("a")) "b" else "a") + fingerprint.substring(1)
        RelayBridge(RelayConfig.parse("127.0.0.1:${server.localPort}", wrong, token), "github.com").use { bridge ->
            localSocket(bridge).use { local ->
                local.getOutputStream().write("CONNECT github.com:443 HTTP/1.1\r\n\r\n".toByteArray())
                assertEquals(502, relayResponseCode(readTunnelHeader(local.getInputStream())))
                assertTrue(bridge.failure.orEmpty().contains("TLS"))
                assertTrue(failed.get(5, TimeUnit.SECONDS))
            }
        }
    }

    @Test fun sharedProxyKeepsOneTunnelForSequentialTraffic() = withServer { server, fingerprint ->
        val payloads = listOf("first", "second")
        val served = CompletableFuture.supplyAsync {
            server.accept().use { peer ->
                peer.soTimeout = 5000
                readTunnelHeader(peer.getInputStream())
                peer.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                peer.getOutputStream().flush()
                val input = java.io.DataInputStream(peer.getInputStream())
                val got = mutableListOf<String>()
                for (payload in payloads) {
                    val buffer = ByteArray(payload.length)
                    input.readFully(buffer)
                    got.add(String(buffer))
                    peer.getOutputStream().write(buffer)
                    peer.getOutputStream().flush()
                }
                got
            }
        }
        val cfg = RelayConfig.parse("127.0.0.1:${server.localPort}", fingerprint, token)
        val proxy = RelayProxy.forConfig(cfg)
        assertSame(proxy, RelayProxy.forConfig(RelayConfig.parse(cfg.address, fingerprint, token)))
        try {
            Socket().use { local ->
                local.connect(InetSocketAddress("127.0.0.1", (proxy.proxy.address() as InetSocketAddress).port), 5000)
                local.soTimeout = 10000
                local.getOutputStream().write(
                    "CONNECT api.github.com:443 HTTP/1.1\r\nHost: api.github.com:443\r\n\r\n".toByteArray())
                assertEquals(200, relayResponseCode(readTunnelHeader(local.getInputStream())))
                for (payload in payloads) {
                    local.getOutputStream().write(payload.toByteArray())
                    local.getOutputStream().flush()
                    val echoed = ByteArray(payload.length)
                    java.io.DataInputStream(local.getInputStream()).readFully(echoed)
                    assertEquals(payload, String(echoed))
                }
            }
            assertEquals(payloads, served.get(5, TimeUnit.SECONDS))
        } finally {
            RelayProxy.shutdown()
        }
    }

    @Test fun sharedProxyReportsRelayFailurePerHost() = withServer { server, fingerprint ->
        val answered = CompletableFuture.runAsync {
            server.accept().use { peer ->
                peer.soTimeout = 5000
                readTunnelHeader(peer.getInputStream())
                peer.getOutputStream().write("HTTP/1.1 407 Proxy Authentication Required\r\n\r\n".toByteArray())
                peer.getOutputStream().flush()
            }
        }
        val cfg = RelayConfig.parse("127.0.0.1:${server.localPort}", fingerprint, token)
        val proxy = RelayProxy.forConfig(cfg)
        try {
            val started = proxy.mark()
            Socket().use { local ->
                local.connect(InetSocketAddress("127.0.0.1", (proxy.proxy.address() as InetSocketAddress).port), 5000)
                local.soTimeout = 10000
                local.getOutputStream().write(
                    "CONNECT api.github.com:443 HTTP/1.1\r\nHost: api.github.com:443\r\n\r\n".toByteArray())
                assertEquals(502, relayResponseCode(readTunnelHeader(local.getInputStream())))
            }
            assertEquals("加速线路访问令牌无效", proxy.failureSince("api.github.com", started))
            assertNull(proxy.failureSince("github.com", started))
            answered.get(5, TimeUnit.SECONDS)
        } finally {
            RelayProxy.shutdown()
        }
    }

    @Test fun sharedProxyRejectsOtherHostsBeforeDialing() {
        val proxy = RelayProxy.forConfig(RelayConfig.parse("127.0.0.1:1", pin, token))
        try {
            Socket().use { local ->
                local.connect(InetSocketAddress("127.0.0.1", (proxy.proxy.address() as InetSocketAddress).port), 5000)
                local.soTimeout = 5000
                local.getOutputStream().write(
                    "CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n".toByteArray())
                assertEquals(502, relayResponseCode(readTunnelHeader(local.getInputStream())))
            }
        } finally {
            RelayProxy.shutdown()
        }
    }

    private fun localSocket(bridge: RelayBridge): Socket = Socket().apply {
        connect(bridge.proxy.address() as InetSocketAddress, 5000)
        soTimeout = 10000
    }

    private fun withServer(test: (SSLServerSocket, String) -> Unit) {
        val dir = Files.createTempDirectory("wristgit-relay-test").toFile()
        try {
            val p12 = File(dir, "synthetic.p12")
            val password = "test-only".toCharArray()
            val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
            val process = ProcessBuilder(keytool, "-genkeypair", "-alias", "test",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "1",
                "-dname", "CN=127.0.0.1", "-storetype", "PKCS12",
                "-keystore", p12.absolutePath, "-storepass", String(password), "-noprompt")
                .redirectErrorStream(true).redirectOutput(File(dir, "keytool.log")).start()
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                fail("Synthetic key generation timed out")
            }
            assertEquals(File(dir, "keytool.log").readText(), 0, process.exitValue())
            val ks = KeyStore.getInstance("PKCS12").apply {
                p12.inputStream().use { load(it, password) }
            }
            val pin = MessageDigest.getInstance("SHA-256").digest(ks.getCertificate("test").encoded)
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(ks, password)
            }
            val ctx = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
            (ctx.serverSocketFactory.createServerSocket() as SSLServerSocket).use { server ->
                server.bind(InetSocketAddress("127.0.0.1", 0))
                server.soTimeout = 10000
                test(server, pin)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
